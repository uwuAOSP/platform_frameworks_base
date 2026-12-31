/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.bgm2;

import android.Manifest;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.IUwuBackgroundManager;
import android.app.UwuBackgroundManager;
import android.app.admin.DevicePolicyManager;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.ServiceManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.telecom.TelecomManager;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.Slog;
import android.util.SparseArray;
import android.util.SparseIntArray;
import android.util.SparseLongArray;
import android.view.inputmethod.InputMethodInfo;

import com.android.internal.os.BackgroundThread;
import com.android.server.AppBackgroundModeInternal;
import com.android.server.DeviceIdleInternal;
import com.android.server.LocalServices;
import com.android.server.inputmethod.InputMethodManagerInternal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Core controller for uwuAOSP Background Manager v2.
 *
 * Purely event-driven: no 3s polling loops. Integrates per-app background modes,
 * auto-start/cross-wake gating, OOM adj tiering, circuit-broken Binder recovery,
 * and optional eBPF RingBuf socket wakeups.
 */
public final class BgmController implements AppBackgroundModeInternal, BgmInternal {
    private static final int CACHED_APP_MIN_ADJ = 900;

    private static final ArraySet<String> ALWAYS_CRITICAL_PACKAGES = new ArraySet<>(Arrays.asList(
            "android",
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.settings",
            "com.android.systemui",
            "org.uwuaosp.settingsext"));

    private static final ArraySet<String> BOOT_BROADCAST_ACTIONS = new ArraySet<>(Arrays.asList(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            "android.intent.action.QUICKBOOT_POWERON"));

    private static final class BreakerState {
        long windowStartMs;
        int failures;
    }

    private final Context mContext;
    private final BgmAmHost mHost;
    private final Handler mHandler;
    private final BgmPolicyStore mStore = new BgmPolicyStore();
    private final BgmBpfSocketMonitor mBpfMonitor;
    private final BinderService mBinderService = new BinderService();

    private PackageManager mPackageManager;
    private boolean mSystemReady;
    private boolean mDeviceIdleRetryScheduled;

    // Policy lock: guards user policies, critical sets, and resolved UID maps.
    private final Object mPolicyLock = new Object();
    private final SparseArray<BgmPolicyStore.UserPolicy> mPoliciesByUser = new SparseArray<>();
    private final SparseArray<ArraySet<String>> mCriticalByUser = new SparseArray<>();
    private final SparseIntArray mUidBgModes = new SparseIntArray();
    private final ArraySet<Integer> mCriticalUids = new ArraySet<>();

    // Runtime state lock: guards protection signals, recent games, and circuit breaker.
    private final Object mStateLock = new Object();
    private final SparseIntArray mRuntimeToAppUid = new SparseIntArray();
    private final SparseArray<ArraySet<Integer>> mVisibleProcesses = new SparseArray<>();
    private final ArraySet<Integer> mAudioUids = new ArraySet<>();
    private final ArraySet<Integer> mRecordingUids = new ArraySet<>();
    private final SparseIntArray mLocationCounts = new SparseIntArray();
    private final ArraySet<Integer> mVpnUids = new ArraySet<>();
    private final ArraySet<Integer> mBinderProtectedUids = new ArraySet<>();
    private final ArraySet<Integer> mSocketProtectedUids = new ArraySet<>();
    private final SparseLongArray mRecentGameBgTimes = new SparseLongArray();
    private final SparseArray<BreakerState> mBinderBreakers = new SparseArray<>();

    // Handler-only scheduled runnables.
    private final SparseArray<Runnable> mPendingFreezes = new SparseArray<>();
    private final SparseArray<Runnable> mBinderTimeouts = new SparseArray<>();
    private final SparseArray<Runnable> mSocketTimeouts = new SparseArray<>();

    // Diagnostic counters.
    private long mBlockedStartsCount;
    private long mSocketWakesCount;
    private long mBreakerTripsCount;

    public BgmController(@NonNull Context context, @NonNull BgmAmHost host) {
        mContext = context;
        mHost = host;
        mHandler = BackgroundThread.getHandler();
        mBpfMonitor = new BgmBpfSocketMonitor(this::onSocketWakeForFrozenUid);
    }

    public void onSystemReady() {
        if (mSystemReady) {
            return;
        }
        mPackageManager = mContext.getPackageManager();
        if (mPackageManager == null) {
            mHandler.postDelayed(this::onSystemReady, 1_000L);
            return;
        }
        mSystemReady = true;

        try {
            ServiceManager.addService(UwuBackgroundManager.SERVICE_NAME, mBinderService);
        } catch (Throwable t) {
            Slog.e(BgmConfig.TAG, "Failed to publish " + UwuBackgroundManager.SERVICE_NAME, t);
        }

        final IntentFilter packages = new IntentFilter();
        packages.addAction(Intent.ACTION_PACKAGE_ADDED);
        packages.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packages.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packages.addDataScheme("package");
        mContext.registerReceiverForAllUsers(mReceiver, packages, null, mHandler);

        final IntentFilter policy = new IntentFilter();
        policy.addAction(Intent.ACTION_USER_ADDED);
        policy.addAction(Intent.ACTION_USER_REMOVED);
        policy.addAction(Intent.ACTION_PREFERRED_ACTIVITY_CHANGED);
        policy.addAction(DevicePolicyManager.ACTION_DEVICE_POLICY_MANAGER_STATE_CHANGED);
        mContext.registerReceiverForAllUsers(mReceiver, policy, null, mHandler);

        mHandler.post(() -> {
            mBpfMonitor.start();
            reloadAllUsers();
        });
        Slog.i(BgmConfig.TAG, "Background Manager v2 ready");
    }

    // ---- BgmInternal ----

    @Override
    public boolean isUnrestrictedUid(int applicationUid) {
        synchronized (mPolicyLock) {
            return mUidBgModes.get(applicationUid, BgmConfig.BG_MODE_SMART)
                    == BgmConfig.BG_MODE_UNRESTRICTED;
        }
    }

    @Override
    public boolean isFreezeManagedUid(int applicationUid) {
        if (!UserHandle.isApp(applicationUid)) {
            return false;
        }
        synchronized (mPolicyLock) {
            if (mCriticalUids.contains(applicationUid)) {
                return false;
            }
            return mUidBgModes.get(applicationUid, BgmConfig.BG_MODE_SMART)
                    != BgmConfig.BG_MODE_UNRESTRICTED;
        }
    }

    @Override
    public int adjustOomAdj(int applicationUid, int nativeAdj) {
        // Never demote or override native foreground/visible/perceptible processes.
        if (nativeAdj <= BgmConfig.NATIVE_PROTECTED_ADJ_THRESHOLD
                || !UserHandle.isApp(applicationUid)) {
            return nativeAdj;
        }
        if (isUnrestrictedUid(applicationUid)) {
            return Math.min(nativeAdj, BgmConfig.UNRESTRICTED_OOM_ADJ);
        }
        if (isInRecentGameSlot(applicationUid)) {
            return Math.min(nativeAdj, BgmConfig.RECENT_GAME_OOM_ADJ);
        }
        return nativeAdj;
    }

    @Override
    public void onProcessOomAdjChanged(int applicationUid, int oldAdj, int newAdj) {
        if (oldAdj >= CACHED_APP_MIN_ADJ || newAdj < CACHED_APP_MIN_ADJ) {
            return;
        }
        if (!isFreezeManagedUid(applicationUid)) {
            return;
        }
        final long delay = getFreezeDelayForUid(applicationUid);
        mHandler.post(() -> scheduleFreezeOnce(applicationUid, delay, "entered cached"));
    }

    @Override
    public void onUidFrozenStateChanged(int applicationUid, boolean frozen) {
        if (!mBpfMonitor.isActive()) {
            return;
        }
        if (!UserHandle.isApp(applicationUid)) {
            return;
        }
        mBpfMonitor.setUidFrozen(applicationUid, frozen && isFreezeManagedUid(applicationUid));
    }

    @Override
    public boolean onBinderException(int applicationUid, @NonNull String reason) {
        if (!isFreezeManagedUid(applicationUid)) {
            return false;
        }
        final long now = SystemClock.uptimeMillis();
        synchronized (mStateLock) {
            BreakerState state = mBinderBreakers.get(applicationUid);
            if (state == null) {
                state = new BreakerState();
                state.windowStartMs = now;
                mBinderBreakers.put(applicationUid, state);
            }
            if (now - state.windowStartMs > BgmConfig.BINDER_BREAKER_WINDOW_MS) {
                state.windowStartMs = now;
                state.failures = 0;
            }
            state.failures++;
            if (state.failures > BgmConfig.BINDER_BREAKER_MAX_FAILURES) {
                mBreakerTripsCount++;
                Slog.w(BgmConfig.TAG, "Binder recovery circuit breaker tripped uid="
                        + applicationUid + " failures=" + state.failures + " reason=" + reason);
                return false;
            }
            mBinderProtectedUids.add(applicationUid);
        }
        mHandler.post(() -> beginBinderProtection(applicationUid, reason));
        return true;
    }

    @Override
    public boolean shouldKeepProcessOnSwipe(int applicationUid) {
        final int userId = UserHandle.getUserId(applicationUid);
        synchronized (mPolicyLock) {
            final BgmPolicyStore.UserPolicy policy = mPoliciesByUser.get(userId);
            if (policy == null || !policy.keepTaskOnSwipe) {
                return false;
            }
            return mUidBgModes.get(applicationUid, BgmConfig.BG_MODE_SMART)
                    == BgmConfig.BG_MODE_UNRESTRICTED;
        }
    }

    @Override
    public boolean checkComponentStart(int componentType, @Nullable Intent intent,
            int callerUid, @Nullable String callerPackage,
            int calleeUid, @Nullable String calleePackage) {
        if (!UserHandle.isApp(calleeUid)) {
            return true;
        }
        String resolvedPkg = calleePackage;
        if (resolvedPkg == null && mPackageManager != null) {
            final String[] pkgs = mPackageManager.getPackagesForUid(calleeUid);
            if (pkgs != null && pkgs.length > 0) {
                resolvedPkg = pkgs[0];
            }
        }
        if (resolvedPkg == null) {
            return true;
        }
        final int userId = UserHandle.getUserId(calleeUid);
        final int startMode;
        synchronized (mPolicyLock) {
            final ArraySet<String> critical = mCriticalByUser.get(userId);
            if (critical != null && critical.contains(resolvedPkg)) {
                return true;
            }
            final BgmPolicyStore.UserPolicy policy = mPoliciesByUser.get(userId);
            startMode = policy != null
                    ? policy.startModes.getOrDefault(resolvedPkg, BgmConfig.START_MODE_SMART)
                    : BgmConfig.START_MODE_SMART;
        }
        if (startMode == BgmConfig.START_MODE_ALLOW) {
            return true;
        }

        // Only gate cold starts; already-running apps are handled by background freeze policy.
        if (mHost.isUidRunning(calleeUid)) {
            return true;
        }

        // Boot broadcasts come from system UID, so check them before the system-caller bypass.
        final String action = intent != null ? intent.getAction() : null;
        if (componentType == COMPONENT_BROADCAST && action != null
                && BOOT_BROADCAST_ACTIONS.contains(action)) {
            mBlockedStartsCount++;
            Slog.i(BgmConfig.TAG, "Blocked boot auto-start pkg=" + resolvedPkg
                    + " action=" + action + " mode=" + BgmConfig.startModeName(startMode));
            return false;
        }

        // Allow system/platform callers and self-calls.
        if (!UserHandle.isApp(callerUid) || callerUid == calleeUid) {
            return true;
        }

        // Allow foreground/visible app jumps (share, login, pay, user interaction).
        if (mHost.isUidForegroundOrVisible(callerUid)) {
            return true;
        }

        // Background cross-app cold wake: blocked under both SMART and DENY.
        mBlockedStartsCount++;
        Slog.i(BgmConfig.TAG, "Blocked cross-app cold wake type=" + componentType
                + " caller=" + callerPackage + "(" + callerUid + ")"
                + " callee=" + resolvedPkg + "(" + calleeUid + ")"
                + " mode=" + BgmConfig.startModeName(startMode));
        return false;
    }

    // ---- AppBackgroundModeInternal (reuses existing Audio/Location/VPN/WM/AMS hooks) ----

    @Override
    public boolean shouldKeepTaskAlive(int applicationUid) {
        return shouldKeepProcessOnSwipe(applicationUid);
    }

    @Override
    public void onProcessActivityStateChanged(int runtimeUid, int processId,
            int applicationUid, boolean visible) {
        if (processId <= 0 || !UserHandle.isApp(applicationUid)) {
            return;
        }
        final boolean wasProtected;
        final boolean protectedNow;
        synchronized (mStateLock) {
            wasProtected = isProtectedLocked(applicationUid);
            if (runtimeUid != applicationUid) {
                mRuntimeToAppUid.put(runtimeUid, applicationUid);
            }
            ArraySet<Integer> vis = mVisibleProcesses.get(applicationUid);
            if (visible) {
                if (vis == null) {
                    vis = new ArraySet<>();
                    mVisibleProcesses.put(applicationUid, vis);
                }
                vis.add(processId);
                mRecentGameBgTimes.delete(applicationUid);
            } else if (vis != null) {
                vis.remove(processId);
                if (vis.isEmpty()) {
                    mVisibleProcesses.remove(applicationUid);
                }
            }
            protectedNow = isProtectedLocked(applicationUid);
        }

        if (visible) {
            mHandler.post(() -> onProtectionStarted(applicationUid, "activity visible"));
        } else if (wasProtected && !protectedNow) {
            recordRecentGameIfApplicable(applicationUid);
            final long delay = getFreezeDelayForUid(applicationUid);
            mHandler.post(() -> scheduleFreezeOnce(applicationUid, delay, "activity background"));
        }
    }

    @Override
    public void onProcessRemoved(int runtimeUid, int processId, int applicationUid) {
        if (processId <= 0) {
            return;
        }
        synchronized (mStateLock) {
            final ArraySet<Integer> vis = mVisibleProcesses.get(applicationUid);
            if (vis != null) {
                vis.remove(processId);
                if (vis.isEmpty()) {
                    mVisibleProcesses.remove(applicationUid);
                }
            }
            if (runtimeUid != applicationUid) {
                mRuntimeToAppUid.delete(runtimeUid);
            }
        }
        mHandler.post(() -> {
            if (!mHost.isUidRunning(applicationUid)) {
                cancelPendingFreeze(applicationUid);
                cancelBinderTimeout(applicationUid);
                cancelSocketTimeout(applicationUid);
                mBpfMonitor.setUidFrozen(applicationUid, false);
                synchronized (mStateLock) {
                    mAudioUids.remove(applicationUid);
                    mRecordingUids.remove(applicationUid);
                    mLocationCounts.delete(applicationUid);
                    mVpnUids.remove(applicationUid);
                    mBinderProtectedUids.remove(applicationUid);
                    mSocketProtectedUids.remove(applicationUid);
                    mRecentGameBgTimes.delete(applicationUid);
                }
            }
        });
    }

    @Override
    public void onAudioPlaybackActiveUidsChanged(int[] uids) {
        final int[] snapshot = uids.clone();
        mHandler.post(() -> updateActiveUidSet(
                mAudioUids, snapshot, BgmConfig.AUDIO_STOP_DEBOUNCE_MS, "audio"));
    }

    @Override
    public void onAudioRecordingActiveUidsChanged(int[] uids) {
        final int[] snapshot = uids.clone();
        mHandler.post(() -> updateActiveUidSet(
                mRecordingUids, snapshot, BgmConfig.SMART_FREEZE_DELAY_MS, "recording"));
    }

    @Override
    public void onLocationListenerChanged(int runtimeUid, boolean added) {
        mHandler.post(() -> {
            final int uid;
            final boolean started;
            final boolean stopped;
            synchronized (mStateLock) {
                uid = mRuntimeToAppUid.get(runtimeUid, runtimeUid);
                final int oldCount = mLocationCounts.get(uid, 0);
                final int newCount = Math.max(0, oldCount + (added ? 1 : -1));
                if (newCount == 0) {
                    mLocationCounts.delete(uid);
                } else {
                    mLocationCounts.put(uid, newCount);
                }
                started = oldCount == 0 && newCount > 0;
                stopped = oldCount > 0 && newCount == 0 && !isProtectedLocked(uid);
            }
            if (started) {
                onProtectionStarted(uid, "location active");
            } else if (stopped) {
                scheduleFreezeOnce(uid, BgmConfig.LOCATION_STOP_DEBOUNCE_MS, "location stopped");
            }
        });
    }

    @Override
    public void onVpnStateChanged(int runtimeUid, boolean connected) {
        mHandler.post(() -> {
            final int uid;
            final boolean changed;
            final boolean unprotected;
            synchronized (mStateLock) {
                uid = mRuntimeToAppUid.get(runtimeUid, runtimeUid);
                changed = connected ? mVpnUids.add(uid) : mVpnUids.remove(uid);
                unprotected = !connected && !isProtectedLocked(uid);
            }
            if (!changed) {
                return;
            }
            if (connected) {
                onProtectionStarted(uid, "VPN connected");
            } else if (unprotected) {
                scheduleFreezeOnce(uid, getFreezeDelayForUid(uid), "VPN disconnected");
            }
        });
    }

    // ---- Internal event-driven scheduling ----

    private void onSocketWakeForFrozenUid(int uid) {
        if (!isFreezeManagedUid(uid)) {
            return;
        }
        mSocketWakesCount++;
        mHandler.post(() -> beginSocketWakeWindow(uid));
    }

    private void beginSocketWakeWindow(int uid) {
        if (!isFreezeManagedUid(uid)) {
            return;
        }
        cancelSocketTimeout(uid);
        cancelPendingFreeze(uid);
        synchronized (mStateLock) {
            mSocketProtectedUids.add(uid);
        }
        mHost.unfreezeUid(uid, "bpf socket wake");

        final Runnable timeout = new Runnable() {
            @Override
            public void run() {
                if (mSocketTimeouts.get(uid) != this) {
                    return;
                }
                mSocketTimeouts.remove(uid);
                final boolean canFreeze;
                synchronized (mStateLock) {
                    mSocketProtectedUids.remove(uid);
                    canFreeze = !isProtectedLocked(uid);
                }
                if (canFreeze) {
                    scheduleFreezeOnce(uid, 0L, "socket wake window ended");
                }
            }
        };
        mSocketTimeouts.put(uid, timeout);
        mHandler.postDelayed(timeout, BgmConfig.SOCKET_WAKE_WINDOW_MS);
    }

    private void beginBinderProtection(int uid, String reason) {
        cancelBinderTimeout(uid);
        cancelPendingFreeze(uid);
        mHost.unfreezeUid(uid, "binder activity: " + reason);

        final Runnable timeout = new Runnable() {
            @Override
            public void run() {
                if (mBinderTimeouts.get(uid) != this) {
                    return;
                }
                mBinderTimeouts.remove(uid);
                final boolean canFreeze;
                synchronized (mStateLock) {
                    mBinderProtectedUids.remove(uid);
                    canFreeze = !isProtectedLocked(uid);
                }
                if (canFreeze) {
                    scheduleFreezeOnce(uid, 0L, "binder protection ended");
                }
            }
        };
        mBinderTimeouts.put(uid, timeout);
        mHandler.postDelayed(timeout, BgmConfig.BINDER_PROTECTION_WINDOW_MS);
    }

    private void updateActiveUidSet(ArraySet<Integer> target, int[] runtimeUids,
            long stopDelayMs, String tag) {
        final ArrayList<Integer> added = new ArrayList<>();
        final ArrayList<Integer> removed = new ArrayList<>();
        synchronized (mStateLock) {
            final ArraySet<Integer> next = new ArraySet<>(runtimeUids.length);
            for (int rUid : runtimeUids) {
                next.add(mRuntimeToAppUid.get(rUid, rUid));
            }
            for (int i = 0; i < target.size(); i++) {
                final int uid = target.valueAt(i);
                if (!next.contains(uid)) {
                    removed.add(uid);
                }
            }
            for (int i = 0; i < next.size(); i++) {
                final int uid = next.valueAt(i);
                if (!target.contains(uid)) {
                    added.add(uid);
                }
            }
            target.clear();
            target.addAll(next);
        }
        for (int uid : added) {
            onProtectionStarted(uid, tag + " started");
        }
        for (int uid : removed) {
            if (!isProtected(uid)) {
                scheduleFreezeOnce(uid, stopDelayMs, tag + " stopped");
            }
        }
    }

    private void onProtectionStarted(int uid, String reason) {
        cancelPendingFreeze(uid);
        if (isFreezeManagedUid(uid)) {
            mHost.unfreezeUid(uid, reason);
        }
    }

    private void scheduleFreezeOnce(int uid, long delayMs, String reason) {
        if (!isFreezeManagedUid(uid) || isProtected(uid) || !mHost.isFreezerEnabled()) {
            return;
        }
        cancelPendingFreeze(uid);
        final Runnable task = () -> {
            mPendingFreezes.remove(uid);
            if (!isFreezeManagedUid(uid) || isProtected(uid)) {
                return;
            }
            // Single attempt only — if not cached/eligible yet, wait for onProcessOomAdjChanged.
            mHost.tryFreezeUidOnce(uid, reason);
        };
        mPendingFreezes.put(uid, task);
        mHandler.postDelayed(task, delayMs);
    }

    private void cancelPendingFreeze(int uid) {
        final Runnable pending = mPendingFreezes.get(uid);
        if (pending != null) {
            mHandler.removeCallbacks(pending);
            mPendingFreezes.remove(uid);
        }
    }

    private void cancelBinderTimeout(int uid) {
        final Runnable r = mBinderTimeouts.get(uid);
        if (r != null) {
            mHandler.removeCallbacks(r);
            mBinderTimeouts.remove(uid);
        }
    }

    private void cancelSocketTimeout(int uid) {
        final Runnable r = mSocketTimeouts.get(uid);
        if (r != null) {
            mHandler.removeCallbacks(r);
            mSocketTimeouts.remove(uid);
        }
    }

    private long getFreezeDelayForUid(int uid) {
        final int mode;
        synchronized (mPolicyLock) {
            mode = mUidBgModes.get(uid, BgmConfig.BG_MODE_SMART);
        }
        return mode == BgmConfig.BG_MODE_RESTRICTED
                ? BgmConfig.RESTRICTED_FREEZE_DELAY_MS
                : BgmConfig.SMART_FREEZE_DELAY_MS;
    }

    private boolean isProtected(int uid) {
        synchronized (mStateLock) {
            return isProtectedLocked(uid);
        }
    }

    private boolean isProtectedLocked(int uid) {
        final ArraySet<Integer> vis = mVisibleProcesses.get(uid);
        return (vis != null && !vis.isEmpty())
                || mAudioUids.contains(uid)
                || mRecordingUids.contains(uid)
                || mLocationCounts.get(uid, 0) > 0
                || mVpnUids.contains(uid)
                || mBinderProtectedUids.contains(uid)
                || mSocketProtectedUids.contains(uid);
    }

    private void recordRecentGameIfApplicable(int applicationUid) {
        if (mPackageManager == null) {
            return;
        }
        final String[] pkgs = mPackageManager.getPackagesForUid(applicationUid);
        if (pkgs == null || pkgs.length == 0) {
            return;
        }
        final int userId = UserHandle.getUserId(applicationUid);
        for (String pkg : pkgs) {
            final ApplicationInfo info = getAppInfo(pkg, userId);
            if (BgmConfig.isGameApplication(info)) {
                synchronized (mStateLock) {
                    mRecentGameBgTimes.put(applicationUid, SystemClock.uptimeMillis());
                }
                return;
            }
        }
    }

    private boolean isInRecentGameSlot(int applicationUid) {
        final long now = SystemClock.uptimeMillis();
        synchronized (mStateLock) {
            final long bgTime = mRecentGameBgTimes.get(applicationUid, -1L);
            if (bgTime < 0) {
                return false;
            }
            if (now - bgTime > BgmConfig.RECENT_GAME_WINDOW_MS) {
                mRecentGameBgTimes.delete(applicationUid);
                return false;
            }
            int moreRecentCount = 0;
            for (int i = mRecentGameBgTimes.size() - 1; i >= 0; i--) {
                final int otherUid = mRecentGameBgTimes.keyAt(i);
                final long otherTime = mRecentGameBgTimes.valueAt(i);
                if (now - otherTime > BgmConfig.RECENT_GAME_WINDOW_MS) {
                    mRecentGameBgTimes.removeAt(i);
                    continue;
                }
                if (otherUid != applicationUid && otherTime > bgTime) {
                    moreRecentCount++;
                }
            }
            return moreRecentCount < BgmConfig.RECENT_GAME_MAX_SLOTS;
        }
    }

    // ---- Policy loading & reconciliation ----

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            final String action = intent.getAction();
            final int userId = intent.getIntExtra(Intent.EXTRA_USER_HANDLE, UserHandle.USER_NULL);
            if (Intent.ACTION_USER_REMOVED.equals(action) && userId != UserHandle.USER_NULL) {
                synchronized (mPolicyLock) {
                    mPoliciesByUser.remove(userId);
                    mCriticalByUser.remove(userId);
                }
                mStore.deleteUser(userId);
                rebuildEffectiveState();
                return;
            }
            if (userId != UserHandle.USER_NULL && userId != UserHandle.USER_ALL) {
                reloadUser(userId, true);
            } else {
                reloadAllUsers();
            }
        }
    };

    private void reloadAllUsers() {
        final UserManager userManager = mContext.getSystemService(UserManager.class);
        if (userManager == null) {
            reloadUser(UserHandle.USER_SYSTEM, true);
            return;
        }
        for (UserHandle user : userManager.getUserHandles(true)) {
            reloadUser(user.getIdentifier(), false);
        }
        rebuildEffectiveState();
    }

    private void reloadUser(int userId, boolean rebuild) {
        if (userId < 0) {
            return;
        }
        final ArraySet<String> critical = collectCriticalPackages(userId);
        final BgmPolicyStore.UserPolicy loaded = mStore.load(userId);
        boolean cleaned = false;
        for (int i = loaded.bgModes.size() - 1; i >= 0; i--) {
            if (!isConfigurablePackage(loaded.bgModes.keyAt(i), userId, critical)) {
                loaded.bgModes.removeAt(i);
                cleaned = true;
            }
        }
        for (int i = loaded.startModes.size() - 1; i >= 0; i--) {
            if (!isConfigurablePackage(loaded.startModes.keyAt(i), userId, critical)) {
                loaded.startModes.removeAt(i);
                cleaned = true;
            }
        }
        synchronized (mPolicyLock) {
            mCriticalByUser.put(userId, critical);
            mPoliciesByUser.put(userId, loaded);
        }
        if (cleaned) {
            mStore.save(userId, loaded);
        }
        if (rebuild) {
            rebuildEffectiveState();
        }
    }

    private void rebuildEffectiveState() {
        final SparseIntArray nextModes = new SparseIntArray();
        final ArraySet<Integer> nextCriticalUids = new ArraySet<>();
        final ArraySet<String> unrestrictedPackages = new ArraySet<>();
        final ArraySet<Integer> unrestrictedAppIds = new ArraySet<>();
        final SparseIntArray previousModes;

        final ArrayMap<Integer, ArrayList<String>> restrictedOps = new ArrayMap<>();

        synchronized (mPolicyLock) {
            previousModes = mUidBgModes.clone();
            for (int u = 0; u < mCriticalByUser.size(); u++) {
                final int userId = mCriticalByUser.keyAt(u);
                final ArraySet<String> critPkgs = mCriticalByUser.valueAt(u);
                for (int i = 0; i < critPkgs.size(); i++) {
                    final ApplicationInfo info = getAppInfo(critPkgs.valueAt(i), userId);
                    if (info != null) {
                        nextCriticalUids.add(info.uid);
                    }
                }
            }
            for (int u = 0; u < mPoliciesByUser.size(); u++) {
                final int userId = mPoliciesByUser.keyAt(u);
                final BgmPolicyStore.UserPolicy policy = mPoliciesByUser.valueAt(u);
                final ArraySet<Integer> candidateUids = new ArraySet<>();
                for (int i = 0; i < policy.bgModes.size(); i++) {
                    final ApplicationInfo info = getAppInfo(policy.bgModes.keyAt(i), userId);
                    if (info != null && !nextCriticalUids.contains(info.uid)) {
                        candidateUids.add(info.uid);
                    }
                }
                for (int i = 0; i < candidateUids.size(); i++) {
                    final int uid = candidateUids.valueAt(i);
                    final String[] pkgs = mPackageManager.getPackagesForUid(uid);
                    if (pkgs == null || pkgs.length == 0) {
                        continue;
                    }
                    final int[] modes = new int[pkgs.length];
                    for (int p = 0; p < pkgs.length; p++) {
                        modes[p] = policy.bgModes.getOrDefault(pkgs[p], BgmConfig.BG_MODE_SMART);
                    }
                    final int resolved = BgmConfig.resolveUidBgMode(modes);
                    if (resolved != BgmConfig.BG_MODE_SMART) {
                        nextModes.put(uid, resolved);
                    }
                    if (resolved == BgmConfig.BG_MODE_UNRESTRICTED) {
                        unrestrictedAppIds.add(UserHandle.getAppId(uid));
                        unrestrictedPackages.addAll(Arrays.asList(pkgs));
                    } else if (resolved == BgmConfig.BG_MODE_RESTRICTED) {
                        restrictedOps.put(uid, new ArrayList<>(Arrays.asList(pkgs)));
                    }
                }
            }

            mUidBgModes.clear();
            for (int i = 0; i < nextModes.size(); i++) {
                mUidBgModes.put(nextModes.keyAt(i), nextModes.valueAt(i));
            }
            mCriticalUids.clear();
            mCriticalUids.addAll(nextCriticalUids);
        }

        updateDeviceIdleAllowlist(unrestrictedPackages, unrestrictedAppIds);
        reconcileModeChanges(previousModes, nextModes, restrictedOps);
    }

    private void reconcileModeChanges(SparseIntArray previous, SparseIntArray next,
            ArrayMap<Integer, ArrayList<String>> restrictedOps) {
        final ArraySet<Integer> changedUids = new ArraySet<>();
        for (int i = 0; i < previous.size(); i++) {
            final int uid = previous.keyAt(i);
            if (previous.valueAt(i) != next.get(uid, BgmConfig.BG_MODE_SMART)) {
                changedUids.add(uid);
            }
        }
        for (int i = 0; i < next.size(); i++) {
            final int uid = next.keyAt(i);
            if (next.valueAt(i) != previous.get(uid, BgmConfig.BG_MODE_SMART)) {
                changedUids.add(uid);
            }
        }
        if (changedUids.isEmpty()) {
            return;
        }
        mHost.requestOomAdjUpdate();
        for (int i = 0; i < changedUids.size(); i++) {
            final int uid = changedUids.valueAt(i);
            final int prevMode = previous.get(uid, BgmConfig.BG_MODE_SMART);
            final int nextMode = next.get(uid, BgmConfig.BG_MODE_SMART);

            // Sync OP_RUN_ANY_IN_BACKGROUND when entering/leaving RESTRICTED.
            if (prevMode == BgmConfig.BG_MODE_RESTRICTED
                    || nextMode == BgmConfig.BG_MODE_RESTRICTED) {
                final String[] pkgs = mPackageManager.getPackagesForUid(uid);
                if (pkgs != null) {
                    final boolean restricted = nextMode == BgmConfig.BG_MODE_RESTRICTED;
                    for (String pkg : pkgs) {
                        mHost.setBackgroundRestricted(uid, pkg, restricted);
                    }
                }
            }

            if (nextMode == BgmConfig.BG_MODE_UNRESTRICTED) {
                cancelPendingFreeze(uid);
                cancelBinderTimeout(uid);
                cancelSocketTimeout(uid);
                mBpfMonitor.setUidFrozen(uid, false);
                mHost.unfreezeUid(uid, "switched to unrestricted");
            } else if (!isProtected(uid)) {
                scheduleFreezeOnce(uid, getFreezeDelayForUid(uid), "mode changed");
            }
        }
    }

    private void updateDeviceIdleAllowlist(ArraySet<String> packages, ArraySet<Integer> appIds) {
        final DeviceIdleInternal deviceIdle = LocalServices.getService(DeviceIdleInternal.class);
        if (deviceIdle == null) {
            if (!mDeviceIdleRetryScheduled) {
                mDeviceIdleRetryScheduled = true;
                mHandler.postDelayed(() -> {
                    mDeviceIdleRetryScheduled = false;
                    rebuildEffectiveState();
                }, 5_000L);
            }
            return;
        }
        mDeviceIdleRetryScheduled = false;
        final int[] ids = new int[appIds.size()];
        for (int i = 0; i < appIds.size(); i++) {
            ids[i] = appIds.valueAt(i);
        }
        Arrays.sort(ids);
        deviceIdle.setAppBackgroundModeWhitelist(packages.toArray(new String[0]), ids);
    }

    private boolean isConfigurablePackage(String packageName, int userId,
            ArraySet<String> criticalPackages) {
        final ApplicationInfo info = getAppInfo(packageName, userId);
        if (BgmConfig.isCoreApplication(info, criticalPackages.contains(packageName))) {
            return false;
        }
        final boolean systemApp = (info.flags & (ApplicationInfo.FLAG_SYSTEM
                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        final String[] shared = mPackageManager.getPackagesForUid(info.uid);
        return !systemApp || shared == null || shared.length <= 1;
    }

    @Nullable
    private ApplicationInfo getAppInfo(String packageName, int userId) {
        if (mPackageManager == null) {
            return null;
        }
        try {
            return mPackageManager.getApplicationInfoAsUser(packageName,
                    PackageManager.ApplicationInfoFlags.of(
                            PackageManager.MATCH_DISABLED_COMPONENTS),
                    userId);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private ArraySet<String> collectCriticalPackages(int userId) {
        final ArraySet<String> packages = new ArraySet<>(ALWAYS_CRITICAL_PACKAGES);
        addResolvedPackages(packages,
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), userId);
        addResolvedPackages(packages,
                new Intent(Intent.ACTION_INSTALL_PACKAGE).setData(Uri.parse("package:example")),
                userId);

        final String permCtrl = mPackageManager.getPermissionControllerPackageName();
        if (permCtrl != null) {
            packages.add(permCtrl);
        }

        final InputMethodManagerInternal imm =
                LocalServices.getService(InputMethodManagerInternal.class);
        if (imm != null) {
            for (InputMethodInfo info : imm.getInputMethodListAsUser(userId)) {
                packages.add(info.getPackageName());
            }
        }

        final DevicePolicyManager dpm = mContext.getSystemService(DevicePolicyManager.class);
        if (dpm != null) {
            final List<ComponentName> admins = dpm.getActiveAdminsAsUser(userId);
            if (admins != null) {
                for (ComponentName admin : admins) {
                    packages.add(admin.getPackageName());
                }
            }
        }

        final TelecomManager telecom = mContext.getSystemService(TelecomManager.class);
        if (telecom != null) {
            final String dialer = telecom.getDefaultDialerPackage(UserHandle.of(userId));
            if (dialer != null) {
                packages.add(dialer);
            }
        }

        final RoleManager roleManager = mContext.getSystemService(RoleManager.class);
        if (roleManager != null) {
            final List<String> smsHolders = roleManager.getRoleHoldersAsUser(
                    RoleManager.ROLE_SMS, UserHandle.of(userId));
            if (smsHolders != null) {
                packages.addAll(smsHolders);
            }
        }

        // Protect active accessibility services and notification listeners.
        addComponentListPackages(packages, Settings.Secure.getStringForUser(
                mContext.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, userId));
        addComponentListPackages(packages, Settings.Secure.getStringForUser(
                mContext.getContentResolver(),
                Settings.Secure.ENABLED_NOTIFICATION_LISTENERS, userId));
        return packages;
    }

    private static void addComponentListPackages(ArraySet<String> out, @Nullable String flat) {
        if (flat == null || flat.isEmpty()) {
            return;
        }
        for (String entry : flat.split(":")) {
            final ComponentName cn = ComponentName.unflattenFromString(entry.trim());
            if (cn != null && cn.getPackageName() != null) {
                out.add(cn.getPackageName());
            }
        }
    }

    private void addResolvedPackages(ArraySet<String> packages, Intent intent, int userId) {
        final List<ResolveInfo> resolved = mPackageManager.queryIntentActivitiesAsUser(intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL), userId);
        for (ResolveInfo info : resolved) {
            if (info.activityInfo != null) {
                packages.add(info.activityInfo.packageName);
            }
        }
    }

    // ---- Binder Service for uwuSettingsExt ----

    private final class BinderService extends IUwuBackgroundManager.Stub {
        private void enforceCaller() {
            mContext.enforceCallingOrSelfPermission(
                    Manifest.permission.WRITE_SECURE_SETTINGS,
                    "Caller requires WRITE_SECURE_SETTINGS for uwu_bgm");
        }

        @Override
        public Bundle getPolicySnapshot(int userId) {
            enforceCaller();
            final long token = Binder.clearCallingIdentity();
            try {
                final Bundle result = new Bundle();
                final Bundle bgBundle = new Bundle();
                final Bundle startBundle = new Bundle();
                final boolean keepTask;
                synchronized (mPolicyLock) {
                    final BgmPolicyStore.UserPolicy policy = mPoliciesByUser.get(userId);
                    if (policy != null) {
                        for (int i = 0; i < policy.bgModes.size(); i++) {
                            bgBundle.putInt(policy.bgModes.keyAt(i), policy.bgModes.valueAt(i));
                        }
                        for (int i = 0; i < policy.startModes.size(); i++) {
                            startBundle.putInt(
                                    policy.startModes.keyAt(i), policy.startModes.valueAt(i));
                        }
                        keepTask = policy.keepTaskOnSwipe;
                    } else {
                        keepTask = false;
                    }
                }
                result.putBundle(UwuBackgroundManager.KEY_BG_MODES, bgBundle);
                result.putBundle(UwuBackgroundManager.KEY_START_MODES, startBundle);
                result.putBoolean(UwuBackgroundManager.KEY_KEEP_TASK_ON_SWIPE, keepTask);
                result.putBoolean(UwuBackgroundManager.KEY_FREEZER_ENABLED,
                        mHost.isFreezerEnabled());
                result.putBoolean(UwuBackgroundManager.KEY_BPF_SOCKET_ACTIVE,
                        mBpfMonitor.isActive());
                return result;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean setBackgroundMode(int userId, String packageName, int mode) {
            enforceCaller();
            if (packageName == null || packageName.isEmpty() || userId < 0) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                final int normalized = BgmConfig.normalizeBgMode(mode);
                final ArraySet<String> critical = collectCriticalPackages(userId);
                if (!isConfigurablePackage(packageName, userId, critical)) {
                    return false;
                }
                final BgmPolicyStore.UserPolicy snapshotToSave;
                synchronized (mPolicyLock) {
                    BgmPolicyStore.UserPolicy policy = mPoliciesByUser.get(userId);
                    if (policy == null) {
                        policy = new BgmPolicyStore.UserPolicy();
                        mPoliciesByUser.put(userId, policy);
                    }
                    if (normalized == BgmConfig.BG_MODE_SMART) {
                        policy.bgModes.remove(packageName);
                    } else {
                        policy.bgModes.put(packageName, normalized);
                    }
                    snapshotToSave = copyPolicy(policy);
                }
                final boolean saved = mStore.save(userId, snapshotToSave);
                mHandler.post(BgmController.this::rebuildEffectiveState);
                return saved;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean setAutoStartMode(int userId, String packageName, int mode) {
            enforceCaller();
            if (packageName == null || packageName.isEmpty() || userId < 0) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                final int normalized = BgmConfig.normalizeStartMode(mode);
                final ArraySet<String> critical = collectCriticalPackages(userId);
                if (!isConfigurablePackage(packageName, userId, critical)) {
                    return false;
                }
                final BgmPolicyStore.UserPolicy snapshotToSave;
                synchronized (mPolicyLock) {
                    BgmPolicyStore.UserPolicy policy = mPoliciesByUser.get(userId);
                    if (policy == null) {
                        policy = new BgmPolicyStore.UserPolicy();
                        mPoliciesByUser.put(userId, policy);
                    }
                    if (normalized == BgmConfig.START_MODE_SMART) {
                        policy.startModes.remove(packageName);
                    } else {
                        policy.startModes.put(packageName, normalized);
                    }
                    snapshotToSave = copyPolicy(policy);
                }
                return mStore.save(userId, snapshotToSave);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean setKeepTaskOnSwipe(int userId, boolean enabled) {
            enforceCaller();
            if (userId < 0) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                final BgmPolicyStore.UserPolicy snapshotToSave;
                synchronized (mPolicyLock) {
                    BgmPolicyStore.UserPolicy policy = mPoliciesByUser.get(userId);
                    if (policy == null) {
                        policy = new BgmPolicyStore.UserPolicy();
                        mPoliciesByUser.put(userId, policy);
                    }
                    policy.keepTaskOnSwipe = enabled;
                    snapshotToSave = copyPolicy(policy);
                }
                return mStore.save(userId, snapshotToSave);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public String getDiagnosticsDump(int userId) {
            enforceCaller();
            final long token = Binder.clearCallingIdentity();
            try {
                final StringBuilder sb = new StringBuilder();
                sb.append("uwuAOSP Background Manager v2\n");
                sb.append("freezerEnabled=").append(mHost.isFreezerEnabled()).append('\n');
                sb.append("bpfSocketActive=").append(mBpfMonitor.isActive()).append('\n');
                sb.append("blockedColdStarts=").append(mBlockedStartsCount).append('\n');
                sb.append("socketWakes=").append(mSocketWakesCount).append('\n');
                sb.append("binderBreakerTrips=").append(mBreakerTripsCount).append('\n');
                synchronized (mPolicyLock) {
                    final BgmPolicyStore.UserPolicy policy = mPoliciesByUser.get(userId);
                    if (policy != null) {
                        sb.append("keepTaskOnSwipe=").append(policy.keepTaskOnSwipe).append('\n');
                        sb.append("bgModes=").append(policy.bgModes.size()).append('\n');
                        for (Map.Entry<String, Integer> e : policy.bgModes.entrySet()) {
                            sb.append("  ").append(e.getKey()).append('=')
                                    .append(BgmConfig.bgModeName(e.getValue())).append('\n');
                        }
                        sb.append("startModes=").append(policy.startModes.size()).append('\n');
                        for (Map.Entry<String, Integer> e : policy.startModes.entrySet()) {
                            sb.append("  ").append(e.getKey()).append('=')
                                    .append(BgmConfig.startModeName(e.getValue())).append('\n');
                        }
                    }
                }
                return sb.toString();
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        private BgmPolicyStore.UserPolicy copyPolicy(BgmPolicyStore.UserPolicy src) {
            final BgmPolicyStore.UserPolicy copy = new BgmPolicyStore.UserPolicy();
            copy.keepTaskOnSwipe = src.keepTaskOnSwipe;
            copy.bgModes.putAll(src.bgModes);
            copy.startModes.putAll(src.startModes);
            return copy;
        }
    }
}
