/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.uwuaosp.systemui.smartspace

import android.app.smartspace.SmartspaceAction
import android.app.smartspace.SmartspaceTarget
import android.app.smartspace.SmartspaceTargetEvent
import android.app.smartspace.uitemplatedata.BaseTemplateData
import android.app.smartspace.uitemplatedata.TapAction
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Parcelable
import android.text.TextUtils
import android.text.format.DateFormat
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import com.android.internal.graphics.ColorUtils
import com.android.systemui.customization.clocks.R as clocksR
import com.android.systemui.plugins.BcSmartspaceConfigPlugin
import com.android.systemui.plugins.BcSmartspaceDataPlugin
import com.android.systemui.plugins.BcSmartspaceDataPlugin.SmartspaceTargetListener
import com.android.systemui.plugins.BcSmartspaceDataPlugin.SmartspaceView
import com.android.systemui.plugins.BcSmartspaceDataPlugin.TimeChangedDelegate
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.res.R
import com.android.systemui.shared.R as sharedR
import java.util.Date
import java.util.Locale

/**
 * Lightweight standalone date (+ optional next alarm / DND) view for Lockscreen & AOD.
 */
class UwUDateSmartspaceView(
    context: Context,
    private val isLargeClock: Boolean = false,
) : LinearLayout(context), SmartspaceView {

    private var dataProvider: BcSmartspaceDataPlugin? = null
    private var timeChangedDelegate: TimeChangedDelegate? = null
    private var primaryTextColor: Int = Color.WHITE
    private var dozeAmount: Float = 0f

    private val dateText: TextView
    private val extraContainer: LinearLayout
    private var alarmIcon: Drawable? = null
    private var alarmText: String? = null
    private var dndIcon: Drawable? = null
    private var dndText: String? = null

    private val timeTickCallback = Runnable { updateDateText() }

    init {
        id = if (isLargeClock) sharedR.id.date_smartspace_view_large else sharedR.id.date_smartspace_view
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = resources.getDimensionPixelSize(clocksR.dimen.date_weather_view_height)
        layoutParams =
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )

        dateText =
            TextView(context, null, 0, R.style.UwUSmartspaceDateWeather).apply {
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }

        extraContainer =
            LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams =
                    LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginStart = dp(8)
                    }
                visibility = View.GONE
            }

        addView(dateText)
        addView(extraContainer)
        updateDateText()
        applyColors()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateDateText()
        timeChangedDelegate?.register(timeTickCallback)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        timeChangedDelegate?.unregister()
    }

    override fun registerDataProvider(plugin: BcSmartspaceDataPlugin) {
        dataProvider = plugin
    }

    override fun registerConfigProvider(configProvider: BcSmartspaceConfigPlugin) {}

    override fun setPrimaryTextColor(color: Int) {
        if (primaryTextColor == color) return
        primaryTextColor = color
        applyColors()
    }

    override fun setUiSurface(uiSurface: String) {}

    override fun setBgHandler(bgHandler: Handler?) {}

    override fun setDozeAmount(amount: Float) {
        if (dozeAmount == amount) return
        dozeAmount = amount
        applyColors()
    }

    override fun setTimeChangedDelegate(delegate: TimeChangedDelegate?) {
        if (isAttachedToWindow) {
            timeChangedDelegate?.unregister()
        }
        timeChangedDelegate = delegate
        if (isAttachedToWindow) {
            delegate?.register(timeTickCallback)
        }
    }

    override fun setFalsingManager(falsingManager: FalsingManager?) {}

    override fun setDnd(image: Drawable?, description: String?) {
        dndIcon = image
        dndText = description
        rebuildExtras()
    }

    override fun setNextAlarm(image: Drawable?, description: String?) {
        alarmIcon = image
        alarmText = description
        rebuildExtras()
    }

    override fun getSelectedPage(): Int = 0

    override fun getCurrentCardTopPadding(): Int = 0

    override fun setHorizontalPaddings(horizontalPadding: Int) {
        setPaddingRelative(horizontalPadding, paddingTop, horizontalPadding, paddingBottom)
    }

    private fun updateDateText() {
        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEMMMd")
        dateText.text = DateFormat.format(pattern, Date())
    }

    private fun rebuildExtras() {
        extraContainer.removeAllViews()
        val color = currentTextColor()
        val iconSize = dp(16)

        if (alarmIcon != null && !alarmText.isNullOrBlank()) {
            extraContainer.addView(
                ImageView(context).apply {
                    layoutParams =
                        LayoutParams(iconSize, iconSize).apply {
                            marginEnd = dp(4)
                        }
                    setImageDrawable(alarmIcon)
                    imageTintList = ColorStateList.valueOf(color)
                }
            )
            extraContainer.addView(
                TextView(context, null, 0, R.style.UwUSmartspaceDateWeather).apply {
                    text = alarmText
                    setTextColor(color)
                    UwUSmartspaceView.applySmartspaceShadow(this, dozeAmount)
                }
            )
        }

        if (dndIcon != null) {
            extraContainer.addView(
                ImageView(context).apply {
                    layoutParams =
                        LayoutParams(iconSize, iconSize).apply {
                            if (extraContainer.childCount > 0) marginStart = dp(8)
                        }
                    setImageDrawable(dndIcon)
                    contentDescription = dndText
                    imageTintList = ColorStateList.valueOf(color)
                }
            )
        }

        extraContainer.visibility = if (extraContainer.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun currentTextColor(): Int =
        ColorUtils.blendARGB(primaryTextColor, Color.WHITE, dozeAmount)

    private fun applyColors() {
        val color = currentTextColor()
        dateText.setTextColor(color)
        UwUSmartspaceView.applySmartspaceShadow(dateText, dozeAmount)
        for (i in 0 until extraContainer.childCount) {
            when (val view = extraContainer.getChildAt(i)) {
                is ImageView -> view.imageTintList = ColorStateList.valueOf(color)
                is TextView -> {
                    view.setTextColor(color)
                    UwUSmartspaceView.applySmartspaceShadow(view, dozeAmount)
                }
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()
}

/**
 * Lightweight standalone weather view for Lockscreen, AOD, and Dream.
 * Preserves Pixel Weather (via AiAi) and supports org.uwuaosp.intelligence / Smartspacer RemoteViews.
 */
class UwUWeatherSmartspaceView(
    context: Context,
    private val isLargeClock: Boolean = false,
) : LinearLayout(context), SmartspaceView, SmartspaceTargetListener {

    private var dataProvider: BcSmartspaceDataPlugin? = null
    private var falsingManager: FalsingManager? = null
    private var primaryTextColor: Int = Color.WHITE
    private var dozeAmount: Float = 0f
    private var currentTarget: SmartspaceTarget? = null
    private var isRegistered = false
    private var screenOn = true
    private var updateAppearance: (() -> Unit)? = null

    init {
        id = if (isLargeClock) sharedR.id.weather_smartspace_view_large else sharedR.id.weather_smartspace_view
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams =
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        visibility = View.GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isRegistered) {
            dataProvider?.registerListener(this)
            isRegistered = true
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (isRegistered) {
            dataProvider?.unregisterListener(this)
            isRegistered = false
        }
        currentTarget = null
        renderTarget()
    }

    override fun registerDataProvider(plugin: BcSmartspaceDataPlugin) {
        if (isRegistered) {
            dataProvider?.unregisterListener(this)
            isRegistered = false
        }
        dataProvider = plugin
        if (isAttachedToWindow) {
            plugin.registerListener(this)
            isRegistered = true
        }
    }

    override fun registerConfigProvider(configProvider: BcSmartspaceConfigPlugin) {}

    override fun setPrimaryTextColor(color: Int) {
        if (primaryTextColor == color) return
        primaryTextColor = color
        updateAppearance?.invoke()
    }

    override fun setUiSurface(uiSurface: String) {}

    override fun setBgHandler(bgHandler: Handler?) {}

    override fun setDozeAmount(amount: Float) {
        val clamped = amount.coerceIn(0f, 1f)
        if (dozeAmount == clamped) return
        dozeAmount = clamped
        updateAppearance?.invoke()
    }

    override fun setFalsingManager(falsingManager: FalsingManager?) {
        this.falsingManager = falsingManager
    }

    override fun setScreenOn(screenOn: Boolean) {
        this.screenOn = screenOn
    }

    override fun setDnd(image: Drawable?, description: String?) {}

    override fun setNextAlarm(image: Drawable?, description: String?) {}

    override fun getSelectedPage(): Int = 0

    override fun getCurrentCardTopPadding(): Int = 0

    override fun setHorizontalPaddings(horizontalPadding: Int) {
        setPaddingRelative(horizontalPadding, paddingTop, horizontalPadding, paddingBottom)
    }

    override fun onSmartspaceTargetsUpdated(targets: List<Parcelable>) {
        val target =
            targets.filterIsInstance<SmartspaceTarget>().firstOrNull {
                it.featureType == SmartspaceTarget.FEATURE_WEATHER
            }
        if (target === currentTarget) return
        currentTarget = target
        renderTarget()
    }

    private fun renderTarget() {
        removeAllViews()
        setOnClickListener(null)
        isClickable = false
        updateAppearance = null

        val target = currentTarget
        if (target == null) {
            visibility = View.GONE
            return
        }

        val remoteViews = target.remoteViews
        if (remoteViews != null) {
            try {
                val inflated = remoteViews.apply(context, this) { view, pending, response ->
                    if (!canInteract(target)) {
                        false
                    } else {
                        val handled = RemoteViews.startPendingIntent(
                            view, pending, response.getLaunchOptions(view)
                        )
                        if (handled) notifyClick(target, target.headerAction?.id ?: target.baseAction?.id)
                        handled
                    }
                }
                val textAlphas = mutableMapOf<TextView, Int>()
                updateAppearance = {
                    UwUSmartspaceView.tintRemoteViewHierarchy(
                        inflated, currentWeatherColor(), dozeAmount, textAlphas
                    )
                }
                updateAppearance?.invoke()
                addView(inflated)
                if (!inflated.hasOnClickListeners()) bindWeatherClick(target)
                visibility = View.VISIBLE
                return
            } catch (e: RuntimeException) {
                updateAppearance = null
                Log.w(TAG, "Failed to inflate weather RemoteViews", e)
            }
        }

        val template: BaseTemplateData? = target.templateData
        val headerAction: SmartspaceAction? = target.headerAction ?: target.baseAction
        val tempText: CharSequence? =
            template?.subtitleItem?.text?.text
                ?: template?.primaryItem?.text?.text
                ?: headerAction?.title
        val templateIcon = template?.subtitleItem?.icon ?: template?.primaryItem?.icon
        val iconDrawable = try {
            (templateIcon?.icon ?: headerAction?.icon)?.loadDrawable(context)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to load Smartspace weather icon", e)
            null
        }

        if (tempText.isNullOrBlank() && iconDrawable == null) {
            visibility = View.GONE
            return
        }

        val weatherIcon = iconDrawable?.let {
            val size = resources.getDimensionPixelSize(R.dimen.uwu_smartspace_icon_size)
            ImageView(context).apply {
                layoutParams = LayoutParams(size, size).apply {
                    if (!tempText.isNullOrBlank()) marginEnd = dp(4)
                }
                setImageDrawable(it)
                contentDescription = templateIcon?.contentDescription
                scaleType = ImageView.ScaleType.FIT_CENTER
                addView(this)
            }
        }
        val weatherText = if (tempText.isNullOrBlank()) null else
            TextView(context, null, 0, R.style.UwUSmartspaceDateWeather).apply {
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                text = tempText
                maxLines = 1
                addView(this)
            }
        updateAppearance = {
            val color = currentWeatherColor()
            if (templateIcon?.shouldTint() == true) {
                weatherIcon?.imageTintList = ColorStateList.valueOf(color)
            }
            if (weatherText != null) {
                weatherText.setTextColor(color)
                UwUSmartspaceView.applySmartspaceShadow(weatherText, dozeAmount)
            }
        }
        updateAppearance?.invoke()

        bindWeatherClick(target)
        visibility = View.VISIBLE
    }

    private fun currentWeatherColor(): Int =
        ColorUtils.blendARGB(primaryTextColor, Color.WHITE, dozeAmount)

    private fun bindWeatherClick(target: SmartspaceTarget) {
        val template = target.templateData
        val headerAction = target.headerAction ?: target.baseAction
        val tapAction: TapAction? =
            template?.subtitleItem?.tapAction ?: template?.primaryItem?.tapAction
        if (tapAction != null || headerAction != null) {
            setOnClickListener { view ->
                if (!canInteract(target)) return@setOnClickListener
                val notifier = dataProvider?.eventNotifier
                val starter = notifier?.intentStarter
                try {
                    if (tapAction != null) {
                        starter?.startFromAction(tapAction, view, tapAction.shouldShowOnLockscreen())
                        notifyClick(target, tapAction.id?.toString())
                    } else if (headerAction != null) {
                        val showOnLock = headerAction.extras?.getBoolean("show_on_lockscreen") == true
                        starter?.startFromAction(headerAction, view, showOnLock)
                        notifyClick(target, headerAction.id)
                    }
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Unable to open Smartspace weather action", e)
                }
            }
        }
    }

    private fun canInteract(target: SmartspaceTarget): Boolean =
        screenOn && currentTarget === target &&
            falsingManager?.isFalseTap(FalsingManager.LOW_PENALTY) != true

    private fun notifyClick(target: SmartspaceTarget, actionId: String?) {
        val builder =
            SmartspaceTargetEvent.Builder(SmartspaceTargetEvent.EVENT_TARGET_INTERACTION)
                .setSmartspaceTarget(target)
        if (!actionId.isNullOrEmpty()) {
            builder.setSmartspaceActionId(actionId)
        }
        dataProvider?.eventNotifier?.notifySmartspaceEvent(builder.build())
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    companion object {
        private const val TAG = "UwUWeatherSmartspaceView"
    }
}
