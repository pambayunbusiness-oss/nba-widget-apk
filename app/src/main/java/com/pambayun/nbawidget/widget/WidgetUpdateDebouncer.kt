package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Serializes widget Binder work onto one background thread and coalesces burst
 * redraws / [AppWidgetManager.notifyAppWidgetViewDataChanged] calls per provider key.
 *
 * User-driven refresh must not be dropped: force paths skip coalescing delays and
 * notify immediately. Trailing notifies keep a fixed deadline so XOS update storms
 * cannot postpone [notifyAppWidgetViewDataChanged] forever.
 */
object WidgetUpdateDebouncer {
    private const val RENDER_DELAY_MS = 180L
    private const val NOTIFY_DELAY_MS = 120L
    private const val NOTIFY_MAX_WAIT_MS = 280L

    private val thread = HandlerThread("widget-update").apply { start() }
    private val handler = Handler(thread.looper)
    private val pendingRenders = ConcurrentHashMap<String, Runnable>()
    private val pendingNotifies = ConcurrentHashMap<String, Runnable>()
    private val notifyDeadlines = ConcurrentHashMap<String, Long>()
    private val lastSignatures = ConcurrentHashMap<String, String>()

    fun isWidgetThread(): Boolean = Thread.currentThread() === thread

    fun handler(): Handler = handler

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
        // Never wait past the broadcast ANR window; widget work continues in background.
        runCatching { latch.await(4, TimeUnit.SECONDS) }
    }

    fun postSerialized(block: () -> Unit) {
        if (isWidgetThread()) {
            block()
            return
        }
        handler.post { runCatching { block() } }
    }

    fun postAtFront(block: () -> Unit) {
        if (isWidgetThread()) {
            block()
            return
        }
        handler.postAtFrontOfQueue { runCatching { block() } }
    }

    fun scheduleRender(key: String, immediate: Boolean = false, block: () -> Unit) {
        pendingRenders.remove(key)?.let { handler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingRenders.remove(key)
            runCatching { block() }
        }
        pendingRenders[key] = runnable
        if (immediate) {
            if (isWidgetThread()) {
                runnable.run()
            } else {
                handler.postAtFrontOfQueue(runnable)
            }
        } else {
            handler.postDelayed(runnable, RENDER_DELAY_MS)
        }
    }

    fun cancelRender(key: String) {
        pendingRenders.remove(key)?.let { handler.removeCallbacks(it) }
    }

    fun notifyViewDataChanged(
        manager: AppWidgetManager,
        widgetIds: IntArray,
        viewId: Int,
        key: String,
        immediate: Boolean = false
    ) {
        if (widgetIds.isEmpty()) return
        val idsCopy = widgetIds.copyOf()
        val fire = Runnable {
            pendingNotifies.remove(key)
            notifyDeadlines.remove(key)
            runCatching {
                @Suppress("DEPRECATION")
                manager.notifyAppWidgetViewDataChanged(idsCopy, viewId)
            }
        }
        if (immediate) {
            pendingNotifies.remove(key)?.let { handler.removeCallbacks(it) }
            notifyDeadlines.remove(key)
            if (isWidgetThread()) {
                fire.run()
            } else {
                handler.postAtFrontOfQueue(fire)
            }
            return
        }

        val now = SystemClock.uptimeMillis()
        val existingDeadline = notifyDeadlines[key]
        if (existingDeadline != null && pendingNotifies.containsKey(key)) {
            // Keep the original deadline so repeated coalescing cannot starve the list reload.
            return
        }
        pendingNotifies.remove(key)?.let { handler.removeCallbacks(it) }
        val deadline = now + NOTIFY_MAX_WAIT_MS
        notifyDeadlines[key] = deadline
        pendingNotifies[key] = fire
        val delay = minOf(NOTIFY_DELAY_MS, (deadline - now).coerceAtLeast(0L))
        handler.postDelayed(fire, delay)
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
