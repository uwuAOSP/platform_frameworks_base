/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import static com.android.server.wm.MomentHandleGesture.Action.BACK;
import static com.android.server.wm.MomentHandleGesture.Action.CLOSE;
import static com.android.server.wm.MomentHandleGesture.Action.DEFER_BACK;
import static com.android.server.wm.MomentHandleGesture.Action.EXPAND;
import static com.android.server.wm.MomentHandleGesture.Action.NONE;

import static org.junit.Assert.assertEquals;

import androidx.test.filters.SmallTest;

import org.junit.Test;

@SmallTest
public class MomentHandleGestureTests {
    private final MomentHandleGesture mGesture = new MomentHandleGesture(1f, 64, 300, true);

    @Test
    public void productionBuildKeepsFastDragsAndBothOriginalTaps() {
        final MomentHandleGesture gesture = new MomentHandleGesture(1f, 64, 300, false);
        gesture.onDown(0, 0, 0);
        gesture.onDragStart(0, -16);
        assertEquals(NONE, gesture.onDragEnd(100, 0, -140, 0, -1500));
        gesture.onDown(300, 0, 0);
        gesture.onDragStart(0, 16);
        assertEquals(NONE, gesture.onDragEnd(100, 0, 140, 0, 1500));
        gesture.onDown(500, 0, 0);
        assertEquals(DEFER_BACK, gesture.onTapUp(530, 0, 0, true, true));
        gesture.onDown(650, 0, 0);
        assertEquals(EXPAND, gesture.onTapUp(680, 0, 0, true, true));
    }

    @Test
    public void productionDoubleTapChecksBothReleaseTimeAndLocation() {
        final MomentHandleGesture gesture = new MomentHandleGesture(1f, 64, 300, false);
        gesture.onDown(60, 0, 0);
        assertEquals(DEFER_BACK, gesture.onTapUp(100, 0, 0, true, true));
        gesture.onDown(360, 0, 0);
        assertEquals(DEFER_BACK, gesture.onTapUp(430, 0, 0, true, true));
        gesture.onDown(480, 60, 0);
        assertEquals(DEFER_BACK, gesture.onTapUp(540, 65, 0, true, true));
    }

    @Test
    public void fastVerticalReleaseClosesUpAndExpandsDown() {
        assertEquals(CLOSE, drag(120, 8, -130, 50, -1500));
        assertEquals(EXPAND, drag(140, -10, 140, -200, 1300));
    }

    @Test
    public void slowOrLongMoveKeepsWindowFloating() {
        assertEquals(NONE, drag(220, 2, -105, 10, -410));
        assertEquals(NONE, drag(520, 15, 200, 120, 1350));
        assertEquals(NONE, drag(180, 5, -120, 0, 0));
    }

    @Test
    public void shortDiagonalAndReversedFlicksAreIgnored() {
        assertEquals(NONE, drag(30, 0, -24, 0, -1300));
        assertEquals(NONE, drag(100, 90, 105, 200, 1100));
        assertEquals(NONE, drag(120, 15, -160, 1100, -1300));
        assertEquals(NONE, drag(120, 10, -120, 0, 1300));
        mGesture.onDown(0, 0, 0);
        mGesture.onDragStart(22, 2);
        assertEquals(NONE, mGesture.onDragEnd(180, 15, -140, 0, -1100));
    }

    @Test
    public void thresholdsScaleWithDisplayDensity() {
        final MomentHandleGesture gesture = new MomentHandleGesture(3.5f, 224, 300, true);
        gesture.onDown(0, 0, 0);
        gesture.onDragStart(0, -50);
        assertEquals(NONE, gesture.onDragEnd(100, 0, -100, 0, -4000));
        gesture.onDown(200, 0, 0);
        gesture.onDragStart(0, 50);
        assertEquals(NONE, gesture.onDragEnd(160, 0, 280, 0, 1700));
        gesture.onDown(400, 0, 0);
        gesture.onDragStart(0, -50);
        assertEquals(CLOSE, gesture.onDragEnd(130, 0, -410, 0, -3900));
    }

    @Test
    public void disabledTapsDoNothingAndSingleOnlyIsImmediate() {
        assertEquals(NONE, tap(10, false, false));
        assertEquals(NONE, tap(130, false, false));
        assertEquals(BACK, tap(230, true, false));
        assertEquals(NONE, tap(350, false, true));
    }

    @Test
    public void doubleOnlyDoesNotScheduleBack() {
        assertEquals(NONE, tap(10, false, true));
        assertEquals(EXPAND, tap(170, false, true));
        assertEquals(NONE, tap(300, false, true));
    }

    @Test
    public void bothTapsDeferBackUntilDoubleTapIsRuledOut() {
        assertEquals(DEFER_BACK, tap(10, true, true));
        assertEquals(EXPAND, tap(150, true, true));
        assertEquals(DEFER_BACK, tap(290, true, true));
        mGesture.cancel();
        assertEquals(DEFER_BACK, tap(435, true, true));
    }

    @Test
    public void distantOrLateSecondTapStartsOver() {
        assertEquals(NONE, tap(0, false, true));
        assertEquals(NONE, tap(400, false, true));
        mGesture.onDown(510, 200, 200);
        assertEquals(NONE, mGesture.onTapUp(550, 200, 200, false, true));
    }

    @Test
    public void dragCancelsPendingTap() {
        assertEquals(DEFER_BACK, tap(0, true, true));
        mGesture.onDown(80, 0, 0);
        mGesture.onDragStart(1, 20);
        assertEquals(NONE, mGesture.onDragEnd(60, 1, 25, 10, 150));
        assertEquals(DEFER_BACK, tap(170, true, true));
    }

    @Test
    public void cancellationOrExtraPointerDisarmsUntilNextDown() {
        mGesture.onDown(0, 0, 0);
        mGesture.cancel();
        assertEquals(NONE, mGesture.onTapUp(80, 0, 0, true, true));
        mGesture.onDown(110, 0, 0);
        mGesture.cancel();
        mGesture.onDragStart(0, 30);
        assertEquals(NONE, mGesture.onDragEnd(120, 2, 115, 0, 1200));
        mGesture.onDown(300, 0, 0);
        mGesture.onDragStart(0, -30);
        mGesture.cancel();
        assertEquals(NONE, mGesture.onDragEnd(100, 0, -150, 0, -1300));
        assertEquals(CLOSE, drag(160, 10, -170, 25, -1350));
    }

    private MomentHandleGesture.Action drag(long duration, int dx, int dy, float vx, float vy) {
        mGesture.onDown(0, 0, 0);
        mGesture.onDragStart(0, Integer.signum(dy) * 16);
        return mGesture.onDragEnd(duration, dx, dy, vx, vy);
    }

    private MomentHandleGesture.Action tap(long downTime, boolean single, boolean doubleTap) {
        mGesture.onDown(downTime, 0, 0);
        return mGesture.onTapUp(downTime + 40, 0, 0, single, doubleTap);
    }
}
