/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.systemui.qsstyle

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.android.compose.theme.LocalAndroidColorScheme
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.qs.panels.ui.compose.EditTileListState
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.InactiveTileCornerRadius
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.LargeTileIconSize
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.TileArrangementPadding
import com.android.systemui.qs.panels.ui.compose.infinitegrid.CommonTileDefaults.TileHeight
import com.android.systemui.qs.panels.ui.compose.infinitegrid.EditAction
import com.android.systemui.qs.panels.ui.compose.infinitegrid.EditTile
import com.android.systemui.qs.panels.ui.compose.infinitegrid.SmallTileContent
import com.android.systemui.qs.panels.ui.compose.selection.InteractiveTileContainer
import com.android.systemui.qs.panels.ui.compose.selection.MutableSelectionState
import com.android.systemui.qs.panels.ui.compose.selection.QSDragAnchorsData
import com.android.systemui.qs.panels.ui.compose.selection.ResizingState
import com.android.systemui.qs.panels.ui.compose.selection.TileState
import com.android.systemui.qs.panels.ui.compose.selection.rememberResizingState
import com.android.systemui.qs.panels.ui.model.TileGridCell
import com.android.systemui.qs.panels.ui.viewmodel.EditTileViewModel
import com.android.systemui.qs.pipeline.shared.TileSpec
import com.android.systemui.res.R
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

private val MorphEditGridPadding = 12.dp
private val MorphEditGridCornerRadius = 42.dp
private val MorphEditSelectedBorderWidth = 2.dp
private val MorphEditBrightnessOuterCorner = 22.dp
private val MorphEditBrightnessInnerCorner = 4.dp
private val MorphEditQqsDividerExtraGap = 14.dp
private val MorphEditQqsDividerStrokeWidth = 1.dp

private val MorphTilePlacementSpec =
    spring(
        stiffness = Spring.StiffnessMediumLow,
        dampingRatio = Spring.DampingRatioLowBouncy,
        visibilityThreshold = IntOffset.VisibilityThreshold,
    )

private val MorphDragSettleSpec =
    spring(
        stiffness = Spring.StiffnessMediumLow,
        dampingRatio = Spring.DampingRatioLowBouncy,
        visibilityThreshold = Offset.VisibilityThreshold,
    )

/**
 * AOSP-styled 2D edit grid for [QSTileStyle.MORPH].
 *
 * Reuses stock AOSP [InteractiveTileContainer], [ResizingState], and [EditTile] for the selection
 * border, right-edge pill resize handle, typography, and live 1x1 <-> 2x1 resizing with immediate
 * neighbor reflow, while laying out 1x1, 2x1, and the 1x2 vertical brightness slider tile
 * (`brightness`) in a compact 4-column 2D grid matching the live morph panel.
 */
@Composable
fun MorphEditCurrentTilesGrid(
    currentTiles: List<EditTileViewModel>,
    listState: EditTileListState,
    selectionState: MutableSelectionState,
    onEditAction: (EditAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listStateTiles = listState.tiles.filterIsInstance<TileGridCell>().map { it.tile }
    val externalTiles = if (currentTiles.isNotEmpty()) currentTiles else listStateTiles
    val externalSpecs = remember(externalTiles) { externalTiles.map { it.tileSpec } }
    val externalLargeTiles = listState.largeTilesSpecs.toSet()

    var workingTiles by remember { mutableStateOf(externalTiles) }
    var workingLargeTiles by remember { mutableStateOf(externalLargeTiles) }
    var draggingSpec by remember { mutableStateOf<TileSpec?>(null) }
    var resizingSpec by remember { mutableStateOf<TileSpec?>(null) }
    var gridWidthPx by remember { mutableIntStateOf(0) }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(externalSpecs, draggingSpec) {
        if (draggingSpec == null) {
            workingTiles = externalTiles
        }
    }
    LaunchedEffect(externalLargeTiles, resizingSpec) {
        if (resizingSpec == null) {
            workingLargeTiles = externalLargeTiles
        }
    }

    val columns = QSTileStyle.MORPH_QS_COLUMNS
    val tileHeight = TileHeight
    val tileSpacing = TileArrangementPadding
    val density = LocalDensity.current
    val spacingPx = with(density) { tileSpacing.roundToPx() }
    val cellHeightPx = with(density) { tileHeight.roundToPx() }
    val qqsRows = QSTileStyle.MORPH_QQS_ROWS
    val qqsDividerExtraPx = with(density) { MorphEditQqsDividerExtraGap.roundToPx() }
    val qqsDividerStrokePx = with(density) { MorphEditQqsDividerStrokeWidth.toPx() }
    val qqsDividerDashEffect =
        remember(density) {
            with(density) { PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())) }
        }

    val placements =
        remember(workingTiles, workingLargeTiles) {
            layoutMorphGrid(
                items = workingTiles,
                columns = columns,
                isVerticalSlider = { it.tileSpec.isMorphBrightnessTile() },
                isWideTile = {
                    !it.tileSpec.isMorphBrightnessTile() && it.tileSpec in workingLargeTiles
                },
            )
        }
    val currentPlacements by rememberUpdatedState(placements)
    val currentWorkingTiles by rememberUpdatedState(workingTiles)
    val currentExternalTiles by rememberUpdatedState(externalTiles)
    val currentWorkingLargeTiles by rememberUpdatedState(workingLargeTiles)
    val currentExternalLargeTiles by rememberUpdatedState(externalLargeTiles)

    val primaryColor = MaterialTheme.colorScheme.primary
    val tileSurfaceColor = LocalAndroidColorScheme.current.surfaceEffect1
    val selectedSpec = selectionState.selection
    val toggleSizeLabel = stringResource(R.string.accessibility_qs_edit_toggle_tile_size_action)

    val totalRows = placements.maxOfOrNull { it.row + it.rowSpan } ?: 1
    val dividerExtra = if (totalRows > qqsRows) qqsDividerExtraPx else 0
    val targetTotalHeight =
        (totalRows * cellHeightPx +
                (totalRows - 1).coerceAtLeast(0) * spacingPx +
                dividerExtra)
            .coerceAtLeast(cellHeightPx)
    val animatedTotalHeight by
        animateIntAsState(
            targetValue = targetTotalHeight,
            animationSpec =
                spring(
                    stiffness = Spring.StiffnessMediumLow,
                    dampingRatio = Spring.DampingRatioNoBouncy,
                ),
            label = "MorphEditGridHeight",
        )

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .border(
                    width = 2.dp,
                    color = primaryColor,
                    shape = RoundedCornerShape(MorphEditGridCornerRadius),
                )
                .drawBehind {
                    drawRoundRect(
                        color = primaryColor,
                        cornerRadius = CornerRadius(MorphEditGridCornerRadius.toPx()),
                        alpha = 0.15f,
                    )
                }
                .padding(MorphEditGridPadding)
                .sysuiResTag("CurrentTilesGrid")
    ) {
        if (workingTiles.isEmpty()) {
            Spacer(modifier = Modifier.fillMaxWidth().height(tileHeight))
        } else {
            val showQqsDivider = totalRows > qqsRows
            val dividerColor = primaryColor.copy(alpha = 0.35f)
            val cellWidthPx =
                if (gridWidthPx > 0) {
                    ((gridWidthPx - spacingPx * (columns - 1)) / columns).coerceAtLeast(1)
                } else {
                    0
                }

            Layout(
                modifier =
                    Modifier.fillMaxWidth()
                        .onSizeChanged { gridWidthPx = it.width }
                        .drawBehind {
                            if (showQqsDivider) {
                                val dividerY =
                                    qqsRows * cellHeightPx +
                                        (qqsRows - 1) * spacingPx +
                                        (spacingPx + qqsDividerExtraPx) / 2f
                                drawLine(
                                    color = dividerColor,
                                    start = Offset(4.dp.toPx(), dividerY),
                                    end = Offset(size.width - 4.dp.toPx(), dividerY),
                                    strokeWidth = qqsDividerStrokePx,
                                    pathEffect = qqsDividerDashEffect,
                                )
                            }
                        },
                content = {
                    placements.forEach { placement ->
                        val tile = placement.item
                        key(tile.tileSpec) {
                            val isDragging = draggingSpec == tile.tileSpec
                            val isSelected = selectedSpec == tile.tileSpec
                            val isBrightness = tile.tileSpec.isMorphBrightnessTile()
                            val isWide = placement.colSpan >= 2
                            val resizingState =
                                rememberResizingState(tile.tileSpec, startsAsIcon = !isWide)
                            val tileState =
                                when {
                                    isSelected && !isBrightness -> TileState.Selected
                                    else -> TileState.None
                                }

                            val targetX = placement.column * (cellWidthPx + spacingPx)
                            val targetY =
                                placement.row * (cellHeightPx + spacingPx) +
                                    if (placement.row >= qqsRows) qqsDividerExtraPx else 0
                            val targetPos = IntOffset(targetX, targetY)

                            // Animate tile reordering with AOSP's spring placement spec.
                            val animatedPos =
                                remember { Animatable(targetPos, IntOffset.VectorConverter) }
                            var hasInitializedPos by remember { mutableStateOf(false) }
                            LaunchedEffect(targetPos, isDragging, resizingState.isDragActive, cellWidthPx) {
                                if (cellWidthPx <= 0) return@LaunchedEffect
                                if (!hasInitializedPos || isDragging || resizingState.isDragActive) {
                                    animatedPos.snapTo(targetPos)
                                    hasInitializedPos = true
                                } else if (animatedPos.targetValue != targetPos) {
                                    animatedPos.animateTo(targetPos, MorphTilePlacementSpec)
                                }
                            }

                            var rawDragOffset by remember { mutableStateOf(Offset.Zero) }
                            val settleOffset =
                                remember { Animatable(Offset.Zero, Offset.VectorConverter) }
                            val dragScale by
                                animateFloatAsState(
                                    targetValue = if (isDragging) 1.04f else 1f,
                                    animationSpec =
                                        spring(
                                            stiffness = Spring.StiffnessMedium,
                                            dampingRatio = Spring.DampingRatioLowBouncy,
                                        ),
                                    label = "MorphTileDragScale",
                                )
                            val dragAlpha by
                                animateFloatAsState(
                                    targetValue = if (isDragging) 0.92f else 1f,
                                    animationSpec =
                                        spring(
                                            stiffness = Spring.StiffnessMedium,
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                        ),
                                    label = "MorphTileDragAlpha",
                                )

                            // Match stock AOSP ResizingState wiring:
                            // 1) Update anchors only when not actively dragging, keyed by actual
                            //    cell width and settled icon state.
                            // 2) Apply temporaryResizeOperation immediately during drag so neighbor
                            //    tiles move out of the way right away.
                            // 3) Commit finalResizeOperation once settled.
                            if (!isBrightness) {
                                val tileWidthPx =
                                    placement.colSpan * cellWidthPx +
                                        (placement.colSpan - 1) * spacingPx
                                val anchorsData =
                                    remember(isWide, tileWidthPx) {
                                        if (tileWidthPx > 0) {
                                            QSDragAnchorsData(isIcon = !isWide, width = tileWidthPx)
                                        } else {
                                            null
                                        }
                                    }
                                LaunchedEffect(resizingState.isDragActive, tile.tileSpec) {
                                    if (resizingState.isDragActive) {
                                        resizingSpec = tile.tileSpec
                                    } else if (resizingSpec == tile.tileSpec) {
                                        resizingSpec = null
                                    }
                                }
                                LaunchedEffect(resizingState.isDragActive, anchorsData) {
                                    anchorsData?.let {
                                        if (!resizingState.isDragActive) {
                                            resizingState.updateAnchors(it, maxSpan = 2, spacingPx)
                                            scope.launch {
                                                resizingState.updateCurrentValue(it.isIcon)
                                            }
                                        }
                                    }
                                }
                                if (tileState == TileState.Selected) {
                                    LaunchedEffect(resizingState) {
                                        launch {
                                            snapshotFlow { resizingState.temporaryResizeOperation }
                                                .distinctUntilChanged()
                                                .drop(1)
                                                .collect { op ->
                                                    val nextLarge =
                                                        if (op.toIcon) {
                                                            currentWorkingLargeTiles - op.spec
                                                        } else {
                                                            currentWorkingLargeTiles + op.spec
                                                        }
                                                    if (nextLarge != currentWorkingLargeTiles) {
                                                        workingLargeTiles = nextLarge
                                                    }
                                                }
                                        }
                                        launch {
                                            snapshotFlow { resizingState.finalResizeOperation }
                                                .distinctUntilChanged()
                                                .drop(1)
                                                .collect { op ->
                                                    val wasIcon =
                                                        op.spec !in currentExternalLargeTiles
                                                    if (wasIcon != op.toIcon) {
                                                        haptics.performHapticFeedback(
                                                            HapticFeedbackType.TextHandleMove
                                                        )
                                                        onEditAction(
                                                            EditAction.ResizeTile(
                                                                op.spec,
                                                                op.toIcon,
                                                            )
                                                        )
                                                    }
                                                }
                                        }
                                    }
                                }
                            }

                            // Keep pointerInput before graphicsLayer so dragAmount stays in the
                            // un-translated coordinate space and does not oscillate while dragging.
                            Box(
                                modifier =
                                    Modifier.zIndex(
                                            when {
                                                isDragging -> 10f
                                                isSelected || !resizingState.isIdle -> 3f
                                                else -> 0f
                                            }
                                        )
                                        .pointerInput(tile.tileSpec) {
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = {
                                                    haptics.performHapticFeedback(
                                                        HapticFeedbackType.LongPress
                                                    )
                                                    draggingSpec = tile.tileSpec
                                                    rawDragOffset = Offset.Zero
                                                    scope.launch {
                                                        settleOffset.snapTo(Offset.Zero)
                                                    }
                                                    selectionState.select(tile.tileSpec)
                                                },
                                                onDragCancel = {
                                                    val releaseOffset = rawDragOffset
                                                    rawDragOffset = Offset.Zero
                                                    draggingSpec = null
                                                    workingTiles = currentExternalTiles
                                                    scope.launch {
                                                        settleOffset.snapTo(releaseOffset)
                                                        settleOffset.animateTo(
                                                            Offset.Zero,
                                                            MorphDragSettleSpec,
                                                        )
                                                    }
                                                },
                                                onDragEnd = {
                                                    val committed =
                                                        currentWorkingTiles.map { it.tileSpec }
                                                    val releaseOffset = rawDragOffset
                                                    rawDragOffset = Offset.Zero
                                                    draggingSpec = null
                                                    scope.launch {
                                                        settleOffset.snapTo(releaseOffset)
                                                        settleOffset.animateTo(
                                                            Offset.Zero,
                                                            MorphDragSettleSpec,
                                                        )
                                                    }
                                                    if (
                                                        committed !=
                                                            currentExternalTiles.map { it.tileSpec }
                                                    ) {
                                                        onEditAction(EditAction.SetTiles(committed))
                                                    }
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    rawDragOffset += dragAmount
                                                    val totalWidth = gridWidthPx
                                                    if (totalWidth <= 0)
                                                        return@detectDragGesturesAfterLongPress
                                                    val cellWidth =
                                                        ((totalWidth - spacingPx * (columns - 1)) /
                                                                columns.toFloat())
                                                            .coerceAtLeast(1f)
                                                    val selfPlacement =
                                                        currentPlacements.firstOrNull {
                                                            it.item.tileSpec == tile.tileSpec
                                                        } ?: return@detectDragGesturesAfterLongPress

                                                    fun centerOf(
                                                        p: MorphGridPlacement<EditTileViewModel>
                                                    ): Offset {
                                                        val w =
                                                            p.colSpan * cellWidth +
                                                                (p.colSpan - 1) * spacingPx
                                                        val h =
                                                            p.rowSpan * cellHeightPx +
                                                                (p.rowSpan - 1) * spacingPx
                                                        val extraY =
                                                            if (p.row >= qqsRows) qqsDividerExtraPx
                                                            else 0
                                                        return Offset(
                                                            x =
                                                                p.column *
                                                                    (cellWidth + spacingPx) +
                                                                    w / 2f,
                                                            y =
                                                                p.row *
                                                                    (cellHeightPx + spacingPx) +
                                                                    extraY +
                                                                    h / 2f,
                                                        )
                                                    }

                                                    val origin = centerOf(selfPlacement)
                                                    val pointer = origin + rawDragOffset

                                                    val targetPlacement =
                                                        currentPlacements.minByOrNull { candidate ->
                                                            val c = centerOf(candidate)
                                                            val dx = pointer.x - c.x
                                                            val dy = pointer.y - c.y
                                                            dx * dx + dy * dy
                                                        } ?: return@detectDragGesturesAfterLongPress

                                                    if (
                                                        targetPlacement.item.tileSpec !=
                                                            tile.tileSpec
                                                    ) {
                                                        val list =
                                                            currentWorkingTiles.toMutableList()
                                                        val fromIndex =
                                                            list.indexOfFirst {
                                                                it.tileSpec == tile.tileSpec
                                                            }
                                                        val toIndex =
                                                            list.indexOfFirst {
                                                                it.tileSpec ==
                                                                    targetPlacement.item.tileSpec
                                                            }
                                                        if (fromIndex >= 0 && toIndex >= 0) {
                                                            val moved = list.removeAt(fromIndex)
                                                            list.add(toIndex, moved)
                                                            workingTiles = list
                                                            haptics.performHapticFeedback(
                                                                HapticFeedbackType.TextHandleMove
                                                            )
                                                            val newPlacements =
                                                                layoutMorphGrid(
                                                                    items = list,
                                                                    columns = columns,
                                                                    isVerticalSlider = {
                                                                        it.tileSpec
                                                                            .isMorphBrightnessTile()
                                                                    },
                                                                    isWideTile = {
                                                                        !it.tileSpec
                                                                            .isMorphBrightnessTile() &&
                                                                            it.tileSpec in
                                                                                currentWorkingLargeTiles
                                                                    },
                                                                )
                                                            val updatedSelf =
                                                                newPlacements.firstOrNull {
                                                                    it.item.tileSpec ==
                                                                        tile.tileSpec
                                                                }
                                                            if (updatedSelf != null) {
                                                                rawDragOffset =
                                                                    pointer - centerOf(updatedSelf)
                                                            }
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                        .clickable { selectionState.select(tile.tileSpec) }
                                        .graphicsLayer {
                                            val delta = animatedPos.value - targetPos
                                            val dragOff =
                                                if (isDragging) rawDragOffset
                                                else settleOffset.value
                                            translationX = delta.x + dragOff.x
                                            translationY = delta.y + dragOff.y
                                            scaleX = dragScale
                                            scaleY = dragScale
                                            alpha = dragAlpha
                                        }
                            ) {
                                if (isBrightness) {
                                    AospStyleBrightnessEditCard(
                                        tile = tile,
                                        selected = isSelected,
                                    )
                                } else {
                                    InteractiveTileContainer(
                                        tileState = tileState,
                                        resizingState = resizingState,
                                        onClick = {
                                            if (tileState == TileState.Selected) {
                                                scope.launch { resizingState.toggleCurrentValue() }
                                            }
                                        },
                                        contentDescription =
                                            if (tileState == TileState.Selected) toggleSizeLabel
                                            else null,
                                        modifier = Modifier.fillMaxSize(),
                                    ) {
                                        Box(
                                            modifier =
                                                Modifier.fillMaxSize()
                                                    .clip(
                                                        RoundedCornerShape(InactiveTileCornerRadius)
                                                    )
                                                    .background(tileSurfaceColor)
                                        ) {
                                            EditTile(
                                                tile = tile,
                                                state = resizingState,
                                                progress = resizingState::progress,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
            ) { measurables, constraints ->
                val totalWidth = constraints.maxWidth
                val cellWidth =
                    ((totalWidth - spacingPx * (columns - 1)) / columns).coerceAtLeast(1)

                val placeables =
                    measurables.mapIndexed { index, measurable ->
                        val p = placements[index]
                        val itemWidth = p.colSpan * cellWidth + (p.colSpan - 1) * spacingPx
                        val itemHeight = p.rowSpan * cellHeightPx + (p.rowSpan - 1) * spacingPx
                        measurable.measure(Constraints.fixed(itemWidth, itemHeight))
                    }

                layout(totalWidth, animatedTotalHeight) {
                    placeables.forEachIndexed { index, placeable ->
                        val p = placements[index]
                        val x = p.column * (cellWidth + spacingPx)
                        val extraY = if (p.row >= qqsRows) qqsDividerExtraPx else 0
                        val y = p.row * (cellHeightPx + spacingPx) + extraY
                        placeable.placeRelative(x, y)
                    }
                }
            }
        }
    }
}

/**
 * AOSP-harmonized 1x2 vertical brightness slider tile preview in the edit grid: split M3
 * Expressive vertical track + pill handle + centered sun icon, with selection border matching the
 * track's exact contour.
 */
@Composable
private fun AospStyleBrightnessEditCard(
    tile: EditTileViewModel,
    selected: Boolean,
) {
    val trackColor = LocalAndroidColorScheme.current.surfaceEffect2
    val activeColor = MaterialTheme.colorScheme.primary
    val handleColor = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val borderColor = MaterialTheme.colorScheme.primary
    val borderAlpha by
        animateFloatAsState(
            targetValue = if (selected) 1f else 0f,
            label = "MorphBrightnessSelectionBorder",
        )
    val previewPath = remember { Path() }

    Box(
        modifier =
            Modifier.fillMaxSize().drawWithContent {
                drawContent()
                if (borderAlpha > 0f) {
                    val overhang = 3.dp.toPx().coerceAtMost(size.width * 0.1f)
                    val strokePx = MorphEditSelectedBorderWidth.toPx()
                    val trackW = (size.width - overhang * 2f).coerceAtLeast(0f)
                    val outerR = MorphEditBrightnessOuterCorner.toPx().coerceAtMost(trackW / 2f)
                    drawRoundRect(
                        brush = SolidColor(borderColor),
                        topLeft = Offset(overhang + strokePx / 2f, strokePx / 2f),
                        size = Size(trackW - strokePx, size.height - strokePx),
                        cornerRadius = CornerRadius(outerR),
                        style = Stroke(strokePx),
                        alpha = borderAlpha,
                    )
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val overhang = 3.dp.toPx().coerceAtMost(w * 0.1f)
            val left = overhang
            val right = w - overhang
            val trackW = (right - left).coerceAtLeast(0f)
            val handleH = 4.dp.toPx()
            val handleHalf = handleH / 2f
            val gap = 5.dp.toPx()
            val outerR = MorphEditBrightnessOuterCorner.toPx().coerceAtMost(trackW / 2f)
            val innerR = MorphEditBrightnessInnerCorner.toPx().coerceAtMost(trackW / 2f)
            val splitY = h * 0.36f

            val topBottom = (splitY - handleHalf - gap).coerceAtLeast(0f)
            if (topBottom > 1f && trackW > 0f) {
                previewPath.reset()
                previewPath.addRoundRect(
                    RoundRect(
                        left = left,
                        top = 0f,
                        right = right,
                        bottom = topBottom,
                        topLeftCornerRadius = CornerRadius(outerR),
                        topRightCornerRadius = CornerRadius(outerR),
                        bottomLeftCornerRadius = CornerRadius(innerR),
                        bottomRightCornerRadius = CornerRadius(innerR),
                    )
                )
                drawPath(previewPath, color = trackColor)
            }

            val bottomTop = (splitY + handleHalf + gap).coerceAtMost(h)
            if (h - bottomTop > 1f && trackW > 0f) {
                previewPath.reset()
                previewPath.addRoundRect(
                    RoundRect(
                        left = left,
                        top = bottomTop,
                        right = right,
                        bottom = h,
                        topLeftCornerRadius = CornerRadius(innerR),
                        topRightCornerRadius = CornerRadius(innerR),
                        bottomLeftCornerRadius = CornerRadius(outerR),
                        bottomRightCornerRadius = CornerRadius(outerR),
                    )
                )
                drawPath(previewPath, color = activeColor)
            }

            drawRoundRect(
                color = handleColor,
                topLeft = Offset(0f, splitY - handleHalf),
                size = Size(w, handleH),
                cornerRadius = CornerRadius(handleHalf, handleHalf),
            )
        }

        Box(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp),
            contentAlignment = Alignment.Center,
        ) {
            SmallTileContent(
                iconProvider = { tile.icon },
                color = onPrimary,
                size = { LargeTileIconSize },
            )
        }
    }
}
