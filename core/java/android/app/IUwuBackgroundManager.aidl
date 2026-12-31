/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package android.app;

import android.os.Bundle;

/** @hide */
interface IUwuBackgroundManager {
    /**
     * Returns a snapshot Bundle for the given user:
     * - "bg_modes": Bundle mapping packageName -> int (BG_MODE_*)
     * - "start_modes": Bundle mapping packageName -> int (START_MODE_*)
     * - "keep_task_on_swipe": boolean
     * - "freezer_enabled": boolean
     * - "bpf_socket_active": boolean
     */
    Bundle getPolicySnapshot(int userId);

    boolean setBackgroundMode(int userId, String packageName, int mode);

    boolean setAutoStartMode(int userId, String packageName, int mode);

    boolean setKeepTaskOnSwipe(int userId, boolean enabled);

    String getDiagnosticsDump(int userId);
}
