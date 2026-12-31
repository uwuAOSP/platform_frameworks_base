/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.am;

import static android.app.ActivityManager.PROCESS_CAPABILITY_CPU_TIME;
import static android.app.ActivityManagerInternal.OOM_ADJ_REASON_RESTRICTION_CHANGE;
import static com.android.server.am.psc.Constants.CACHED_APP_MIN_ADJ;
import static com.android.server.am.psc.Constants.VISIBLE_APP_ADJ;

import android.annotation.NonNull;
import android.app.AppOpsManager;
import android.util.Slog;

import org.uwuaosp.bgm2.BgmAmHost;
import org.uwuaosp.bgm2.BgmConfig;

import java.util.ArrayList;

/**
 * Thin package-private bridge inside com.android.server.am exposing ActivityManagerService and
 * CachedAppOptimizer primitives to org.uwuaosp.bgm2 without widening AOSP visibility.
 */
final class BgmAmBridge implements BgmAmHost {
    private final ActivityManagerService mService;

    BgmAmBridge(@NonNull ActivityManagerService service) {
        mService = service;
    }

    @Override
    public boolean isFreezerEnabled() {
        return mService.getCachedAppOptimizer().useFreezer();
    }

    @Override
    public boolean tryFreezeUidOnce(int applicationUid, @NonNull String reason) {
        if (!isFreezerEnabled()) {
            return false;
        }
        synchronized (mService) {
            synchronized (mService.mProcLock) {
                final ArrayList<ProcessRecord> procs = collectProcessesLSP(applicationUid);
                if (procs.isEmpty()) {
                    return false;
                }
                for (int i = 0; i < procs.size(); i++) {
                    if (!isProcessEligibleForFreezeLSP(procs.get(i))) {
                        // Event-driven: do not schedule polling retries here.
                        return false;
                    }
                }
                boolean frozeAny = false;
                for (int i = 0; i < procs.size(); i++) {
                    final ProcessRecord proc = procs.get(i);
                    if (proc.isFrozen() || proc.isPendingFreeze()) {
                        frozeAny = true;
                        continue;
                    }
                    mService.getCachedAppOptimizer().freezeAppAsyncImmediateLSP(proc);
                    frozeAny = true;
                }
                if (frozeAny) {
                    Slog.d(BgmConfig.TAG, "Scheduled immediate freeze uid=" + applicationUid
                            + " procs=" + procs.size() + " reason=" + reason);
                }
                return frozeAny;
            }
        }
    }

    @Override
    public void unfreezeUid(int applicationUid, @NonNull String reason) {
        synchronized (mService) {
            synchronized (mService.mProcLock) {
                final ArrayList<ProcessRecord> procs = collectProcessesLSP(applicationUid);
                for (int i = 0; i < procs.size(); i++) {
                    final ProcessRecord proc = procs.get(i);
                    if (proc.isFrozen() || proc.isPendingFreeze()) {
                        mService.getCachedAppOptimizer().unfreezeAppLSP(proc,
                                CachedAppOptimizer.UNFREEZE_REASON_UI_VISIBILITY, true);
                    }
                }
            }
        }
    }

    @Override
    public void requestOomAdjUpdate() {
        synchronized (mService) {
            mService.updateOomAdjLocked(OOM_ADJ_REASON_RESTRICTION_CHANGE);
        }
    }

    @Override
    public boolean isUidRunning(int applicationUid) {
        synchronized (mService.mProcLock) {
            final boolean[] running = {false};
            mService.mProcessList.forEachLruProcessesLOSP(false, proc -> {
                if (!running[0] && proc.getApplicationUid() == applicationUid
                        && proc.getPid() > 0 && proc.getThread() != null) {
                    running[0] = true;
                }
            });
            return running[0];
        }
    }

    @Override
    public boolean isUidForegroundOrVisible(int applicationUid) {
        synchronized (mService.mProcLock) {
            final boolean[] visible = {false};
            mService.mProcessList.forEachLruProcessesLOSP(false, proc -> {
                if (!visible[0] && proc.getApplicationUid() == applicationUid
                        && (proc.getHasForegroundActivities()
                                || proc.getHasVisibleActivities()
                                || proc.getSetAdj() <= VISIBLE_APP_ADJ)) {
                    visible[0] = true;
                }
            });
            return visible[0];
        }
    }

    @Override
    public void setBackgroundRestricted(int uid, @NonNull String packageName, boolean restricted) {
        try {
            mService.getAppOpsManager().setMode(
                    AppOpsManager.OP_RUN_ANY_IN_BACKGROUND,
                    uid,
                    packageName,
                    restricted ? AppOpsManager.MODE_IGNORED : AppOpsManager.MODE_ALLOWED);
        } catch (RuntimeException e) {
            Slog.w(BgmConfig.TAG, "Failed to update OP_RUN_ANY_IN_BACKGROUND for "
                    + packageName + " uid=" + uid, e);
        }
    }

    private ArrayList<ProcessRecord> collectProcessesLSP(int applicationUid) {
        final ArrayList<ProcessRecord> procs = new ArrayList<>();
        mService.mProcessList.forEachLruProcessesLOSP(false, proc -> {
            if (proc.getApplicationUid() == applicationUid) {
                procs.add(proc);
            }
        });
        return procs;
    }

    private static boolean isProcessEligibleForFreezeLSP(ProcessRecord proc) {
        if (proc.getPid() == 0 || proc.getThread() == null) {
            return false;
        }
        if (proc.getHasForegroundActivities() || proc.getHasVisibleActivities()) {
            return false;
        }
        if (proc.mServices.hasForegroundServices() || proc.mServices.hasExecutingServices()) {
            return false;
        }
        if (proc.mReceivers.isReceivingBroadcast() || proc.hasActiveInstrumentation()) {
            return false;
        }
        if ((proc.getCurCapability() & PROCESS_CAPABILITY_CPU_TIME) != 0) {
            return false;
        }
        if (proc.getCurAdj() < CACHED_APP_MIN_ADJ || proc.getSetAdj() < CACHED_APP_MIN_ADJ) {
            return false;
        }
        return proc.isFreezable();
    }
}
