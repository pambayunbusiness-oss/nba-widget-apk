package com.pambayun.nbawidget.data

import android.content.Context
import java.util.Locale

object NbaPreferences {
    private const val PREFS_NAME = "nba_widget_prefs"
    private const val KEY_FAVORITES = "favorite_teams"
    private const val KEY_WIDGET_ROW_COUNT = "widget_row_count"

    // No hardcoded default favorite teams: empty on fresh install until user taps star ★
    val DEFAULT_FAVORITES: Set<String> = emptySet()
    val ALLOWED_ROW_COUNTS = listOf(3, 5, 7, 10, 15)
    const val DEFAULT_WIDGET_ROW_COUNT = 5

    fun getFavoriteTeams(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_FAVORITES, null)
        if (raw.isNullOrBlank()) {
            return emptySet()
        }
        return raw.split(",")
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    fun getFavoriteTeamsCsv(context: Context): String {
        return getFavoriteTeams(context).sorted().joinToString(",")
    }

    fun saveFavoriteTeams(context: Context, teams: Set<String>): Set<String> {
        val cleaned = teams.map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_FAVORITES, cleaned.sorted().joinToString(",")).apply()
        return cleaned
    }

    fun saveFavoriteTeamsCsv(context: Context, csv: String): Set<String> {
        val cleaned = csv.split(",")
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
        return saveFavoriteTeams(context, cleaned)
    }

    fun toggleFavoriteTeam(context: Context, teamCode: String): Boolean {
        val code = teamCode.trim().uppercase(Locale.US)
        if (code.isEmpty()) return false
        val current = getFavoriteTeams(context).toMutableSet()
        val nowFavorite = if (current.contains(code)) {
            current.remove(code)
            false
        } else {
            current.add(code)
            true
        }
        saveFavoriteTeams(context, current)
        return nowFavorite
    }

    fun getWidgetRowCount(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getInt(KEY_WIDGET_ROW_COUNT, DEFAULT_WIDGET_ROW_COUNT)
        return if (saved in ALLOWED_ROW_COUNTS) saved else DEFAULT_WIDGET_ROW_COUNT
    }

    fun saveWidgetRowCount(context: Context, count: Int): Int {
        val valid = if (count in ALLOWED_ROW_COUNTS) count else DEFAULT_WIDGET_ROW_COUNT
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_WIDGET_ROW_COUNT, valid).apply()
        return valid
    }
}
