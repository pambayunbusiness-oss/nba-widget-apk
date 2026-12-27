package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Runs AppWidgetProvider broadcasts off the main thread with goAsync(), so disk
 * hydrate and RemoteViews work cannot stall the UI or launcher callback.
 */
object WidgetProviderDispatch {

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
        val appContext = context.applicationContext
        val action = intent.action
        val skipSync = intent.getBooleanExtra(NbaWidgetProvider.EXTRA_SKIP_SYNC, false)
        val widgetIds = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: intArrayOf()
        val widgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        WidgetUpdateDebouncer.postSerialized {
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
                pending.finish()
            }
        }
    }
}
