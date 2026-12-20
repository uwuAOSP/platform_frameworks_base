/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.systemui.qsstyle

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.app.tracing.coroutines.launchTraced as launch
import com.android.compose.lifecycle.DisposableEffectWithLifecycle
import com.android.compose.theme.LocalAndroidColorScheme
import com.android.compose.ui.graphics.drawInOverlay
import com.android.systemui.brightness.domain.model.GammaBrightness
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.brightness.ui.viewmodel.Drag
import com.android.systemui.common.ui.compose.Icon as SysUiIcon
import com.android.systemui.compose.modifiers.sysuiResTag
import com.android.systemui.res.R
import com.android.systemui.shade.ui.composable.dualShadeControlGesture
import com.android.systemui.util.policy.PolicyRestriction
import kotlin.math.roundToInt

// Material 3 Expressive vertical slider geometry.
private val MorphSliderOuterCornerRadius = 22.dp
private val MorphSliderInnerCornerRadius = 4.dp
private val MorphSliderHandleGap = 6.dp
private val MorphSliderHandleThicknessIdle = 4.dp
private val MorphSliderHandleThicknessDragging = 2.5.dp
private val MorphSliderHandleOverhang = 4.dp
private val MorphSliderIconSize = 24.dp
private val MorphSliderIconBottomPadding = 16.dp

/**
 * Vertical brightness slider for [QSTileStyle.MORPH], modeled after Material 3 Expressive slider
 * geometry: two independently rounded track segments (large outer corners, small inner corners)
 * separated by a gap around a pill-shaped horizontal handle that overhangs the track slightly.
 */
@Composable
fun MorphVerticalBrightnessSlider(
    viewModel: BrightnessSliderViewModel,
    modifier: Modifier = Modifier.height(MorphHeaderHeight),
    interactable: Boolean = true,
) {
    val gamma = viewModel.currentBrightness.value
    if (gamma == BrightnessSliderViewModel.initialValue.value) {
        return
    }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val restriction by
        viewModel.policyRestriction.collectAsStateWithLifecycle(
            initialValue = PolicyRestriction.NoRestriction
        )
    val overriddenByAppState by viewModel.brightnessOverriddenByWindow.collectAsStateWithLifecycle()

    var dragging by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(false) }

    DisposableEffectWithLifecycle(Unit) {
        enabled = true
        onDispose {
            dragging = false
            viewModel.setIsDragging(false)
            enabled = false
        }
    }

    val minGamma = viewModel.minBrightness.value
    val maxGamma = viewModel.maxBrightness.value
    val span = (maxGamma - minGamma).coerceAtLeast(1)
    val externalFraction = ((gamma - minGamma).toFloat() / span.toFloat()).coerceIn(0f, 1f)

    var dragFraction by remember { mutableFloatStateOf(externalFraction) }
    val targetFraction = if (dragging) dragFraction else externalFraction
    val animatedFraction by
        animateFloatAsState(
            targetValue = targetFraction,
            animationSpec =
                if (dragging) {
                    spring(dampingRatio = 1f, stiffness = 1600f)
                } else {
                    spring(dampingRatio = 0.85f, stiffness = 400f)
                },
            label = "MorphBrightnessFraction",
        )
    val handleThickness by
        animateDpAsState(
            targetValue =
                if (dragging) {
                    MorphSliderHandleThicknessDragging
                } else {
                    MorphSliderHandleThicknessIdle
                },
            animationSpec = spring(dampingRatio = 0.7f, stiffness = 500f),
            label = "MorphBrightnessHandleThickness",
        )

    val isRestricted = restriction is PolicyRestriction.Restricted
    val canInteract = enabled && interactable && !isRestricted
    val currentCanInteract by rememberUpdatedState(canInteract)
    val currentOverridden by rememberUpdatedState(overriddenByAppState)

    fun fractionToGamma(fraction: Float): Int =
        (minGamma + fraction.coerceIn(0f, 1f) * span).roundToInt().coerceIn(minGamma, maxGamma)

    fun emitDrag(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        dragFraction = clamped
        if (!dragging) {
            dragging = true
            viewModel.setIsDragging(true)
        }
        val gammaValue = fractionToGamma(clamped)
        coroutineScope.launch { viewModel.onDrag(Drag.Dragging(GammaBrightness(gammaValue))) }
    }

    fun emitStop(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        dragFraction = clamped
        dragging = false
        viewModel.setIsDragging(false)
        val gammaValue = fractionToGamma(clamped)
        coroutineScope.launch { viewModel.onDrag(Drag.Stopped(GammaBrightness(gammaValue))) }
        if (currentOverridden) {
            viewModel.showToast(context, com.android.internal.R.string.brightness_unable_adjust_msg)
        }
    }

    val trackColor = LocalAndroidColorScheme.current.surfaceEffect2
    val activeColor = MaterialTheme.colorScheme.primary
    val handleColor = MaterialTheme.colorScheme.primary
    val iconTint by
        animateColorAsState(
            targetValue =
                if (animatedFraction > 0.24f) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            label = "MorphBrightnessIconTint",
        )

    val percentage = animatedFraction * 100f
    val iconRes = BrightnessSliderViewModel.getIconForPercentage(percentage)
    val loadedIcon by
        produceState<com.android.systemui.common.shared.model.Icon.Loaded?>(
            initialValue = null,
            key1 = iconRes,
            key2 = context,
        ) {
            value = viewModel.loadImage(iconRes, context)
        }

    val a11yLabel = stringResource(R.string.accessibility_brightness)
    val trackPath = remember { Path() }

    Box(
        modifier =
            modifier
                .dualShadeControlGesture()
                .then(if (viewModel.showMirror) Modifier.drawInOverlay() else Modifier)
                .sysuiResTag("brightness_slider")
                .semantics {
                    contentDescription = a11yLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(animatedFraction, 0f..1f)
                }
                .then(
                    if (isRestricted) {
                        Modifier.clickable {
                            viewModel.showPolicyRestrictionDialog(
                                restriction as PolicyRestriction.Restricted
                            )
                        }
                    } else {
                        Modifier.pointerInput(minGamma, maxGamma) {
                                detectTapGestures { offset ->
                                    if (!currentCanInteract || size.height <= 0) return@detectTapGestures
                                    viewModel.emitBrightnessTouchForFalsing()
                                    val newFraction = 1f - (offset.y / size.height.toFloat())
                                    emitDrag(newFraction)
                                    emitStop(newFraction)
                                }
                            }
                            .pointerInput(minGamma, maxGamma) {
                                detectVerticalDragGestures(
                                    onDragStart = { offset ->
                                        if (!currentCanInteract || size.height <= 0) return@detectVerticalDragGestures
                                        viewModel.emitBrightnessTouchForFalsing()
                                        val startFraction = 1f - (offset.y / size.height.toFloat())
                                        emitDrag(startFraction)
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        if (!currentCanInteract || size.height <= 0) return@detectVerticalDragGestures
                                        change.consume()
                                        val deltaFraction = -dragAmount / size.height.toFloat()
                                        emitDrag(dragFraction + deltaFraction)
                                    },
                                    onDragEnd = {
                                        if (dragging) {
                                            emitStop(dragFraction)
                                        }
                                    },
                                    onDragCancel = {
                                        if (dragging) {
                                            emitStop(dragFraction)
                                        }
                                    },
                                )
                            }
                    }
                )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val totalWidth = size.width
            val totalHeight = size.height
            val overhangPx = MorphSliderHandleOverhang.toPx().coerceAtMost(totalWidth * 0.12f)
            val trackLeft = overhangPx
            val trackRight = totalWidth - overhangPx
            val trackWidth = (trackRight - trackLeft).coerceAtLeast(0f)

            val handleThicknessPx = handleThickness.toPx()
            val handleHalfPx = handleThicknessPx / 2f
            val gapPx = MorphSliderHandleGap.toPx()
            val outerRadiusPx = MorphSliderOuterCornerRadius.toPx().coerceAtMost(trackWidth / 2f)
            val innerRadiusPx = MorphSliderInnerCornerRadius.toPx().coerceAtMost(trackWidth / 2f)

            // Keep the handle inside the vertical bounds of the slider.
            val edgeMarginPx = handleHalfPx + 2.dp.toPx()
            val usableHeight = (totalHeight - edgeMarginPx * 2f).coerceAtLeast(0f)
            val handleCenterY = edgeMarginPx + usableHeight * (1f - animatedFraction)

            // Top inactive track: large outer top corners, small inner bottom corners.
            val inactiveBottom = (handleCenterY - handleHalfPx - gapPx).coerceAtLeast(0f)
            if (inactiveBottom > 1f && trackWidth > 0f) {
                val topRadius = CornerRadius(outerRadiusPx.coerceAtMost(inactiveBottom / 2f))
                val bottomRadius = CornerRadius(innerRadiusPx.coerceAtMost(inactiveBottom / 2f))
                trackPath.reset()
                trackPath.addRoundRect(
                    RoundRect(
                        left = trackLeft,
                        top = 0f,
                        right = trackRight,
                        bottom = inactiveBottom,
                        topLeftCornerRadius = topRadius,
                        topRightCornerRadius = topRadius,
                        bottomLeftCornerRadius = bottomRadius,
                        bottomRightCornerRadius = bottomRadius,
                    )
                )
                drawPath(path = trackPath, color = trackColor)
            }

            // Bottom active track: small inner top corners, large outer bottom corners.
            val activeTop = (handleCenterY + handleHalfPx + gapPx).coerceAtMost(totalHeight)
            val activeHeight = (totalHeight - activeTop).coerceAtLeast(0f)
            if (activeHeight > 1f && trackWidth > 0f) {
                val topRadius = CornerRadius(innerRadiusPx.coerceAtMost(activeHeight / 2f))
                val bottomRadius = CornerRadius(outerRadiusPx.coerceAtMost(activeHeight / 2f))
                trackPath.reset()
                trackPath.addRoundRect(
                    RoundRect(
                        left = trackLeft,
                        top = activeTop,
                        right = trackRight,
                        bottom = totalHeight,
                        topLeftCornerRadius = topRadius,
                        topRightCornerRadius = topRadius,
                        bottomLeftCornerRadius = bottomRadius,
                        bottomRightCornerRadius = bottomRadius,
                    )
                )
                drawPath(path = trackPath, color = activeColor)
            }

            // M3 Expressive pill handle extending slightly beyond the track edges.
            drawRoundRect(
                color = handleColor,
                topLeft = Offset(0f, handleCenterY - handleHalfPx),
                size = Size(totalWidth, handleThicknessPx),
                cornerRadius = CornerRadius(handleHalfPx, handleHalfPx),
            )
        }

        Box(
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = MorphSliderIconBottomPadding)
                    .size(MorphSliderIconSize),
            contentAlignment = Alignment.Center,
        ) {
            val icon = loadedIcon
            if (icon != null) {
                SysUiIcon(
                    icon = icon,
                    tint = iconTint,
                    modifier = Modifier.size(MorphSliderIconSize),
                )
            } else {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(MorphSliderIconSize),
                )
            }
        }
    }
}
