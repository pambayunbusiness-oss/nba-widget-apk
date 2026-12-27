package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.pambayun.nbawidget.data.FootballLeague

class UclWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        FootballSyncWorker.schedulePeriodic(context)
        FootballSyncWorker.enqueueImmediate(context, priorityLeague = FootballLeague.UCL, forceRefresh = true)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        if (appWidgetIds.isEmpty()) return
        WidgetCacheHydrator.hydrateFootballFromDisk(context, FootballLeague.UCL)
        FootballWidgetRenderer.updateLeagueWidgetsNow(context, FootballLeague.UCL, forceRefresh = false)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        FootballWidgetRenderer.updateLeagueWidgetsNow(context, FootballLeague.UCL)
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
                    priorityLeague = FootballLeague.UCL,
                    forceRefresh = true
                )
            },
            onUpdate = { appContext, ids, _ ->
                if (ids.isNotEmpty()) {
                    WidgetCacheHydrator.hydrateFootballFromDisk(appContext, FootballLeague.UCL)
                    FootballWidgetRenderer.updateLeagueWidgetsNow(
                        appContext,
                        FootballLeague.UCL,
                        forceRefresh = false
                    )
                }
            },
            onOptionsChanged = { appContext, _ ->
                FootballWidgetRenderer.updateLeagueWidgetsNow(appContext, FootballLeague.UCL)
            },
            onRefresh = { appContext ->
                FootballSyncWorker.enqueueImmediate(
                    appContext,
                    priorityLeague = FootballLeague.UCL,
                    forceRefresh = true
                )
                WidgetCacheHydrator.hydrateFootballFromDisk(appContext, FootballLeague.UCL)
                FootballWidgetRenderer.updateLeagueWidgetsNow(
                    appContext,
                    FootballLeague.UCL,
                    isSyncing = true,
                    forceRefresh = true
                )
            }
        )
    }

    companion object {
        const val ACTION_REFRESH = "com.pambayun.nbawidget.ACTION_REFRESH_UCL"
    }
}
