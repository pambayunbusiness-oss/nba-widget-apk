package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.content.ContextCompat
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FavoriteTeamMatch
import com.pambayun.nbawidget.data.FavoriteTeamPreferences
import com.pambayun.nbawidget.data.FavoriteTeamScheduleAggregator
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.FootballPreferences
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.ui.FootballMatchDetailActivity
import java.util.Locale

class FavoriteTeamWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val widgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        )
        return FavoriteTeamRemoteViewsFactory(applicationContext, widgetId)
    }
}

private class FavoriteTeamRemoteViewsFactory(
    private val context: Context,
    private val appWidgetId: Int
) : RemoteViewsService.RemoteViewsFactory {

    private var matches: List<FavoriteTeamMatch> = emptyList()
    private var teamCode: String = FavoriteTeamPreferences.DEFAULT_TEAM_CODE
    private var opacityPct: Int = FootballPreferences.getWidgetOpacity(context)
    private var contrastSafe: Boolean = false

    override fun onCreate() {
        loadData()
    }

    override fun onDataSetChanged() {
        loadData()
    }

    private fun loadData() {
        val previous = matches
        try {
            teamCode = FavoriteTeamPreferences.resolveTeam(context, appWidgetId)
            opacityPct = FootballPreferences.getWidgetOpacity(context)
            contrastSafe = WidgetPresetHelper.usesContrastSafeChrome(context)
            val rowLimit = FootballPreferences.getWidgetRowCount(context).coerceIn(1, 15)
            val snapshot = FavoriteTeamScheduleAggregator.loadSnapshot(context, teamCode, rowLimit)
            matches = snapshot.matches
        } catch (_: Exception) {
            if (matches.isEmpty()) matches = previous
        }
    }

    override fun onDestroy() {
        matches = emptyList()
    }

    override fun getCount(): Int = matches.size

    override fun getViewAt(position: Int): RemoteViews? {
        return try {
            bindGame(position)
        } catch (_: Exception) {
            fallbackGameView(position)
        }
    }

    private fun fallbackGameView(position: Int): RemoteViews? {
        val match = matches.getOrNull(position) ?: return null
        val game = match.game
        val views = RemoteViews(context.packageName, R.layout.item_widget_favorite_team_game)
        views.setTextViewText(R.id.item_home_code, game.home.code.ifBlank { game.home.shortName.take(3) })
        views.setTextViewText(R.id.item_away_code, game.away.code.ifBlank { game.away.shortName.take(3) })
        views.setTextViewText(R.id.item_status_badge, game.kickoffWib.ifBlank { game.statusText })
        views.setTextViewText(R.id.item_comp_badge, match.competitionBadge)
        views.setImageViewResource(R.id.item_home_logo, R.drawable.ic_football_team_fallback)
        views.setImageViewResource(R.id.item_away_logo, R.drawable.ic_football_team_fallback)
        return views
    }

    private fun bindGame(position: Int): RemoteViews? {
        val match = matches.getOrNull(position) ?: return null
        val game = match.game
        val views = RemoteViews(context.packageName, R.layout.item_widget_favorite_team_game)
        val green = ContextCompat.getColor(context, R.color.accent_favorite_green)
        val white = ContextCompat.getColor(context, R.color.widget_text_on_contrast)
        val homeFav = FavoriteTeamScheduleAggregator.favoriteIsHome(game, teamCode)
        val awayFav = !homeFav && FavoriteTeamScheduleAggregator.involvesTeam(game, teamCode)

        views.setInt(
            R.id.widget_item_root,
            "setBackgroundResource",
            WidgetPresetHelper.rowBackgroundRes(true, opacityPct, contrastSafe)
        )
        views.setTextViewText(R.id.item_home_ha, "H")
        views.setTextViewText(R.id.item_away_ha, "A")
        views.setTextViewText(
            R.id.item_home_code,
            game.home.code.ifBlank { game.home.shortName.take(3).uppercase(Locale.US) }
        )
        views.setTextViewText(
            R.id.item_away_code,
            game.away.code.ifBlank { game.away.shortName.take(3).uppercase(Locale.US) }
        )
        views.setTextColor(R.id.item_home_code, if (homeFav) green else white)
        views.setTextColor(R.id.item_away_code, if (awayFav) green else white)
        views.setTextColor(R.id.item_home_score, white)
        views.setTextColor(R.id.item_away_score, white)
        views.setTextColor(R.id.item_status_badge, white)
        views.setTextColor(R.id.item_comp_badge, white)
        views.setTextViewText(R.id.item_comp_badge, match.competitionBadge)
        views.setInt(
            R.id.item_home_slot,
            "setBackgroundResource",
            if (homeFav) R.drawable.widget_slot_favorite else R.drawable.widget_slot_plain
        )
        views.setInt(
            R.id.item_away_slot,
            "setBackgroundResource",
            if (awayFav) R.drawable.widget_slot_favorite else R.drawable.widget_slot_plain
        )

        bindLogo(views, R.id.item_home_logo, game.leagueKey, game.home.code)
        bindLogo(views, R.id.item_away_logo, game.leagueKey, game.away.code)

        val freshness = FeedStatusHelper.evaluateMatchFreshness(
            rawStatus = game.status,
            startEpoch = game.kickoffEpoch,
            feedUpdatedAtEpoch = game.feedUpdatedAtEpoch,
            explicitFeedStale = game.feedStale,
            fromCache = game.fromCache,
            isBasketball = false
        )
        val finishedLabel = finishedStatusLabel(game)
        when (freshness.state) {
            FeedStatusHelper.MatchState.LIVE_FRESH -> {
                showScores(views, game, true)
                val clockLabel = game.matchClock.ifBlank { game.statusText }
                views.setTextViewText(
                    R.id.item_status_badge,
                    if (clockLabel.isNotBlank()) "LIVE • $clockLabel" else "LIVE"
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_live)
            }
            FeedStatusHelper.MatchState.LIVE_STALE -> {
                showScores(views, game, true)
                val clockLabel = game.matchClock.ifBlank { game.statusText }
                val prefix = if (game.fromCache) "CACHE" else "STALE"
                views.setTextViewText(
                    R.id.item_status_badge,
                    if (clockLabel.isNotBlank()) "$prefix • $clockLabel" else prefix
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_stale)
            }
            FeedStatusHelper.MatchState.FINAL -> {
                showScores(views, game, true)
                views.setTextViewText(R.id.item_status_badge, finishedLabel)
                views.setInt(
                    R.id.item_status_badge,
                    "setBackgroundResource",
                    WidgetPresetHelper.headerBadgeBackground(opacityPct, contrastSafe)
                )
            }
            FeedStatusHelper.MatchState.PRE_PAST_KICKOFF_STALE -> {
                showScores(views, game, false)
                val base = game.kickoffTimeShortWib.ifBlank { game.kickoffWib.ifBlank { "WIB" } }
                views.setTextViewText(R.id.item_status_badge, "CACHE • $base")
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_stale)
            }
            FeedStatusHelper.MatchState.PRE_UPCOMING -> {
                showScores(views, game, false)
                views.setTextViewText(
                    R.id.item_status_badge,
                    game.kickoffWib.ifBlank { game.kickoffTimeWib }
                )
                views.setInt(R.id.item_status_badge, "setBackgroundResource", R.drawable.widget_badge_contrast)
            }
        }

        val fillInIntent = Intent().apply {
            putExtra(FootballMatchDetailActivity.EXTRA_EVENT_ID, game.eventId)
            putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_KEY, game.leagueKey)
            putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_NAME, game.leagueName)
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

    private fun showScores(
        views: RemoteViews,
        game: com.pambayun.nbawidget.data.FootballGame,
        visible: Boolean
    ) {
        views.setViewVisibility(R.id.item_home_score, if (visible) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.item_away_score, if (visible) View.VISIBLE else View.GONE)
        if (!visible) return
        views.setTextViewText(R.id.item_home_score, scoreLabel(game.home.score, game.penHome))
        views.setTextViewText(R.id.item_away_score, scoreLabel(game.away.score, game.penAway))
    }

    private fun scoreLabel(score: String, pens: Int?): String {
        val base = score.ifBlank { "0" }
        return if (pens != null) "$base ($pens)" else base
    }

    private fun finishedStatusLabel(game: com.pambayun.nbawidget.data.FootballGame): String {
        val text = game.statusText.uppercase(Locale.US)
        return when {
            game.penHome != null && game.penAway != null -> "FT (Pen)"
            text.contains("PEN") -> "FT (Pen)"
            text.contains("AET") || text.contains("EXTRA") -> "FT (AET)"
            else -> "FT"
        }
    }

    private fun bindLogo(
        views: RemoteViews,
        viewId: Int,
        leagueKey: String,
        code: String
    ) {
        val keys = listOf("${leagueKey}_$code", "epl_$code", "seriea_$code", "ucl_$code")
        val bitmap = keys.firstNotNullOfOrNull { key ->
            WidgetBitmapHelper.cachedLogo(key) {
                FootballRepository.getCachedLogoBitmap(context, key)
            }
        }
        if (bitmap != null) {
            views.setImageViewBitmap(viewId, bitmap)
        } else {
            views.setImageViewResource(viewId, R.drawable.ic_football_team_fallback)
        }
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false
}
