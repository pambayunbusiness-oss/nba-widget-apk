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
        if (WidgetPresence.hasNbaWidgets(context)) {
            runCatching {
                val feed = NbaRepository.loadScheduleForWidget(context)
                if (feed != null && (feed.games.isNotEmpty() || feed.playoffs.isNotEmpty())) {
                    NbaRepository.persistScheduleForWidget(context, feed)
                }
            }
            runCatching { NbaRepository.loadCachedSeasonResults(context) }
        }
        FootballLeague.values().forEach { league ->
            if (!WidgetPresence.hasFootballWidgets(context, league)) return@forEach
            runCatching {
                val feed = FootballRepository.loadScheduleForWidget(context, league)
                if (feed != null && (feed.games.isNotEmpty() || feed.recentResults.isNotEmpty())) {
                    FootballRepository.persistScheduleForWidget(context, league, feed)
                }
            }
            runCatching { FootballRepository.loadCachedStandings(context, league) }
        }
    }

    fun hydrateAndRefreshWidgets(context: Context) {
        if (!WidgetPresence.hasAnyWidgets(context)) return
        hydrateFromDisk(context)
        if (WidgetPresence.hasNbaWidgets(context)) {
            runCatching {
                WidgetRenderer.updateAllWidgets(
                    context = context,
                    isSyncing = false,
                    forceRefresh = false
                )
            }
        }
        if (WidgetPresence.hasAnyFootballWidgets(context)) {
            runCatching {
                FootballWidgetRenderer.updateAllFootballWidgets(
                    context = context,
                    isSyncing = false,
                    forceRefresh = false
                )
            }
        }
    }
}
