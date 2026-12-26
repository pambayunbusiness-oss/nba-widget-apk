package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

/**
 * Coalesces [AppWidgetManager.notifyAppWidgetViewDataChanged] calls so rapid in-app
 * refreshes and multi-league widget redraws cannot flood Binder/IPC or trigger ANR.
 */
object WidgetUpdateDebouncer {
    private const val DELAY_MS = 400L
    private val handler = Handler(Looper.getMainLooper())
    private val pending = ConcurrentHashMap<String, Runnable>()

    fun notifyViewDataChanged(
        manager: AppWidgetManager,
        widgetIds: IntArray,
        viewId: Int,
        key: String
    ) {
        if (widgetIds.isEmpty()) return
        val idsCopy = widgetIds.copyOf()
        pending.remove(key)?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            pending.remove(key)
            runCatching {
                @Suppress("DEPRECATION")
                manager.notifyAppWidgetViewDataChanged(idsCopy, viewId)
            }
        }
        pending[key] = runnable
        handler.postDelayed(runnable, DELAY_MS)
    }
}
