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
    private final MomentHandleGesture mGesture = new MomentHandleGesture(1f, 64, 300);

    @Test
    public void cancellationClearsPendingDoubleTapAcrossStyles() {
        assertEquals(DEFER_BACK, tap(0, true, true));
        mGesture.cancel();
        assertEquals(DEFER_BACK, tap(100, true, true));
        assertEquals(EXPAND, tap(200, true, true));
    }

    @Test
    public void doubleTapChecksBothReleaseTimeAndLocation() {
        final MomentHandleGesture gesture = new MomentHandleGesture(1f, 64, 300);
        gesture.onDown(60, 0, 0);
        assertEquals(DEFER_BACK, gesture.onTapUp(100, 0, 0, true, true));
        gesture.onDown(360, 0, 0);
        assertEquals(DEFER_BACK, gesture.onTapUp(430, 0, 0, true, true));
        gesture.onDown(480, 60, 0);
        assertEquals(DEFER_BACK, gesture.onTapUp(540, 65, 0, true, true));
    }

    @Test
    public void distanceAloneDeterminesCloseAndExpand() {
        assertEquals(CLOSE, drag(0, -32));
        assertEquals(EXPAND, drag(0, 32));
        assertEquals(CLOSE, drag(8, -130));
        assertEquals(EXPAND, drag(-10, 140));
    }

    @Test
    public void canRetreatAfterCrossingThreshold() {
        mGesture.onDown(0, 0, 0);
        mGesture.onDragStart(1, -12);
        assertEquals(CLOSE, mGesture.swipeAction(1, -65));
        assertEquals(NONE, mGesture.swipeAction(1, -18));
        assertEquals(NONE, mGesture.swipeAction(1, 80));
        assertEquals(NONE, mGesture.onTapUp(500, 0, 0, true, true));
    }

    @Test
    public void shortDiagonalAndHorizontalGesturesAreIgnored() {
        assertEquals(NONE, drag(0, -31));
        assertEquals(NONE, drag(0, 31));
        assertEquals(NONE, drag(90, 105));
        mGesture.onDown(0, 0, 0);
        mGesture.onDragStart(22, 2);
        assertEquals(NONE, mGesture.swipeAction(15, -140));
    }

    @Test
    public void thresholdsScaleWithDisplayDensity() {
        final MomentHandleGesture gesture = new MomentHandleGesture(3.5f, 224, 300);
        gesture.onDown(0, 0, 0);
        gesture.onDragStart(0, -50);
        assertEquals(NONE, gesture.swipeAction(0, -111));
        assertEquals(CLOSE, gesture.swipeAction(0, -112));
        gesture.onDown(200, 0, 0);
        gesture.onDragStart(0, 50);
        assertEquals(EXPAND, gesture.swipeAction(0, 112));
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
        assertEquals(NONE, mGesture.swipeAction(1, 25));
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
        assertEquals(NONE, mGesture.swipeAction(2, 115));
        mGesture.onDown(300, 0, 0);
        mGesture.onDragStart(0, -30);
        mGesture.cancel();
        assertEquals(NONE, mGesture.swipeAction(0, -150));
        assertEquals(CLOSE, drag(10, -170));
    }

    private MomentHandleGesture.Action drag(int dx, int dy) {
        mGesture.onDown(0, 0, 0);
        mGesture.onDragStart(0, Integer.signum(dy) * 16);
        return mGesture.swipeAction(dx, dy);
    }

    private MomentHandleGesture.Action tap(long downTime, boolean single, boolean doubleTap) {
        mGesture.onDown(downTime, 0, 0);
        return mGesture.onTapUp(downTime + 40, 0, 0, single, doubleTap);
    }
}
