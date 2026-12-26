package com.pambayun.nbawidget.widget

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.content.ContextCompat
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballGame
import com.pambayun.nbawidget.data.FootballJsonParser
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballPreferences
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.ui.FootballMatchDetailActivity
import java.util.Locale

class FootballWidgetListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val rawKey = intent.getStringExtra(EXTRA_LEAGUE_KEY)
            ?: intent.data?.host
            ?: FootballLeague.EPL.key
        val league = FootballLeague.fromKey(rawKey)
        return FootballWidgetRemoteViewsFactory(applicationContext, league)
    }

    companion object {
        const val EXTRA_LEAGUE_KEY = "extra_football_league_key"
    }
}

private class FootballWidgetRemoteViewsFactory(
    private val context: Context,
    private val league: FootballLeague
) : RemoteViewsService.RemoteViewsFactory {

    private var games: List<FootballGame> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var favoriteGames: Set<String> = emptySet()
    private var pinnedGames: Set<String> = emptySet()
    private var pinnedClub: String = ""
    private var opacityPct: Int = FootballPreferences.getWidgetOpacity(context)

    override fun onCreate() {
        loadData()
    }

    override fun onDataSetChanged() {
        loadData()
    }

    private fun loadData() {
        favorites = FootballPreferences.getFavoriteClubs(context)
        favoriteGames = FootballPreferences.getFavoriteGames(context)
        pinnedGames = FootballPreferences.getPinnedGames(context, league.key)
        pinnedClub = FootballPreferences.getPinnedClub(context, league.key)
        opacityPct = FootballPreferences.getWidgetOpacity(context)
        val rowLimit = FootballPreferences.getWidgetRowCount(context)
        val cached = FootballRepository.loadCachedSchedule(context, league)
        val rawGames = cached?.games.orEmpty()
        val upcoming = if (rawGames.isNotEmpty()) {
            FootballJsonParser.sortUpcoming(rawGames)
        } else {
            emptyList()
        }
        val recent = FootballJsonParser.sortRecent(cached?.recentResults.orEmpty())
        val upcomingIds = upcoming.map { it.eventId }.toSet()
        val pinnedRecent = recent.filter { game ->
            game.eventId !in upcomingIds && (
                pinnedGames.contains(game.eventId) ||
                    (pinnedClub.isNotBlank() && (
                        game.home.code.equals(pinnedClub, ignoreCase = true) ||
                            game.away.code.equals(pinnedClub, ignoreCase = true)
                        ))
                )
        }
        val ordered = if (upcoming.isNotEmpty()) upcoming + pinnedRecent else recent
        games = WidgetPinOrder.prioritize(
            games = ordered,
            rowLimit = rowLimit,
            eventId = { it.eventId },
            involvesTeam = { game, team ->
                game.home.code.equals(team, ignoreCase = true) ||
                    game.away.code.equals(team, ignoreCase = true)
            },
            pinnedGames = pinnedGames,
            pinnedTeam = pinnedClub
        )
    }

    override fun onDestroy() {
        games = emptyList()
    }

    override fun getCount(): Int = games.size

    override fun getViewAt(position: Int): RemoteViews? {
        val game = games.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.item_widget_football_game)

        val greenColor = ContextCompat.getColor(context, R.color.accent_favorite_green)
        val whiteColor = ContextCompat.getColor(context, R.color.text_primary)
        val homeUpper = game.home.code.uppercase(Locale.US)
        val awayUpper = game.away.code.uppercase(Locale.US)
        val isHomeFav = favorites.contains(homeUpper)
        val isAwayFav = favorites.contains(awayUpper)
        val isPinned = pinnedGames.contains(game.eventId) ||
            (pinnedClub.isNotBlank() && (pinnedClub == homeUpper || pinnedClub == awayUpper))
        val isFavRow = isHomeFav || isAwayFav || favoriteGames.contains(game.eventId) || isPinned

        val rowBgRes = when {
            isFavRow && opacityPct <= 20 -> R.drawable.widget_row_favorite_transparent
            isFavRow && opacityPct <= 55 -> R.drawable.widget_row_favorite_glass
            isFavRow -> R.drawable.widget_pill_favorite
            opacityPct <= 20 -> R.drawable.widget_row_transparent
            opacityPct <= 55 -> R.drawable.widget_row_glass
            else -> R.drawable.widget_row_dark
        }
        views.setInt(R.id.widget_item_root, "setBackgroundResource", rowBgRes)
        views.setViewVisibility(R.id.item_fav_star, if (isFavRow) View.VISIBLE else View.GONE)

        // Football standard order: HOME vs AWAY
        views.setTextViewText(R.id.item_home_code, game.home.code.ifBlank { game.home.shortName.take(3).uppercase(Locale.US) })
        views.setTextViewText(R.id.item_away_code, game.away.code.ifBlank { game.away.shortName.take(3).uppercase(Locale.US) })
        views.setTextColor(R.id.item_home_code, if (isHomeFav) greenColor else whiteColor)
        views.setTextColor(R.id.item_away_code, if (isAwayFav) greenColor else whiteColor)

        val homeBitmap = FootballRepository.getCachedLogoBitmap(context, "${league.key}_${game.home.code}")
        if (homeBitmap != null) {
            views.setImageViewBitmap(R.id.item_home_logo, homeBitmap)
        } else {
            views.setImageViewResource(R.id.item_home_logo, R.drawable.ic_football_team_fallback)
        }

        val awayBitmap = FootballRepository.getCachedLogoBitmap(context, "${league.key}_${game.away.code}")
        if (awayBitmap != null) {
            views.setImageViewBitmap(R.id.item_away_logo, awayBitmap)
        } else {
            views.setImageViewResource(R.id.item_away_logo, R.drawable.ic_football_team_fallback)
        }

        val freshness = com.pambayun.nbawidget.data.FeedStatusHelper.evaluateMatchFreshness(
            rawStatus = game.status,
            startEpoch = game.kickoffEpoch,
            feedUpdatedAtEpoch = game.feedUpdatedAtEpoch,
            explicitFeedStale = game.feedStale,
            fromCache = game.fromCache,
            isBasketball = false
        )
        when (freshness.state) {
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_FRESH -> {
                views.setViewVisibility(R.id.item_home_score, View.VISIBLE)
                views.setViewVisibility(R.id.item_away_score, View.VISIBLE)
                views.setTextViewText(R.id.item_home_score, game.home.score)
                views.setTextViewText(R.id.item_away_score, game.away.score)
                val clockLabel = game.matchClock.ifBlank { game.statusText }
                views.setTextViewText(
                    R.id.item_status_badge,
                    if (clockLabel.isNotBlank()) "LIVE • $clockLabel" else "LIVE"
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_live)
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_STALE -> {
                views.setViewVisibility(R.id.item_home_score, View.VISIBLE)
                views.setViewVisibility(R.id.item_away_score, View.VISIBLE)
                views.setTextViewText(R.id.item_home_score, game.home.score)
                views.setTextViewText(R.id.item_away_score, game.away.score)
                val clockLabel = game.matchClock.ifBlank { game.statusText }
                val prefix = if (game.fromCache) "CACHE" else "STALE"
                views.setTextViewText(
                    R.id.item_status_badge,
                    if (clockLabel.isNotBlank()) "$prefix • $clockLabel" else prefix
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_stale)
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.FINAL -> {
                views.setViewVisibility(R.id.item_home_score, View.VISIBLE)
                views.setViewVisibility(R.id.item_away_score, View.VISIBLE)
                views.setTextViewText(R.id.item_home_score, game.home.score)
                views.setTextViewText(R.id.item_away_score, game.away.score)
                views.setTextViewText(R.id.item_status_badge, "FT")
                views.setInt(
                    R.id.item_status_badge,
                    "setBackgroundResource",
                    if (opacityPct <= 55) R.drawable.widget_badge_transparent else R.drawable.widget_badge_final
                )
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_PAST_KICKOFF_STALE -> {
                views.setViewVisibility(R.id.item_home_score, View.GONE)
                views.setViewVisibility(R.id.item_away_score, View.GONE)
                val base = game.kickoffTimeShortWib.ifBlank { game.kickoffWib.ifBlank { "WIB" } }
                views.setTextViewText(R.id.item_status_badge, "CACHE • $base")
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_stale)
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_UPCOMING -> {
                views.setViewVisibility(R.id.item_home_score, View.GONE)
                views.setViewVisibility(R.id.item_away_score, View.GONE)
                views.setTextViewText(
                    R.id.item_status_badge,
                    game.kickoffWib.ifBlank { game.kickoffTimeWib }
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_transparent)
            }
        }

        val fillInIntent = Intent().apply {
            putExtra(FootballMatchDetailActivity.EXTRA_EVENT_ID, game.eventId)
            putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_KEY, league.key)
            putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_NAME, game.leagueName.ifBlank { league.displayName })
            putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_LOGO, game.leagueLogoUrl)
            putExtra(FootballMatchDetailActivity.EXTRA_HOME_CODE, game.home.code)
            putExtra(FootballMatchDetailActivity.EXTRA_HOME_NAME, game.home.name)
            putExtra(FootballMatchDetailActivity.EXTRA_HOME_LOGO, game.home.logo)
            putExtra(FootballMatchDetailActivity.EXTRA_HOME_SCORE, game.home.score)
            putExtra(FootballMatchDetailActivity.EXTRA_AWAY_CODE, game.away.code)
            putExtra(FootballMatchDetailActivity.EXTRA_AWAY_NAME, game.away.name)
            putExtra(FootballMatchDetailActivity.EXTRA_AWAY_LOGO, game.away.logo)
            putExtra(FootballMatchDetailActivity.EXTRA_AWAY_SCORE, game.away.score)
            putExtra(FootballMatchDetailActivity.EXTRA_STATUS, game.status)
            putExtra(FootballMatchDetailActivity.EXTRA_STATUS_TEXT, game.statusText.ifBlank { game.kickoffWib })
            putExtra(FootballMatchDetailActivity.EXTRA_VENUE, game.venue)
            putExtra(FootballMatchDetailActivity.EXTRA_ROUND, game.round)
        }
        views.setOnClickFillInIntent(R.id.widget_item_root, fillInIntent)
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false
}
