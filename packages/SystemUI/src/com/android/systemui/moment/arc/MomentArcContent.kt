/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.moment.arc

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.util.Log
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.android.compose.theme.PlatformTheme
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.res.R
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Composable
internal fun MomentArcContent(
    state: MomentArcUiState,
    loadApps: suspend () -> MomentArcApps,
    onLaunch: (MomentArcTarget) -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
    directInput: () -> Boolean,
    onArcTouch: (Float, Float, Boolean, Boolean) -> Unit,
    onGestureSelection: () -> Unit,
    blurDrawable: BackgroundBlurDrawable? = null,
    blurEnabled: Boolean = false,
) {
    state.Animations()
    MomentArcLoadApps(state, loadApps)
    // Slots are immutable once attached; empty slots retain their original hit-test indices.
    val visibleIcons = remember(state) { state.icons.filter { it.drawable != null } }
    PlatformTheme {
        val density = LocalDensity.current
        val maxBlurPx = with(density) { 28.dp.toPx() }
        val rimStrokePx = with(density) { 1.dp.toPx() }
        val selectionOutsetPx = with(density) { 3.5.dp.toPx() }
        val selectionStrokePx = with(density) { 2.dp.toPx() }
        val colorScheme = MaterialTheme.colorScheme
        val blurTintBase = colorResource(R.color.volume_dialog_view_background_blur)
        val shellPath = remember { Path() }
        val shellRadii = remember { FloatArray(8) }
        val shellFillPaint = remember {
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.FILL
            }
        }
        val shellStrokePaint = remember {
            android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.STROKE
            }
        }
        val iconClipPath = remember { Path() }
        val iconRectF = remember { RectF() }

        // Do not restart the pointer coroutine when the panel opens: a direct-input finger may
        // still be down after returning from the panel to the circle.
        Box(Modifier.fillMaxSize().pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (!directInput() || state.exiting || state.continuousGesture) return@awaitEachGesture
                if (state.panelVisible) {
                    val bounds = state.panelGeometry?.bounds
                    val handle = state.panelGeometry?.handleTouchBounds
                    if (handle?.contains(down.position.x.toInt(), down.position.y.toInt()) == true) {
                        // The handle owns this touch when interactive; ignore it while opening.
                        return@awaitEachGesture
                    }
                    val outside = bounds == null || !bounds.contains(down.position.x.toInt(), down.position.y.toInt())
                    if (!outside && state.panelInteractive) return@awaitEachGesture
                    down.consume()
                    var released: Boolean
                    do {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                        released = event.changes.none { it.pressed }
                    } while (!released)
                    if (outside) onDismiss()
                } else {
                    onArcTouch(down.position.x, down.position.y, false, false)
                    down.consume()
                    var finished = false
                    try {
                        var pressed: Boolean
                        do {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            pressed = change.pressed
                            finished = !pressed
                            onArcTouch(change.position.x, change.position.y, !pressed, false)
                            change.consume()
                        } while (pressed)
                    } finally {
                        if (!finished) onArcTouch(down.position.x, down.position.y, false, true)
                    }
                }
            }
        }) {
            // Background: legacy dark scrim, or M3E panel-only scrim + unified frosted glass shell.
            Canvas(Modifier.fillMaxSize()) {
                if (!state.expressiveUi) {
                    drawRect(Color.Black.copy(alpha = state.backdropAlpha / 255f))
                    return@Canvas
                }
                val scrimAlpha = (state.backdropAlpha / 255f) * 0.28f * state.panelProgress.coerceIn(0f, 1f)
                if (scrimAlpha > 0.001f) {
                    drawRect(Color.Black.copy(alpha = scrimAlpha))
                }
                val shell = computeShellFrame(state)
                if (shell == null || shell.alpha <= 0.005f || shell.rect.width() <= 1f || shell.rect.height() <= 1f) {
                    blurDrawable?.apply {
                        setBlurRadius(0)
                        setAlpha(0)
                    }
                    return@Canvas
                }
                val r = shell.rect
                if (blurEnabled && blurDrawable != null) {
                    val effectiveTintAlpha = if (blurTintBase.alpha >= 0.99f) {
                        0.68f * shell.alpha
                    } else {
                        blurTintBase.alpha * shell.alpha
                    }
                    val blurRadius = (maxBlurPx * state.blurProgress.coerceIn(0f, 1f)).roundToInt()
                    blurDrawable.setBounds(
                        r.left.roundToInt(),
                        r.top.roundToInt(),
                        r.right.roundToInt(),
                        r.bottom.roundToInt(),
                    )
                    blurDrawable.setCornerRadius(shell.tl, shell.tr, shell.bl, shell.br)
                    blurDrawable.setBlurRadius(blurRadius)
                    blurDrawable.setAlpha((shell.alpha * 255f).roundToInt().coerceIn(0, 255))
                    blurDrawable.setColor(blurTintBase.copy(alpha = effectiveTintAlpha).toArgb())
                    blurDrawable.setVisible(true, false)
                    drawIntoCanvas { canvas ->
                        blurDrawable.draw(canvas.nativeCanvas)
                    }
                } else {
                    blurDrawable?.apply {
                        setBlurRadius(0)
                        setAlpha(0)
                    }
                    shellRadii[0] = shell.tl; shellRadii[1] = shell.tl
                    shellRadii[2] = shell.tr; shellRadii[3] = shell.tr
                    shellRadii[4] = shell.br; shellRadii[5] = shell.br
                    shellRadii[6] = shell.bl; shellRadii[7] = shell.bl
                    shellPath.reset()
                    shellPath.addRoundRect(r, shellRadii, Path.Direction.CW)
                    shellFillPaint.color = colorScheme.surfaceContainer.copy(alpha = shell.alpha).toArgb()
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawPath(shellPath, shellFillPaint)
                    }
                }
                // Delicate M3 glass rim highlight around the frosted shell.
                shellRadii[0] = shell.tl; shellRadii[1] = shell.tl
                shellRadii[2] = shell.tr; shellRadii[3] = shell.tr
                shellRadii[4] = shell.br; shellRadii[5] = shell.br
                shellRadii[6] = shell.bl; shellRadii[7] = shell.bl
                shellPath.reset()
                shellPath.addRoundRect(r, shellRadii, Path.Direction.CW)
                shellStrokePaint.color = colorScheme.outlineVariant.copy(alpha = 0.36f * shell.alpha).toArgb()
                shellStrokePaint.strokeWidth = rimStrokePx
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawPath(shellPath, shellStrokePaint)
                }
            }

            // Arc icons with M3E shape morphing, primaryContainer selection halo, and tonal MORE button.
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    visibleIcons.forEach { icon ->
                        val iconFade = if (state.expressiveUi) {
                            icon.alpha * (1f - state.panelProgress * 1.35f).coerceIn(0f, 1f)
                        } else {
                            icon.alpha * (1f - state.panelProgress)
                        }
                        Canvas(Modifier.graphicsLayer {
                            translationX = icon.translationX + if (state.expressiveUi) icon.nudgeX else 0f
                            translationY = icon.translationY + if (state.expressiveUi) icon.nudgeY else 0f
                            scaleX = icon.scaleX
                            scaleY = icon.scaleY
                            alpha = iconFade
                        }) {
                            val drawable = icon.drawable ?: return@Canvas
                            val sel = if (state.expressiveUi) icon.selectionProgress.coerceIn(0f, 1f) else 0f
                            val diameter = min(size.width, size.height)
                            val x = (size.width - diameter) / 2f
                            val y = (size.height - diameter) / 2f
                            // Keep both the icon and its selection ring circular.
                            val cornerFraction = 0.50f
                            val cornerRadius = diameter * cornerFraction

                            if (state.expressiveUi && icon.isMore) {
                                val bgColor = lerpColor(
                                    colorScheme.secondaryContainer,
                                    colorScheme.primaryContainer,
                                    sel,
                                )
                                val fgColor = lerpColor(
                                    colorScheme.onSecondaryContainer,
                                    colorScheme.onPrimaryContainer,
                                    sel,
                                )
                                drawRoundRect(
                                    color = bgColor,
                                    topLeft = Offset(x, y),
                                    size = Size(diameter, diameter),
                                    cornerRadius = CornerRadius(cornerRadius),
                                )
                                if (sel > 0.01f) {
                                    drawRoundRect(
                                        color = colorScheme.primary.copy(alpha = sel),
                                        topLeft = Offset(x, y),
                                        size = Size(diameter, diameter),
                                        cornerRadius = CornerRadius(cornerRadius),
                                        style = Stroke(width = selectionStrokePx),
                                    )
                                }
                                val cx = x + diameter / 2f
                                val cy = y + diameter / 2f
                                val dotRadius = diameter * 0.07f
                                val dotSpacing = diameter * 0.21f
                                drawCircle(fgColor, dotRadius, Offset(cx - dotSpacing, cy))
                                drawCircle(fgColor, dotRadius, Offset(cx, cy))
                                drawCircle(fgColor, dotRadius, Offset(cx + dotSpacing, cy))
                            } else {
                                if (sel > 0.01f) {
                                    val outset = selectionOutsetPx * sel
                                    val haloRadius = (diameter + outset * 2f) * cornerFraction
                                    drawRoundRect(
                                        color = colorScheme.primaryContainer.copy(alpha = 0.85f * sel),
                                        topLeft = Offset(x - outset, y - outset),
                                        size = Size(diameter + outset * 2f, diameter + outset * 2f),
                                        cornerRadius = CornerRadius(haloRadius),
                                    )
                                    drawRoundRect(
                                        color = colorScheme.primary.copy(alpha = 0.9f * sel),
                                        topLeft = Offset(x - outset, y - outset),
                                        size = Size(diameter + outset * 2f, diameter + outset * 2f),
                                        cornerRadius = CornerRadius(haloRadius),
                                        style = Stroke(width = selectionStrokePx),
                                    )
                                }
                                drawIntoCanvas { canvas ->
                                    val native = canvas.nativeCanvas
                                    val saved = native.save()
                                    if (icon.circularClip) {
                                        iconRectF.set(x, y, x + diameter, y + diameter)
                                        iconClipPath.reset()
                                        iconClipPath.addRoundRect(
                                            iconRectF,
                                            cornerRadius,
                                            cornerRadius,
                                            Path.Direction.CW,
                                        )
                                        native.clipPath(iconClipPath)
                                    }
                                    val w = drawable.intrinsicWidth
                                    val h = drawable.intrinsicHeight
                                    if (w > 0 && h > 0) {
                                        icon.source.set(0f, 0f, w.toFloat(), h.toFloat())
                                        icon.destination.set(0f, 0f, size.width, size.height)
                                        icon.fitMatrix.setRectToRect(
                                            icon.source, icon.destination, Matrix.ScaleToFit.CENTER
                                        )
                                        native.concat(icon.fitMatrix)
                                        drawable.setBounds(0, 0, w, h)
                                    } else {
                                        drawable.setBounds(0, 0, size.width.toInt(), size.height.toInt())
                                    }
                                    drawable.draw(native)
                                    native.restoreToCount(saved)
                                }
                            }
                        }
                    }
                },
            ) { measurables, constraints ->
                val placeables = measurables.mapIndexed { index, measurable ->
                    val bounds = visibleIcons[index].bounds
                    measurable.measure(Constraints.fixed(bounds.width(), bounds.height()))
                }
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeables.forEachIndexed { index, placeable ->
                        val bounds = visibleIcons[index].bounds
                        // Absolute placement: RTL must not mirror the selected left/right side.
                        placeable.place(bounds.left, bounds.top)
                    }
                }
            }

            // Floating M3E label pill showing the currently highlighted arc app/shortcut.
            val selectedLabel = state.icons.getOrNull(state.selectedIconIndex)?.label
            val geo = state.currentGeometry
            if (state.expressiveUi && geo != null) {
                val showPill = !selectedLabel.isNullOrBlank() && !state.panelVisible && !state.exiting
                val pillTopPx = with(density) {
                    (geo.fanBounds.top - 56.dp.toPx()).coerceAtLeast(geo.topSafeInset + 16.dp.toPx())
                }.roundToInt()
                val sideMarginPx = with(density) { 20.dp.toPx() }.roundToInt()
                Layout(
                    modifier = Modifier.fillMaxSize(),
                    content = {
                        AnimatedVisibility(
                            visible = showPill,
                            enter = fadeIn(tween(110)) + scaleIn(
                                initialScale = 0.86f,
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = 620f),
                            ),
                            exit = fadeOut(tween(90)) + scaleOut(
                                targetScale = 0.9f,
                                animationSpec = tween(90),
                            ),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = colorScheme.surfaceContainerHighest.copy(alpha = 0.94f),
                                shadowElevation = 4.dp,
                                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.45f)),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .padding(horizontal = 16.dp, vertical = 10.dp)
                                        .widthIn(max = 220.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AnimatedContent(
                                        targetState = selectedLabel.orEmpty(),
                                        transitionSpec = {
                                            fadeIn(tween(90)) togetherWith fadeOut(tween(70))
                                        },
                                        label = "MomentArcSelectedLabel",
                                    ) { text ->
                                        Text(
                                            text = text,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    },
                ) { measurables, constraints ->
                    val placeable = measurables.firstOrNull()?.measure(
                        constraints.copy(minWidth = 0, minHeight = 0),
                    )
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        if (placeable != null) {
                            val x = if (geo.isLeft) {
                                geo.leftSafeInset + sideMarginPx
                            } else {
                                (constraints.maxWidth - geo.rightSafeInset - sideMarginPx - placeable.width)
                                    .coerceAtLeast(geo.leftSafeInset + sideMarginPx)
                            }
                            placeable.place(x, pillTopPx)
                        }
                    }
                }
            }

            if (state.panelVisible) {
                MomentArcAllAppsPanel(state, onLaunch, onGestureSelection, onBack, onDismiss)
            }
        }
    }
}

internal data class ShellFrame(
    val rect: RectF,
    val tl: Float,
    val tr: Float,
    val bl: Float,
    val br: Float,
    val alpha: Float,
)

internal fun computeShellFrame(state: MomentArcUiState): ShellFrame? {
    val geo = state.currentGeometry
    val pGeo = state.panelGeometry
    if (state.startedFromAllApps) {
        if (pGeo == null) return null
        val rect = panelRect(state)
        val f = state.panelProgress.coerceIn(0f, 1f)
        val cr = pGeo.cornerRadius * f
        return ShellFrame(rect, cr, cr, cr, cr, state.panelExitAlpha * f)
    }
    if (geo == null) return null
    val p = state.panelProgress
    if (p <= 0.001f || pGeo == null) {
        val r = geo.fanRadius * state.arcProgress.coerceAtLeast(0f)
        if (r <= 0.5f) return null
        val rect = if (geo.isLeft) {
            RectF(0f, geo.heightPx - r, r, geo.heightPx.toFloat())
        } else {
            RectF(geo.widthPx - r, geo.heightPx - r, geo.widthPx.toFloat(), geo.heightPx.toFloat())
        }
        val tl = if (geo.isLeft) 0f else r
        val tr = if (geo.isLeft) r else 0f
        return ShellFrame(rect, tl, tr, 0f, 0f, state.arcProgress.coerceIn(0f, 1f))
    }
    // Seamless morph from the 1/4-circle fan directly into the All-Apps rounded-rect panel.
    val fan = geo.fanBounds
    val target = panelTargetRect(state)
    val rect = RectF(
        lerpF(fan.left, target.left, p),
        lerpF(fan.top, target.top, p),
        lerpF(fan.right, target.right, p),
        lerpF(fan.bottom, target.bottom, p),
    )
    val cr = pGeo.cornerRadius
    val startTl = if (geo.isLeft) 0f else geo.fanRadius
    val startTr = if (geo.isLeft) geo.fanRadius else 0f
    return ShellFrame(
        rect = rect,
        tl = lerpF(startTl, cr, p).coerceAtLeast(0f),
        tr = lerpF(startTr, cr, p).coerceAtLeast(0f),
        bl = lerpF(0f, cr, p).coerceAtLeast(0f),
        br = lerpF(0f, cr, p).coerceAtLeast(0f),
        alpha = state.panelExitAlpha,
    )
}

private fun lerpF(start: Float, end: Float, fraction: Float) = start + (end - start) * fraction

/** Loading belongs to this presentation and user; closing, returning or refreshing cancels it. */
@Composable
internal fun MomentArcLoadApps(state: MomentArcUiState, loadApps: suspend () -> MomentArcApps) {
    LaunchedEffect(state.allAppsRequested, state.appsVersion, state.exiting) {
        if (!state.allAppsRequested || state.exiting) return@LaunchedEffect
        val version = state.appsVersion
        state.appsLoading = true
        state.appsLoadFailed = false
        try {
            val apps = loadApps()
            currentCoroutineContext().ensureActive()
            if (state.allAppsRequested && !state.exiting && state.appsVersion == version) state.apps = apps
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("MomentArc", "Failed to load all apps", error)
            if (state.allAppsRequested && !state.exiting && state.appsVersion == version) state.appsLoadFailed = true
        } finally {
            if (state.appsVersion == version) state.appsLoading = false
        }
    }
}
