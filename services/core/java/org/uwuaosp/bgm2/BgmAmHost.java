/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.bgm2;

import android.annotation.NonNull;

/**
 * Thin bridge implemented inside com.android.server.am to expose package-private
 * ActivityManagerService / CachedAppOptimizer capabilities to org.uwuaosp.bgm2.
 */
public interface BgmAmHost {
    boolean isFreezerEnabled();

    /**
     * Attempts a single event-driven freeze of all freezable cached processes for the UID.
     * Does NOT schedule polling retries if the UID is not currently eligible.
     *
     * @return true if at least one process was frozen or already frozen.
     */
    boolean tryFreezeUidOnce(int applicationUid, @NonNull String reason);

    /** Unfreezes all frozen/pending processes for the UID. */
    void unfreezeUid(int applicationUid, @NonNull String reason);

    /** Requests an OOM adj recomputation across active processes. */
    void requestOomAdjUpdate();

    /** Returns whether the UID currently has any live process. */
    boolean isUidRunning(int applicationUid);

    /** Returns whether the UID currently hosts a foreground/visible activity or top state. */
    boolean isUidForegroundOrVisible(int applicationUid);

    /** Syncs AppOps OP_RUN_ANY_IN_BACKGROUND for restricted mode. */
    void setBackgroundRestricted(int uid, @NonNull String packageName, boolean restricted);
}
