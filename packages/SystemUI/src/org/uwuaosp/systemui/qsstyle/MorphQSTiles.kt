/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

@file:OptIn(ExperimentalFoundationApi::class)

package org.uwuaosp.systemui.qsstyle

import android.content.Context
import android.service.quicksettings.Tile.STATE_ACTIVE
import android.service.quicksettings.Tile.STATE_INACTIVE
import android.text.TextUtils
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.compose.animation.Expandable
import com.android.compose.animation.rememberExpandableController
import com.android.compose.animation.scene.ContentScope
import com.android.compose.modifiers.height as dynamicHeight
import com.android.compose.theme.LocalAndroidColorScheme
import com.android.systemui.Flags
import com.android.systemui.animation.Expandable
import com.android.systemui.animation.TransitionAnimator.Companion.dynamicTargetResolutionEnabled
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.haptics.msdl.qs.TileHapticsViewModel
import com.android.systemui.lifecycle.rememberViewModel
import com.android.systemui.qs.flags.QsDetailedView
import com.android.systemui.qs.panels.ui.compose.Tooltip
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.longPressLabelMoreDetails
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.longPressLabelSettings
import com.android.systemui.qs.panels.ui.compose.infinitegrid.SmallTileContent
import com.android.systemui.qs.panels.ui.compose.infinitegrid.verticalSquish
import com.android.systemui.qs.panels.ui.viewmodel.DetailsViewModel
import com.android.systemui.qs.panels.ui.viewmodel.IconProvider
import com.android.systemui.qs.panels.ui.viewmodel.TileUiState
import com.android.systemui.qs.panels.ui.viewmodel.TileViewModel
import com.android.systemui.qs.panels.ui.viewmodel.toIconProvider
import com.android.systemui.qs.panels.ui.viewmodel.toUiState
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.qs.shared.ui.QuickSettings.Elements.toElementKey
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.qs.tiles.BrightnessTile
import com.android.systemui.qs.ui.compose.borderOnFocus
import com.android.systemui.res.R
import com.android.systemui.shade.ui.composable.dualShadeControlGesture
import com.android.systemui.shade.ui.composable.dualShadePart
import kotlin.math.roundToInt

/** Height of a single row of morph icon tiles. */
val MorphTileRowHeight = 72.dp

/** Spacing between morph tiles and between adjacent columns. */
val MorphTileSpacing = 10.dp

/** Total height of a 2-row morph block and any 1x2 vertical slider tile inside it. */
val MorphHeaderHeight = MorphTileRowHeight * 2 + MorphTileSpacing

private val MorphTileIconSize = 26.dp
private val MorphActiveCornerRadius = MorphTileRowHeight / 2
private val MorphInactiveCornerRadius = 22.dp
private val MorphPressedCornerRadius = 18.dp
private val MorphWideStartPadding = 20.dp
private val MorphWideEndPadding = 16.dp
private val MorphWideIconLabelGap = 12.dp
private val MorphWideLabelSlideOffset = 14.dp

private const val MorphActiveWeight = 1.42f
private const val MorphInactiveWeight = 0.95f
private const val MorphPressedWeightDelta = 0.16f

private const val MorphWideActiveWeight = 2.35f
private const val MorphWideInactiveWeight = 1.95f
private const val MorphWidePressedWeightDelta = 0.18f

private val MorphShapeSpring =
    spring<androidx.compose.ui.unit.Dp>(dampingRatio = 0.65f, stiffness = 420f)
private val MorphWeightSpring = spring<Float>(dampingRatio = 0.65f, stiffness = 420f)
private val MorphContentRevealSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 420f)

/** Whether this [TileSpec] represents the 1x2 vertical brightness slider tile. */
fun TileSpec.isMorphBrightnessTile(): Boolean = spec == BrightnessTile.TILE_SPEC

/** Position of an item inside a 2D morph grid supporting 1x1, 2x1, and 1x2 tiles. */
data class MorphGridPlacement<T>(
    val item: T,
    val row: Int,
    val column: Int,
    val colSpan: Int,
    val rowSpan: Int,
)

/**
 * Packs [items] into a 2D grid with [columns] columns where vertical slider tiles occupy 1x2 cells,
 * wide tiles occupy 2x1 cells, and regular icon tiles occupy 1x1 cells.
 *
 * When [forbidQqsBoundaryCross] is true, 1x2 tiles are never placed spanning across the Quick QS
 * boundary (rows 1..2); they either stay inside the top 2 QQS rows (rows 0..1) or start cleanly
 * below it (rows 2..3).
 */
fun <T> layoutMorphGrid(
    items: List<T>,
    columns: Int = QSTileStyle.MORPH_QS_COLUMNS,
    isVerticalSlider: (T) -> Boolean,
    isWideTile: (T) -> Boolean = { false },
    forbidQqsBoundaryCross: Boolean = true,
): List<MorphGridPlacement<T>> {
    val occupied = HashSet<Long>()
    val placements = ArrayList<MorphGridPlacement<T>>(items.size)

    fun cellKey(row: Int, col: Int): Long = row.toLong() * 64L + col.toLong()

    fun fits(row: Int, col: Int, colSpan: Int, rowSpan: Int): Boolean {
        if (col + colSpan > columns) return false
        if (
            forbidQqsBoundaryCross &&
                rowSpan > 1 &&
                row < QSTileStyle.MORPH_QQS_ROWS &&
                row + rowSpan > QSTileStyle.MORPH_QQS_ROWS
        ) {
            return false
        }
        for (dr in 0 until rowSpan) {
            for (dc in 0 until colSpan) {
                if (occupied.contains(cellKey(row + dr, col + dc))) return false
            }
        }
        return true
    }

    for (item in items) {
        val (colSpan, rowSpan) =
            when {
                isVerticalSlider(item) -> 1 to 2
                isWideTile(item) -> 2.coerceAtMost(columns) to 1
                else -> 1 to 1
            }
        var placedRow = 0
        var placedCol = 0
        var found = false
        var row = 0
        while (!found) {
            for (col in 0 until columns) {
                if (fits(row, col, colSpan, rowSpan)) {
                    placedRow = row
                    placedCol = col
                    found = true
                    break
                }
            }
            if (!found) row++
        }
        for (dr in 0 until rowSpan) {
            for (dc in 0 until colSpan) {
                occupied.add(cellKey(placedRow + dr, placedCol + dc))
            }
        }
        placements.add(MorphGridPlacement(item, placedRow, placedCol, colSpan, rowSpan))
    }
    return placements
}

/**
 * Returns the prefix of [items] whose placed cells fit completely within [maxRows] rows of the 2D
 * morph grid.
 */
fun <T> takeMorphRows(
    items: List<T>,
    maxRows: Int,
    columns: Int = QSTileStyle.MORPH_QS_COLUMNS,
    isVerticalSlider: (T) -> Boolean,
    isWideTile: (T) -> Boolean = { false },
    forbidQqsBoundaryCross: Boolean = true,
): List<T> {
    if (items.isEmpty() || maxRows <= 0) return emptyList()
    val placements =
        layoutMorphGrid(items, columns, isVerticalSlider, isWideTile, forbidQqsBoundaryCross)
    return placements.filter { it.row + it.rowSpan <= maxRows }.map { it.item }
}

/**
 * Splits [items] into pages where each page fits within [maxRows] rows of the 2D morph grid
 * without splitting any 1x2 tile across a page boundary.
 */
fun <T> splitMorphIntoPages(
    items: List<T>,
    maxRows: Int,
    columns: Int = QSTileStyle.MORPH_QS_COLUMNS,
    isVerticalSlider: (T) -> Boolean,
    isWideTile: (T) -> Boolean = { false },
): List<List<T>> {
    if (items.isEmpty()) return emptyList()
    val safeRows = maxRows.coerceAtLeast(2)
    val pages = mutableListOf<List<T>>()
    var remaining = items
    var pageIndex = 0
    while (remaining.isNotEmpty()) {
        val pageItems =
            takeMorphRows(
                items = remaining,
                maxRows = safeRows,
                columns = columns,
                isVerticalSlider = isVerticalSlider,
                isWideTile = isWideTile,
                forbidQqsBoundaryCross = pageIndex == 0,
            )
        if (pageItems.isEmpty()) {
            pages.add(listOf(remaining.first()))
            remaining = remaining.drop(1)
        } else {
            pages.add(pageItems)
            remaining = remaining.drop(pageItems.size)
        }
        pageIndex++
    }
    return pages
}

/** Renders the top two rows of the morph grid for Quick QS. */
@Composable
fun ContentScope.MorphQuickSettingsHeaderGrid(
    tiles: List<TileViewModel>,
    largeTiles: Set<TileSpec>,
    tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
    modifier: Modifier = Modifier,
    squishiness: () -> Float = { 1f },
    detailsViewModel: DetailsViewModel? = null,
    isVisible: () -> Boolean = { true },
    requestToggleTextFeedback: (TileSpec) -> Unit = {},
    brightnessSlider: (@Composable ContentScope.(Modifier) -> Unit)? =
        LocalMorphBrightnessSlider.current,
) {
    val qqsTiles =
        remember(tiles, largeTiles) {
            takeMorphRows(
                items = tiles,
                maxRows = QSTileStyle.MORPH_QQS_ROWS,
                columns = QSTileStyle.MORPH_QS_COLUMNS,
                isVerticalSlider = { it.spec.isMorphBrightnessTile() },
                isWideTile = { !it.spec.isMorphBrightnessTile() && it.spec in largeTiles },
            )
        }
    MorphTileGridContent(
        tiles = qqsTiles,
        largeTiles = largeTiles,
        tileHapticsViewModelFactory = tileHapticsViewModelFactory,
        modifier = modifier,
        squishiness = squishiness,
        detailsViewModel = detailsViewModel,
        isVisible = isVisible,
        requestToggleTextFeedback = requestToggleTextFeedback,
        brightnessSlider = brightnessSlider,
    )
}

/** Renders an expanded Quick Settings page in [QSTileStyle.MORPH]. */
@Composable
fun ContentScope.MorphExpandedTileGrid(
    tiles: List<TileViewModel>,
    largeTiles: Set<TileSpec>,
    tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
    modifier: Modifier = Modifier,
    squishiness: () -> Float = { 1f },
    detailsViewModel: DetailsViewModel? = null,
    isVisible: () -> Boolean = { true },
    requestToggleTextFeedback: (TileSpec) -> Unit = {},
    brightnessSlider: (@Composable ContentScope.(Modifier) -> Unit)? =
        LocalMorphBrightnessSlider.current,
) {
    MorphTileGridContent(
        tiles = tiles,
        largeTiles = largeTiles,
        tileHapticsViewModelFactory = tileHapticsViewModelFactory,
        modifier = modifier,
        squishiness = squishiness,
        detailsViewModel = detailsViewModel,
        isVisible = isVisible,
        requestToggleTextFeedback = requestToggleTextFeedback,
        brightnessSlider = brightnessSlider,
    )
}

@Composable
private fun ContentScope.MorphTileGridContent(
    tiles: List<TileViewModel>,
    largeTiles: Set<TileSpec>,
    tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
    modifier: Modifier = Modifier,
    squishiness: () -> Float = { 1f },
    detailsViewModel: DetailsViewModel? = null,
    isVisible: () -> Boolean = { true },
    requestToggleTextFeedback: (TileSpec) -> Unit = {},
    brightnessSlider: (@Composable ContentScope.(Modifier) -> Unit)? =
        LocalMorphBrightnessSlider.current,
) {
    val columns = QSTileStyle.MORPH_QS_COLUMNS
    val isFirstPage = LocalMorphPageIndex.current == 0
    val placements =
        remember(tiles, largeTiles, isFirstPage) {
            layoutMorphGrid(
                items = tiles,
                columns = columns,
                isVerticalSlider = { it.spec.isMorphBrightnessTile() },
                isWideTile = { !it.spec.isMorphBrightnessTile() && it.spec in largeTiles },
                forbidQqsBoundaryCross = isFirstPage,
            )
        }
    val totalRows = placements.maxOfOrNull { it.row + it.rowSpan } ?: 0

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MorphTileSpacing),
    ) {
        var row = 0
        while (row < totalRows) {
            val spanningInThisRow = placements.filter { it.row == row && it.rowSpan == 2 }
            if (spanningInThisRow.isEmpty()) {
                val rowPlacements =
                    placements
                        .filter { it.row == row && it.rowSpan == 1 }
                        .sortedBy { it.column }
                MorphTileRow(
                    placements = rowPlacements,
                    slotsPerRow = columns,
                    rowRank = row,
                    squishiness = squishiness,
                    tileHapticsViewModelFactory = tileHapticsViewModelFactory,
                    detailsViewModel = detailsViewModel,
                    isVisible = isVisible,
                    requestToggleTextFeedback = requestToggleTextFeedback,
                )
                row += 1
            } else {
                MorphTwoRowBand(
                    startRow = row,
                    columns = columns,
                    placements = placements,
                    squishiness = squishiness,
                    tileHapticsViewModelFactory = tileHapticsViewModelFactory,
                    detailsViewModel = detailsViewModel,
                    isVisible = isVisible,
                    requestToggleTextFeedback = requestToggleTextFeedback,
                    brightnessSlider = brightnessSlider,
                )
                row += 2
            }
        }
    }
}

@Composable
private fun ContentScope.MorphTwoRowBand(
    startRow: Int,
    columns: Int,
    placements: List<MorphGridPlacement<TileViewModel>>,
    squishiness: () -> Float,
    tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
    detailsViewModel: DetailsViewModel?,
    isVisible: () -> Boolean,
    requestToggleTextFeedback: (TileSpec) -> Unit,
    brightnessSlider: (@Composable ContentScope.(Modifier) -> Unit)?,
) {
    val spanningByCol =
        placements
            .filter { it.row == startRow && it.rowSpan == 2 }
            .associateBy { it.column }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MorphTileSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        var col = 0
        while (col < columns) {
            val sliderPlacement = spanningByCol[col]
            if (sliderPlacement != null) {
                val sliderTile = sliderPlacement.item
                val sliderHeightModifier =
                    Modifier.dynamicHeight {
                        val s = squishiness().coerceIn(0f, 1f)
                        (MorphTileRowHeight.toPx() * 2f * s + MorphTileSpacing.toPx()).roundToInt()
                    }
                Element(
                    key = sliderTile.spec.toElementKey(),
                    modifier =
                        Modifier.weight(1f)
                            .then(sliderHeightModifier)
                            .dualShadePart(
                                rank = 2f + startRow + col * 0.08f,
                                key = sliderTile.spec,
                            ),
                ) {
                    if (brightnessSlider != null) {
                        brightnessSlider(Modifier.fillMaxSize())
                    } else {
                        val interactionSource = remember(sliderTile.spec) {
                            MutableInteractionSource()
                        }
                        val isPressed by interactionSource.collectIsPressedAsState()
                        LocalConfiguration.current
                        val resources = LocalResources.current
                        val uiState by
                            produceState(
                                sliderTile.currentState.toUiState(resources),
                                sliderTile,
                                resources,
                            ) {
                                sliderTile.state.collect { value = it.toUiState(resources) }
                            }
                        MorphTile(
                            tile = sliderTile,
                            uiState = uiState,
                            isWide = false,
                            interactionSource = interactionSource,
                            isPressed = isPressed,
                            squishiness = { 1f },
                            tileHapticsViewModelFactory = tileHapticsViewModelFactory,
                            detailsViewModel = detailsViewModel,
                            isVisible = isVisible,
                            requestToggleTextFeedback = requestToggleTextFeedback,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                col += 1
            } else {
                val segmentStart = col
                while (col < columns && !spanningByCol.containsKey(col)) {
                    col += 1
                }
                val segmentCols = col - segmentStart
                val topPlacements =
                    placements
                        .filter {
                            it.row == startRow &&
                                it.rowSpan == 1 &&
                                it.column >= segmentStart &&
                                it.column < col
                        }
                        .sortedBy { it.column }
                val bottomPlacements =
                    placements
                        .filter {
                            it.row == startRow + 1 &&
                                it.rowSpan == 1 &&
                                it.column >= segmentStart &&
                                it.column < col
                        }
                        .sortedBy { it.column }
                Column(
                    modifier = Modifier.weight(segmentCols.toFloat()),
                    verticalArrangement = Arrangement.spacedBy(MorphTileSpacing),
                ) {
                    MorphTileRow(
                        placements = topPlacements,
                        slotsPerRow = segmentCols,
                        rowRank = startRow,
                        squishiness = squishiness,
                        tileHapticsViewModelFactory = tileHapticsViewModelFactory,
                        detailsViewModel = detailsViewModel,
                        isVisible = isVisible,
                        requestToggleTextFeedback = requestToggleTextFeedback,
                    )
                    MorphTileRow(
                        placements = bottomPlacements,
                        slotsPerRow = segmentCols,
                        rowRank = startRow + 1,
                        squishiness = squishiness,
                        tileHapticsViewModelFactory = tileHapticsViewModelFactory,
                        detailsViewModel = detailsViewModel,
                        isVisible = isVisible,
                        requestToggleTextFeedback = requestToggleTextFeedback,
                    )
                }
            }
        }
    }
}

@Composable
private fun ContentScope.MorphTileRow(
    placements: List<MorphGridPlacement<TileViewModel>>,
    slotsPerRow: Int,
    rowRank: Int,
    squishiness: () -> Float,
    tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
    detailsViewModel: DetailsViewModel?,
    isVisible: () -> Boolean,
    requestToggleTextFeedback: (TileSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MorphTileSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        placements.forEachIndexed { index, placement ->
            val tile = placement.item
            val isWide = placement.colSpan >= 2
            LocalConfiguration.current
            val resources = LocalResources.current
            val uiState by
                produceState(tile.currentState.toUiState(resources), tile, resources) {
                    tile.state.collect { value = it.toUiState(resources) }
                }
            val interactionSource = remember(tile.spec) { MutableInteractionSource() }
            val isPressed by interactionSource.collectIsPressedAsState()

            val baseWeight =
                if (isWide) {
                    if (uiState.visualState == STATE_ACTIVE) MorphWideActiveWeight
                    else MorphWideInactiveWeight
                } else {
                    if (uiState.visualState == STATE_ACTIVE) MorphActiveWeight
                    else MorphInactiveWeight
                }
            val pressDelta =
                if (isPressed) {
                    if (isWide) MorphWidePressedWeightDelta else MorphPressedWeightDelta
                } else {
                    0f
                }
            val animatedWeight by
                animateFloatAsState(
                    targetValue = baseWeight + pressDelta,
                    animationSpec = MorphWeightSpring,
                    label = "MorphTileWeight_${tile.spec.spec}",
                )

            Element(
                key = tile.spec.toElementKey(),
                modifier =
                    Modifier.weight(animatedWeight)
                        .dualShadePart(
                            rank = 2f + rowRank + index * 0.08f,
                            key = tile.spec,
                        ),
            ) {
                MorphTile(
                    tile = tile,
                    uiState = uiState,
                    isWide = isWide,
                    interactionSource = interactionSource,
                    isPressed = isPressed,
                    squishiness = squishiness,
                    tileHapticsViewModelFactory = tileHapticsViewModelFactory,
                    detailsViewModel = detailsViewModel,
                    isVisible = isVisible,
                    requestToggleTextFeedback = requestToggleTextFeedback,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Keep partial trailing rows proportioned instead of stretching a single tile full-width.
        val usedSlots = placements.sumOf { it.colSpan }
        val emptySlots = (slotsPerRow - usedSlots).coerceAtLeast(0)
        repeat(emptySlots) { Spacer(modifier = Modifier.weight(1f)) }
    }
}

@Composable
private fun MorphTile(
    tile: TileViewModel,
    uiState: TileUiState,
    isWide: Boolean,
    interactionSource: MutableInteractionSource,
    isPressed: Boolean,
    squishiness: () -> Float,
    tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
    detailsViewModel: DetailsViewModel?,
    isVisible: () -> Boolean,
    requestToggleTextFeedback: (TileSpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon by
        produceState(tile.currentState.toIconProvider(), tile) {
            tile.state.collect { value = it.toIconProvider() }
        }
    val hapticsViewModel: TileHapticsViewModel =
        rememberViewModel(traceName = "MorphTileHapticsViewModel") {
            tileHapticsViewModelFactory.create(tile)
        }

    val isActive = uiState.visualState == STATE_ACTIVE
    val targetCornerRadius =
        when {
            isPressed -> MorphPressedCornerRadius
            isActive -> MorphActiveCornerRadius
            else -> MorphInactiveCornerRadius
        }
    val animatedCornerRadius by
        animateDpAsState(
            targetValue = targetCornerRadius,
            animationSpec = MorphShapeSpring,
            label = "MorphTileCorner_${tile.spec.spec}",
        )
    val tileShape = RoundedCornerShape(animatedCornerRadius)

    val (targetBg, targetContentColor) =
        when (uiState.visualState) {
            STATE_ACTIVE ->
                MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
            STATE_INACTIVE ->
                LocalAndroidColorScheme.current.surfaceEffect2 to
                    MaterialTheme.colorScheme.onSurface
            else ->
                MaterialTheme.colorScheme.surface.copy(alpha = 0.18f) to
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        }

    val animatedBgColor by
        animateColorAsState(
            targetValue = targetBg,
            animationSpec = spring(),
            label = "MorphTileBg_${tile.spec.spec}",
        )
    val animatedContentColor by
        animateColorAsState(
            targetValue = targetContentColor,
            animationSpec = spring(),
            label = "MorphTileContentTint_${tile.spec.spec}",
        )

    val isClickable = uiState.handlesMainClick
    val isDualTarget = uiState.handlesToggleClick
    val hasLongClickEffect = uiState.hasLongClickEffect
    val useLongClickToSettings = !(isDualTarget && isClickable)
    val handlesLongClick = !useLongClickToSettings || uiState.handlesSettingsClick

    val expandable =
        if (dynamicTargetResolutionEnabled()) {
            tile.expandable
        } else {
            remember { Expandable(mutableSetOf()) }
        }

    fun handleClick(contentExpandable: Expandable) {
        if (!isClickable) return
        if (isDualTarget) {
            tile.toggleClick()
        } else {
            val hasDetails =
                QsDetailedView.isEnabled && detailsViewModel?.onTileClicked(tile.spec) == true
            if (hasDetails) return
            tile.mainClick(contentExpandable)
        }
        hapticsViewModel.setTileInteractionState(
            TileHapticsViewModel.TileInteractionState.CLICKED
        )
        if (uiState.isToggleable) {
            requestToggleTextFeedback(tile.spec)
        }
    }

    fun handleLongClick(contentExpandable: Expandable) {
        if (hasLongClickEffect) {
            hapticsViewModel.setTileInteractionState(
                TileHapticsViewModel.TileInteractionState.LONG_CLICKED
            )
        }
        if (useLongClickToSettings) {
            tile.settingsClick(contentExpandable)
        } else {
            val hasDetails =
                QsDetailedView.isEnabled && detailsViewModel?.onTileClicked(tile.spec) == true
            if (!hasDetails) {
                tile.mainClick(contentExpandable)
            }
        }
    }

    val longClickLabel =
        if (useLongClickToSettings) longPressLabelSettings() else longPressLabelMoreDetails()

    Tooltip(
        text = uiState.label,
        modifier = modifier,
        enabled = Flags.enableQsTileTooltips(),
    ) { tooltipModifier ->
        Expandable(
            expandable = expandable,
            controller =
                rememberExpandableController(
                    color = { animatedBgColor },
                    shape = tileShape,
                ),
            modifier =
                tooltipModifier
                    .dualShadeControlGesture()
                    .borderOnFocus(color = MaterialTheme.colorScheme.secondary, tileShape.topEnd)
                    .sysuiResTag("tile_expandable")
                    .clip(tileShape)
                    .verticalSquish(squishiness),
            useModifierBasedImplementation = true,
        ) { contentExpandable ->
            val stateAwareExpandable =
                hapticsViewModel
                    .takeIf { hasLongClickEffect }
                    ?.createStateAwareExpandable(contentExpandable) ?: contentExpandable
            val iconProvider: Context.() -> Icon = { getMorphTileIcon(icon) }
            Box(
                modifier =
                    Modifier.fillMaxWidth()
                        .height(MorphTileRowHeight)
                        .combinedClickable(
                            onClick = { handleClick(stateAwareExpandable) },
                            onLongClick =
                                if (handlesLongClick) {
                                    { handleLongClick(stateAwareExpandable) }
                                } else {
                                    null
                                },
                            onClickLabel = uiState.accessibilityUiState.clickLabel,
                            onLongClickLabel = longClickLabel.takeIf { handlesLongClick },
                            hapticFeedbackEnabled = false,
                            interactionSource = interactionSource,
                            indication = null,
                        )
                        .semantics {
                            val a11y = uiState.accessibilityUiState
                            contentDescription = a11y.contentDescription
                            stateDescription = a11y.stateDescription
                            a11y.toggleableState?.let { toggleableState = it }
                            role = if (uiState.isToggleable) Role.Switch else Role.Button
                        },
                contentAlignment = Alignment.Center,
            ) {
                if (isWide) {
                    MorphWideTileContent(
                        iconProvider = iconProvider,
                        label = uiState.label,
                        secondaryLabel = uiState.secondaryLabel,
                        isActive = isActive,
                        contentColor = animatedContentColor,
                    )
                } else {
                    SmallTileContent(
                        iconProvider = iconProvider,
                        color = animatedContentColor,
                        size = { MorphTileIconSize },
                    )
                }
            }
        }
    }
}

/**
 * Dynamic content for a 2x1 morph tile:
 * - Inactive: centered icon only, keeping the tile calm and minimal.
 * - Active: icon glides smoothly to the left while the primary and secondary labels fade and slide
 *   in on the right.
 */
@Composable
private fun MorphWideTileContent(
    iconProvider: Context.() -> Icon,
    label: String,
    secondaryLabel: String?,
    isActive: Boolean,
    contentColor: Color,
) {
    val reveal by
        animateFloatAsState(
            targetValue = if (isActive) 1f else 0f,
            animationSpec = MorphContentRevealSpring,
            label = "MorphWideContentReveal",
        )
    val labelAlpha = ((reveal - 0.15f) / 0.85f).coerceIn(0f, 1f)

    Layout(
        modifier = Modifier.fillMaxSize(),
        content = {
            SmallTileContent(
                iconProvider = iconProvider,
                color = contentColor,
                size = { MorphTileIconSize },
            )
            Column(
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.graphicsLayer { alpha = labelAlpha },
            ) {
                BasicText(
                    text = label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style =
                        MaterialTheme.typography.titleSmall.copy(
                            color = contentColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                )
                if (!TextUtils.isEmpty(secondaryLabel)) {
                    BasicText(
                        text = secondaryLabel ?: "",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                color = contentColor.copy(alpha = 0.8f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Normal,
                            ),
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val startPad = MorphWideStartPadding.roundToPx()
        val endPad = MorphWideEndPadding.roundToPx()
        val iconGap = MorphWideIconLabelGap.roundToPx()
        val slidePx = MorphWideLabelSlideOffset.roundToPx()

        val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val iconPlaceable = measurables[0].measure(looseConstraints)
        val maxLabelWidth =
            (constraints.maxWidth - startPad - iconPlaceable.width - iconGap - endPad)
                .coerceAtLeast(0)
        val labelPlaceable =
            measurables[1].measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = maxLabelWidth,
                    minHeight = 0,
                    maxHeight = constraints.maxHeight,
                )
            )

        layout(constraints.maxWidth, constraints.maxHeight) {
            val centeredIconX = (constraints.maxWidth - iconPlaceable.width) / 2f
            val activeIconX = startPad.toFloat()
            val iconX = (centeredIconX + (activeIconX - centeredIconX) * reveal).roundToInt()
            val iconY = (constraints.maxHeight - iconPlaceable.height) / 2
            iconPlaceable.placeRelative(iconX, iconY)

            if (labelAlpha > 0.01f && maxLabelWidth > 0) {
                val targetLabelX = startPad + iconPlaceable.width + iconGap
                val labelX = targetLabelX + ((1f - reveal) * slidePx).roundToInt()
                val labelY = (constraints.maxHeight - labelPlaceable.height) / 2
                labelPlaceable.placeRelative(labelX, labelY)
            }
        }
    }
}

private fun Context.getMorphTileIcon(icon: IconProvider): Icon {
    return icon.icon?.let {
        if (it is QSTileImpl.ResourceIcon) {
            Icon.Resource(it.resId, null)
        } else {
            Icon.Loaded(it.getDrawable(this), null)
        }
    } ?: Icon.Resource(R.drawable.ic_error_outline, null)
}
