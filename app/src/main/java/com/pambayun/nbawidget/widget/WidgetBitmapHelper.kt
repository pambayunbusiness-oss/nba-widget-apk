package com.pambayun.nbawidget.widget

import android.graphics.Bitmap

/**
 * Keeps RemoteViews row bitmaps small enough for the widget binder transaction.
 */
object WidgetBitmapHelper {
    private const val MAX_WIDGET_LOGO_PX = 72

    fun forWidgetRow(bitmap: Bitmap?): Bitmap? {
        if (bitmap == null || bitmap.isRecycled) return null
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        if (width <= MAX_WIDGET_LOGO_PX && height <= MAX_WIDGET_LOGO_PX) return bitmap
        return runCatching {
            Bitmap.createScaledBitmap(bitmap, MAX_WIDGET_LOGO_PX, MAX_WIDGET_LOGO_PX, true)
        }.getOrNull() ?: bitmap
    }
}
