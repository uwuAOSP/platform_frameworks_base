/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package android.app;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.ServiceManager;

/**
 * Client facade for uwuAOSP Background Manager v2.
 *
 * @hide
 */
public final class UwuBackgroundManager {
    public static final String SERVICE_NAME = "uwu_bgm";

    /** Smart background policy: event-driven freeze, real-time protection, short game retention. */
    public static final int BG_MODE_SMART = 0;
    /** Unrestricted background policy: no freeze, Doze allowlist, OOM adj protection. */
    public static final int BG_MODE_UNRESTRICTED = 1;
    /** Restricted background policy: fast freeze and RUN_ANY_IN_BACKGROUND restriction. */
    public static final int BG_MODE_RESTRICTED = 2;

    /** Smart auto-start policy: block boot/background cross-app cold starts, allow foreground/user. */
    public static final int START_MODE_SMART = 0;
    /** Allow all auto-start and cross-app starts. */
    public static final int START_MODE_ALLOW = 1;
    /** Deny non-user-initiated background cold starts. */
    public static final int START_MODE_DENY = 2;

    public static final String KEY_BG_MODES = "bg_modes";
    public static final String KEY_START_MODES = "start_modes";
    public static final String KEY_KEEP_TASK_ON_SWIPE = "keep_task_on_swipe";
    public static final String KEY_FREEZER_ENABLED = "freezer_enabled";
    public static final String KEY_BPF_SOCKET_ACTIVE = "bpf_socket_active";

    private UwuBackgroundManager() {}

    @Nullable
    private static IUwuBackgroundManager getService() {
        return IUwuBackgroundManager.Stub.asInterface(
                ServiceManager.getService(SERVICE_NAME));
    }

    public static boolean isAvailable() {
        return getService() != null;
    }

    @Nullable
    public static Bundle getPolicySnapshot(int userId) {
        final IUwuBackgroundManager service = getService();
        if (service == null) {
            return null;
        }
        try {
            return service.getPolicySnapshot(userId);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public static boolean setBackgroundMode(int userId, @NonNull String packageName, int mode) {
        final IUwuBackgroundManager service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setBackgroundMode(userId, packageName, mode);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public static boolean setAutoStartMode(int userId, @NonNull String packageName, int mode) {
        final IUwuBackgroundManager service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setAutoStartMode(userId, packageName, mode);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    public static boolean setKeepTaskOnSwipe(int userId, boolean enabled) {
        final IUwuBackgroundManager service = getService();
        if (service == null) {
            return false;
        }
        try {
            return service.setKeepTaskOnSwipe(userId, enabled);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    @NonNull
    public static String getDiagnosticsDump(int userId) {
        final IUwuBackgroundManager service = getService();
        if (service == null) {
            return "uwu_bgm service unavailable\n";
        }
        try {
            final String dump = service.getDiagnosticsDump(userId);
            return dump != null ? dump : "";
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }
}
