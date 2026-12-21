/*
 * Copyright (C) 2026 The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.moment.arc

import android.app.ActivityOptions
import android.app.WindowConfiguration
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.res.R
import com.android.systemui.settings.UserTracker
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@SysUISingleton
class MomentArcController
@Inject
constructor(
    private val context: Context,
    private val userTracker: UserTracker,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val maxLifetimeRunnable = Runnable { hide() }
    private var overlayView: MomentArcView? = null
    private var showingAllAppsOnly = false
    private val exitingViews = HashSet<MomentArcView>()
    private var lastWindowManagerErrorLogTime = Long.MIN_VALUE
    private var suppressedWindowManagerErrorCount = 0

    private val packageCallback = object : LauncherApps.Callback() {
        private fun refresh(user: UserHandle) {
            if (isActiveProfile(user.identifier)) overlayView?.invalidateApps()
        }
        override fun onPackageRemoved(packageName: String, user: UserHandle) = refresh(user)
        override fun onPackageAdded(packageName: String, user: UserHandle) = refresh(user)
        override fun onPackageChanged(packageName: String, user: UserHandle) = refresh(user)
        override fun onPackagesAvailable(packageNames: Array<String>, user: UserHandle, replacing: Boolean) = refresh(user)
        override fun onPackagesUnavailable(packageNames: Array<String>, user: UserHandle, replacing: Boolean) = refresh(user)
        override fun onPackagesSuspended(packageNames: Array<String>, user: UserHandle) = refresh(user)
        override fun onPackagesUnsuspended(packageNames: Array<String>, user: UserHandle) = refresh(user)
        override fun onShortcutsChanged(packageName: String, shortcuts: List<ShortcutInfo>, user: UserHandle) = refresh(user)
    }

    init {
        runCatching { launcherApps.registerCallback(packageCallback, mainHandler) }
            .onFailure { Log.w(TAG, "Failed to observe launcher package changes", it) }
    }

    fun showAllApps() = show(isLeft = true, allAppsOnly = true)

    fun onSettingsChanged() {
        if (!isMomentEnabled() || (!showingAllAppsOnly && !isMomentArcEnabled())) {
            hide(immediate = true)
        }
    }

    fun show(
        isLeft: Boolean,
        initialTouchX: Float = -1f,
        initialTouchY: Float = -1f,
        allAppsOnly: Boolean = false,
    ) {
        hide()
        fun enabled() = isMomentEnabled() && (allAppsOnly || isMomentArcEnabled())
        if (!enabled()) {
            Log.w(TAG, "Cannot show Moment UI: disabled, allAppsOnly=$allAppsOnly")
            return
        }

        val view = MomentArcView(context, isLeft, startInAllApps = allAppsOnly)
        val user = userTracker.userHandle
        val innerTargets = getTargetSlots(INNER_RING_TARGETS, INNER_MAX_ICONS - 1)
        val outerTargets = getTargetSlots(OUTER_RING_TARGETS, OUTER_MAX_ICONS)
        val displayedInnerTargets = ArrayList<MomentArcTarget?>()
        val displayedOuterTargets = ArrayList<MomentArcTarget?>()

        innerTargets.forEach { target ->
            val resolved = target?.let(::loadTargetPresentation)
            view.addIcon(resolved?.first, label = resolved?.second)
            displayedInnerTargets.add(if (resolved != null) target else null)
        }
        view.addIcon(
            context.getDrawable(R.drawable.ic_moment_arc_all_apps),
            circularClip = false,
            label = context.getString(R.string.moment_arc_all_apps_title),
            isMore = true,
        )
        outerTargets.forEach { target ->
            val resolved = target?.let(::loadTargetPresentation)
            view.addIcon(resolved?.first, label = resolved?.second)
            displayedOuterTargets.add(if (resolved != null) target else null)
        }

        view.setOnIconLaunchListener { index ->
            if (!enabled() || user != userTracker.userHandle) {
                hide()
                return@setOnIconLaunchListener
            }
            when {
                index < INNER_MAX_ICONS - 1 -> displayedInnerTargets.getOrNull(index)?.let(::launch)
                index == INNER_MAX_ICONS - 1 -> {
                    if (!view.showAllApps()) hide()
                    return@setOnIconLaunchListener
                }
                else -> displayedOuterTargets.getOrNull(index - INNER_MAX_ICONS)?.let(::launch)
            }
            hide()
        }
        view.setOnAllAppsOpenedListener { mainHandler.removeCallbacks(maxLifetimeRunnable) }
        val configuredTargets = momentArcConfiguredTargets(innerTargets, outerTargets)
        view.setAppsLoader {
            withContext(backgroundDispatcher) {
                val userContext = context.createContextAsUser(user, 0)
                val profiles = activeProfiles()
                val arcApps = configuredTargets.mapNotNull { (slot, target) ->
                    currentCoroutineContext().ensureActive()
                    runCatching {
                        val (icon, label) = loadPresentation(target)
                        MomentArcApp("arc:$slot", label, icon, target)
                    }.getOrNull()
                }
                MomentArcApps(
                    arcApps,
                    groupMomentArcApps(loadMomentArcApps(userContext, profiles), userContext.resources.configuration.locales[0]),
                )
            }
        }
        view.setOnAppLaunchListener { target ->
            if (overlayView === view && user == userTracker.userHandle && enabled()) {
                if (launch(target)) {
                    if (!view.animateAppLaunch {
                        if (overlayView === view) hide(immediate = true)
                    }) hide()
                }
            }
        }
        view.setOnDismissListener { hide() }
        if (initialTouchX >= 0f && initialTouchY >= 0f) {
            view.setInitialTouchPoint(initialTouchX, initialTouchY)
        }
        try {
            windowManager.addView(view, MomentArcView.createLayoutParams(directInput = allAppsOnly))
            overlayView = view
            showingAllAppsOnly = allAppsOnly
            if (allAppsOnly) Log.i(TAG, "Attached all-apps window for user=${user.identifier}")
            if (!allAppsOnly) mainHandler.postDelayed(maxLifetimeRunnable, MAX_LIFETIME_MS)
        } catch (e: Exception) {
            logWindowManagerFailure("Failed to add MomentArc view", e)
        }
    }

    fun onTouchCoordinates(x: Float, y: Float, isUp: Boolean, isCancelled: Boolean) {
        if (overlayView?.acceptsGestureBroadcast == false) return
        if (!isMomentArcEnabled() || isCancelled) {
            overlayView?.dispatchTouchCoordinates(x, y, false, true) ?: hide()
            return
        }
        overlayView?.dispatchTouchCoordinates(x, y, isUp, false)
    }

    fun hide(immediate: Boolean = false) {
        mainHandler.removeCallbacks(maxLifetimeRunnable)
        if (immediate) exitingViews.toList().forEach(::removeOverlay)
        val view = overlayView ?: return
        overlayView = null
        if (immediate) removeOverlay(view) else {
            exitingViews.add(view)
            view.animateExit { removeOverlay(view) }
        }
    }

    private fun removeOverlay(view: MomentArcView) {
        exitingViews.remove(view)
        try {
            windowManager.removeView(view)
        } catch (e: Exception) {
            logWindowManagerFailure("Failed to remove MomentArc view", e)
        }
    }

    private fun isMomentEnabled(): Boolean =
        Settings.Secure.getIntForUser(
            context.contentResolver,
            Settings.Secure.MOMENT_ENABLED,
            0,
            userTracker.userId,
        ) != 0

    fun isMomentArcEnabled(): Boolean {
        return isMomentEnabled() &&
            Settings.Secure.getIntForUser(
                context.contentResolver,
                Settings.Secure.MOMENT_ARC_GESTURE_ENABLED,
                1,
                userTracker.userId,
            ) != 0
    }

    private fun loadTargetPresentation(target: MomentArcTarget): Pair<Drawable, String>? =
        runCatching { loadPresentation(target) }
            .onFailure { Log.w(TAG, "Failed to load icon for $target", it) }
            .getOrNull()

    private fun loadPresentation(target: MomentArcTarget): Pair<Drawable, String> {
        val densityDpi = context.resources.displayMetrics.densityDpi
        return when (target) {
            is MomentArcTarget.App -> {
                val userId = resolveUserId(target.userId)
                val activity = launcherApps.getActivityList(target.packageName, UserHandle.of(userId))
                    .firstOrNull()
                if (activity != null) {
                    activity.getBadgedIcon(densityDpi) to activity.label.toString()
                } else {
                    fallbackAppPresentation(target.packageName, userId)
                }
            }
            is MomentArcTarget.Shortcut -> {
                val info = getShortcutInfo(target)
                    ?: return fallbackAppPresentation(target.packageName, target.userId)
                check(info.isEnabled)
                val fallback by lazy { fallbackAppPresentation(target.packageName, target.userId) }
                val icon = launcherApps.getShortcutBadgedIconDrawable(info, densityDpi)
                    ?: fallback.first
                val label = info.shortLabel?.toString()?.takeIf { it.isNotBlank() }
                    ?: info.longLabel?.toString()?.takeIf { it.isNotBlank() }
                    ?: fallback.second
                icon to label
            }
            is MomentArcTarget.Activity -> {
                val activity = launcherApps.getActivityList(
                    target.component.packageName, UserHandle.of(target.userId)
                ).first { it.componentName == target.component }
                activity.getBadgedIcon(densityDpi) to activity.label.toString()
            }
        }
    }

    private fun fallbackAppPresentation(packageName: String, userId: Int): Pair<Drawable, String> {
        val userHandle = UserHandle.of(userId)
        val userContext = context.createContextAsUser(userHandle, 0)
        val packageManager = userContext.packageManager
        val appInfo = packageManager.getApplicationInfo(packageName, 0)
        check(appInfo.enabled)
        val rawIcon = appInfo.loadIcon(packageManager)
        val icon = if (userId != userTracker.userId) {
            packageManager.getUserBadgedIcon(rawIcon, userHandle)
        } else {
            rawIcon
        }
        return icon to appInfo.loadLabel(packageManager).toString()
    }

    private fun launch(target: MomentArcTarget): Boolean {
        val launched = when (target) {
            is MomentArcTarget.App -> launchPackage(target.packageName, resolveUserId(target.userId))
            is MomentArcTarget.Shortcut -> launchShortcut(target)
            is MomentArcTarget.Activity -> runCatching {
                check(isActiveProfile(target.userId))
                check(launcherApps.isActivityEnabled(target.component, UserHandle.of(target.userId)))
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(target.component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                context.startActivityAsUser(intent, momentOptions().toBundle(), UserHandle.of(target.userId))
            }.onFailure { Log.w(TAG, "Failed to launch ${target.component}", it) }.isSuccess
        }
        if (!launched) Toast.makeText(context, R.string.moment_arc_launch_failed, Toast.LENGTH_SHORT).show()
        return launched
    }

    private fun launchPackage(packageName: String, userId: Int): Boolean {
        if (!isActiveProfile(userId)) {
            Log.w(TAG, "Ignoring app target for inactive user=$userId")
            return false
        }
        return runCatching {
            val userHandle = UserHandle.of(userId)
            val activity = launcherApps.getActivityList(packageName, userHandle).firstOrNull()
            val intent = if (activity != null) {
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(activity.componentName)
            } else {
                checkNotNull(
                    context.createContextAsUser(userHandle, 0)
                        .packageManager.getLaunchIntentForPackage(packageName)
                )
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            context.startActivityAsUser(intent, momentOptions().toBundle(), userHandle)
        }.onFailure { Log.w(TAG, "Failed to launch package $packageName for user=$userId", it) }.isSuccess
    }

    private fun launchShortcut(target: MomentArcTarget.Shortcut): Boolean {
        if (!isActiveProfile(target.userId)) {
            Log.w(TAG, "Ignoring shortcut target for an inactive user=${target.userId}")
            return false
        }
        val options = momentOptions().apply { setApplyMultipleTaskFlagForShortcut(true) }
        return runCatching {
            check(getShortcutInfo(target)?.isEnabled == true)
            launcherApps.startShortcut(
                target.packageName,
                target.shortcutId,
                null,
                options.toBundle(),
                UserHandle.of(target.userId),
            )
        }.onFailure {
            Log.w(TAG, "Failed to launch shortcut ${target.packageName}/${target.shortcutId}", it)
        }.isSuccess
    }

    private fun momentOptions() =
        ActivityOptions.makeBasic().apply {
            setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_MOMENT)
            setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            )
        }

    private fun getTargetSlots(key: String, slotCount: Int): List<MomentArcTarget?> {
        val entries = Settings.System.getStringForUser(context.contentResolver, key, userTracker.userId)
            .orEmpty()
            .split(ENTRY_SEPARATOR)
        return List(slotCount) { index ->
            entries.getOrNull(index)?.takeUnless { it.trim() == EMPTY_TARGET }?.let(::parseTarget)
        }
    }

    private fun parseTarget(rawEntry: String): MomentArcTarget? {
        val entry = rawEntry.trim()
        if (entry.isBlank()) return null
        if (!entry.startsWith(APP_PREFIX) && !entry.startsWith(SHORTCUT_PREFIX)) {
            return MomentArcTarget.App(entry, userTracker.userId)
        }
        if (entry.startsWith(APP_PREFIX)) {
            val parts = entry.split(FIELD_SEPARATOR, limit = 3)
            return when (parts.size) {
                3 -> {
                    val userId = parts[1].toIntOrNull() ?: return null
                    val packageName = Uri.decode(parts[2]).trim()
                    if (packageName.isBlank() || !isActiveProfile(userId)) null
                    else MomentArcTarget.App(packageName, userId)
                }
                2 -> Uri.decode(parts[1]).trim().takeIf(String::isNotBlank)
                    ?.let { MomentArcTarget.App(it, userTracker.userId) }
                else -> null
            }
        }
        val parts = entry.split(FIELD_SEPARATOR, limit = 4)
        if (parts.size !in 3..4) return malformedShortcut(entry)
        val explicitUser = parts.size == 4
        val userId = if (explicitUser) parts[1].toIntOrNull() else userTracker.userId
        val packageName = Uri.decode(parts[if (explicitUser) 2 else 1]).trim()
        val shortcutId = Uri.decode(parts[if (explicitUser) 3 else 2]).trim()
        if (userId == null || packageName.isBlank() || shortcutId.isBlank()) {
            return malformedShortcut(entry)
        }
        if (!isActiveProfile(userId)) {
            Log.w(TAG, "Ignoring MomentArc shortcut target for an inactive user=$userId")
            return null
        }
        return MomentArcTarget.Shortcut(packageName, shortcutId, userId)
    }

    private fun resolveUserId(userId: Int): Int =
        if (userId == UserHandle.USER_CURRENT) userTracker.userId else userId

    private fun activeProfiles(): List<UserHandle> =
        userTracker.userProfiles.map { it.userHandle }.ifEmpty { listOf(userTracker.userHandle) }

    private fun isActiveProfile(userId: Int): Boolean =
        userId == userTracker.userId || userTracker.userProfiles.any { it.id == userId }

    private fun malformedShortcut(entry: String): MomentArcTarget? {
        Log.w(TAG, "Ignoring malformed MomentArc shortcut entry: $entry")
        return null
    }

    private fun getShortcutInfo(target: MomentArcTarget.Shortcut): ShortcutInfo? =
        queryShortcut(target, LauncherApps.ShortcutQuery.FLAG_MATCH_ALL_KINDS_WITH_ALL_PINNED)
            ?: queryShortcut(target, LauncherApps.ShortcutQuery.FLAG_MATCH_ALL_KINDS)

    private fun queryShortcut(target: MomentArcTarget.Shortcut, flags: Int): ShortcutInfo? =
        runCatching {
            launcherApps.getShortcuts(
                LauncherApps.ShortcutQuery()
                    .setPackage(target.packageName)
                    .setShortcutIds(listOf(target.shortcutId))
                    .setQueryFlags(flags),
                UserHandle.of(target.userId),
            )
        }.onFailure {
            Log.w(TAG, "Failed to query shortcut ${target.packageName}/${target.shortcutId}", it)
        }.getOrNull()?.firstOrNull()

    private fun currentUserContext() = context.createContextAsUser(userTracker.userHandle, 0)

    @Synchronized
    private fun logWindowManagerFailure(message: String, error: Exception) {
        val now = SystemClock.elapsedRealtime()
        if (lastWindowManagerErrorLogTime != Long.MIN_VALUE &&
            now - lastWindowManagerErrorLogTime < WINDOW_MANAGER_ERROR_LOG_INTERVAL_MS
        ) {
            suppressedWindowManagerErrorCount++
            return
        }
        val suffix = if (suppressedWindowManagerErrorCount > 0) {
            " ($suppressedWindowManagerErrorCount similar failures suppressed)"
        } else ""
        Log.w(TAG, message + suffix, error)
        lastWindowManagerErrorLogTime = now
        suppressedWindowManagerErrorCount = 0
    }

    private companion object {
        const val TAG = "MomentArc"
        const val WINDOW_MANAGER_ERROR_LOG_INTERVAL_MS = 30_000L
        const val MAX_LIFETIME_MS = 10_000L
        const val INNER_MAX_ICONS = MomentArcGeometry.INNER_COUNT
        const val OUTER_MAX_ICONS = MomentArcGeometry.OUTER_COUNT
        const val ENTRY_SEPARATOR = "|"
        const val APP_PREFIX = "app:"
        const val SHORTCUT_PREFIX = "shortcut:"
        const val EMPTY_TARGET = "empty:"
        const val FIELD_SEPARATOR = ":"
        const val INNER_RING_TARGETS = "moment_arc_selected_targets"
        const val OUTER_RING_TARGETS = "moment_arc_outer_ring_selected_targets"
    }
}
