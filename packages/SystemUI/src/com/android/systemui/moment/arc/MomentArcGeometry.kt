/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.moment.arc

import android.graphics.Insets
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Pixel geometry shared by Compose rendering and the existing broadcast hit testing. */
internal class MomentArcGeometry(
    private val width: Int,
    private val height: Int,
    navbarHeight: Int,
    isLeft: Boolean,
    density: Float = 0f,
    private val safeInsets: Insets = Insets.of(0, 0, 0, navbarHeight),
) {
    private val dimension = if (density > 0f) {
        min(min(width, height), (MAX_ARC_DIMENSION_DP * density).roundToInt()).coerceAtLeast(1)
    } else {
        min(width, height).coerceAtLeast(1)
    }
    private val bottomInset = max(navbarHeight, safeInsets.bottom)
    private val iconRadius = dimension * .1f / 2f
    val isLeft: Boolean = isLeft
    val widthPx: Int get() = width
    val heightPx: Int get() = height
    val iconSizePx: Float get() = iconRadius * 2f
    val topSafeInset: Int get() = safeInsets.top
    val leftSafeInset: Int get() = safeInsets.left
    val rightSafeInset: Int get() = safeInsets.right
    val centerX = if (isLeft) {
        safeInsets.left + dimension * .1f
    } else {
        width - safeInsets.right - dimension * .1f
    }
    val centerY = height - bottomInset - max(iconRadius, min(height * .05f, dimension * .08f))
    private val leftSide = isLeft

    val fanRadius: Float by lazy {
        val cornerX = if (leftSide) 0f else width.toFloat()
        val cornerY = height.toFloat()
        var maxDist = 0f
        for (i in 0 until (INNER_COUNT + OUTER_COUNT)) {
            val b = bounds(i)
            val d = hypot(b.exactCenterX() - cornerX, cornerY - b.exactCenterY()) + iconRadius
            if (d > maxDist) maxDist = d
        }
        val padding = dimension * FAN_OUTER_PADDING_FRACTION
        (maxDist + padding).coerceAtMost(min(width, height).toFloat())
    }

    val fanBounds: RectF by lazy {
        val r = fanRadius
        if (leftSide) {
            RectF(0f, height - r, r, height.toFloat())
        } else {
            RectF(width - r, height - r, width.toFloat(), height.toFloat())
        }
    }

    fun slotAngleDegrees(index: Int): Float {
        val inner = index < INNER_COUNT
        val localIndex = if (inner) index else index - INNER_COUNT
        val total = if (inner) INNER_COUNT else OUTER_COUNT
        val startAngle = if (inner) INNER_START_DEG else OUTER_START_DEG
        val endAngle = if (inner) INNER_END_DEG else OUTER_END_DEG
        val fraction = if (total > 1) localIndex.toFloat() / (total - 1) else 0.5f
        return startAngle + (endAngle - startAngle) * fraction
    }

    fun bounds(index: Int): Rect {
        val inner = index < INNER_COUNT
        val radius = dimension * if (inner) INNER_RADIUS_FRACTION else OUTER_RADIUS_FRACTION
        val angle = slotAngleDegrees(index)
        val horizontal = radius * cos(Math.toRadians(angle.toDouble()))
        val vertical = radius * sin(Math.toRadians(angle.toDouble()))
        val rawX = (if (leftSide) centerX + horizontal else centerX - horizontal).toFloat()
        val rawY = (centerY - vertical).toFloat()
        val minX = safeInsets.left + iconRadius
        val maxX = max(minX, width - safeInsets.right - iconRadius)
        val minY = safeInsets.top + iconRadius
        val maxY = max(minY, height - bottomInset - iconRadius)
        val x = rawX.coerceIn(minX, maxX)
        val y = rawY.coerceIn(minY, maxY)
        return Rect((x - iconRadius).toInt(), (y - iconRadius).toInt(),
            (x + iconRadius).toInt(), (y + iconRadius).toInt())
    }

    companion object {
        const val INNER_COUNT = 6
        const val OUTER_COUNT = 7
        private const val MAX_ARC_DIMENSION_DP = 412f
        private const val INNER_RADIUS_FRACTION = .44f
        private const val OUTER_RADIUS_FRACTION = .60f
        private const val FAN_OUTER_PADDING_FRACTION = .065f
        private const val INNER_START_DEG = 92f
        private const val INNER_END_DEG = 2f
        private const val OUTER_START_DEG = 88f
        private const val OUTER_END_DEG = 0f

        fun introDuration(index: Int) = 180L + index * 15L +
            if (index >= INNER_COUNT) 100L else 0L
    }
}
