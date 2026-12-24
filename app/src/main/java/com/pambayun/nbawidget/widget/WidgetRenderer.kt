package com.pambayun.nbawidget.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.ScheduleGame
import com.pambayun.nbawidget.ui.MatchDetailActivity

object WidgetRenderer {

    private data class RowIds(
        val container: Int,
        val favStar: Int,
        val awayLogo: Int,
        val awayCode: Int,
        val awayScore: Int,
        val statusBadge: Int,
        val homeScore: Int,
        val homeCode: Int,
        val homeLogo: Int
    )

    private val ROWS = listOf(
        RowIds(
            R.id.widget_row_1,
            R.id.row1_fav_star,
            R.id.row1_away_logo,
            R.id.row1_away_code,
            R.id.row1_away_score,
            R.id.row1_status_badge,
            R.id.row1_home_score,
            R.id.row1_home_code,
            R.id.row1_home_logo
        ),
        RowIds(
            R.id.widget_row_2,
            R.id.row2_fav_star,
            R.id.row2_away_logo,
            R.id.row2_away_code,
            R.id.row2_away_score,
            R.id.row2_status_badge,
            R.id.row2_home_score,
            R.id.row2_home_code,
            R.id.row2_home_logo
        ),
        RowIds(
            R.id.widget_row_3,
            R.id.row3_fav_star,
            R.id.row3_away_logo,
            R.id.row3_away_code,
            R.id.row3_away_score,
            R.id.row3_status_badge,
            R.id.row3_home_score,
            R.id.row3_home_code,
            R.id.row3_home_logo
        )
    )

    fun updateAllWidgets(context: Context, feed: ScheduleFeed? = null) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, NbaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds.isEmpty()) return

        val data = feed ?: NbaRepository.loadCachedSchedule(context)
        val views = buildRemoteViews(context, data)
        for (id in widgetIds) {
            manager.updateAppWidget(id, views)
        }
    }

    private fun buildRemoteViews(context: Context, feed: ScheduleFeed?): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_nba)
        val favorites = NbaPreferences.getFavoriteTeams(context)

        // Bind refresh button
        val refreshIntent = Intent(context, NbaWidgetProvider::class.java).apply {
            action = NbaWidgetProvider.ACTION_REFRESH
        }
        val refreshPending = PendingIntent.getBroadcast(
            context,
            900,
            refreshIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPending)

        val games = feed?.games.orEmpty().take(3)
        if (games.isEmpty()) {
            views.setViewVisibility(R.id.widget_empty, View.VISIBLE)
            views.setTextViewText(R.id.widget_empty, "Tap refresh untuk memuat jadwal NBA")
            ROWS.forEach { views.setViewVisibility(it.container, View.GONE) }
            return views
        }

        views.setViewVisibility(R.id.widget_empty, View.GONE)
        val greenColor = ContextCompat.getColor(context, R.color.accent_favorite_green)
        val whiteColor = ContextCompat.getColor(context, R.color.text_primary)

        ROWS.forEachIndexed { index, row ->
            val game = games.getOrNull(index)
            if (game == null) {
                views.setViewVisibility(row.container, View.GONE)
            } else {
                views.setViewVisibility(row.container, View.VISIBLE)
                bindGameRow(context, views, row, game, index, favorites, greenColor, whiteColor)
            }
        }
        return views
    }

    private fun bindGameRow(
        context: Context,
        views: RemoteViews,
        row: RowIds,
        game: ScheduleGame,
        index: Int,
        favorites: Set<String>,
        greenColor: Int,
        whiteColor: Int
    ) {
        val isAwayFav = favorites.contains(game.away.code.uppercase())
        val isHomeFav = favorites.contains(game.home.code.uppercase())
        val isFavRow = isAwayFav || isHomeFav

        views.setInt(
            row.container,
            "setBackgroundResource",
            if (isFavRow) R.drawable.widget_pill_favorite else R.drawable.widget_pill_normal
        )
        views.setViewVisibility(row.favStar, if (isFavRow) View.VISIBLE else View.GONE)

        views.setTextViewText(row.awayCode, game.away.code)
        views.setTextViewText(row.homeCode, game.home.code)
        views.setTextColor(row.awayCode, if (isAwayFav) greenColor else whiteColor)
        views.setTextColor(row.homeCode, if (isHomeFav) greenColor else whiteColor)

        val awayBitmap = NbaRepository.getCachedLogoBitmap(context, game.away.code)
        if (awayBitmap != null) {
            views.setImageViewBitmap(row.awayLogo, awayBitmap)
        } else {
            views.setImageViewResource(row.awayLogo, R.drawable.ic_nba_logo_fallback)
        }

        val homeBitmap = NbaRepository.getCachedLogoBitmap(context, game.home.code)
        if (homeBitmap != null) {
            views.setImageViewBitmap(row.homeLogo, homeBitmap)
        } else {
            views.setImageViewResource(row.homeLogo, R.drawable.ic_nba_logo_fallback)
        }

        when (game.status.uppercase()) {
            "LIVE" -> {
                views.setViewVisibility(row.awayScore, View.VISIBLE)
                views.setViewVisibility(row.homeScore, View.VISIBLE)
                views.setTextViewText(row.awayScore, game.away.score)
                views.setTextViewText(row.homeScore, game.home.score)
                views.setTextViewText(
                    row.statusBadge,
                    if (game.statusText.isNotBlank()) "LIVE • ${game.statusText}" else "LIVE"
                )
                views.setInt(row.statusBadge, "setBackgroundResource", R.drawable.widget_badge_live)
            }
            "FINAL" -> {
                views.setViewVisibility(row.awayScore, View.VISIBLE)
                views.setViewVisibility(row.homeScore, View.VISIBLE)
                views.setTextViewText(row.awayScore, game.away.score)
                views.setTextViewText(row.homeScore, game.home.score)
                views.setTextViewText(row.statusBadge, "FINAL")
                views.setInt(row.statusBadge, "setBackgroundResource", R.drawable.widget_badge_final)
            }
            else -> {
                views.setViewVisibility(row.awayScore, View.GONE)
                views.setViewVisibility(row.homeScore, View.GONE)
                views.setTextViewText(
                    row.statusBadge,
                    game.tipoffWib.ifBlank { game.tipoffTimeWib }
                )
                views.setInt(row.statusBadge, "setBackgroundResource", R.drawable.widget_badge_pre)
            }
        }

        val detailIntent = Intent(context, MatchDetailActivity::class.java).apply {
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
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val rowPending = PendingIntent.getActivity(
            context,
            1000 + index,
            detailIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(row.container, rowPending)
    }
}
