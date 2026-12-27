package com.pambayun.nbawidget.widget

import android.content.Context
import android.content.Intent
import android.util.TypedValue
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
    private var standings: List<WidgetPresetHelper.NbaStandingPeek> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var favoriteGames: Set<String> = emptySet()
    private var pinnedGames: Set<String> = emptySet()
    private var pinnedTeam: String = ""
    private var opacityPct: Int = NbaPreferences.DEFAULT_WIDGET_OPACITY
    private var layoutPreset: String = NbaPreferences.DEFAULT_WIDGET_LAYOUT_PRESET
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
            favorites = NbaPreferences.getFavoriteTeams(context)
            favoriteGames = NbaPreferences.getFavoriteGames(context)
            pinnedGames = NbaPreferences.getPinnedGames(context)
            pinnedTeam = NbaPreferences.getPinnedTeam(context)
            opacityPct = NbaPreferences.getWidgetOpacity(context)
            layoutPreset = NbaPreferences.getWidgetLayoutPreset(context)
            contrastSafe = WidgetPresetHelper.usesContrastSafeChrome(context)
            val rowLimit = NbaPreferences.getWidgetRowCount(context).coerceIn(1, 15)
            if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                val season = NbaRepository.loadCachedSeasonResults(context)
                val seasonGames = season?.games.orEmpty()
                standings = WidgetPresetHelper.computeNbaStandings(seasonGames).take(rowLimit)
                if (standings.isEmpty()) {
                    val scheduleFinals = (
                        NbaRepository.loadScheduleForWidget(context)
                            ?: WidgetDiskSnapshot.loadNbaSchedule(context)
                        )?.games.orEmpty()
                        .filter {
                            com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(it.status) ==
                                com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_FINAL
                        }
                        .map { game ->
                            com.pambayun.nbawidget.data.SeasonGameSummary(
                                eventId = game.eventId,
                                dateWib = game.tipoffDateWib,
                                timeWib = game.tipoffTimeWib,
                                tipoffWib = game.tipoffWib,
                                tipoffEpoch = game.tipoffEpoch,
                                away = game.away,
                                home = game.home,
                                status = game.status,
                                statusText = game.statusText,
                                venue = game.venue,
                                hasBoxScore = false,
                                detailFile = game.detailFile
                            )
                        }
                    standings = WidgetPresetHelper.computeNbaStandings(scheduleFinals).take(rowLimit)
                }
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
            val cached = NbaRepository.loadScheduleForWidget(context)
                ?: WidgetDiskSnapshot.loadNbaSchedule(context)
            val sourceGames = cached?.games.orEmpty().ifEmpty { cached?.playoffs.orEmpty() }
            val ordered = if (layoutPreset == WidgetPresetHelper.PRESET_LIVE_TICKER) {
                WidgetPresetHelper.sortLiveTickerNba(sourceGames)
            } else {
                com.pambayun.nbawidget.data.NbaJsonParser.sortChronological(sourceGames)
            }
            val nextGames = WidgetPinOrder.prioritize(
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
            games = when {
                nextGames.isNotEmpty() -> nextGames
                previousGames.isNotEmpty() -> previousGames
                sourceGames.isNotEmpty() -> sourceGames.take(rowLimit)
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
            WidgetBitmapHelper.cachedLogo("nba_${game.away.code.uppercase()}") {
                NbaRepository.getCachedLogoBitmap(context, game.away.code)
            }
            WidgetBitmapHelper.cachedLogo("nba_${game.home.code.uppercase()}") {
                NbaRepository.getCachedLogoBitmap(context, game.home.code)
            }
        }
    }

    private fun preloadStandingLogos() {
        standings.forEach { row ->
            WidgetBitmapHelper.cachedLogo("nba_${row.code.uppercase()}") {
                NbaRepository.getCachedLogoBitmap(context, row.code)
            }
        }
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
        val views = RemoteViews(context.packageName, R.layout.item_widget_game)
        views.setTextViewText(R.id.item_away_code, game.away.code)
        views.setTextViewText(R.id.item_home_code, game.home.code)
        views.setTextViewText(
            R.id.item_status_badge,
            game.tipoffWib.ifBlank { game.tipoffTimeWib.ifBlank { game.statusText } }
        )
        views.setImageViewResource(R.id.item_away_logo, R.drawable.ic_nba_logo_fallback)
        views.setImageViewResource(R.id.item_home_logo, R.drawable.ic_nba_logo_fallback)
        return views
    }

    private fun bindStanding(position: Int): RemoteViews? {
        val row = standings.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.item_widget_nba_standing)
        val isFav = favorites.contains(row.code.uppercase())
        views.setInt(
            R.id.widget_item_root,
            "setBackgroundResource",
            WidgetPresetHelper.rowBackgroundRes(isFav, opacityPct, contrastSafe)
        )
        views.setTextViewText(R.id.item_standing_rank, row.rank.toString())
        views.setTextViewText(R.id.item_standing_name, row.code)
        views.setTextViewText(R.id.item_standing_meta, row.recordLabel)
        views.setTextViewText(R.id.item_standing_pts, row.winPctLabel)
        views.setTextColor(
            R.id.item_standing_name,
            if (isFav) {
                ContextCompat.getColor(context, R.color.accent_favorite_green)
            } else {
                ContextCompat.getColor(context, R.color.widget_text_on_contrast)
            }
        )
        val logo = WidgetBitmapHelper.cachedLogo("nba_${row.code.uppercase()}") {
            NbaRepository.getCachedLogoBitmap(context, row.code)
        }
        if (logo != null) {
            views.setImageViewBitmap(R.id.item_standing_logo, logo)
        } else {
            views.setImageViewResource(R.id.item_standing_logo, R.drawable.ic_nba_logo_fallback)
        }
        views.setOnClickFillInIntent(R.id.widget_item_root, Intent())
        return views
    }

    private fun bindGame(position: Int): RemoteViews? {
        val game = games.getOrNull(position) ?: return null
        val views = RemoteViews(context.packageName, R.layout.item_widget_game)

        val greenColor = ContextCompat.getColor(context, R.color.accent_favorite_green)
        val whiteColor = ContextCompat.getColor(context, R.color.widget_text_on_contrast)
        val awayUpper = game.away.code.uppercase()
        val homeUpper = game.home.code.uppercase()
        val isAwayFav = favorites.contains(awayUpper)
        val isHomeFav = favorites.contains(homeUpper)
        val isPinned = pinnedGames.contains(game.eventId) ||
            (pinnedTeam.isNotBlank() && (pinnedTeam == awayUpper || pinnedTeam == homeUpper))
        val isFavRow = isAwayFav || isHomeFav || favoriteGames.contains(game.eventId) || isPinned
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
            views.setTextViewTextSize(R.id.item_away_code, TypedValue.COMPLEX_UNIT_SP, 11f)
            views.setTextViewTextSize(R.id.item_home_code, TypedValue.COMPLEX_UNIT_SP, 11f)
            views.setTextViewTextSize(R.id.item_away_score, TypedValue.COMPLEX_UNIT_SP, 13f)
            views.setTextViewTextSize(R.id.item_home_score, TypedValue.COMPLEX_UNIT_SP, 13f)
        }

        views.setTextViewText(R.id.item_away_code, game.away.code)
        views.setTextViewText(R.id.item_home_code, game.home.code)
        views.setTextColor(R.id.item_away_code, if (isAwayFav) greenColor else whiteColor)
        views.setTextColor(R.id.item_home_code, if (isHomeFav) greenColor else whiteColor)
        views.setTextColor(R.id.item_away_score, whiteColor)
        views.setTextColor(R.id.item_home_score, whiteColor)
        views.setTextColor(R.id.item_status_badge, whiteColor)

        val awayBitmap = WidgetBitmapHelper.cachedLogo("nba_${game.away.code.uppercase()}") {
            NbaRepository.getCachedLogoBitmap(context, game.away.code)
        }
        if (awayBitmap != null) {
            views.setImageViewBitmap(R.id.item_away_logo, awayBitmap)
        } else {
            views.setImageViewResource(R.id.item_away_logo, R.drawable.ic_nba_logo_fallback)
        }

        val homeBitmap = WidgetBitmapHelper.cachedLogo("nba_${game.home.code.uppercase()}") {
            NbaRepository.getCachedLogoBitmap(context, game.home.code)
        }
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
                views.setTextViewText(R.id.item_status_badge, if (compact) "FT" else "FINAL")
                views.setInt(
                    R.id.item_status_badge,
                    "setBackgroundResource",
                    WidgetPresetHelper.headerBadgeBackground(opacityPct, contrastSafe)
                )
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_PAST_KICKOFF_STALE -> {
                views.setViewVisibility(R.id.item_away_score, if (compact) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.item_home_score, if (compact) View.VISIBLE else View.GONE)
                if (compact) {
                    views.setTextViewText(R.id.item_away_score, game.away.score.ifBlank { "-" })
                    views.setTextViewText(R.id.item_home_score, game.home.score.ifBlank { "-" })
                }
                val base = game.tipoffTimeShortWib.ifBlank { game.tipoffWib.ifBlank { "WIB" } }
                views.setTextViewText(R.id.item_status_badge, "CACHE • $base")
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_stale)
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_UPCOMING -> {
                val showScores = compact
                views.setViewVisibility(R.id.item_away_score, if (showScores) View.VISIBLE else View.GONE)
                views.setViewVisibility(R.id.item_home_score, if (showScores) View.VISIBLE else View.GONE)
                if (showScores) {
                    views.setTextViewText(R.id.item_away_score, "-")
                    views.setTextViewText(R.id.item_home_score, "-")
                }
                val timeLabel = if (ticker) {
                    game.tipoffTimeShortWib.ifBlank { game.tipoffWib.ifBlank { game.tipoffTimeWib } }
                } else {
                    game.tipoffWib.ifBlank { game.tipoffTimeWib }
                }
                views.setTextViewText(R.id.item_status_badge, timeLabel)
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_contrast)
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

    override fun getViewTypeCount(): Int = 2

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false
}
