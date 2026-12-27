package com.pambayun.nbawidget.widget

import android.content.Context
import android.content.Intent
import android.util.TypedValue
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
import com.pambayun.nbawidget.data.FootballStandingEntry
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
    private var standings: List<FootballStandingEntry> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var favoriteGames: Set<String> = emptySet()
    private var pinnedGames: Set<String> = emptySet()
    private var pinnedClub: String = ""
    private var opacityPct: Int = FootballPreferences.getWidgetOpacity(context)
    private var layoutPreset: String = FootballPreferences.getWidgetLayoutPreset(context)
    private var contrastSafe: Boolean = false

    override fun onCreate() {
        loadData()
    }

    override fun onDataSetChanged() {
        loadData()
    }

    private fun loadData() {
        val previousGames = games
        val previousStandings = standings
        try {
            favorites = FootballPreferences.getFavoriteClubs(context)
            favoriteGames = FootballPreferences.getFavoriteGames(context)
            pinnedGames = FootballPreferences.getPinnedGames(context, league.key)
            pinnedClub = FootballPreferences.getPinnedClub(context, league.key)
            opacityPct = FootballPreferences.getWidgetOpacity(context)
            layoutPreset = FootballPreferences.getWidgetLayoutPreset(context)
            contrastSafe = WidgetPresetHelper.usesContrastSafeChrome(context)
            val rowLimit = FootballPreferences.getWidgetRowCount(context).coerceIn(1, 15)
            if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                val feed = FootballRepository.loadCachedStandings(context, league)
                standings = feed?.groups.orEmpty()
                    .flatMap { it.entries }
                    .sortedBy { it.rank }
                    .take(rowLimit)
                if (standings.isEmpty() && previousStandings.isNotEmpty()) {
                    standings = previousStandings
                }
                games = emptyList()
                preloadStandingLogos()
                return
            }
            standings = emptyList()
            // Always hydrate from the persisted disk snapshot when in-memory rows are empty.
            // Favorit / Quick Pin only restyle or reorder rows; they must not empty the widget.
            val cached = FootballRepository.loadScheduleForWidget(context, league)
                ?: WidgetDiskSnapshot.loadFootballSchedule(context, league)
            val rawGames = cached?.games.orEmpty()
            val upcoming = if (rawGames.isNotEmpty()) {
                FootballJsonParser.sortUpcoming(rawGames)
            } else {
                emptyList()
            }
            val recent = FootballJsonParser.sortRecent(cached?.recentResults.orEmpty())
            val upcomingIds = upcoming.map { it.eventId }.toSet()
            val pinnedRecent = recent.filter { game ->
                game.eventId !in upcomingIds && isPinnedFootballGame(game)
            }
            val ordered = when {
                layoutPreset == WidgetPresetHelper.PRESET_LIVE_TICKER -> {
                    val pool = if (rawGames.isNotEmpty()) rawGames else cached?.recentResults.orEmpty()
                    val tickerOrdered = WidgetPresetHelper.sortLiveTickerFootball(pool)
                    val tickerIds = tickerOrdered.map { it.eventId }.toSet()
                    tickerOrdered + recent.filter { game ->
                        game.eventId !in tickerIds && isPinnedFootballGame(game)
                    }
                }
                upcoming.isNotEmpty() -> upcoming + pinnedRecent
                rawGames.isNotEmpty() -> FootballJsonParser.sortUpcoming(rawGames)
                else -> recent
            }
            val nextGames = WidgetPinOrder.prioritize(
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
            games = when {
                nextGames.isNotEmpty() -> nextGames
                previousGames.isNotEmpty() -> previousGames
                ordered.isNotEmpty() -> ordered.take(rowLimit)
                else -> emptyList()
            }
            preloadGameLogos()
        } catch (_: Exception) {
            if (games.isEmpty()) games = previousGames
            if (standings.isEmpty()) standings = previousStandings
        }
    }

    private fun preloadGameLogos() {
        games.forEach { game ->
            val homeKey = "${league.key}_${game.home.code}"
            val awayKey = "${league.key}_${game.away.code}"
            WidgetBitmapHelper.cachedLogo(homeKey) {
                FootballRepository.getCachedLogoBitmap(context, homeKey)
            }
            WidgetBitmapHelper.cachedLogo(awayKey) {
                FootballRepository.getCachedLogoBitmap(context, awayKey)
            }
        }
    }

    private fun preloadStandingLogos() {
        standings.forEach { row ->
            val code = row.team.code.ifBlank { row.team.shortName.take(3).uppercase(Locale.US) }
            val logoKey = "${league.key}_$code"
            WidgetBitmapHelper.cachedLogo(logoKey) {
                FootballRepository.getCachedLogoBitmap(context, logoKey)
            }
        }
    }

    private fun isPinnedFootballGame(game: FootballGame): Boolean {
        if (pinnedGames.contains(game.eventId)) return true
        if (pinnedClub.isBlank()) return false
        return game.home.code.equals(pinnedClub, ignoreCase = true) ||
            game.away.code.equals(pinnedClub, ignoreCase = true)
    }

    override fun onDestroy() {
        games = emptyList()
        standings = emptyList()
    }

    override fun getCount(): Int = if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
        standings.size
    } else {
        games.size
    }

    override fun getViewAt(position: Int): RemoteViews? {
        return try {
            if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                bindStanding(position)
            } else {
                bindGame(position)
            }
        } catch (_: Exception) {
            fallbackGameView(position)
        }
    }

    private fun fallbackGameView(position: Int): RemoteViews? {
        val game = games.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.item_widget_football_game)
        views.setTextViewText(
            R.id.item_home_code,
            game.home.code.ifBlank { game.home.shortName.take(3).uppercase(Locale.US) }
        )
        views.setTextViewText(
            R.id.item_away_code,
            game.away.code.ifBlank { game.away.shortName.take(3).uppercase(Locale.US) }
        )
        views.setTextViewText(
            R.id.item_status_badge,
            game.kickoffWib.ifBlank { game.kickoffTimeWib.ifBlank { game.statusText } }
        )
        views.setImageViewResource(R.id.item_home_logo, R.drawable.ic_football_team_fallback)
        views.setImageViewResource(R.id.item_away_logo, R.drawable.ic_football_team_fallback)
        return views
    }

    private fun bindStanding(position: Int): RemoteViews? {
        val row = standings.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.item_widget_standing)
        val code = row.team.code.ifBlank { row.team.shortName.take(3).uppercase(Locale.US) }
        val isFav = favorites.contains(code.uppercase(Locale.US))
        views.setInt(
            R.id.widget_item_root,
            "setBackgroundResource",
            WidgetPresetHelper.rowBackgroundRes(isFav, opacityPct, contrastSafe)
        )
        views.setTextViewText(R.id.item_standing_rank, row.rank.toString())
        views.setTextViewText(R.id.item_standing_name, code)
        views.setTextViewText(R.id.item_standing_meta, "${row.played} P • ${row.goalDiff}")
        views.setTextViewText(R.id.item_standing_pts, row.points.toString())
        views.setTextColor(
            R.id.item_standing_name,
            if (isFav) {
                ContextCompat.getColor(context, R.color.accent_favorite_green)
            } else {
                ContextCompat.getColor(context, R.color.widget_text_on_contrast)
            }
        )
        val logo = WidgetBitmapHelper.cachedLogo("${league.key}_$code") {
            FootballRepository.getCachedLogoBitmap(context, "${league.key}_$code")
        }
        if (logo != null) {
            views.setImageViewBitmap(R.id.item_standing_logo, logo)
        } else {
            views.setImageViewResource(R.id.item_standing_logo, R.drawable.ic_football_team_fallback)
        }
        views.setOnClickFillInIntent(R.id.widget_item_root, Intent())
        return views
    }

    private fun bindGame(position: Int): RemoteViews? {
        val game = games.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.item_widget_football_game)

        val greenColor = ContextCompat.getColor(context, R.color.accent_favorite_green)
        val whiteColor = ContextCompat.getColor(context, R.color.widget_text_on_contrast)
        val homeUpper = game.home.code.uppercase(Locale.US)
        val awayUpper = game.away.code.uppercase(Locale.US)
        val isHomeFav = favorites.contains(homeUpper)
        val isAwayFav = favorites.contains(awayUpper)
        val isPinned = isPinnedFootballGame(game)
        val isFavRow = isHomeFav || isAwayFav || favoriteGames.contains(game.eventId) || isPinned
        val compact = layoutPreset == WidgetPresetHelper.PRESET_COMPACT_SCORE
        val ticker = layoutPreset == WidgetPresetHelper.PRESET_LIVE_TICKER

        views.setInt(
            R.id.widget_item_root,
            "setBackgroundResource",
            WidgetPresetHelper.rowBackgroundRes(isFavRow, opacityPct, contrastSafe)
        )
        views.setViewVisibility(R.id.item_fav_star, if (isFavRow) View.VISIBLE else View.GONE)
        if (compact) {
            views.setViewPadding(R.id.widget_item_root, 10, 4, 10, 4)
            views.setTextViewTextSize(R.id.item_home_code, TypedValue.COMPLEX_UNIT_SP, 11f)
            views.setTextViewTextSize(R.id.item_away_code, TypedValue.COMPLEX_UNIT_SP, 11f)
            views.setTextViewTextSize(R.id.item_home_score, TypedValue.COMPLEX_UNIT_SP, 13f)
            views.setTextViewTextSize(R.id.item_away_score, TypedValue.COMPLEX_UNIT_SP, 13f)
        }

        // Football standard order: HOME vs AWAY
        views.setTextViewText(R.id.item_home_code, game.home.code.ifBlank { game.home.shortName.take(3).uppercase(Locale.US) })
        views.setTextViewText(R.id.item_away_code, game.away.code.ifBlank { game.away.shortName.take(3).uppercase(Locale.US) })
        views.setTextColor(R.id.item_home_code, if (isHomeFav) greenColor else whiteColor)
        views.setTextColor(R.id.item_away_code, if (isAwayFav) greenColor else whiteColor)
        views.setTextColor(R.id.item_home_score, whiteColor)
        views.setTextColor(R.id.item_away_score, whiteColor)
        views.setTextColor(R.id.item_status_badge, whiteColor)

        val homeBitmap = WidgetBitmapHelper.cachedLogo("${league.key}_${game.home.code}") {
            FootballRepository.getCachedLogoBitmap(context, "${league.key}_${game.home.code}")
        }
        if (homeBitmap != null) {
            views.setImageViewBitmap(R.id.item_home_logo, homeBitmap)
        } else {
            views.setImageViewResource(R.id.item_home_logo, R.drawable.ic_football_team_fallback)
        }

        val awayBitmap = WidgetBitmapHelper.cachedLogo("${league.key}_${game.away.code}") {
            FootballRepository.getCachedLogoBitmap(context, "${league.key}_${game.away.code}")
        }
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
                    WidgetPresetHelper.headerBadgeBackground(opacityPct, contrastSafe)
                )
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_PAST_KICKOFF_STALE -> {
                views.setViewVisibility(R.id.item_home_score, if (compact) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.item_away_score, if (compact) View.VISIBLE else View.GONE)
                if (compact) {
                    views.setTextViewText(R.id.item_home_score, game.home.score.ifBlank { "-" })
                    views.setTextViewText(R.id.item_away_score, game.away.score.ifBlank { "-" })
                }
                val base = game.kickoffTimeShortWib.ifBlank { game.kickoffWib.ifBlank { "WIB" } }
                views.setTextViewText(R.id.item_status_badge, "CACHE • $base")
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_stale)
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_UPCOMING -> {
                views.setViewVisibility(R.id.item_home_score, if (compact) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.item_away_score, if (compact) View.VISIBLE else View.GONE)
                if (compact) {
                    views.setTextViewText(R.id.item_home_score, "-")
                    views.setTextViewText(R.id.item_away_score, "-")
                }
                val timeLabel = if (ticker) {
                    game.kickoffTimeShortWib.ifBlank { game.kickoffWib.ifBlank { game.kickoffTimeWib } }
                } else {
                    game.kickoffWib.ifBlank { game.kickoffTimeWib }
                }
                views.setTextViewText(R.id.item_status_badge, timeLabel)
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_contrast)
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

    override fun getViewTypeCount(): Int = 2

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false
}
