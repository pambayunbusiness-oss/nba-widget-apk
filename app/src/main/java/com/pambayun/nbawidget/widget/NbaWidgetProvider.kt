package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle

class NbaWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        NbaSyncWorker.schedulePeriodic(context)
        NbaSyncWorker.enqueueImmediate(context, forceRefresh = true)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        if (appWidgetIds.isEmpty()) return
        WidgetCacheHydrator.hydrateNbaFromDisk(context)
        WidgetRenderer.updateAllWidgetsNow(context, forceRefresh = false)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        WidgetRenderer.updateAllWidgetsNow(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        WidgetProviderDispatch.onReceive(
            receiver = this,
            context = context,
            intent = intent,
            refreshAction = ACTION_REFRESH,
            onEnabled = { appContext ->
                NbaSyncWorker.schedulePeriodic(appContext)
                NbaSyncWorker.enqueueImmediate(appContext, forceRefresh = true)
            },
            onUpdate = { appContext, ids, _ ->
                if (ids.isNotEmpty()) {
                    WidgetCacheHydrator.hydrateNbaFromDisk(appContext)
                    WidgetRenderer.updateAllWidgetsNow(appContext, forceRefresh = false)
                }
            },
            onOptionsChanged = { appContext, _ ->
                WidgetRenderer.updateAllWidgetsNow(appContext)
            },
            onRefresh = { appContext ->
                NbaSyncWorker.enqueueImmediate(appContext, forceRefresh = true)
                WidgetCacheHydrator.hydrateNbaFromDisk(appContext)
                WidgetRenderer.updateAllWidgetsNow(appContext, isSyncing = true, forceRefresh = true)
            }
        )
    }

    companion object {
        const val ACTION_REFRESH = "com.pambayun.nbawidget.ACTION_REFRESH"
        const val EXTRA_SKIP_SYNC = "com.pambayun.nbawidget.EXTRA_SKIP_SYNC"
    }
}
