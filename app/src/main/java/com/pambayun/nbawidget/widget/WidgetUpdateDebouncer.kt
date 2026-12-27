package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.os.Handler
import android.os.HandlerThread
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Serializes widget Binder work onto one background thread and coalesces burst
 * redraws / [AppWidgetManager.notifyAppWidgetViewDataChanged] calls per provider key.
 */
object WidgetUpdateDebouncer {
    private const val RENDER_DELAY_MS = 220L
    private const val NOTIFY_DELAY_MS = 280L

    private val thread = HandlerThread("widget-update").apply { start() }
    private val handler = Handler(thread.looper)
    private val pendingRenders = ConcurrentHashMap<String, Runnable>()
    private val pendingNotifies = ConcurrentHashMap<String, Runnable>()
    private val lastSignatures = ConcurrentHashMap<String, String>()

    fun isWidgetThread(): Boolean = Thread.currentThread() === thread

    fun runSerialized(block: () -> Unit) {
        if (isWidgetThread()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        handler.post {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        runCatching { latch.await(12, TimeUnit.SECONDS) }
    }

    fun postSerialized(block: () -> Unit) {
        if (isWidgetThread()) {
            block()
            return
        }
        handler.post { runCatching { block() } }
    }

    fun scheduleRender(key: String, block: () -> Unit) {
        pendingRenders.remove(key)?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingRenders.remove(key)
            runCatching { block() }
        }
        pendingRenders[key] = runnable
        handler.postDelayed(runnable, RENDER_DELAY_MS)
    }

    fun notifyViewDataChanged(
        manager: AppWidgetManager,
        widgetIds: IntArray,
        viewId: Int,
        key: String
    ) {
        if (widgetIds.isEmpty()) return
        val idsCopy = widgetIds.copyOf()
        pendingNotifies.remove(key)?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingNotifies.remove(key)
            runCatching {
                @Suppress("DEPRECATION")
                manager.notifyAppWidgetViewDataChanged(idsCopy, viewId)
            }
        }
        pendingNotifies[key] = runnable
        handler.postDelayed(runnable, NOTIFY_DELAY_MS)
    }

    fun shouldSkip(key: String, signature: String, forceRefresh: Boolean): Boolean {
        if (forceRefresh) return false
        return lastSignatures[key] == signature
    }

    fun rememberSignature(key: String, signature: String) {
        lastSignatures[key] = signature
    }

    fun clearSignature(key: String) {
        lastSignatures.remove(key)
    }
}
