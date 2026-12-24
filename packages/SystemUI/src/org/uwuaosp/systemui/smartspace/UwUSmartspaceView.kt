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
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Parcelable
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.android.internal.graphics.ColorUtils
import com.android.systemui.plugins.BcSmartspaceConfigPlugin
import com.android.systemui.plugins.BcSmartspaceDataPlugin
import com.android.systemui.plugins.BcSmartspaceDataPlugin.SmartspaceTargetListener
import com.android.systemui.plugins.BcSmartspaceDataPlugin.SmartspaceView
import com.android.systemui.plugins.FalsingManager
import com.android.systemui.res.R
import com.android.systemui.shared.R as sharedR
import kotlin.math.abs

/**
 * Thin Smartspace host view for SystemUI.
 *
 * Renders SmartspaceTarget.remoteViews directly (giving full UI control to
 * org.uwuaosp.intelligence and community Smartspacer), and falls back to a clean
 * icon + title + subtitle layout for standard SmartspaceTarget payloads (e.g. AiAi).
 */
class UwUSmartspaceView(
    context: Context,
) : LinearLayout(context), SmartspaceView, SmartspaceTargetListener {

    private var dataProvider: BcSmartspaceDataPlugin? = null
    private var falsingManager: FalsingManager? = null
    private var bgHandler: Handler? = null
    private var uiSurface: String = BcSmartspaceDataPlugin.UI_SURFACE_LOCK_SCREEN_AOD

    private var primaryTextColor: Int = Color.WHITE
    private var dozeAmount: Float = 0f
    private var targets: List<SmartspaceTarget> = emptyList()
    private var mediaTarget: SmartspaceTarget? = null
    private var isRegistered = false
    private var dotPosition = 0f
    private var describedPage = -1
    private var screenOn = true
    private var surfaceActive = false
    private var reportedTarget: SmartspaceTarget? = null
    private var pendingItems: List<SmartspaceTarget>? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var pagingTouch = false
    private var pagingDirectionDecided = false
    private var pagingDownX = 0f
    private var pagingDownY = 0f

    private val pager: ViewPager2
    private val recyclerView: RecyclerView
    private val dotContainer: LinearLayout
    private val adapter = CardAdapter()
    private val applyPendingUpdate = Runnable { applyPendingItems() }

    init {
        orientation = VERTICAL
        clipChildren = false
        id = sharedR.id.bc_smartspace_view
        clipToPadding = false
        layoutParams =
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )

        pager =
            ViewPager2(context).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                orientation = ViewPager2.ORIENTATION_HORIZONTAL
                offscreenPageLimit = 1
                adapter = this@UwUSmartspaceView.adapter
                registerOnPageChangeCallback(
                    object : ViewPager2.OnPageChangeCallback() {
                        override fun onPageScrolled(
                            position: Int,
                            positionOffset: Float,
                            positionOffsetPixels: Int,
                        ) {
                            dotPosition = position + positionOffset
                            updateDots()
                        }

                        override fun onPageScrollStateChanged(state: Int) {
                            if (state == ViewPager2.SCROLL_STATE_IDLE) {
                                dotPosition = this@apply.currentItem.toFloat()
                                updateDots()
                                scheduleCardUpdate()
                                updateReportedTarget()
                            }
                        }

                        override fun onPageSelected(position: Int) {
                            if (this@apply.scrollState == ViewPager2.SCROLL_STATE_IDLE) {
                                updateReportedTarget()
                            }
                        }
                    }
                )
            }
        recyclerView = pager.getChildAt(0) as RecyclerView
        recyclerView.itemAnimator = null

        dotContainer =
            LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                setPaddingRelative(dp(2), dp(8), 0, dp(8))
                visibility = View.GONE
            }

        addView(pager)
        addView(dotContainer)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isRegistered) {
            dataProvider?.registerListener(this)
            isRegistered = true
        }
    }

    override fun onDetachedFromWindow() {
        finishPagingTouch()
        setSurfaceActive(false)
        removeCallbacks(applyPendingUpdate)
        super.onDetachedFromWindow()
        if (isRegistered) {
            dataProvider?.unregisterListener(this)
            isRegistered = false
        }
        targets = emptyList()
        mediaTarget = null
        rebuildItems()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishPagingTouch()
                if (
                    adapter.itemCount > 1 && pager.visibility == View.VISIBLE &&
                        event.x >= pager.left && event.x < pager.right &&
                        event.y >= pager.top && event.y < pager.bottom
                ) {
                    pagingDownX = event.x
                    pagingDownY = event.y
                    pagingTouch = true
                    // The host Compose scene and ViewPager2 both recognize horizontal drags.
                    // Claim the stream on down so AndroidView delivers moves to the pager first.
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pagingTouch && !pagingDirectionDecided) {
                    val dx = abs(event.x - pagingDownX)
                    val dy = abs(event.y - pagingDownY)
                    if (maxOf(dx, dy) > touchSlop) {
                        if (dy > dx) {
                            finishPagingTouch()
                        } else {
                            pagingDirectionDecided = true
                        }
                    }
                }
            }
        }

        val handled = super.dispatchTouchEvent(event)
        if (!handled || event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            finishPagingTouch()
        }
        return handled
    }

    private fun finishPagingTouch() {
        if (!pagingTouch) return
        pagingTouch = false
        pagingDirectionDecided = false
        parent?.requestDisallowInterceptTouchEvent(false)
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

    override fun registerConfigProvider(configProvider: BcSmartspaceConfigPlugin) {
        // Thin shell does not depend on Google-specific config flags.
    }

    override fun setPrimaryTextColor(color: Int) {
        if (primaryTextColor == color) return
        primaryTextColor = color
        refreshVisibleColors()
    }

    override fun setUiSurface(uiSurface: String) {
        if (this.uiSurface == uiSurface) return
        this.uiSurface = uiSurface
        updateDozeAlpha()
        refreshVisibleColors()
    }

    override fun setBgHandler(bgHandler: Handler?) {
        this.bgHandler = bgHandler
    }

    override fun setDozeAmount(amount: Float) {
        val clampedAmount = amount.coerceIn(0f, 1f)
        if (dozeAmount == clampedAmount) return
        dozeAmount = clampedAmount
        updateDozeAlpha()
        refreshVisibleColors()
    }

    override fun setScreenOn(screenOn: Boolean) {
        if (this.screenOn == screenOn) return
        this.screenOn = screenOn
        updateReportedTarget()
    }

    internal fun setSurfaceActive(active: Boolean) {
        surfaceActive = active
        updateReportedTarget()
    }

    private fun updateReportedTarget() {
        val selected = adapter.items.getOrNull(pager.currentItem)?.takeIf {
            surfaceActive && screenOn && isAttachedToWindow
        }
        val previous = reportedTarget
        if (previous != null && selected != null && sameCard(previous, selected)) {
            reportedTarget = selected
            return
        }
        reportedTarget = selected
        previous?.let { dispatchEvent(it, SmartspaceTargetEvent.EVENT_TARGET_HIDDEN) }
        selected?.let { dispatchEvent(it, SmartspaceTargetEvent.EVENT_TARGET_SHOWN) }
    }

    override fun setFalsingManager(falsingManager: FalsingManager?) {
        this.falsingManager = falsingManager
    }

    override fun setDnd(image: Drawable?, description: String?) {}

    override fun setNextAlarm(image: Drawable?, description: String?) {}

    override fun setMediaTarget(target: SmartspaceTarget?) {
        mediaTarget = target
        rebuildItems()
    }

    override fun getSelectedPage(): Int = pager.currentItem

    override fun getCurrentCardTopPadding(): Int = 0

    override fun setHorizontalPaddings(horizontalPadding: Int) {
        setPaddingRelative(horizontalPadding, paddingTop, horizontalPadding, paddingBottom)
    }

    override fun onSmartspaceTargetsUpdated(newTargets: List<Parcelable>) {
        targets = newTargets.filterIsInstance<SmartspaceTarget>()
        rebuildItems()
    }

    private fun rebuildItems() {
        val combined =
            buildList {
                addAll(targets)
                mediaTarget?.let { media ->
                    if (none { it.smartspaceTargetId == media.smartspaceTargetId }) {
                        add(media)
                    }
                }
            }
        pendingItems = combined
        if (combined.isEmpty() || adapter.items.any { old ->
                old.isSensitive && combined.none { sameCard(old, it) }
            }
        ) {
            if (!recyclerView.isComputingLayout) {
                applyPendingItems()
                return
            }
            pager.visibility = View.INVISIBLE
        }
        scheduleCardUpdate()
    }

    private fun scheduleCardUpdate() {
        if (pendingItems == null) return
        removeCallbacks(applyPendingUpdate)
        post(applyPendingUpdate)
    }

    private fun applyPendingItems() {
        val next = pendingItems ?: return
        if (recyclerView.isComputingLayout) {
            scheduleCardUpdate()
            return
        }
        val removingPrivateCard = adapter.items.any { old ->
            old.isSensitive && next.none { sameCard(old, it) }
        }
        if (pager.scrollState != ViewPager2.SCROLL_STATE_IDLE &&
            next.isNotEmpty() && !removingPrivateCard) return
        pendingItems = null

        val page = pager.currentItem
        val selected = adapter.items.getOrNull(page)
        adapter.submit(next)
        pager.visibility = View.VISIBLE
        visibility = if (next.isEmpty()) View.GONE else View.VISIBLE
        if (next.isNotEmpty()) {
            val selectedIndex = next.indexOfFirst { selected != null && sameCard(it, selected) }
            val nextPage = if (selectedIndex >= 0) selectedIndex else page.coerceAtMost(next.lastIndex)
            if (nextPage != page) pager.setCurrentItem(nextPage, false)
        }
        dotPosition = pager.currentItem.toFloat()
        rebuildDots(next.size)
        updateDots()
        updateReportedTarget()
    }

    private fun sameCard(old: SmartspaceTarget, new: SmartspaceTarget): Boolean =
        old.smartspaceTargetId == new.smartspaceTargetId &&
            old.userHandle == new.userHandle && old.componentName == new.componentName

    private fun currentTextColor(): Int =
        ColorUtils.blendARGB(primaryTextColor, Color.WHITE, dozeAmount)

    private fun updateDozeAlpha() {
        // Fade the cards, leaving the parent view's alpha to the keyguard transitions.
        val cardAlpha =
            when {
                uiSurface != BcSmartspaceDataPlugin.UI_SURFACE_LOCK_SCREEN_AOD -> 1f
                dozeAmount < DOZE_FADE_POINT -> 1f - dozeAmount / DOZE_FADE_POINT
                else -> (dozeAmount - DOZE_FADE_POINT) / (1f - DOZE_FADE_POINT)
            }
        pager.alpha = cardAlpha
        dotContainer.alpha = cardAlpha
    }

    private fun refreshVisibleColors() {
        for (i in 0 until recyclerView.childCount) {
            val holder = recyclerView.getChildViewHolder(recyclerView.getChildAt(i))
            (holder as? CardAdapter.Holder)?.updateAppearance()
        }
        updateDots()
    }

    private fun rebuildDots(count: Int) {
        if (count == dotContainer.childCount) return
        dotContainer.removeAllViews()
        describedPage = -1
        if (count <= 1) {
            dotContainer.visibility = View.GONE
            dotContainer.contentDescription = null
            return
        }
        dotContainer.visibility = View.VISIBLE
        val size = dp(6)
        val gap = dp(6)
        for (i in 0 until count) {
            val dot =
                View(context).apply {
                    layoutParams =
                        LayoutParams(size, size).apply {
                            if (i > 0) marginStart = gap
                        }
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
                }
            dotContainer.addView(dot)
        }
    }

    private fun updateDots() {
        val activeColor = currentTextColor()
        val inactiveColor = ColorUtils.setAlphaComponent(activeColor, 102)
        for (i in 0 until dotContainer.childCount) {
            val highlight = (1f - abs(i - dotPosition)).coerceAtLeast(0f)
            val dot = dotContainer.getChildAt(i).background as GradientDrawable
            dot.setColor(ColorUtils.blendARGB(inactiveColor, activeColor, highlight))
        }
        val count = dotContainer.childCount
        if (count > 1) {
            val page = (dotPosition + 0.5f).toInt().coerceIn(0, count - 1)
            if (page != describedPage) {
                describedPage = page
                dotContainer.contentDescription =
                    resources.getString(R.string.uwu_smartspace_page_description, page + 1, count)
            }
        }
    }

    private inner class CardAdapter : RecyclerView.Adapter<CardAdapter.Holder>() {
        var items: List<SmartspaceTarget> = emptyList()
            private set

        fun submit(newItems: List<SmartspaceTarget>) {
            val oldItems = items
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = oldItems.size
                override fun getNewListSize() = newItems.size
                override fun areItemsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                    sameCard(oldItems[oldPosition], newItems[newPosition])
                override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                    oldItems[oldPosition] === newItems[newPosition]
            })
            items = newItems
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val container =
                FrameLayout(parent.context).apply {
                    layoutParams =
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                }
            return Holder(container)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val target = items[position]
            val container = holder.container
            container.removeAllViews()
            holder.appearanceUpdates.clear()

            val remoteViews = target.remoteViews
            if (remoteViews != null) {
                try {
                    val action = target.headerAction ?: target.baseAction
                    val inflated = remoteViews.apply(context, container) { view, pending, response ->
                        if (!canInteract(target)) {
                            false
                        } else {
                            val starter = dataProvider?.eventNotifier?.intentStarter
                            val isLocalCardAction = target.componentName.packageName == LOCAL_PROVIDER &&
                                pending == action?.pendingIntent
                            val handled = if (isLocalCardAction && starter != null) {
                                starter.startPendingIntent(view, pending, false)
                                true
                            } else {
                                RemoteViews.startPendingIntent(
                                    view, pending, response.getLaunchOptions(view)
                                )
                            }
                            if (handled) {
                                dispatchEvent(
                                    target, SmartspaceTargetEvent.EVENT_TARGET_INTERACTION, action?.id
                                )
                            }
                            handled
                        }
                    }
                    val textAlphas = mutableMapOf<TextView, Int>()
                    holder.appearanceUpdates += { color, doze ->
                        tintRemoteViewHierarchy(inflated, color, doze, textAlphas)
                    }
                    if (!inflated.hasOnClickListeners()) {
                        bindClick(inflated, target, action = action)
                    }
                    if (target.actionChips.isEmpty()) {
                        container.addView(inflated)
                    } else {
                        container.addView(LinearLayout(context).apply {
                            orientation = VERTICAL
                            addView(inflated)
                            addActionChips(this, target, holder.appearanceUpdates)
                        })
                    }
                    holder.updateAppearance()
                    return
                } catch (e: RuntimeException) {
                    container.removeAllViews()
                    holder.appearanceUpdates.clear()
                    Log.w(TAG, "Failed to inflate Smartspace RemoteViews for ${target.smartspaceTargetId}", e)
                }
            }

            container.addView(buildFallbackCard(target, holder.appearanceUpdates))
            holder.updateAppearance()
        }

        override fun onViewRecycled(holder: Holder) {
            holder.container.removeAllViews()
            holder.appearanceUpdates.clear()
            super.onViewRecycled(holder)
        }

        override fun onViewAttachedToWindow(holder: Holder) {
            super.onViewAttachedToWindow(holder)
            holder.updateAppearance()
        }

        inner class Holder(val container: FrameLayout) : RecyclerView.ViewHolder(container) {
            val appearanceUpdates = mutableListOf<(Int, Float) -> Unit>()

            fun updateAppearance() {
                val color = currentTextColor()
                appearanceUpdates.forEach { it(color, dozeAmount) }
            }
        }
    }

    private fun buildFallbackCard(
        target: SmartspaceTarget,
        appearanceUpdates: MutableList<(Int, Float) -> Unit>,
    ): View {
        val template: BaseTemplateData? = target.templateData
        val headerAction: SmartspaceAction? = target.headerAction
        val baseAction: SmartspaceAction? = target.baseAction

        val primary = template?.primaryItem
        val subtitle = template?.subtitleItem
        val primaryText = primary?.text?.text ?: headerAction?.title ?: baseAction?.title
        val subtitleText = subtitle?.text?.text ?: (headerAction ?: baseAction)?.subtitle
        val legacyIcon = if (template == null) (headerAction ?: baseAction)?.icon else null

        val root =
            LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(dp(16), 0, 0, 0)
                minimumHeight =
                    resources.getDimensionPixelSize(R.dimen.uwu_smartspace_card_min_height)
                layoutParams =
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                    )
            }

        addCardRow(
            root, primaryText, primary?.icon?.icon ?: legacyIcon.takeIf { subtitleText.isNullOrBlank() },
            primary?.icon?.shouldTint() ?: (legacyIcon != null),
            R.style.UwUSmartspaceTitle, appearanceUpdates,
        )
        bindClick(root, target, primary?.tapAction, headerAction ?: baseAction)

        val hideSubtitle =
            headerAction?.extras?.getBoolean("hide_subtitle_on_aod") == true ||
                baseAction?.extras?.getBoolean("hide_subtitle_on_aod") == true
        val secondaryRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val subtitleView = addCardRow(
            secondaryRow, subtitleText,
            subtitle?.icon?.icon ?: legacyIcon.takeUnless { subtitleText.isNullOrBlank() },
            subtitle?.icon?.shouldTint() ?: (legacyIcon != null),
            R.style.UwUSmartspaceSubtitle, appearanceUpdates,
        )
        if (subtitle?.tapAction != null) {
            subtitleView?.let { bindClick(it, target, subtitle.tapAction) }
        }
        val supplementalItem = template?.subtitleSupplementalItem
        val supplementalAction = baseAction.takeIf { template == null && headerAction != null }
        val supplementalView =
            addCardRow(
                secondaryRow,
                supplementalItem?.text?.text ?: supplementalAction?.subtitle,
                supplementalItem?.icon?.icon ?: supplementalAction?.icon,
                supplementalItem?.icon?.shouldTint() ?: (supplementalAction?.icon != null),
                R.style.UwUSmartspaceSubtitle, appearanceUpdates,
            )
        if (supplementalView != null) {
            if (subtitleView != null) {
                (supplementalView.layoutParams as LayoutParams).marginStart = dp(8)
                (subtitleView.layoutParams as LayoutParams).apply {
                    width = 0
                    weight = 1f
                }
            }
            bindClick(supplementalView, target, supplementalItem?.tapAction, supplementalAction)
        }
        if (secondaryRow.childCount > 0) {
            root.addView(
                secondaryRow,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(9)
                },
            )
            if (hideSubtitle) {
                appearanceUpdates += { _, doze ->
                    val visibility =
                        if (uiSurface == BcSmartspaceDataPlugin.UI_SURFACE_LOCK_SCREEN_AOD &&
                            doze >= 1f) View.GONE else View.VISIBLE
                    if (secondaryRow.visibility != visibility) secondaryRow.visibility = visibility
                }
            }
        }
        template?.supplementalLineItem?.let { item ->
            addCardRow(
                root, item.text?.text, item.icon?.icon, item.icon?.shouldTint() == true,
                R.style.UwUSmartspaceSubtitle, appearanceUpdates,
            )?.let {
                (it.layoutParams as LayoutParams).topMargin = dp(4)
                bindClick(it, target, item.tapAction)
            }
        }
        addActionChips(root, target, appearanceUpdates)
        return root
    }

    private fun addActionChips(
        root: LinearLayout,
        target: SmartspaceTarget,
        appearanceUpdates: MutableList<(Int, Float) -> Unit>,
    ) {
        for (action in target.actionChips) {
            addCardRow(
                root, action.title, action.icon, true,
                R.style.UwUSmartspaceSubtitle, appearanceUpdates,
            )?.let {
                (it.layoutParams as LayoutParams).topMargin = dp(9)
                it.setPaddingRelative(dp(10), dp(4), dp(10), dp(4))
                val border = GradientDrawable().apply { cornerRadius = dp(16).toFloat() }
                it.background = border
                appearanceUpdates += { color, _ ->
                    border.setStroke(dp(1), ColorUtils.setAlphaComponent(color, 153))
                }
                bindClick(it, target, action = action)
            }
        }
    }

    private fun addCardRow(
        parent: LinearLayout,
        label: CharSequence?,
        icon: Icon?,
        tint: Boolean,
        textStyle: Int,
        appearanceUpdates: MutableList<(Int, Float) -> Unit>,
    ): View? {
        val drawable = try {
            icon?.loadDrawable(context)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to load Smartspace icon", e)
            null
        }
        if (label.isNullOrBlank() && drawable == null) return null
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (drawable != null) {
            val size = resources.getDimensionPixelSize(R.dimen.uwu_smartspace_icon_size)
            row.addView(ImageView(context).apply {
                layoutParams = LayoutParams(size, size).apply { marginEnd = dp(4) }
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageDrawable(drawable)
                if (tint) appearanceUpdates += { color, _ ->
                    imageTintList = ColorStateList.valueOf(color)
                }
            })
        }
        if (!label.isNullOrBlank()) {
            row.addView(TextView(context, null, 0, textStyle).apply {
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                text = label
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                appearanceUpdates += { color, doze ->
                    setTextColor(color)
                    applySmartspaceShadow(this, doze)
                }
            })
        }
        parent.addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        return row
    }

    private fun bindClick(
        view: View,
        target: SmartspaceTarget,
        tapAction: TapAction? = null,
        action: SmartspaceAction? = null,
    ) {
        if (tapAction == null && action == null) return
        view.setOnClickListener {
            if (!canInteract(target)) return@setOnClickListener
            val starter = dataProvider?.eventNotifier?.intentStarter
            val actionId = tapAction?.id?.toString() ?: action?.id
            val eventOnly = target.featureType == SmartspaceTarget.FEATURE_FLASHLIGHT &&
                actionId == FLASHLIGHT_ACTION_ID
            try {
                if (!eventOnly && starter != null) {
                    val showOnLock = tapAction?.shouldShowOnLockscreen()
                        ?: (action?.extras?.getBoolean("show_on_lockscreen") == true)
                    val intent = if (tapAction != null) tapAction.intent else action?.intent
                    val pending = if (tapAction != null) tapAction.pendingIntent else action?.pendingIntent
                    if (intent != null &&
                        (intent.selector != null || !intent.filterEquals(EMPTY_INTENT))) {
                        starter.startIntent(it, intent, showOnLock)
                    } else if (pending != null) {
                        starter.startPendingIntent(it, pending, showOnLock)
                    }
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to open Smartspace action $actionId", e)
            }
            dispatchEvent(target, SmartspaceTargetEvent.EVENT_TARGET_INTERACTION, actionId)
        }
    }

    private fun canInteract(target: SmartspaceTarget): Boolean =
        screenOn && (targets.any { it === target } || mediaTarget === target) &&
            falsingManager?.isFalseTap(FalsingManager.LOW_PENALTY) != true

    private fun dispatchEvent(target: SmartspaceTarget, eventType: Int, actionId: String? = null) {
        val builder = SmartspaceTargetEvent.Builder(eventType).setSmartspaceTarget(target)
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
        private const val TAG = "UwUSmartspaceView"
        private const val DOZE_FADE_POINT = 0.36f
        private const val FLASHLIGHT_ACTION_ID = "FLASHLIGHT"
        private const val LOCAL_PROVIDER = "org.uwuaosp.intelligence"
        private val EMPTY_INTENT = Intent()

        internal fun applySmartspaceShadow(textView: TextView, dozeAmount: Float) {
            val alpha = ((1f - dozeAmount) * 140).toInt().coerceIn(0, 140)
            if (alpha > 0) {
                textView.setShadowLayer(2f, 0f, 1f, Color.argb(alpha, 0, 0, 0))
            } else {
                textView.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            }
        }

        internal fun tintRemoteViewHierarchy(
            view: View,
            textColor: Int,
            dozeAmount: Float,
            textAlphas: MutableMap<TextView, Int>? = null,
        ) {
            if (view is TextView) {
                val baseAlpha =
                    textAlphas?.getOrPut(view) { Color.alpha(view.currentTextColor) }
                        ?: Color.alpha(view.currentTextColor)
                val targetAlpha = if (dozeAmount > 0.5f) 255 else baseAlpha.coerceIn(180, 255)
                view.setTextColor(ColorUtils.setAlphaComponent(textColor, targetAlpha))
                applySmartspaceShadow(view, dozeAmount)
            } else if (view is ImageView) {
                view.imageTintList = ColorStateList.valueOf(textColor)
            } else if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    tintRemoteViewHierarchy(view.getChildAt(i), textColor, dozeAmount, textAlphas)
                }
            }
        }
    }
}
