/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

/** Recognizes taps and distance-based swipes on a regular Moment window's bottom handle. */
final class MomentHandleGesture {
    enum Action { NONE, BACK, DEFER_BACK, EXPAND, CLOSE }

    static final int SWIPE_DISTANCE_DP = 32;
    private static final float VERTICAL_BIAS = 1.5f;

    private final float mMinDistance;
    private final int mDoubleTapSlop;
    private final long mDoubleTapTimeout;
    private long mLastTapUp = -1;
    private int mLastTapX;
    private int mLastTapY;
    private boolean mTapCandidate;
    private int mSwipeDirection;

    MomentHandleGesture(float density, int doubleTapSlop, long doubleTapTimeout) {
        mMinDistance = Math.round(SWIPE_DISTANCE_DP * density);
        mDoubleTapSlop = doubleTapSlop;
        mDoubleTapTimeout = doubleTapTimeout;
    }

    void onDown(long time, int x, int y) {
        if (time - mLastTapUp > mDoubleTapTimeout
                || Math.hypot(x - mLastTapX, y - mLastTapY) > mDoubleTapSlop) {
            mLastTapUp = -1;
        }
        mTapCandidate = true;
        mSwipeDirection = 0;
    }

    void onDragStart(int dx, int dy) {
        // Lock the initial direction. A horizontal move or a second finger must not close a task.
        if (mTapCandidate && Math.abs(dy) > Math.abs(dx)) {
            mSwipeDirection = Integer.signum(dy);
        }
        mTapCandidate = false;
        mLastTapUp = -1;
    }

    Action swipeAction(int dx, int dy) {
        if (mSwipeDirection == 0 || mSwipeDirection * dy < mMinDistance
                || Math.abs(dy) < VERTICAL_BIAS * Math.abs(dx)) {
            return Action.NONE;
        }
        return mSwipeDirection < 0 ? Action.CLOSE : Action.EXPAND;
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
        mSwipeDirection = 0;
    }
}
