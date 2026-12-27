package com.pambayun.nbawidget.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import com.pambayun.nbawidget.data.FootballLeague

/**
 * Cheap installed-widget checks so update paths no-op when the homescreen
 * has no NBA / Football widgets.
 */
object WidgetPresence {

    fun nbaIds(context: Context): IntArray {
        return idsFor(context, NbaWidgetProvider::class.java)
    }

    fun footballIds(context: Context, league: FootballLeague): IntArray {
        return idsFor(context, FootballWidgetRenderer.providerClassFor(league))
    }

    fun hasNbaWidgets(context: Context): Boolean = nbaIds(context).isNotEmpty()

    fun hasFootballWidgets(context: Context, league: FootballLeague): Boolean =
        footballIds(context, league).isNotEmpty()

    fun hasAnyFootballWidgets(context: Context): Boolean =
        FootballLeague.values().any { hasFootballWidgets(context, it) }

    fun favoriteTeamIds(context: Context): IntArray {
        return idsFor(context, FavoriteTeamWidgetProvider::class.java)
    }

    fun hasFavoriteTeamWidgets(context: Context): Boolean = favoriteTeamIds(context).isNotEmpty()

    fun hasAnyWidgets(context: Context): Boolean =
        hasNbaWidgets(context) || hasAnyFootballWidgets(context) || hasFavoriteTeamWidgets(context)

    private fun idsFor(context: Context, provider: Class<*>): IntArray {
        return runCatching {
            AppWidgetManager.getInstance(context)
                .getAppWidgetIds(ComponentName(context, provider))
        }.getOrDefault(intArrayOf())
    }
}
