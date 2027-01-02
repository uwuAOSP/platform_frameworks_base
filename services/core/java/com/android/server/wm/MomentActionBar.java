/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.server.wm;

import static com.android.internal.graphics.ColorUtils.setAlphaComponent;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.PathShape;
import android.util.PathParser;
import android.view.CrossWindowBlurListeners;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.android.internal.R;
import com.android.internal.dynamicanimation.animation.SpringAnimation;
import com.android.internal.graphics.drawable.BackgroundBlurDrawable;

import java.util.function.Consumer;

/** A non-modal row inside the Moment handle window, above the application's content. */
final class MomentActionBar extends LinearLayout {
    private final GradientDrawable mSurface = new GradientDrawable();
    private final WindowManager mWindowManager;
    private final Consumer<Boolean> mBlurListener = this::updateBlur;
    private final SpringAnimation mSpring = MomentMotion.spring(
            0f, 1f, 0f, MomentMotion.FAST_SPATIAL, .002f);
    private BackgroundBlurDrawable mBlur;
    private boolean mListening;
    private boolean mOpen;
    private int mSurfaceColor;

    MomentActionBar(Context context, Runnable close, Runnable fullscreen, Runnable minimize) {
        super(context);
        mWindowManager = context.getSystemService(WindowManager.class);
        setVisibility(GONE);
        setBaselineAligned(false);
        setElevation(dp(5));
        setBackground(mSurface);
        setClipToOutline(true);
        addAction(context.getDrawable(R.drawable.ic_close), close);
        addAction(fullscreenIcon(), fullscreen);
        addAction(context.getDrawable(R.drawable.ic_minus), minimize);
        updateAppearance();
        mSpring.addUpdateListener((animation, value, velocity) -> applyProgress(value));
        mSpring.addEndListener((animation, canceled, value, velocity) -> {
            if (!canceled && !mOpen) hideBar();
        });
        applyProgress(0f);
    }

    boolean isOpen() {
        return mOpen;
    }

    void setOpen(boolean open, boolean animate) {
        if (mOpen == open && (animate || !mSpring.isRunning())) return;
        mOpen = open;
        setImportantForAccessibility(open ? IMPORTANT_FOR_ACCESSIBILITY_AUTO
                : IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        if (open) {
            setVisibility(VISIBLE);
            listenForBlur();
        } else {
            cancelPendingInputEvents();
        }
        final float target = open ? 1f : 0f;
        if (animate && isAttachedToWindow()) {
            // Preserve velocity when the handle is tapped again mid-transition.
            mSpring.getSpring().setDampingRatio(open
                    ? MomentMotion.FAST_SPATIAL.damping : MomentMotion.EXIT_SPATIAL.damping);
            mSpring.animateToFinalPosition(target);
        } else {
            mSpring.cancel();
            mSpring.setStartValue(target);
            applyProgress(target);
            if (!open) hideBar();
        }
    }

    private void applyProgress(float value) {
        setAlpha(MomentMotion.clamp(value));
        setTranslationY(dp(8) * (value - 1f));
        setScaleX(.9f + .1f * value);
        setScaleY(getScaleX());
    }

    private void addAction(Drawable icon, Runnable action) {
        final ImageButton button = new ImageButton(getContext(), null, 0);
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        button.setImageDrawable(icon);
        button.setOnClickListener(view -> {
            if (mOpen && isAttachedToWindow()) action.run();
        });
        addView(button, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
    }

    private Drawable fullscreenIcon() {
        final ShapeDrawable icon = new ShapeDrawable(new PathShape(
                PathParser.createPathFromPathData("M5,9V5H9 M15,5H19V9 M19,15V19H15 M9,19H5V15"),
                24f, 24f));
        icon.setIntrinsicWidth(dp(24));
        icon.setIntrinsicHeight(dp(24));
        icon.getPaint().setStyle(Paint.Style.STROKE);
        icon.getPaint().setStrokeWidth(2f);
        icon.getPaint().setStrokeCap(Paint.Cap.ROUND);
        icon.getPaint().setStrokeJoin(Paint.Join.ROUND);
        return icon;
    }

    private void updateAppearance() {
        final Context context = getContext();
        final boolean dark = getResources().getConfiguration().isNightModeActive();
        mSurfaceColor = context.getColor(dark ? android.R.color.system_surface_container_high_dark
                : android.R.color.system_surface_container_high_light);
        mSurface.setColor(mBlur == null ? mSurfaceColor : setAlphaComponent(mSurfaceColor, 210));
        final int edge = context.getColor(dark ? android.R.color.system_outline_variant_dark
                : android.R.color.system_outline_variant_light);
        mSurface.setStroke(1, setAlphaComponent(edge, 150));
        final int primary = context.getColor(dark ? android.R.color.system_primary_dark
                : android.R.color.system_primary_light);
        styleAction(0, R.string.close_button_text, context.getColor(
                dark ? android.R.color.system_error_dark : android.R.color.system_error_light));
        styleAction(1, R.string.moment_window_fullscreen, primary);
        styleAction(2, R.string.moment_window_minimize, primary);
    }

    private void styleAction(int index, int description, int color) {
        final ImageButton button = (ImageButton) getChildAt(index);
        button.setContentDescription(getContext().getText(description));
        button.setImageTintList(ColorStateList.valueOf(color));
        final GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        final ColorStateList ripple = ColorStateList.valueOf(setAlphaComponent(color, 64));
        button.setBackground(new RippleDrawable(ripple, null, new InsetDrawable(mask, dp(4))));
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateAppearance();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        mSurface.setCornerRadius(h / 2f);
        if (mBlur != null) mBlur.setCornerRadius(h / 2f);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        listenForBlur();
    }

    private void listenForBlur() {
        if (!mOpen || mListening || !isAttachedToWindow() || !isHardwareAccelerated()
                || !CrossWindowBlurListeners.CROSS_WINDOW_BLUR_SUPPORTED) return;
        // Deliver callbacks on the same UiThread that owns the handle.
        mListening = true;
        mWindowManager.addCrossWindowBlurEnabledListener(getHandler()::post, mBlurListener);
    }

    private void updateBlur(boolean enabled) {
        if (!mListening || enabled == (mBlur != null)) return;
        if (enabled) {
            mBlur = getViewRootImpl().createBackgroundBlurDrawable();
            mBlur.setCornerRadius(getHeight() / 2f);
            mBlur.setBlurRadius(dp(20));
            mSurface.setColor(setAlphaComponent(mSurfaceColor, 210));
            // Detach the surface before the layer takes ownership of its callback.
            setBackground(null);
            setBackground(new LayerDrawable(new Drawable[] {mBlur, mSurface}));
        } else {
            mBlur.setBlurRadius(0);
            mBlur = null;
            mSurface.setColor(mSurfaceColor);
            setBackground(mSurface);
        }
    }

    private void hideBar() {
        if (mListening) {
            mWindowManager.removeCrossWindowBlurEnabledListener(mBlurListener);
            updateBlur(false);
            mListening = false;
        }
        setVisibility(GONE);
    }

    @Override
    protected void onDetachedFromWindow() {
        setOpen(false, false);
        super.onDetachedFromWindow();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
