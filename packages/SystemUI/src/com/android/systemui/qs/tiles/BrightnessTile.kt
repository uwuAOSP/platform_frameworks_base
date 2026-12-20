/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.qs.tiles

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import com.android.internal.logging.MetricsLogger
import com.android.internal.logging.nano.MetricsProto.MetricsEvent
import com.android.systemui.animation.Expandable
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.plugins.qs.QSTile
import com.android.systemui.plugins.statusbar.StatusBarStateController
import com.android.systemui.qs.QSHost
import com.android.systemui.qs.QsEventLogger
import com.android.systemui.qs.logging.QSLogger
import com.android.systemui.qs.tileimpl.QSTileImpl
import com.android.systemui.res.R
import javax.inject.Inject

/**
 * Built-in Quick Settings tile representing the brightness control.
 *
 * In [org.uwuaosp.systemui.qsstyle.QSTileStyle.MORPH], this tile is rendered as a 1x2 vertical
 * Material 3 Expressive brightness slider and can be freely added, removed, or repositioned from
 * the QS edit grid. In other styles it acts as a standard shortcut tile to Display settings.
 */
class BrightnessTile
@Inject
constructor(
    host: QSHost,
    uiEventLogger: QsEventLogger,
    @Background backgroundLooper: Looper,
    @Main mainHandler: Handler,
    falsingManager: FalsingManager,
    metricsLogger: MetricsLogger,
    statusBarStateController: StatusBarStateController,
    activityStarter: ActivityStarter,
    qsLogger: QSLogger,
) :
    QSTileImpl<QSTile.State>(
        host,
        uiEventLogger,
        backgroundLooper,
        mainHandler,
        falsingManager,
        metricsLogger,
        statusBarStateController,
        activityStarter,
        qsLogger,
    ) {

    override fun newTileState(): QSTile.State = QSTile.State()

    override fun getLongClickIntent(): Intent = DISPLAY_SETTINGS_INTENT

    override fun handleClick(expandable: Expandable?) {
        mActivityStarter.postStartActivityDismissingKeyguard(
            DISPLAY_SETTINGS_INTENT,
            0,
            expandable?.activityTransitionController(),
        )
    }

    override fun getTileLabel(): CharSequence =
        mContext.getString(R.string.accessibility_brightness)

    override fun handleUpdateState(state: QSTile.State, arg: Any?) {
        state.label = tileLabel
        state.icon = ResourceIcon.get(R.drawable.ic_brightness_medium)
        state.state = Tile.STATE_ACTIVE
        state.contentDescription = state.label
    }

    override fun getMetricsCategory(): Int = MetricsEvent.QS_PANEL

    companion object {
        const val TILE_SPEC = "brightness"
        private val DISPLAY_SETTINGS_INTENT = Intent(Settings.ACTION_DISPLAY_SETTINGS)
    }
}
