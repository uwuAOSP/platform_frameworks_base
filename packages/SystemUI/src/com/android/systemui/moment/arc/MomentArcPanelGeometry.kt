/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.moment.arc

import android.graphics.Insets
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.uwuaosp.aconfig.momentarc.Flags

/** Arc browser and Moment launch frames share the same safe-area center. */
internal data class MomentArcPanelGeometry(
    val bounds: Rect,
    val scale: Float,
    val cornerRadius: Float,
    val gridBounds: Rect,
    val launchBounds: Rect,
    val handleTouchBounds: Rect,
    val handleVisualBounds: RectF,
    val animateLaunch: Boolean,
    val contentScale: Float = scale,
    val columns: Int = 4,
) {
    companion object {
        private const val LARGE_SCREEN_MIN_SHORT_EDGE_DP = 600f
        private const val MAX_LOGICAL_SHORT_EDGE_DP = 412f
        private const val MOMENT_ASPECT_RATIO = 16f / 9f

        fun calculate(
            width: Int,
            height: Int,
            bars: Insets,
            density: Float,
            safeInsets: Insets = bars,
            expressiveUi: Boolean = Flags.experimentalUi(),
        ): MomentArcPanelGeometry {
            val landscape = width > height
            val physicalShortEdge = min(width, height)
            val largeScreen = density > 0f && (physicalShortEdge / density) >= LARGE_SCREEN_MIN_SHORT_EDGE_DP
            val canvasWidth = physicalShortEdge
            val canvasHeight = max(width, height)
            val margin = (5 * density).roundToInt()
            val safe = Rect(
                safeInsets.left + margin, safeInsets.top + margin,
                max(safeInsets.left + margin + 1, width - safeInsets.right - margin),
                max(safeInsets.top + margin + 1, height - safeInsets.bottom - margin),
            )
            // Reserve a full-size handle target below the surface, including in landscape.
            val maxHeight = max(1, safe.height() - (48 * density).roundToInt())

            fun centeredFrame(frameWidth: Int, frameHeight: Int): Rect {
                val w = frameWidth.coerceIn(1, safe.width())
                val h = frameHeight.coerceIn(1, maxHeight)
                val left = safe.left + (safe.width() - w) / 2
                val top = safe.top + min(
                    (safe.height() - h) / 2,
                    max(0, safe.height() - h - (48 * density).roundToInt()),
                )
                return Rect(left, top, left + w, top + h)
            }

            fun phoneFrame(frameScale: Float): Rect = centeredFrame(
                (canvasWidth * frameScale).roundToInt(),
                ((canvasHeight - bars.top - bars.bottom) * frameScale).roundToInt(),
            )

            val scale: Float
            val contentScale: Float
            val columns: Int
            val bounds: Rect
            val launchBounds: Rect
            when {
                largeScreen -> {
                    scale = 1f
                    contentScale = 1f
                    columns = 5
                    val targetWidth = ((if (landscape) 520f else 480f) * density).roundToInt()
                    val targetHeight = ((if (landscape) 560f else 680f) * density).roundToInt()
                    bounds = centeredFrame(targetWidth, targetHeight)
                    val logicalWidth = min(physicalShortEdge, (MAX_LOGICAL_SHORT_EDGE_DP * density).roundToInt())
                    val launchScale = 0.85f
                    launchBounds = centeredFrame(
                        (logicalWidth * launchScale).roundToInt(),
                        (logicalWidth * MOMENT_ASPECT_RATIO * launchScale).roundToInt(),
                    )
                }
                landscape -> {
                    scale = .85f
                    contentScale = .85f
                    columns = 5
                    bounds = centeredFrame(
                        (460f * density).roundToInt(),
                        (safe.height() * .86f).roundToInt(),
                    )
                    launchBounds = phoneFrame(.44f)
                }
                else -> {
                    scale = .80f
                    contentScale = .80f
                    columns = 4
                    bounds = phoneFrame(.80f)
                    launchBounds = phoneFrame(.55f)
                }
            }
            val gridBounds = if (expressiveUi) {
                val inset = (10 * density * contentScale).roundToInt()
                val gridLeft = min(bounds.right, bounds.left + inset)
                val gridTop = min(bounds.bottom, bounds.top + inset)
                val gridRight = max(gridLeft, bounds.right - inset)
                val gridBottom = max(gridTop, bounds.bottom - inset)
                Rect(gridLeft, gridTop, gridRight, gridBottom)
            } else {
                val footer = (16 * density * contentScale).roundToInt()
                val gridTop = min(bounds.bottom, bounds.top + (56 * density * contentScale).roundToInt())
                val gridBottom = max(gridTop, bounds.bottom - footer)
                Rect(bounds.left, gridTop, bounds.right, gridBottom)
            }
            val handleHeight = (bounds.width() * .015f).coerceIn(2 * density, 5 * density)
            val handleY = bounds.bottom + 9 * density
            val handleWidth = bounds.width() / 3f
            val handleTouchWidth = max(bounds.width() / 2f, 100 * density)
                .coerceAtMost(safe.width().toFloat())
            val handleTouchBounds = Rect(
                (bounds.exactCenterX() - handleTouchWidth / 2f).roundToInt(),
                (handleY - 16 * density).roundToInt(),
                (bounds.exactCenterX() + handleTouchWidth / 2f).roundToInt(),
                min(safe.bottom, (handleY + 16 * density).roundToInt()),
            )
            return MomentArcPanelGeometry(
                bounds, scale, 28 * density * contentScale,
                gridBounds, launchBounds,
                handleTouchBounds,
                RectF(bounds.exactCenterX() - handleWidth / 2f, handleY - handleHeight / 2f,
                    bounds.exactCenterX() + handleWidth / 2f, handleY + handleHeight / 2f),
                bounds != launchBounds,
                contentScale,
                columns,
            )
        }
    }
}
