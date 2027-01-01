/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

/** Recognizes taps and short vertical flings on a regular Moment window's bottom handle. */
final class MomentHandleGesture {
    enum Action { NONE, BACK, DEFER_BACK, EXPAND, CLOSE }

    private static final int MAX_FLING_DURATION_MS = 350;
    private static final float MIN_DISTANCE_DP = 32f;
    private static final float MIN_SPEED_DP_PER_SECOND = 900f;
    private static final float VERTICAL_BIAS = 1.5f;

    private final float mMinDistance;
    private final float mMinSpeed;
    private final int mDoubleTapSlop;
    private final long mDoubleTapTimeout;
    private final boolean mFlingsEnabled;
    private long mLastTapUp = -1;
    private int mLastTapX;
    private int mLastTapY;
    private boolean mTapCandidate;
    private int mFlingDirection;

    MomentHandleGesture(float density, int doubleTapSlop, long doubleTapTimeout,
            boolean flingsEnabled) {
        mMinDistance = MIN_DISTANCE_DP * density;
        mMinSpeed = MIN_SPEED_DP_PER_SECOND * density;
        mDoubleTapSlop = doubleTapSlop;
        mDoubleTapTimeout = doubleTapTimeout;
        mFlingsEnabled = flingsEnabled;
    }

    void onDown(long time, int x, int y) {
        if (time - mLastTapUp > mDoubleTapTimeout
                || Math.hypot(x - mLastTapX, y - mLastTapY) > mDoubleTapSlop) {
            mLastTapUp = -1;
        }
        mTapCandidate = true;
        mFlingDirection = 0;
    }

    void onDragStart(int dx, int dy) {
        // A horizontal drag or pointer handoff must not become a close at the end of a move.
        if (mFlingsEnabled && mTapCandidate && Math.abs(dy) > Math.abs(dx)) {
            mFlingDirection = Integer.signum(dy);
        }
        mTapCandidate = false;
        mLastTapUp = -1;
    }

    Action onDragEnd(long duration, int dx, int dy, float velocityX, float velocityY) {
        final int direction = mFlingDirection;
        cancel();
        if (direction == 0 || duration > MAX_FLING_DURATION_MS
                || direction * dy < mMinDistance || direction * velocityY < mMinSpeed
                || Math.abs(dy) < VERTICAL_BIAS * Math.abs(dx)
                || Math.abs(velocityY) < VERTICAL_BIAS * Math.abs(velocityX)) {
            return Action.NONE;
        }
        return direction < 0 ? Action.CLOSE : Action.EXPAND;
    }

    Action onTapUp(long time, int x, int y, boolean singleEnabled, boolean doubleEnabled) {
        if (!mTapCandidate) return Action.NONE;
        mTapCandidate = false;
        if (doubleEnabled && mLastTapUp >= 0 && time - mLastTapUp <= mDoubleTapTimeout
                && Math.hypot(x - mLastTapX, y - mLastTapY) <= mDoubleTapSlop) {
            mLastTapUp = -1;
            return Action.EXPAND;
        }
        mLastTapUp = -1;
        if (!doubleEnabled) return singleEnabled ? Action.BACK : Action.NONE;
        mLastTapUp = time;
        mLastTapX = x;
        mLastTapY = y;
        return singleEnabled ? Action.DEFER_BACK : Action.NONE;
    }

    void cancel() {
        mLastTapUp = -1;
        mTapCandidate = false;
        mFlingDirection = 0;
    }
}
