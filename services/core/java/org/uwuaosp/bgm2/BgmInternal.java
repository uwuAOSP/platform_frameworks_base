/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.bgm2;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.Intent;
import android.content.pm.ApplicationInfo;

/**
 * LocalServices interface for uwuAOSP Background Manager v2 hooks in AMS, PSC, WM, and IFW.
 */
public interface BgmInternal {
    int COMPONENT_SERVICE = 1;
    int COMPONENT_BROADCAST = 2;
    int COMPONENT_PROVIDER = 3;

    /** Returns true if the application UID is in Unrestricted mode and must never be frozen. */
    boolean isUnrestrictedUid(int applicationUid);

    /** Returns true if the application UID is managed by v2 freeze protection (Smart/Restricted). */
    boolean isFreezeManagedUid(int applicationUid);

    /**
     * Computes an adjusted OOM adj for Unrestricted apps and short-term background games.
     * Never demotes processes whose nativeAdj <= 400.
     */
    int adjustOomAdj(int applicationUid, int nativeAdj);

    /** Event-driven notification when a process transitions into cached OOM adj. */
    void onProcessOomAdjChanged(int applicationUid, int oldAdj, int newAdj);

    /** Event-driven notification when a process's frozen state changes (for eBPF map sync). */
    void onUidFrozenStateChanged(int applicationUid, boolean frozen);

    /**
     * Handles Binder activity / freeze error for a v2-managed UID with circuit breaking.
     *
     * @return true if v2 will recover/unfreeze the UID (caller should NOT kill);
     *         false if circuit breaker tripped or UID is not managed (caller falls back to AOSP).
     */
    boolean onBinderException(int applicationUid, @NonNull String reason);

    /** Returns whether swipe-away task removal should skip killing this UID's processes. */
    boolean shouldKeepProcessOnSwipe(int applicationUid);

    /**
     * Checks whether a cold component start (Service / Broadcast / Provider) is allowed under
     * the target package's auto-start and cross-app wake policy.
     */
    boolean checkComponentStart(int componentType, @Nullable Intent intent,
            int callerUid, @Nullable String callerPackage,
            int calleeUid, @Nullable String calleePackage);
}
