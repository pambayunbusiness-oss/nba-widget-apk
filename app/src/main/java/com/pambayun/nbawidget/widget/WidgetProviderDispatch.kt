package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs AppWidgetProvider broadcasts off the main thread with goAsync(), so disk
 * hydrate and RemoteViews work cannot stall the UI or launcher callback.
 *
 * The PendingResult is always finished within [GO_ASYNC_TIMEOUT_MS] so a busy
 * widget thread cannot hold the broadcast past Android's ~10s ANR window.
 * User refresh is posted to the front of the widget queue and is never dropped
 * behind coalesced onUpdate work.
 */
object WidgetProviderDispatch {
    private const val GO_ASYNC_TIMEOUT_MS = 8_000L

    fun onReceive(
        receiver: BroadcastReceiver,
        context: Context,
        intent: Intent,
        refreshAction: String,
        onEnabled: (Context) -> Unit,
        onUpdate: (Context, IntArray, skipSync: Boolean) -> Unit,
        onOptionsChanged: (Context, Int) -> Unit,
        onRefresh: (Context) -> Unit
    ) {
        val pending = receiver.goAsync()
        val finished = AtomicBoolean(false)
        fun finishOnce() {
            if (finished.compareAndSet(false, true)) {
                runCatching { pending.finish() }
            }
        }

        val appContext = context.applicationContext
        val action = intent.action
        val skipSync = intent.getBooleanExtra(NbaWidgetProvider.EXTRA_SKIP_SYNC, false)
        val widgetIds = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: intArrayOf()
        val widgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        val isRefresh = action == refreshAction

        WidgetUpdateDebouncer.handler().postDelayed({ finishOnce() }, GO_ASYNC_TIMEOUT_MS)

        val work = {
            try {
                when (action) {
                    AppWidgetManager.ACTION_APPWIDGET_ENABLED -> onEnabled(appContext)
                    AppWidgetManager.ACTION_APPWIDGET_UPDATE -> {
                        if (widgetIds.isNotEmpty()) {
                            onUpdate(appContext, widgetIds, skipSync)
                        }
                    }
                    AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED -> {
                        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                            onOptionsChanged(appContext, widgetId)
                        }
                    }
                    refreshAction -> onRefresh(appContext)
                }
            } finally {
                finishOnce()
            }
        }

        if (isRefresh) {
            WidgetUpdateDebouncer.postAtFront(work)
        } else {
            WidgetUpdateDebouncer.postSerialized(work)
        }
    }
}
