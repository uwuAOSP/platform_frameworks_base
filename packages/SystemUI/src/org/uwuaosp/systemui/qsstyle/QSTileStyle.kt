/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.systemui.qsstyle

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.android.compose.animation.scene.ContentScope

/**
 * Tile rendering style for Quick QS and Quick Settings.
 *
 * The active style is persisted in [android.provider.Settings.Secure.UWU_QS_STYLE] and observed
 * reactively by [QSStyleRepository], so switching styles applies immediately without restarting
 * SystemUI.
 */
enum class QSTileStyle {
    /** Default AOSP style. Kept untouched and used unless another style is selected. */
    DEFAULT,

    /** Circular icon tiles, with a single row of five columns in the Quick QS panel. */
    CIRCULAR,

    /**
     * Expressive shape-morph icon tiles with a side-by-side vertical brightness slider in the top
     * two rows.
     */
    MORPH;

    val isCircular: Boolean
        get() = this == CIRCULAR

    val isMorph: Boolean
        get() = this == MORPH

    companion object {
        /** `Settings.Secure.UWU_QS_STYLE` value for [DEFAULT]. */
        const val SETTING_DEFAULT = 0

        /** `Settings.Secure.UWU_QS_STYLE` value for [CIRCULAR]. */
        const val SETTING_CIRCULAR = 1

        /** `Settings.Secure.UWU_QS_STYLE` value for [MORPH]. */
        const val SETTING_MORPH = 2

        /** Single cell tiles per row in the circular Quick QS panel. */
        const val CIRCULAR_QQS_COLUMNS = 5

        /** Tile rows shown in the circular Quick QS panel. */
        const val CIRCULAR_QQS_ROWS = 1

        /** Icon tiles per row in the top 2x3 morph header block (beside the vertical slider). */
        const val MORPH_QQS_COLUMNS = 3

        /** Tile rows shown in the top morph header block (matching the vertical slider height). */
        const val MORPH_QQS_ROWS = 2

        /** Total tiles in the top morph header block (2 rows x 3 columns). */
        const val MORPH_HEADER_TILE_COUNT = MORPH_QQS_COLUMNS * MORPH_QQS_ROWS

        /** Icon tiles per row in the expanded morph grid below the header block. */
        const val MORPH_QS_COLUMNS = 4

        fun fromSetting(value: Int): QSTileStyle =
            when (value) {
                SETTING_CIRCULAR -> CIRCULAR
                SETTING_MORPH -> MORPH
                else -> DEFAULT
            }
    }
}

/**
 * Carries the active [QSTileStyle] down to the Quick Settings tile composables.
 *
 * Provided once around the Quick QS / Quick Settings scene content; tiles read it to pick their
 * shape and label behavior.
 */
val LocalQSTileStyle = compositionLocalOf { QSTileStyle.DEFAULT }

/**
 * Provides the vertical brightness slider composable to [QSTileStyle.MORPH] tile grids so the
 * slider can sit beside the top 2x3 tile block and stay shared across QQS and QS transitions.
 */
val LocalMorphBrightnessSlider =
    compositionLocalOf<(@Composable ContentScope.(Modifier) -> Unit)?> { null }

/**
 * Tracks the current page index inside a paginated QS grid so [QSTileStyle.MORPH] only places the
 * top 2x3 header and vertical brightness slider on the first page.
 */
val LocalMorphPageIndex = compositionLocalOf { 0 }

/**
 * Corner radius used by the circular style. Corner radii are clamped to half of the shape size, so
 * this renders any tile or icon background as a perfect circle.
 */
val CircularCornerRadius = 1000.dp

/**
 * Tile height used by the circular style. Taller than the default so the circular icon and the two
 * centered label lines below it fit without clipping.
 */
val CircularTileHeight = 92.dp
