package com.pambayun.nbawidget.widget

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.content.ContextCompat
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleGame
import com.pambayun.nbawidget.ui.MatchDetailActivity

class NbaWidgetListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return NbaWidgetRemoteViewsFactory(applicationContext)
    }
}

private class NbaWidgetRemoteViewsFactory(
    private val context: Context
) : RemoteViewsService.RemoteViewsFactory {

    private var games: List<ScheduleGame> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var favoriteGames: Set<String> = emptySet()
    private var pinnedGames: Set<String> = emptySet()
    private var pinnedTeam: String = ""
    private var opacityPct: Int = NbaPreferences.DEFAULT_WIDGET_OPACITY

    override fun onCreate() {
        loadData()
    }

    override fun onDataSetChanged() {
        loadData()
    }

    private fun loadData() {
        favorites = NbaPreferences.getFavoriteTeams(context)
        favoriteGames = NbaPreferences.getFavoriteGames(context)
        pinnedGames = NbaPreferences.getPinnedGames(context)
        pinnedTeam = NbaPreferences.getPinnedTeam(context)
        opacityPct = NbaPreferences.getWidgetOpacity(context)
        val rowLimit = NbaPreferences.getWidgetRowCount(context)
        val cached = NbaRepository.loadCachedSchedule(context)
        val ordered = com.pambayun.nbawidget.data.NbaJsonParser.sortChronological(cached?.games.orEmpty())
        games = WidgetPinOrder.prioritize(
            games = ordered,
            rowLimit = rowLimit,
            eventId = { it.eventId },
            involvesTeam = { game, team ->
                game.away.code.equals(team, ignoreCase = true) ||
                    game.home.code.equals(team, ignoreCase = true)
            },
            pinnedGames = pinnedGames,
            pinnedTeam = pinnedTeam
        )
    }

    override fun onDestroy() {
        games = emptyList()
    }

    override fun getCount(): Int = games.size

    override fun getViewAt(position: Int): RemoteViews? {
        val game = games.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.item_widget_game)

        val greenColor = ContextCompat.getColor(context, R.color.accent_favorite_green)
        val whiteColor = ContextCompat.getColor(context, R.color.text_primary)
        val awayUpper = game.away.code.uppercase()
        val homeUpper = game.home.code.uppercase()
        val isAwayFav = favorites.contains(awayUpper)
        val isHomeFav = favorites.contains(homeUpper)
        val isPinned = pinnedGames.contains(game.eventId) ||
            (pinnedTeam.isNotBlank() && (pinnedTeam == awayUpper || pinnedTeam == homeUpper))
        val isFavRow = isAwayFav || isHomeFav || favoriteGames.contains(game.eventId) || isPinned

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

        views.setTextViewText(R.id.item_away_code, game.away.code)
        views.setTextViewText(R.id.item_home_code, game.home.code)
        views.setTextColor(R.id.item_away_code, if (isAwayFav) greenColor else whiteColor)
        views.setTextColor(R.id.item_home_code, if (isHomeFav) greenColor else whiteColor)

        val awayBitmap = NbaRepository.getCachedLogoBitmap(context, game.away.code)
        if (awayBitmap != null) {
            views.setImageViewBitmap(R.id.item_away_logo, awayBitmap)
        } else {
            views.setImageViewResource(R.id.item_away_logo, R.drawable.ic_nba_logo_fallback)
        }

        val homeBitmap = NbaRepository.getCachedLogoBitmap(context, game.home.code)
        if (homeBitmap != null) {
            views.setImageViewBitmap(R.id.item_home_logo, homeBitmap)
        } else {
            views.setImageViewResource(R.id.item_home_logo, R.drawable.ic_nba_logo_fallback)
        }

        val freshness = com.pambayun.nbawidget.data.FeedStatusHelper.evaluateMatchFreshness(
            rawStatus = game.status,
            startEpoch = game.tipoffEpoch,
            feedUpdatedAtEpoch = game.feedUpdatedAtEpoch,
            explicitFeedStale = game.feedStale,
            fromCache = game.fromCache,
            isBasketball = true
        )
        when (freshness.state) {
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_FRESH -> {
                views.setViewVisibility(R.id.item_away_score, View.VISIBLE)
                views.setViewVisibility(R.id.item_home_score, View.VISIBLE)
                views.setTextViewText(R.id.item_away_score, game.away.score)
                views.setTextViewText(R.id.item_home_score, game.home.score)
                views.setTextViewText(
                    R.id.item_status_badge,
                    if (game.statusText.isNotBlank()) "LIVE • ${game.statusText}" else "LIVE"
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_live)
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_STALE -> {
                views.setViewVisibility(R.id.item_away_score, View.VISIBLE)
                views.setViewVisibility(R.id.item_home_score, View.VISIBLE)
                views.setTextViewText(R.id.item_away_score, game.away.score)
                views.setTextViewText(R.id.item_home_score, game.home.score)
                val prefix = if (game.fromCache) "CACHE" else "STALE"
                views.setTextViewText(
                    R.id.item_status_badge,
                    if (game.statusText.isNotBlank()) "$prefix • ${game.statusText}" else prefix
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_stale)
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.FINAL -> {
                views.setViewVisibility(R.id.item_away_score, View.VISIBLE)
                views.setViewVisibility(R.id.item_home_score, View.VISIBLE)
                views.setTextViewText(R.id.item_away_score, game.away.score)
                views.setTextViewText(R.id.item_home_score, game.home.score)
                views.setTextViewText(R.id.item_status_badge, "FINAL")
                views.setInt(
                    R.id.item_status_badge,
                    "setBackgroundResource",
                    if (opacityPct <= 55) R.drawable.widget_badge_transparent else R.drawable.widget_badge_final
                )
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_PAST_KICKOFF_STALE -> {
                views.setViewVisibility(R.id.item_away_score, View.GONE)
                views.setViewVisibility(R.id.item_home_score, View.GONE)
                val base = game.tipoffTimeShortWib.ifBlank { game.tipoffWib.ifBlank { "WIB" } }
                views.setTextViewText(R.id.item_status_badge, "CACHE • $base")
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_stale)
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_UPCOMING -> {
                views.setViewVisibility(R.id.item_away_score, View.GONE)
                views.setViewVisibility(R.id.item_home_score, View.GONE)
                views.setTextViewText(
                    R.id.item_status_badge,
                    game.tipoffWib.ifBlank { game.tipoffTimeWib }
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_transparent)
            }
        }

        val fillInIntent = Intent().apply {
            putExtra(MatchDetailActivity.EXTRA_EVENT_ID, game.eventId)
            putExtra(MatchDetailActivity.EXTRA_AWAY_CODE, game.away.code)
            putExtra(MatchDetailActivity.EXTRA_AWAY_NAME, game.away.name)
            putExtra(MatchDetailActivity.EXTRA_AWAY_LOGO, game.away.logo)
            putExtra(MatchDetailActivity.EXTRA_AWAY_SCORE, game.away.score)
            putExtra(MatchDetailActivity.EXTRA_HOME_CODE, game.home.code)
            putExtra(MatchDetailActivity.EXTRA_HOME_NAME, game.home.name)
            putExtra(MatchDetailActivity.EXTRA_HOME_LOGO, game.home.logo)
            putExtra(MatchDetailActivity.EXTRA_HOME_SCORE, game.home.score)
            putExtra(MatchDetailActivity.EXTRA_STATUS, game.status)
            putExtra(MatchDetailActivity.EXTRA_STATUS_TEXT, game.statusText)
            putExtra(MatchDetailActivity.EXTRA_VENUE, game.venue)
            putExtra(MatchDetailActivity.EXTRA_DEFAULT_TAB, 0)
        }
        views.setOnClickFillInIntent(R.id.widget_item_root, fillInIntent)
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false
}
