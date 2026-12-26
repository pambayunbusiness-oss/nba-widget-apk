package com.pambayun.nbawidget.widget

import android.content.Context
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.NbaRepository

/**
 * Reloads persisted schedule snapshots and redraws homescreen widgets from disk.
 * Used on process start and widget wake so homescreen lists stay populated from disk.
 */
object WidgetCacheHydrator {

    fun hydrateFromDisk(context: Context) {
        runCatching { NbaRepository.loadScheduleForWidget(context) }
        FootballLeague.values().forEach { league ->
            runCatching { FootballRepository.loadScheduleForWidget(context, league) }
            runCatching { FootballRepository.loadCachedStandings(context, league) }
        }
        runCatching { NbaRepository.loadCachedSeasonResults(context) }
    }

    fun hydrateAndRefreshWidgets(context: Context) {
        hydrateFromDisk(context)
        runCatching {
            WidgetRenderer.updateAllWidgets(
                context = context,
                isSyncing = false,
                forceRefresh = false
            )
        }
        runCatching {
            FootballWidgetRenderer.updateAllFootballWidgets(
                context = context,
                isSyncing = false,
                forceRefresh = false
            )
        }
    }
}
