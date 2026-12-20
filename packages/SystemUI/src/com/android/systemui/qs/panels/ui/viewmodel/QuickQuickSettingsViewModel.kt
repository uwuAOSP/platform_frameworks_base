/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.qs.panels.ui.viewmodel

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import com.android.systemui.haptics.msdl.qs.TileHapticsViewModel
import com.android.systemui.lifecycle.HydratedActivatable
import com.android.systemui.media.controls.ui.controller.MediaHierarchyManager.Companion.LOCATION_QQS
import com.android.systemui.media.remedia.ui.compose.MediaUiBehavior
import com.android.systemui.media.remedia.ui.viewmodel.MediaCarouselVisibility
import com.android.systemui.qs.panels.domain.interactor.QuickQuickSettingsRowInteractor
import com.android.systemui.qs.panels.shared.model.SizedTileImpl
import com.android.systemui.qs.panels.shared.model.splitInRowsSequence
import com.android.systemui.qs.pipeline.domain.interactor.CurrentTilesInteractor
import com.android.systemui.qs.pipeline.shared.TileSpec
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.uwuaosp.systemui.qsstyle.QSStyleRepository
import org.uwuaosp.systemui.qsstyle.QSTileStyle
import org.uwuaosp.systemui.qsstyle.isMorphBrightnessTile
import org.uwuaosp.systemui.qsstyle.takeMorphRows

class QuickQuickSettingsViewModel
@AssistedInject
constructor(
    tilesInteractor: CurrentTilesInteractor,
    qsColumnsViewModelFactory: QSColumnsViewModel.Factory,
    quickQuickSettingsRowInteractor: QuickQuickSettingsRowInteractor,
    mediaInRowInLandscapeViewModelFactory: MediaInRowInLandscapeViewModel.Factory,
    val squishinessViewModel: TileSquishinessViewModel,
    iconTilesViewModel: IconTilesViewModel,
    private val qsStyleRepository: QSStyleRepository,
    val tileHapticsViewModelFactory: TileHapticsViewModel.Factory,
) : HydratedActivatable() {

    private val qsColumnsViewModel = qsColumnsViewModelFactory.create(LOCATION_QQS, mediaUiBehavior)
    private val mediaInRowViewModel =
        mediaInRowInLandscapeViewModelFactory.create(LOCATION_QQS, mediaUiBehavior)

    /** Active tile style. Observed as snapshot state so style changes recompose immediately. */
    private val qsStyle by qsStyleRepository.style.hydratedStateOf()

    /**
     * Raw style flow, observed directly by the tile composables. Unlike the hydrated state above it
     * is always in sync with the setting, so the panel never lays out tiles with a stale style.
     */
    val tileStyleFlow: StateFlow<QSTileStyle> = qsStyleRepository.style

    /**
     * Whether the circular style is active, taking the raw setting into account so the panel does
     * not depend on the hydrator having finished.
     */
    private val isCircular: Boolean
        get() = qsStyle.isCircular || qsStyleRepository.style.value.isCircular

    private val isMorph: Boolean
        get() = qsStyle.isMorph || qsStyleRepository.style.value.isMorph

    /** Whether the circular tile style is active. Read during composition to stay reactive. */
    val isCircularStyle: Boolean
        get() = isCircular

    /** Active tile style, provided to the tile composables through `LocalQSTileStyle`. */
    val tileStyle: QSTileStyle
        get() =
            when {
                isCircular -> QSTileStyle.CIRCULAR
                isMorph -> QSTileStyle.MORPH
                else -> qsStyle
            }

    val columns: Int
        get() =
            when {
                isCircular -> QSTileStyle.CIRCULAR_QQS_COLUMNS
                isMorph -> QSTileStyle.MORPH_QS_COLUMNS
                else -> qsColumnsViewModel.columns
            }

    private val largeTiles by iconTilesViewModel.largeTiles.hydratedStateOf()

    /** Set of tile specs configured as 2x1 wide tiles. */
    val largeTileSpecs: Set<TileSpec>
        get() = largeTiles

    private val rows: Int
        get() =
            when {
                isCircular -> QSTileStyle.CIRCULAR_QQS_ROWS
                isMorph -> QSTileStyle.MORPH_QQS_ROWS
                mediaInRowViewModel.shouldMediaShowInRow -> rowsWithoutMedia * 2
                else -> rowsWithoutMedia
            }

    private val rowsWithoutMedia by
        quickQuickSettingsRowInteractor.rows.hydratedStateOf(
            initialValue = quickQuickSettingsRowInteractor.defaultRows
        )

    private val largeTilesSpan: Int
        get() = if (isCircular || isMorph) 1 else qsColumnsViewModel.largeSpan

    private val currentTiles by tilesInteractor.currentTiles.hydratedStateOf()

    val tileViewModels by derivedStateOf {
        if (isMorph) {
            takeMorphRows(
                    items = currentTiles,
                    maxRows = QSTileStyle.MORPH_QQS_ROWS,
                    columns = QSTileStyle.MORPH_QS_COLUMNS,
                    isVerticalSlider = { it.spec.isMorphBrightnessTile() },
                    isWideTile = { !it.spec.isMorphBrightnessTile() && largeTiles.contains(it.spec) },
                )
                .map { SizedTileImpl(TileViewModel(it.tile, it.spec, it.expandable), 1) }
        } else {
            currentTiles
                .map {
                    // The circular style forces every tile to a single cell.
                    val span = if (isCircular) 1 else it.spec.width()
                    SizedTileImpl(TileViewModel(it.tile, it.spec, it.expandable), span)
                }
                .let { splitInRowsSequence(it, columns).take(rows).toList().flatten() }
        }
    }

    override suspend fun onActivated() {
        coroutineScope {
            launch { qsColumnsViewModel.activate() }
            launch { mediaInRowViewModel.activate() }
        }
    }

    @AssistedFactory
    interface Factory {
        fun create(): QuickQuickSettingsViewModel
    }

    private fun TileSpec.width(): Int = if (largeTiles.contains(this)) largeTilesSpan else 1

    companion object {
        /** Behavior of the media carousel in quick quick settings */
        @VisibleForTesting
        val mediaUiBehavior: MediaUiBehavior
            get() =
                MediaUiBehavior(
                    isCarouselDismissible = true,
                    carouselVisibility = MediaCarouselVisibility.WhenAnyCardIsActive,
                )
    }
}
