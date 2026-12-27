package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.pambayun.nbawidget.data.FavoriteTeamPreferences

class FavoriteTeamWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        FavoriteTeamSyncWorker.schedulePeriodic(context)
        FavoriteTeamSyncWorker.enqueueImmediate(context, forceRefresh = true)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        if (appWidgetIds.isEmpty()) return
        WidgetCacheHydrator.hydrateFavoriteTeamFromDisk(context)
        FavoriteTeamWidgetRenderer.updateWidgetsNow(context, forceRefresh = false)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        FavoriteTeamWidgetRenderer.updateWidgetsNow(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        FavoriteTeamPreferences.clearTeams(context, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AppWidgetManager.ACTION_APPWIDGET_DELETED) {
            val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS) ?: intArrayOf()
            FavoriteTeamPreferences.clearTeams(context.applicationContext, ids)
            super.onReceive(context, intent)
            return
        }
        WidgetProviderDispatch.onReceive(
            receiver = this,
            context = context,
            intent = intent,
            refreshAction = ACTION_REFRESH,
            onEnabled = { appContext ->
                FavoriteTeamSyncWorker.schedulePeriodic(appContext)
                FavoriteTeamSyncWorker.enqueueImmediate(appContext, forceRefresh = true)
            },
            onUpdate = { appContext, ids, _ ->
                if (ids.isNotEmpty()) {
                    WidgetCacheHydrator.hydrateFavoriteTeamFromDisk(appContext)
                    FavoriteTeamWidgetRenderer.updateWidgetsNow(appContext, forceRefresh = false)
                }
            },
            onOptionsChanged = { appContext, _ ->
                FavoriteTeamWidgetRenderer.updateWidgetsNow(appContext)
            },
            onRefresh = { appContext ->
                FavoriteTeamSyncWorker.enqueueImmediate(appContext, forceRefresh = true)
                WidgetCacheHydrator.hydrateFavoriteTeamFromDisk(appContext)
                FavoriteTeamWidgetRenderer.updateWidgetsNow(
                    appContext,
                    isSyncing = true,
                    forceRefresh = true
                )
            }
        )
    }

    companion object {
        const val ACTION_REFRESH = "com.pambayun.nbawidget.ACTION_REFRESH_FAVORITE_TEAM"
    }
}
