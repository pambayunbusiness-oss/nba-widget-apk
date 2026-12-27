package com.pambayun.nbawidget.widget

import android.content.Context
import android.os.SystemClock
import com.pambayun.nbawidget.data.FavoriteTeamCompetition
import com.pambayun.nbawidget.data.FavoriteTeamScheduleStore
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.NbaRepository
import java.util.concurrent.ConcurrentHashMap

/**
 * Reloads persisted schedule snapshots and redraws homescreen widgets from disk.
 * Used on process start and widget wake so homescreen lists stay populated from disk.
 *
 * Hydration is read-only: writing the snapshot on every onUpdate raced factory reloads
 * and stalled the launcher Binder thread.
 */
object WidgetCacheHydrator {
    private const val HYDRATE_THROTTLE_MS = 750L
    private val lastHydrateAt = ConcurrentHashMap<String, Long>()

    fun hydrateNbaFromDisk(context: Context) {
        if (!WidgetPresence.hasNbaWidgets(context)) return
        if (!shouldHydrate("nba")) return
        runCatching { NbaRepository.loadScheduleForWidget(context) }
        runCatching { NbaRepository.loadCachedSeasonResults(context) }
    }

    fun hydrateFootballFromDisk(context: Context, league: FootballLeague) {
        if (!WidgetPresence.hasFootballWidgets(context, league)) return
        if (!shouldHydrate("football-${league.key}")) return
        runCatching { FootballRepository.loadScheduleForWidget(context, league) }
        runCatching { FootballRepository.loadCachedStandings(context, league) }
    }

    fun hydrateFavoriteTeamFromDisk(context: Context) {
        if (!WidgetPresence.hasFavoriteTeamWidgets(context)) return
        if (!shouldHydrate("favorite-team")) return
        FootballLeague.values().forEach { league ->
            runCatching { FootballRepository.loadScheduleForWidget(context, league) }
        }
        FavoriteTeamCompetition.EXTRA.forEach { competition ->
            runCatching { FavoriteTeamScheduleStore.loadFeed(context, competition) }
        }
    }

    fun hydrateFromDisk(context: Context) {
        hydrateNbaFromDisk(context)
        FootballLeague.values().forEach { league ->
            hydrateFootballFromDisk(context, league)
        }
        hydrateFavoriteTeamFromDisk(context)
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
        if (WidgetPresence.hasFavoriteTeamWidgets(context)) {
            runCatching {
                FavoriteTeamWidgetRenderer.updateWidgets(
                    context = context,
                    isSyncing = false,
                    forceRefresh = false
                )
            }
        }
    }

    private fun shouldHydrate(key: String): Boolean {
        val now = SystemClock.uptimeMillis()
        val previous = lastHydrateAt[key] ?: 0L
        if (now - previous < HYDRATE_THROTTLE_MS) return false
        lastHydrateAt[key] = now
        return true
    }
}
