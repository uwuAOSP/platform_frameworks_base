/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.bgm2;

import android.annotation.NonNull;
import android.util.Slog;

/**
 * JNI client for the uwu_bgm_sock eBPF RingBuf socket wake monitor.
 * Gracefully degrades to a no-op if the kernel or bpfloader did not load the program.
 */
final class BgmBpfSocketMonitor {
    interface Listener {
        void onSocketWakeForFrozenUid(int uid);
    }

    private final Listener mListener;
    private volatile boolean mActive;
    private volatile boolean mStopping;
    private Thread mPollThread;

    BgmBpfSocketMonitor(@NonNull Listener listener) {
        mListener = listener;
    }

    synchronized void start() {
        if (mActive) {
            return;
        }
        try {
            if (!nativeInit()) {
                Slog.i(BgmConfig.TAG,
                        "eBPF socket wake monitor unavailable; running without socket wake");
                return;
            }
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            Slog.w(BgmConfig.TAG, "eBPF socket wake monitor init failed", e);
            return;
        }
        mStopping = false;
        mActive = true;
        mPollThread = new Thread(this::pollLoop, "UwuBgmBpfMonitor");
        mPollThread.setDaemon(true);
        mPollThread.start();
        Slog.i(BgmConfig.TAG, "eBPF socket wake monitor active");
    }

    boolean isActive() {
        return mActive;
    }

    void setUidFrozen(int uid, boolean frozen) {
        if (!mActive) {
            return;
        }
        try {
            nativeSetUidFrozen(uid, frozen);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            Slog.w(BgmConfig.TAG, "Failed to update BPF frozen map uid=" + uid, e);
        }
    }

    private void pollLoop() {
        while (!mStopping && mActive) {
            try {
                final int uid = nativePollNextUid(5_000);
                if (uid > 0) {
                    mListener.onSocketWakeForFrozenUid(uid);
                } else if (uid < -1) {
                    // Fatal poll error: disable gracefully.
                    Slog.w(BgmConfig.TAG, "eBPF ringbuf poll returned fatal error=" + uid);
                    mActive = false;
                    break;
                }
            } catch (Throwable t) {
                Slog.w(BgmConfig.TAG, "eBPF ringbuf poll loop error", t);
                mActive = false;
                break;
            }
        }
        try {
            nativeClose();
        } catch (Throwable ignored) {
        }
    }

    private static native boolean nativeInit();
    private static native void nativeSetUidFrozen(int uid, boolean frozen);
    private static native int nativePollNextUid(int timeoutMs);
    private static native void nativeClose();
}
