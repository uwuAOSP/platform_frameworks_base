/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.bgm2;

import android.annotation.Nullable;
import android.app.UwuBackgroundManager;
import android.content.pm.ApplicationInfo;
import android.os.UserHandle;

/**
 * Policy constants, timing windows, and pure arbitration helpers for Background Manager v2.
 */
public final class BgmConfig {
    public static final String TAG = "UwuBgm2";

    public static final int BG_MODE_SMART = UwuBackgroundManager.BG_MODE_SMART;
    public static final int BG_MODE_UNRESTRICTED = UwuBackgroundManager.BG_MODE_UNRESTRICTED;
    public static final int BG_MODE_RESTRICTED = UwuBackgroundManager.BG_MODE_RESTRICTED;

    public static final int START_MODE_SMART = UwuBackgroundManager.START_MODE_SMART;
    public static final int START_MODE_ALLOW = UwuBackgroundManager.START_MODE_ALLOW;
    public static final int START_MODE_DENY = UwuBackgroundManager.START_MODE_DENY;

    // Event-driven freeze scheduling delays (no polling loops).
    public static final long SMART_FREEZE_DELAY_MS = 5_000L;
    public static final long RESTRICTED_FREEZE_DELAY_MS = 2_000L;
    public static final long AUDIO_STOP_DEBOUNCE_MS = 1_000L;
    public static final long LOCATION_STOP_DEBOUNCE_MS = 1_000L;
    public static final long BINDER_PROTECTION_WINDOW_MS = 3_000L;
    public static final long SOCKET_WAKE_WINDOW_MS = 2_500L;

    // Binder recovery circuit breaker: fall back to AOSP kill if a UID trips repeatedly.
    public static final long BINDER_BREAKER_WINDOW_MS = 60_000L;
    public static final int BINDER_BREAKER_MAX_FAILURES = 5;

    // OOM adj protection tiers (never demote processes whose native adj <= 400).
    public static final int NATIVE_PROTECTED_ADJ_THRESHOLD = 400;
    public static final int UNRESTRICTED_OOM_ADJ = 200; // PERCEPTIBLE_APP_ADJ
    public static final int RECENT_GAME_OOM_ADJ = 430;
    public static final long RECENT_GAME_WINDOW_MS = 180_000L; // 3 minutes
    public static final int RECENT_GAME_MAX_SLOTS = 2;

    private BgmConfig() {}

    public static int normalizeBgMode(int mode) {
        switch (mode) {
            case BG_MODE_SMART:
            case BG_MODE_UNRESTRICTED:
            case BG_MODE_RESTRICTED:
                return mode;
            default:
                return BG_MODE_SMART;
        }
    }

    public static int normalizeStartMode(int mode) {
        switch (mode) {
            case START_MODE_SMART:
            case START_MODE_ALLOW:
            case START_MODE_DENY:
                return mode;
            default:
                return START_MODE_SMART;
        }
    }

    /**
     * Resolves effective background mode across packages sharing a UID.
     * Priority: UNRESTRICTED > SMART > RESTRICTED (all packages must be RESTRICTED).
     */
    public static int resolveUidBgMode(int... packageModes) {
        if (packageModes == null || packageModes.length == 0) {
            return BG_MODE_SMART;
        }
        boolean allRestricted = true;
        for (int raw : packageModes) {
            final int mode = normalizeBgMode(raw);
            if (mode == BG_MODE_UNRESTRICTED) {
                return BG_MODE_UNRESTRICTED;
            }
            if (mode != BG_MODE_RESTRICTED) {
                allRestricted = false;
            }
        }
        return allRestricted ? BG_MODE_RESTRICTED : BG_MODE_SMART;
    }

    public static boolean isCoreApplication(@Nullable ApplicationInfo info,
            boolean criticalPackage) {
        return info == null
                || !UserHandle.isApp(info.uid)
                || (info.flags & ApplicationInfo.FLAG_PERSISTENT) != 0
                || criticalPackage;
    }

    public static boolean isGameApplication(@Nullable ApplicationInfo info) {
        if (info == null) {
            return false;
        }
        return info.category == ApplicationInfo.CATEGORY_GAME
                || (info.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
    }

    public static String bgModeName(int mode) {
        switch (mode) {
            case BG_MODE_UNRESTRICTED:
                return "UNRESTRICTED";
            case BG_MODE_RESTRICTED:
                return "RESTRICTED";
            default:
                return "SMART";
        }
    }

    public static String startModeName(int mode) {
        switch (mode) {
            case START_MODE_ALLOW:
                return "ALLOW";
            case START_MODE_DENY:
                return "DENY";
            default:
                return "SMART";
        }
    }
}
