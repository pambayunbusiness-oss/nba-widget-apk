package com.pambayun.nbawidget.data

import android.content.Context
import java.util.Locale

/**
 * Per-widget favorite club selection. Falls back to the app's active football
 * favorite, then to Real Madrid (RMA) when nothing is stored yet.
 */
object FavoriteTeamPreferences {
    private const val PREFS_NAME = "favorite_team_widget_prefs"
    private const val KEY_TEAM_PREFIX = "favorite_team_"
    const val DEFAULT_TEAM_CODE = "RMA"
    const val DEFAULT_TEAM_NAME = "Real Madrid"

    fun getStoredTeam(context: Context, appWidgetId: Int): String {
        if (appWidgetId < 0) return ""
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_TEAM_PREFIX + appWidgetId, "")
            .orEmpty()
            .trim()
            .uppercase(Locale.US)
    }

    fun saveTeam(context: Context, appWidgetId: Int, teamCode: String): String {
        val cleaned = normalizeTeam(teamCode).ifBlank { resolveFallbackTeam(context) }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_TEAM_PREFIX + appWidgetId, cleaned).apply()
        return cleaned
    }

    fun clearTeam(context: Context, appWidgetId: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_TEAM_PREFIX + appWidgetId).apply()
    }

    fun clearTeams(context: Context, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        appWidgetIds.forEach { editor.remove(KEY_TEAM_PREFIX + it) }
        editor.apply()
    }

    fun resolveTeam(context: Context, appWidgetId: Int): String {
        val stored = getStoredTeam(context, appWidgetId)
        if (stored.isNotBlank()) return stored
        return resolveFallbackTeam(context)
    }

    fun resolveFallbackTeam(context: Context): String {
        val appFavorites = FootballPreferences.getFavoriteClubs(context)
        if (appFavorites.contains(DEFAULT_TEAM_CODE)) return DEFAULT_TEAM_CODE
        val first = appFavorites.sorted().firstOrNull()
        return first?.ifBlank { DEFAULT_TEAM_CODE } ?: DEFAULT_TEAM_CODE
    }

    fun normalizeTeam(raw: String): String {
        return raw.trim().uppercase(Locale.US)
    }
}
