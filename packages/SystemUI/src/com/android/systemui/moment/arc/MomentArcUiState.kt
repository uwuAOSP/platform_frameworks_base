/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.moment.arc

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.uwuaosp.aconfig.momentarc.Flags

/** UI state and animations. All animation work uses the composition's frame clock and lifetime. */
internal class MomentArcUiState(
    val expressiveUi: Boolean = Flags.experimentalUi(),
) {
    val icons = ArrayList<Icon>()
    var backdropAlpha by mutableIntStateOf(0)
        private set
    var arcProgress by mutableFloatStateOf(0f)
        private set
    var blurProgress by mutableFloatStateOf(0f)
        private set
    var selectedIconIndex by mutableIntStateOf(-1)
        private set
    var currentGeometry by mutableStateOf<MomentArcGeometry?>(null)
        private set
    var startedFromAllApps by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
    var exiting by mutableStateOf(false)
        private set
    private var selectionVersion by mutableIntStateOf(0)
    private var selectedIndex = -1
    private var geometry: MomentArcGeometry? = null
    private var exitCallback: (() -> Unit)? = null
    private var introJob: Job? = null
    private var selectionJob: Job? = null
    private var panelJob: Job? = null
    private var launchJob: Job? = null
    private var launchCallback: (() -> Unit)? = null
    var panelGeometry by mutableStateOf<MomentArcPanelGeometry?>(null)
    var panelSource by mutableStateOf(RectF())
        private set
    var allAppsRequested by mutableStateOf(false)
        private set
    var panelProgress by mutableFloatStateOf(0f)
        private set
    var panelContentAlpha by mutableFloatStateOf(0f)
        private set
    var panelExitAlpha by mutableFloatStateOf(1f)
        private set
    var launchingApp by mutableStateOf(false)
        private set
    var launchProgress by mutableFloatStateOf(0f)
        private set
    var appsVersion by mutableIntStateOf(0)
        private set
    var apps by mutableStateOf<MomentArcApps?>(null)
    var appsLoading by mutableStateOf(false)
    var appsLoadFailed by mutableStateOf(false)
    var continuousGesture by mutableStateOf(false)
        private set
    var gestureX by mutableFloatStateOf(0f)
        private set
    var gestureY by mutableFloatStateOf(0f)
        private set
    var gestureSelection by mutableStateOf<MomentArcApp?>(null)
        private set
    private var gestureSelectionBounds: RectF? = null
    val panelVisible by derivedStateOf { allAppsRequested || panelProgress > 0.001f }
    val panelInteractive by derivedStateOf {
        val readyThreshold = if (expressiveUi) 0.96f else 1f
        allAppsRequested && panelProgress >= readyThreshold && !exiting && !launchingApp
    }

    fun invalidateApps() { appsVersion++ }

    fun startContinuousGesture(x: Float, y: Float) {
        continuousGesture = true
        setGestureSelection(null)
        moveContinuousGesture(x, y)
        val icon = icons.getOrNull(MomentArcGeometry.INNER_COUNT - 1)
        val half = (icon?.width ?: 0) / 2f
        panelSource = RectF(x - half, y - half, x + half, y + half)
    }

    fun moveContinuousGesture(x: Float, y: Float) {
        gestureX = x
        gestureY = y
    }

    fun setGestureSelection(app: MomentArcApp?, bounds: RectF? = null): Boolean {
        if (!continuousGesture) return false
        val changed = gestureSelection?.key != app?.key
        gestureSelection = app
        gestureSelectionBounds = bounds
        return changed && app != null
    }

    fun selectionAt(x: Float, y: Float): MomentArcApp? =
        gestureSelection?.takeIf { gestureSelectionBounds?.contains(x, y) == true }

    fun endContinuousGesture(): MomentArcApp? {
        val selection = gestureSelection
        continuousGesture = false
        gestureSelection = null
        gestureSelectionBounds = null
        return selection
    }

    fun openAllApps(fromHandle: Boolean = false) {
        if (exiting || allAppsRequested || panelGeometry == null) return
        introJob?.cancel()
        selectionJob?.cancel()
        if (fromHandle && panelProgress == 0f) {
            startedFromAllApps = true
            panelSource = RectF(checkNotNull(panelGeometry).handleVisualBounds)
            backdropAlpha = 128
        } else if (panelProgress == 0f && !continuousGesture) {
            val icon = icons.getOrNull(MomentArcGeometry.INNER_COUNT - 1) ?: return
            val cx = icon.left + icon.width / 2f + icon.translationX
            val cy = icon.top + icon.height / 2f + icon.translationY
            val halfW = icon.width * icon.scaleX / 2f
            val halfH = icon.height * icon.scaleY / 2f
            panelSource = RectF(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        }
        appsVersion++
        allAppsRequested = true
    }

    fun syncPanelSource(fromHandle: Boolean) {
        if (launchingApp || continuousGesture || panelGeometry == null) return
        if (fromHandle) {
            startedFromAllApps = true
            panelSource = RectF(checkNotNull(panelGeometry).handleVisualBounds)
        } else {
            val icon = icons.getOrNull(MomentArcGeometry.INNER_COUNT - 1) ?: return
            val cx = icon.left + icon.width / 2f
            val cy = icon.top + icon.height / 2f
            panelSource = RectF(cx - icon.width / 2f, cy - icon.height / 2f,
                cx + icon.width / 2f, cy + icon.height / 2f)
        }
    }

    fun returnToArc() {
        if (exiting || launchingApp) return
        // Restore the steady arc beneath the reverse morph, not its old unfinished intro pose.
        arcProgress = 1f
        blurProgress = 1f
        selectedIndex = -1
        selectedIconIndex = -1
        icons.forEach {
            it.translationX = 0f
            it.translationY = 0f
            it.nudgeX = 0f
            it.nudgeY = 0f
            it.scaleX = 1f
            it.scaleY = 1f
            it.selectionProgress = 0f
            it.alpha = 1f
        }
        allAppsRequested = false
        appsLoading = false
        endContinuousGesture()
    }

    fun animateAppLaunch(onEnd: () -> Unit): Boolean {
        if (!panelInteractive || panelGeometry?.animateLaunch != true) return false
        endContinuousGesture()
        launchCallback = onEnd
        launchingApp = true
        return true
    }

    fun updateGeometry(value: MomentArcGeometry) {
        geometry = value
        currentGeometry = value
        icons.forEachIndexed { index, icon ->
            icon.bounds = value.bounds(index)
            if (!ready && !exiting) {
                icon.translationX = value.centerX - (icon.left + icon.width / 2f)
                icon.translationY = value.centerY - (icon.top + icon.height / 2f)
            }
        }
    }

    fun select(index: Int) {
        selectedIndex = index
        selectedIconIndex = index
        selectionVersion++
    }

    fun exit(value: MomentArcGeometry, onEnd: () -> Unit) {
        if (exiting) return
        geometry = value
        currentGeometry = value
        exitCallback = onEnd
        appsLoading = false
        launchCallback = null
        endContinuousGesture()
        exiting = true
    }

    @Composable
    fun Animations() {
        LaunchedEffect(ready) {
            if (!ready || exiting || allAppsRequested) return@LaunchedEffect
            introJob = currentCoroutineContext()[Job]
            runIntro()
        }
        LaunchedEffect(selectionVersion) {
            if (selectionVersion == 0 || exiting || panelVisible) return@LaunchedEffect
            selectionJob = currentCoroutineContext()[Job]
            if (!expressiveUi) {
                val starts = icons.map { it.scaleX to it.scaleY }
                val targetScale = { index: Int -> if (index == selectedIndex) 1.1f else 1f }
                animate(0f, 1f, animationSpec = tween(100, easing = STANDARD_EASING)) { f, _ ->
                    icons.forEachIndexed { index, icon ->
                        if (icon.drawable != null) {
                            val t = targetScale(index)
                            icon.scaleX = lerp(starts[index].first, t, f)
                            icon.scaleY = lerp(starts[index].second, t, f)
                        }
                    }
                }
                return@LaunchedEffect
            }
            val starts = icons.map {
                SelectionPose(it.scaleX, it.scaleY, it.selectionProgress, it.nudgeX, it.nudgeY)
            }
            val selected = selectedIndex
            val geo = geometry
            val nudgeDist = (geo?.iconSizePx ?: 0f) * 0.14f
            val targets = icons.indices.map { index ->
                val isSelected = index == selected
                var tx = 0f
                var ty = 0f
                if (!isSelected && selected >= 0 && geo != null) {
                    val sameRing = (index < MomentArcGeometry.INNER_COUNT) ==
                        (selected < MomentArcGeometry.INNER_COUNT)
                    val delta = index - selected
                    if (sameRing && (delta == 1 || delta == -1)) {
                        val rad = Math.toRadians(geo.slotAngleDegrees(index).toDouble())
                        val dirX = if (geo.isLeft) sin(rad).toFloat() else -sin(rad).toFloat()
                        val dirY = cos(rad).toFloat()
                        tx = dirX * nudgeDist * delta
                        ty = dirY * nudgeDist * delta
                    }
                }
                SelectionPose(
                    scaleX = if (isSelected) 1.18f else 1f,
                    scaleY = if (isSelected) 1.18f else 1f,
                    selection = if (isSelected) 1f else 0f,
                    nudgeX = tx,
                    nudgeY = ty,
                )
            }
            animate(0f, 1f, animationSpec = SELECTION_SPRING) { f, _ ->
                icons.forEachIndexed { index, icon ->
                    if (icon.drawable != null) {
                        val s = starts[index]
                        val t = targets[index]
                        icon.scaleX = lerp(s.scaleX, t.scaleX, f)
                        icon.scaleY = lerp(s.scaleY, t.scaleY, f)
                        icon.selectionProgress = lerp(s.selection, t.selection, f).coerceIn(0f, 1f)
                        icon.nudgeX = lerp(s.nudgeX, t.nudgeX, f)
                        icon.nudgeY = lerp(s.nudgeY, t.nudgeY, f)
                    }
                }
            }
        }
        LaunchedEffect(allAppsRequested) {
            if (exiting || (!allAppsRequested && panelProgress == 0f)) return@LaunchedEffect
            panelJob = currentCoroutineContext()[Job]
            val start = panelProgress
            val startAlpha = panelContentAlpha
            if (!expressiveUi) {
                if (allAppsRequested) {
                    animate(start, 1f, animationSpec = tween(200, easing = PANEL_EASING)) { v, _ ->
                        panelProgress = v
                        panelContentAlpha = lerp(startAlpha, 1f, ((v - .3f) / .7f).coerceIn(0f, 1f))
                    }
                } else {
                    animate(start, 0f, animationSpec = tween(150, easing = PANEL_REVERSE_EASING)) { v, _ ->
                        panelProgress = v
                        panelContentAlpha = (startAlpha * ((v - .55f) / .45f).coerceIn(0f, 1f))
                    }
                }
                return@LaunchedEffect
            }
            val startBlur = blurProgress
            val target = if (allAppsRequested) 1f else 0f
            coroutineScope {
                launch {
                    animate(start, target, animationSpec = PANEL_SPRING) { v, _ ->
                        panelProgress = v.coerceAtLeast(0f)
                    }
                }
                launch {
                    animate(
                        startAlpha,
                        target,
                        animationSpec = tween(
                            durationMillis = if (allAppsRequested) 180 else 120,
                            easing = FastOutSlowInEasing,
                        ),
                    ) { v, _ ->
                        panelContentAlpha = v.coerceIn(0f, 1f)
                    }
                }
                if (allAppsRequested && startBlur < 1f) {
                    launch {
                        animate(
                            startBlur,
                            1f,
                            animationSpec = tween(220, easing = FastOutSlowInEasing),
                        ) { v, _ ->
                            blurProgress = v.coerceIn(0f, 1f)
                        }
                    }
                }
            }
        }
        LaunchedEffect(launchingApp) {
            if (!launchingApp || exiting) return@LaunchedEffect
            launchJob = currentCoroutineContext()[Job]
            panelJob?.cancel()
            val startBlur = blurProgress
            animate(0f, 1f, animationSpec = tween(260, easing = LinearEasing)) { f, _ ->
                panelContentAlpha = (1f - f / .35f).coerceIn(0f, 1f)
                launchProgress = PANEL_EASING.transform(((f - .15f) / .85f).coerceIn(0f, 1f))
                blurProgress = lerp(startBlur, 0f, f)
            }
            launchCallback?.invoke()
            launchCallback = null
        }
        LaunchedEffect(exiting) {
            if (!exiting) return@LaunchedEffect
            // Exit owns the pose: don't let a still-running intro/selection overwrite it.
            introJob?.cancel()
            selectionJob?.cancel()
            panelJob?.cancel()
            launchJob?.cancel()
            runExit()
            exitCallback?.invoke()
            exitCallback = null
        }
    }

    private suspend fun runIntro() = coroutineScope {
        val visible = icons.withIndex().filter { it.value.drawable != null }
        val starts = visible.map { it.value.translationX to it.value.translationY }
        if (!expressiveUi) {
            animate(0f, 1f, animationSpec = tween(200, easing = INTRO_EASING)) { f, _ ->
                backdropAlpha = (128 * f).toInt()
                visible.forEachIndexed { i, entry ->
                    val icon = entry.value
                    icon.translationX = lerp(starts[i].first, 0f, f)
                    icon.translationY = lerp(starts[i].second, 0f, f)
                    icon.scaleX = lerp(.8f, 1f, f)
                    icon.scaleY = lerp(.8f, 1f, f)
                    icon.alpha = f
                }
            }
            return@coroutineScope
        }
        // Fan shell blooms out from the corner with an expressive spatial spring.
        launch {
            animate(0f, 1f, animationSpec = INTRO_SPATIAL_SPRING) { f, _ ->
                arcProgress = f.coerceAtLeast(0f)
            }
        }
        // Blur radius and scrim ramp up smoothly without overshoot.
        launch {
            animate(0f, 1f, animationSpec = tween(260, easing = FastOutSlowInEasing)) { f, _ ->
                blurProgress = f.coerceIn(0f, 1f)
                backdropAlpha = (128 * f).toInt()
            }
        }
        visible.forEachIndexed { i, entry ->
            val slotIndex = entry.index
            val localIndex = if (slotIndex < MomentArcGeometry.INNER_COUNT) {
                slotIndex
            } else {
                slotIndex - MomentArcGeometry.INNER_COUNT
            }
            val staggerMs = (localIndex * 14L) +
                if (slotIndex >= MomentArcGeometry.INNER_COUNT) 45L else 0L
            launch {
                if (staggerMs > 0L) delay(staggerMs)
                val icon = entry.value
                val startX = starts[i].first
                val startY = starts[i].second
                animate(0f, 1f, animationSpec = INTRO_SPATIAL_SPRING) { f, _ ->
                    icon.translationX = lerp(startX, 0f, f)
                    icon.translationY = lerp(startY, 0f, f)
                    icon.scaleX = lerp(.72f, 1f, f)
                    icon.scaleY = lerp(.72f, 1f, f)
                    icon.alpha = f.coerceIn(0f, 1f)
                }
            }
        }
    }

    private suspend fun runExit() {
        val target = checkNotNull(geometry)
        val visible = icons.filter { it.drawable != null }
        val starts = visible.map {
            Pose(it.translationX, it.translationY, it.nudgeX, it.nudgeY, it.scaleX, it.scaleY,
                it.selectionProgress, it.alpha)
        }
        val background = backdropAlpha
        val startArc = arcProgress
        val startBlur = blurProgress
        val panelAlpha = panelContentAlpha
        animate(0f, 1f, animationSpec = tween(160, easing = EXIT_EASING)) { f, _ ->
            backdropAlpha = background + ((0 - background) * f).toInt()
            arcProgress = lerp(startArc, 0f, f).coerceAtLeast(0f)
            blurProgress = lerp(startBlur, 0f, f).coerceIn(0f, 1f)
            panelExitAlpha = 1f - f
            panelContentAlpha = lerp(panelAlpha, 0f, f)
            visible.forEachIndexed { i, icon ->
                val start = starts[i]
                icon.translationX = lerp(start.x, target.centerX - (icon.left + icon.width / 2f), f)
                icon.translationY = lerp(start.y, target.centerY - (icon.top + icon.height / 2f), f)
                icon.nudgeX = lerp(start.nudgeX, 0f, f)
                icon.nudgeY = lerp(start.nudgeY, 0f, f)
                icon.scaleX = lerp(start.scaleX, .72f, f)
                icon.scaleY = lerp(start.scaleY, .72f, f)
                icon.selectionProgress = lerp(start.selection, 0f, f)
                icon.alpha = lerp(start.alpha, 0f, f)
            }
        }
    }

    class Icon(
        val drawable: Drawable?,
        val circularClip: Boolean,
        val label: String? = null,
        val isMore: Boolean = false,
    ) {
        val fitMatrix = Matrix()
        val source = RectF()
        val destination = RectF()
        var bounds by mutableStateOf(Rect())
        var translationX by mutableFloatStateOf(0f)
        var translationY by mutableFloatStateOf(0f)
        var nudgeX by mutableFloatStateOf(0f)
        var nudgeY by mutableFloatStateOf(0f)
        var scaleX by mutableFloatStateOf(.72f)
        var scaleY by mutableFloatStateOf(.72f)
        var selectionProgress by mutableFloatStateOf(0f)
        var alpha by mutableFloatStateOf(0f)
        val left get() = bounds.left
        val top get() = bounds.top
        val right get() = bounds.right
        val bottom get() = bounds.bottom
        val width get() = bounds.width()
        val height get() = bounds.height()
    }

    private data class Pose(
        val x: Float,
        val y: Float,
        val nudgeX: Float,
        val nudgeY: Float,
        val scaleX: Float,
        val scaleY: Float,
        val selection: Float,
        val alpha: Float,
    )

    private data class SelectionPose(
        val scaleX: Float,
        val scaleY: Float,
        val selection: Float,
        val nudgeX: Float,
        val nudgeY: Float,
    )

    companion object {
        // Exact equivalents of the original platform interpolators, kept for compatibility.
        internal val STANDARD_EASING = Easing { ((cos((it + 1) * Math.PI) / 2) + .5).toFloat() }
        internal val INTRO_EASING = Easing { 1f - (1f - it) * (1f - it) * (1f - it) }
        internal val EXIT_EASING = Easing { it * it }
        internal val PANEL_EASING = CubicBezierEasing(.3f, 0f, .1f, 1f)
        internal val PANEL_REVERSE_EASING = Easing { 1f - PANEL_EASING.transform(1f - it) }

        // Material 3 Expressive spatial springs.
        private val INTRO_SPATIAL_SPRING = spring<Float>(dampingRatio = 0.74f, stiffness = 420f)
        private val SELECTION_SPRING = spring<Float>(dampingRatio = 0.68f, stiffness = 650f)
        private val PANEL_SPRING = spring<Float>(dampingRatio = 0.82f, stiffness = 460f)

        private fun lerp(start: Float, end: Float, fraction: Float) = start + (end - start) * fraction
    }
}
