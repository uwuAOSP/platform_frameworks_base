/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.smartspace;

import android.app.smartspace.ISmartspaceCallback;
import android.app.smartspace.SmartspaceConfig;
import android.app.smartspace.SmartspaceSessionId;
import android.app.smartspace.SmartspaceTarget;
import android.app.smartspace.SmartspaceTargetEvent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ParceledListSlice;
import android.os.Handler;
import android.os.IBinder;
import android.os.RemoteCallbackList;
import android.os.RemoteException;
import android.os.UserHandle;
import android.os.UserManager;
import android.service.smartspace.ISmartspaceService;
import android.service.smartspace.SmartspaceService;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.Slog;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.infra.AbstractRemoteService.AsyncRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Merges two independent Smartspace connections for one SystemUI session. */
final class MergedSmartspaceSession {
    private static final String TAG = "MergedSmartspaceSession";
    private static final int BIND_FLAGS = Context.BIND_AUTO_CREATE | Context.BIND_FOREGROUND_SERVICE
            | Context.BIND_INCLUDE_CAPABILITIES;
    private static final long BIND_RETRY_DELAY_MS = 5_000;

    private final Context mContext;
    private final Object mLock;
    private final Handler mHandler;
    private final SmartspaceConfig mConfig;
    private final SmartspaceSessionId mSessionId;
    private final List<Provider> mProviders;
    private final RemoteCallbackList<ISmartspaceCallback> mCallbacks = new RemoteCallbackList<>();
    private final Runnable mExpireTargets = this::expireTargets;
    private final Runnable mPublishTargets = this::expireTargets;

    @GuardedBy("mLock")
    private boolean mDestroyed;
    @GuardedBy("mLock")
    private List<SmartspaceTarget> mPublishedTargets = List.of();
    @GuardedBy("mLock")
    private Map<TargetKey, Provider> mTargetOwners = Map.of();
    @GuardedBy("mLock")
    private Map<TargetKey, Provider> mPreviousTargetOwners = Map.of();
    @GuardedBy("mLock")
    private SmartspaceTargetEvent mSurfaceEvent;

    MergedSmartspaceSession(Context context, Object lock, SmartspaceConfig config,
            SmartspaceSessionId sessionId, ComponentName primary, ComponentName supplemental) {
        mContext = context;
        mLock = lock;
        mHandler = context.getMainThreadHandler();
        mConfig = config;
        mSessionId = sessionId;
        mProviders = List.of(new Provider(primary), new Provider(supplemental));
    }

    @GuardedBy("mLock")
    void bindLocked() {
        for (Provider provider : mProviders) {
            provider.bindLocked();
        }
    }

    @GuardedBy("mLock")
    void addCallbackLocked(ISmartspaceCallback callback) {
        if (mCallbacks.register(callback)) {
            sendTargets(callback, new ParceledListSlice<>(mPublishedTargets));
        }
    }

    @GuardedBy("mLock")
    void removeCallbackLocked(ISmartspaceCallback callback) {
        mCallbacks.unregister(callback);
    }

    @GuardedBy("mLock")
    void requestUpdateLocked() {
        for (Provider provider : mProviders) {
            provider.bindLocked();
            provider.sendLocked(service -> service.requestSmartspaceUpdate(mSessionId));
        }
    }

    @GuardedBy("mLock")
    void notifyEventLocked(SmartspaceTargetEvent event) {
        final SmartspaceTarget target = event.getSmartspaceTarget();
        if (target == null) {
            if (event.getEventType() == SmartspaceTargetEvent.EVENT_UI_SURFACE_SHOWN
                    || event.getEventType() == SmartspaceTargetEvent.EVENT_UI_SURFACE_HIDDEN) {
                mSurfaceEvent = event;
            }
            for (Provider provider : mProviders) {
                provider.sendLocked(service -> service.notifySmartspaceEvent(mSessionId, event));
            }
            return;
        }
        final TargetKey key = TargetKey.from(target);
        final Provider owner = mTargetOwners.getOrDefault(key, mPreviousTargetOwners.get(key));
        if (owner != null) {
            owner.sendLocked(service -> service.notifySmartspaceEvent(mSessionId, event));
        }
    }

    private void expireTargets() {
        synchronized (mLock) {
            publishTargetsLocked();
        }
    }

    @GuardedBy("mLock")
    void destroyLocked() {
        mDestroyed = true;
        mHandler.removeCallbacks(mExpireTargets);
        mHandler.removeCallbacks(mPublishTargets);
        mCallbacks.kill();
        for (Provider provider : mProviders) {
            provider.sendLocked(service -> service.onDestroySmartspaceSession(mSessionId));
            provider.unbindLocked();
        }
    }

    @GuardedBy("mLock")
    void invalidateLocked() {
        // A null result tells the SystemUI client to open a new session. An empty list is
        // an ordinary update and does not mean the session was removed.
        mCallbacks.broadcast(callback -> sendTargets(callback, null));
    }

    @GuardedBy("mLock")
    private void publishTargetsLocked() {
        if (mDestroyed) return;

        final long now = System.currentTimeMillis();
        long nextUpdate = Long.MAX_VALUE;
        final List<SmartspaceTarget> targets = new ArrayList<>();
        final ArrayMap<TargetKey, Provider> owners = new ArrayMap<>();
        final ArraySet<UserTargetId> targetIds = new ArraySet<>();
        final ArraySet<UserHandle> weatherUsers = new ArraySet<>();
        for (Provider provider : mProviders) {
            for (SmartspaceTarget target : provider.mTargets) {
                // AiAi timestamps flashlight cards at creation. The provider removes them
                // when the torch turns off, so they must not expire on a timer.
                final long expiry = target.getFeatureType() == SmartspaceTarget.FEATURE_FLASHLIGHT
                        ? 0 : target.getExpiryTimeMillis();
                if (expiry > 0 && expiry <= now) continue;
                final UserTargetId id = new UserTargetId(
                        target.getUserHandle(), target.getSmartspaceTargetId());
                if (targetIds.contains(id)) continue;
                if (target.getFeatureType() == SmartspaceTarget.FEATURE_WEATHER) {
                    final long creationTime = target.getCreationTimeMillis();
                    if (creationTime > now) {
                        nextUpdate = Math.min(nextUpdate, creationTime);
                        continue;
                    }
                    if (!weatherUsers.add(target.getUserHandle())) continue;
                }

                targetIds.add(id);
                if (expiry > 0) nextUpdate = Math.min(nextUpdate, expiry);
                targets.add(target);
                owners.put(TargetKey.from(target), provider);
            }
        }

        mHandler.removeCallbacks(mExpireTargets);
        if (nextUpdate != Long.MAX_VALUE) {
            mHandler.postDelayed(mExpireTargets, nextUpdate - now);
        }
        if (!mTargetOwners.equals(owners)) {
            // A page can report that its old card was hidden after receiving the new list.
            mPreviousTargetOwners = mTargetOwners;
            mTargetOwners = owners;
        }
        if (!sameTargetInstances(mPublishedTargets, targets)) {
            mPublishedTargets = targets;
            final ParceledListSlice<SmartspaceTarget> result = new ParceledListSlice<>(targets);
            mCallbacks.broadcast(callback -> sendTargets(callback, result));
        }
    }

    private static boolean sameTargetInstances(
            List<SmartspaceTarget> before, List<SmartspaceTarget> after) {
        // SmartspaceAction.equals() only compares IDs, not the content or click action.
        if (before.size() != after.size()) return false;
        for (int i = 0; i < before.size(); i++) {
            if (before.get(i) != after.get(i)) return false;
        }
        return true;
    }

    static void sendTargets(ISmartspaceCallback callback,
            ParceledListSlice<SmartspaceTarget> targets) {
        try {
            callback.onResult(targets);
        } catch (RemoteException e) {
            Slog.d(TAG, "Smartspace client disconnected", e);
        }
    }

    private record UserTargetId(UserHandle user, String id) {}

    private record TargetKey(String id, ComponentName component, UserHandle user) {
        static TargetKey from(SmartspaceTarget target) {
            return new TargetKey(target.getSmartspaceTargetId(), target.getComponentName(),
                    target.getUserHandle());
        }
    }

    private final class Provider implements ServiceConnection {
        private final ComponentName mComponent;
        private final Runnable mRetryBind = this::retryBind;
        @GuardedBy("mLock")
        private ISmartspaceService mService;
        @GuardedBy("mLock")
        private ISmartspaceCallback mCallback;
        @GuardedBy("mLock")
        private List<SmartspaceTarget> mTargets = List.of();
        @GuardedBy("mLock")
        private boolean mBound;

        Provider(ComponentName component) {
            mComponent = component;
        }

        @GuardedBy("mLock")
        void bindLocked() {
            if (mBound || mDestroyed) return;
            mHandler.removeCallbacks(mRetryBind);
            final Intent intent = new Intent(SmartspaceService.SERVICE_INTERFACE)
                    .setComponent(mComponent);
            try {
                mBound = mContext.bindServiceAsUser(intent, this, BIND_FLAGS, mHandler,
                        mSessionId.getUserHandle());
                if (!mBound) {
                    mContext.unbindService(this);
                    Slog.w(TAG, "Unable to bind " + mComponent);
                }
            } catch (SecurityException e) {
                mContext.unbindService(this);
                Slog.w(TAG, "Unable to bind " + mComponent, e);
            }
            if (!mBound && mContext.getSystemService(UserManager.class)
                    .isUserUnlocked(mSessionId.getUserHandle())) {
                mHandler.postDelayed(mRetryBind, BIND_RETRY_DELAY_MS);
            }
        }

        private void retryBind() {
            synchronized (mLock) {
                bindLocked();
            }
        }

        @GuardedBy("mLock")
        void unbindLocked() {
            mHandler.removeCallbacks(mRetryBind);
            if (!mBound) return;
            mBound = false;
            mContext.unbindService(this);
            clearConnectionLocked();
        }

        @GuardedBy("mLock")
        void sendLocked(AsyncRequest<ISmartspaceService> request) {
            if (mService == null) return;
            try {
                request.run(mService);
            } catch (RemoteException e) {
                Slog.d(TAG, "Smartspace provider disconnected: " + mComponent, e);
            }
        }

        @Override
        public void onServiceConnected(ComponentName component, IBinder binder) {
            synchronized (mLock) {
                if (!mBound || mDestroyed) return;
                mService = ISmartspaceService.Stub.asInterface(binder);
                final ISmartspaceCallback callback = new ISmartspaceCallback.Stub() {
                    @Override
                    @SuppressWarnings("rawtypes")
                    public void onResult(ParceledListSlice result) {
                        final List<SmartspaceTarget> targets = new ArrayList<>();
                        if (result != null) {
                            for (Object item : result.getList()) {
                                if (item instanceof SmartspaceTarget target) targets.add(target);
                            }
                        }
                        synchronized (mLock) {
                            if (mDestroyed || mCallback != this) return;
                            mTargets = targets;
                            if (!mHandler.hasCallbacks(mPublishTargets)) {
                                mHandler.post(mPublishTargets);
                            }
                        }
                    }
                };
                mCallback = callback;
                sendLocked(service -> service.onCreateSmartspaceSession(mConfig, mSessionId));
                sendLocked(service -> service.registerSmartspaceUpdates(mSessionId, callback));
                if (mSurfaceEvent != null) {
                    sendLocked(service -> service.notifySmartspaceEvent(mSessionId, mSurfaceEvent));
                }
                sendLocked(service -> service.requestSmartspaceUpdate(mSessionId));
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName component) {
            synchronized (mLock) {
                clearConnectionLocked();
            }
        }

        @Override
        public void onBindingDied(ComponentName component) {
            synchronized (mLock) {
                unbindLocked();
                bindLocked();
            }
        }

        @Override
        public void onNullBinding(ComponentName component) {
            synchronized (mLock) {
                unbindLocked();
            }
        }

        @GuardedBy("mLock")
        private void clearConnectionLocked() {
            mService = null;
            mCallback = null;
            mTargets = List.of();
            publishTargetsLocked();
        }
    }
}
