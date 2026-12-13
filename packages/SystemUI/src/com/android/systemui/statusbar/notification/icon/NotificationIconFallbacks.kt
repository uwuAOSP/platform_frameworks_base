/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.notification.icon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Environment
import android.util.Base64
import android.util.Log
import android.util.LruCache
import java.io.File
import org.json.JSONArray

/** Monochrome notification masks from the bundled Android Notification Icon Project resources. */
internal class NotificationIconFallbacks private constructor() {
    companion object {
        private var instance: NotificationIconFallbacks? = null

        @Synchronized
        fun getInstance(): NotificationIconFallbacks =
            instance ?: NotificationIconFallbacks().also { instance = it }
    }

    private val encodedIcons: Map<String, String> by lazy {
        runCatching {
            val file = File(Environment.getSystemExtDirectory(), "etc/uwu/anip/notification_icon_fallbacks.json")
            if (!file.isFile) return@lazy emptyMap()
            val data = JSONArray(file.readText())
            buildMap {
                for (i in 0 until data.length()) {
                    val entry = data.optJSONObject(i) ?: continue
                    if (!entry.optBoolean("isEnabled")) continue
                    val name = entry.optString("packageName")
                    val image = entry.optString("iconBitmap")
                    if (name.isNotEmpty() && image.isNotEmpty()) put(name, image)
                }
            }
        }.getOrElse {
            Log.w("NotificationIconFallbacks", "Could not read notification icon table", it)
            emptyMap()
        }
    }
    private val cache = LruCache<String, Icon>(48)

    fun needsFallback(icon: Icon?, context: Context, packageName: String): Boolean =
        NotificationSmallIconUtils.needsLauncherMonochrome(icon, context) ||
            (NotificationSmallIconUtils.isOpaqueBlock(icon, context) &&
                encodedIcons.containsKey(packageName))

    fun getIcon(packageName: String): Icon? {
        cache.get(packageName)?.let { return it }
        val encoded = encodedIcons[packageName] ?: return null
        return runCatching {
            val unpadded = encoded.trim().trimEnd('=')
            val padded = unpadded.padEnd((unpadded.length + 3) / 4 * 4, '=')
            val bytes = Base64.decode(padded, Base64.DEFAULT)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val width = bitmap.width
            val height = bitmap.height
            if (width !in 1..256 || height !in 1..256) return null
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            // Keep the original silhouette. SystemUI applies the display-specific tint.
            if (pixels.none { Color.alpha(it) == 0 } || pixels.none { Color.alpha(it) > 0 }) {
                return null
            }
            for (i in pixels.indices) {
                pixels[i] = Color.argb(Color.alpha(pixels[i]), 255, 255, 255)
            }
            Icon.createWithBitmap(Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888))
                .also { cache.put(packageName, it) }
        }.getOrNull()
    }
}
