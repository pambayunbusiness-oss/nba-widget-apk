package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.pambayun.nbawidget.data.FootballLeague

class SerieAWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        FootballSyncWorker.schedulePeriodic(context)
        FootballSyncWorker.enqueueImmediate(context)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        FootballWidgetRenderer.updateLeagueWidgets(context, FootballLeague.SERIE_A)
        FootballSyncWorker.enqueueImmediate(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        FootballWidgetRenderer.updateLeagueWidgets(context, FootballLeague.SERIE_A)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            FootballWidgetRenderer.updateLeagueWidgets(context, FootballLeague.SERIE_A)
            FootballSyncWorker.enqueueImmediate(context)
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.pambayun.nbawidget.ACTION_REFRESH_SERIEA"
    }
}
