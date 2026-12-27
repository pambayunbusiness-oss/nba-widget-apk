package com.pambayun.nbawidget.widget

import android.graphics.Bitmap
import android.util.LruCache
import com.pambayun.nbawidget.data.BitmapSampler
import java.io.File

/**
 * Keeps RemoteViews row bitmaps small enough for the widget binder transaction
 * and reuses scaled copies so getViewAt() does not decode the same logo twice.
 */
object WidgetBitmapHelper {
    private const val MAX_WIDGET_LOGO_PX = 72
    private const val MAX_WIDGET_BG_SIDE_PX = 420

    private val scaledLogoCache = object : LruCache<String, Bitmap>(48) {}
    private val backgroundCache = object : LruCache<String, Bitmap>(8) {}

    fun forWidgetRow(bitmap: Bitmap?): Bitmap? {
        if (bitmap == null || bitmap.isRecycled) return null
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        if (width <= MAX_WIDGET_LOGO_PX && height <= MAX_WIDGET_LOGO_PX) {
            return copyForRemoteViews(bitmap)
        }
        return runCatching {
            Bitmap.createScaledBitmap(bitmap, MAX_WIDGET_LOGO_PX, MAX_WIDGET_LOGO_PX, true)
        }.getOrNull() ?: copyForRemoteViews(bitmap)
    }

    fun cachedLogo(cacheKey: String, loader: () -> Bitmap?): Bitmap? {
        if (cacheKey.isBlank()) return null
        scaledLogoCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
        val loaded = forWidgetRow(loader()) ?: return null
        scaledLogoCache.put(cacheKey, loaded)
        return loaded
    }

    fun decodeLogoFile(file: File): Bitmap? {
        return BitmapSampler.decodeFile(file, MAX_WIDGET_LOGO_PX)
    }

    fun backgroundCacheKey(
        widthDp: Int,
        heightDp: Int,
        colorHex: String,
        opacityPct: Int,
        contrastSafe: Boolean
    ): String = "$widthDp|$heightDp|$colorHex|$opacityPct|$contrastSafe"

    fun cachedBackground(key: String): Bitmap? =
        backgroundCache.get(key)?.takeIf { !it.isRecycled }

    fun rememberBackground(key: String, bitmap: Bitmap) {
        backgroundCache.put(key, bitmap)
    }

    fun widgetBackgroundMaxSidePx(): Int = MAX_WIDGET_BG_SIDE_PX

    fun logoTargetPx(): Int = MAX_WIDGET_LOGO_PX

    private fun copyForRemoteViews(bitmap: Bitmap): Bitmap {
        return runCatching {
            bitmap.copy(bitmap.config ?: Bitmap.Config.ARGB_8888, false)
        }.getOrNull() ?: bitmap
    }
}
