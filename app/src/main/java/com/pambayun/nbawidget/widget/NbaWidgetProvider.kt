package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle

class NbaWidgetProvider : AppWidgetProvider() {

    private var skipNextSync = false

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
        WidgetCacheHydrator.hydrateFromDisk(context)
        WidgetRenderer.updateAllWidgets(context, forceRefresh = !skipNextSync)
        if (!skipNextSync) {
            NbaSyncWorker.enqueueImmediate(context, forceRefresh = true)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        WidgetRenderer.updateAllWidgets(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        skipNextSync = intent.getBooleanExtra(EXTRA_SKIP_SYNC, false)
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            WidgetRenderer.updateAllWidgets(context, isSyncing = true, forceRefresh = true)
            NbaSyncWorker.enqueueImmediate(context, forceRefresh = true)
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.pambayun.nbawidget.ACTION_REFRESH"
        const val EXTRA_SKIP_SYNC = "com.pambayun.nbawidget.EXTRA_SKIP_SYNC"
    }
}
