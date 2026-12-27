package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.pambayun.nbawidget.data.FootballLeague

class EplWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        FootballSyncWorker.schedulePeriodic(context)
        FootballSyncWorker.enqueueImmediate(context, priorityLeague = FootballLeague.EPL, forceRefresh = true)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        if (appWidgetIds.isEmpty()) return
        WidgetCacheHydrator.hydrateFootballFromDisk(context, FootballLeague.EPL)
        FootballWidgetRenderer.updateLeagueWidgetsNow(context, FootballLeague.EPL, forceRefresh = false)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        FootballWidgetRenderer.updateLeagueWidgetsNow(context, FootballLeague.EPL)
    }

    override fun onReceive(context: Context, intent: Intent) {
        WidgetProviderDispatch.onReceive(
            receiver = this,
            context = context,
            intent = intent,
            refreshAction = ACTION_REFRESH,
            onEnabled = { appContext ->
                FootballSyncWorker.schedulePeriodic(appContext)
                FootballSyncWorker.enqueueImmediate(
                    appContext,
                    priorityLeague = FootballLeague.EPL,
                    forceRefresh = true
                )
            },
            onUpdate = { appContext, ids, _ ->
                if (ids.isNotEmpty()) {
                    WidgetCacheHydrator.hydrateFootballFromDisk(appContext, FootballLeague.EPL)
                    FootballWidgetRenderer.updateLeagueWidgetsNow(
                        appContext,
                        FootballLeague.EPL,
                        forceRefresh = false
                    )
                }
            },
            onOptionsChanged = { appContext, _ ->
                FootballWidgetRenderer.updateLeagueWidgetsNow(appContext, FootballLeague.EPL)
            },
            onRefresh = { appContext ->
                FootballSyncWorker.enqueueImmediate(
                    appContext,
                    priorityLeague = FootballLeague.EPL,
                    forceRefresh = true
                )
                WidgetCacheHydrator.hydrateFootballFromDisk(appContext, FootballLeague.EPL)
                FootballWidgetRenderer.updateLeagueWidgetsNow(
                    appContext,
                    FootballLeague.EPL,
                    isSyncing = true,
                    forceRefresh = true
                )
            }
        )
    }

    companion object {
        const val ACTION_REFRESH = "com.pambayun.nbawidget.ACTION_REFRESH_EPL"
    }
}
