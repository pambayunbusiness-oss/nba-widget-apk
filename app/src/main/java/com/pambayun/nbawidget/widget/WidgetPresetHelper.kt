package com.pambayun.nbawidget.widget

import android.content.Context
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.SeasonGameSummary

/**
 * Shared widget preset, contrast, and CACHE/LIVE freshness helpers for XOS homescreen widgets.
 */
object WidgetPresetHelper {

    const val PRESET_CUSTOM = "custom"
    const val PRESET_COMPACT_SCORE = "compact_score"
    const val PRESET_LIVE_TICKER = "live_ticker"
    const val PRESET_STANDINGS_PEEK = "standings_peek"

    data class FreshnessBadge(
        val sourceLabel: String,
        val isLive: Boolean,
        val updateTimeLabel: String
    )

    data class NbaStandingPeek(
        val rank: Int,
        val code: String,
        val wins: Int,
        val losses: Int,
        val logo: String
    ) {
        val recordLabel: String get() = "$wins-$losses"
        val winPctLabel: String
            get() {
                val played = wins + losses
                if (played <= 0) return ".000"
                val pct = wins.toDouble() / played.toDouble()
                return String.format(java.util.Locale.US, "%.3f", pct).removePrefix("0")
            }
    }

    fun currentPreset(context: Context): String = NbaPreferences.getWidgetLayoutPreset(context)

    fun isCompactScore(context: Context): Boolean = currentPreset(context) == PRESET_COMPACT_SCORE

    fun isLiveTicker(context: Context): Boolean = currentPreset(context) == PRESET_LIVE_TICKER

    fun isStandingsPeek(context: Context): Boolean = currentPreset(context) == PRESET_STANDINGS_PEEK

    fun usesContrastSafeChrome(context: Context): Boolean {
        val preset = currentPreset(context)
        return preset != PRESET_CUSTOM || NbaPreferences.getWidgetOpacity(context) < 60
    }

    fun resolveFreshness(
        rawUpdatedAt: String,
        updatedAtEpoch: Long,
        fromCache: Boolean,
        isStale: Boolean,
        isSyncing: Boolean,
        isLiveOverride: Boolean
    ): FreshnessBadge {
        val ts = FeedStatusHelper.formatFeedTimestampWib(rawUpdatedAt, updatedAtEpoch, compact = true)
        val updateTime = when {
            isSyncing -> "Memuat..."
            ts.isNotBlank() -> ts
            else -> "Belum sync"
        }
        val live = !isSyncing && !fromCache && !isStale && (isLiveOverride || updatedAtEpoch > 0L || ts.isNotBlank())
        return FreshnessBadge(
            sourceLabel = if (live) "LIVE" else "CACHE",
            isLive = live,
            updateTimeLabel = updateTime
        )
    }

    fun bindFreshnessHeader(
        context: Context,
        views: RemoteViews,
        badge: FreshnessBadge
    ) {
        views.setTextViewText(R.id.widget_freshness_badge, badge.sourceLabel)
        views.setInt(
            R.id.widget_freshness_badge,
            "setBackgroundResource",
            if (badge.isLive) R.drawable.widget_badge_live_feed else R.drawable.widget_badge_cache
        )
        views.setTextColor(
            R.id.widget_freshness_badge,
            ContextCompat.getColor(context, R.color.widget_text_on_contrast)
        )
        views.setTextViewText(R.id.widget_clock_wib, badge.updateTimeLabel)
        views.setTextColor(
            R.id.widget_clock_wib,
            ContextCompat.getColor(context, R.color.widget_text_on_contrast)
        )
        views.setTextColor(
            R.id.widget_title,
            ContextCompat.getColor(context, R.color.widget_text_on_contrast)
        )
        views.setViewVisibility(R.id.widget_status_dot, android.view.View.GONE)
    }

    fun rowBackgroundRes(
        isFavRow: Boolean,
        opacityPct: Int,
        contrastSafe: Boolean
    ): Int {
        val forceContrast = contrastSafe || opacityPct < 60
        return when {
            isFavRow && forceContrast -> R.drawable.widget_row_favorite_contrast
            isFavRow && opacityPct <= 20 -> R.drawable.widget_row_favorite_transparent
            isFavRow && opacityPct <= 55 -> R.drawable.widget_row_favorite_glass
            isFavRow -> R.drawable.widget_pill_favorite
            forceContrast -> R.drawable.widget_row_contrast
            opacityPct <= 20 -> R.drawable.widget_row_transparent
            opacityPct <= 55 -> R.drawable.widget_row_glass
            else -> R.drawable.widget_row_dark
        }
    }

    fun headerBadgeBackground(opacityPct: Int, contrastSafe: Boolean): Int {
        return if (contrastSafe || opacityPct <= 55) {
            R.drawable.widget_badge_contrast
        } else {
            R.drawable.widget_badge_final
        }
    }

    fun sortLiveTickerNba(games: List<com.pambayun.nbawidget.data.ScheduleGame>): List<com.pambayun.nbawidget.data.ScheduleGame> {
        val nowEpoch = FeedStatusHelper.nowEpochSeconds()
        return games.sortedWith { a, b ->
            val fa = FeedStatusHelper.evaluateMatchFreshness(
                a.status, a.tipoffEpoch, a.feedUpdatedAtEpoch, a.feedStale, a.fromCache, true, nowEpoch
            )
            val fb = FeedStatusHelper.evaluateMatchFreshness(
                b.status, b.tipoffEpoch, b.feedUpdatedAtEpoch, b.feedStale, b.fromCache, true, nowEpoch
            )
            val pa = tickerPriority(fa.state)
            val pb = tickerPriority(fb.state)
            if (pa != pb) return@sortedWith pa.compareTo(pb)
            val ea = if (a.tipoffEpoch > 0L) a.tipoffEpoch else Long.MAX_VALUE
            val eb = if (b.tipoffEpoch > 0L) b.tipoffEpoch else Long.MAX_VALUE
            ea.compareTo(eb).takeIf { it != 0 } ?: a.eventId.compareTo(b.eventId)
        }
    }

    fun sortLiveTickerFootball(games: List<com.pambayun.nbawidget.data.FootballGame>): List<com.pambayun.nbawidget.data.FootballGame> {
        val nowEpoch = FeedStatusHelper.nowEpochSeconds()
        return games.sortedWith { a, b ->
            val fa = FeedStatusHelper.evaluateMatchFreshness(
                a.status, a.kickoffEpoch, a.feedUpdatedAtEpoch, a.feedStale, a.fromCache, false, nowEpoch
            )
            val fb = FeedStatusHelper.evaluateMatchFreshness(
                b.status, b.kickoffEpoch, b.feedUpdatedAtEpoch, b.feedStale, b.fromCache, false, nowEpoch
            )
            val pa = tickerPriority(fa.state)
            val pb = tickerPriority(fb.state)
            if (pa != pb) return@sortedWith pa.compareTo(pb)
            val ea = if (a.kickoffEpoch > 0L) a.kickoffEpoch else Long.MAX_VALUE
            val eb = if (b.kickoffEpoch > 0L) b.kickoffEpoch else Long.MAX_VALUE
            ea.compareTo(eb).takeIf { it != 0 } ?: a.eventId.compareTo(b.eventId)
        }
    }

    fun computeNbaStandings(games: List<SeasonGameSummary>): List<NbaStandingPeek> {
        data class Acc(var wins: Int = 0, var losses: Int = 0, var logo: String = "")
        val table = linkedMapOf<String, Acc>()
        games.forEach { game ->
            if (FeedStatusHelper.normalizeStatus(game.status) != FeedStatusHelper.STATUS_FINAL) return@forEach
            val awayScore = game.away.score.toIntOrNull() ?: return@forEach
            val homeScore = game.home.score.toIntOrNull() ?: return@forEach
            if (awayScore == homeScore) return@forEach
            val away = table.getOrPut(game.away.code.uppercase()) { Acc(logo = game.away.logo) }
            val home = table.getOrPut(game.home.code.uppercase()) { Acc(logo = game.home.logo) }
            if (away.logo.isBlank()) away.logo = game.away.logo
            if (home.logo.isBlank()) home.logo = game.home.logo
            if (awayScore > homeScore) {
                away.wins += 1
                home.losses += 1
            } else {
                home.wins += 1
                away.losses += 1
            }
        }
        return table.entries
            .map { (code, acc) ->
                Triple(code, acc, acc.wins.toDouble() / (acc.wins + acc.losses).coerceAtLeast(1))
            }
            .sortedWith(
                compareByDescending<Triple<String, Acc, Double>> { it.third }
                    .thenByDescending { it.second.wins }
                    .thenBy { it.second.losses }
                    .thenBy { it.first }
            )
            .mapIndexed { index, triple ->
                NbaStandingPeek(
                    rank = index + 1,
                    code = triple.first,
                    wins = triple.second.wins,
                    losses = triple.second.losses,
                    logo = triple.second.logo
                )
            }
    }

    private fun tickerPriority(state: FeedStatusHelper.MatchState): Int = when (state) {
        FeedStatusHelper.MatchState.LIVE_FRESH -> 0
        FeedStatusHelper.MatchState.LIVE_STALE -> 1
        FeedStatusHelper.MatchState.PRE_PAST_KICKOFF_STALE -> 2
        FeedStatusHelper.MatchState.PRE_UPCOMING -> 3
        FeedStatusHelper.MatchState.FINAL -> 4
    }
}
