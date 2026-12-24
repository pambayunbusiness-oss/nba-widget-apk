package com.pambayun.nbawidget.data

import android.content.Context

object NbaPreferences {
    private const val PREFS_NAME = "nba_widget_prefs"
    private const val KEY_FAVORITES = "favorite_teams"
    private const val KEY_WIDGET_ROW_COUNT = "widget_row_count"

    val DEFAULT_FAVORITES = setOf("OKC", "BOS")
    val ALLOWED_ROW_COUNTS = listOf(3, 5, 7, 10)
    const val DEFAULT_WIDGET_ROW_COUNT = 3

    fun getFavoriteTeams(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_FAVORITES, null)
        if (raw.isNullOrBlank()) {
            return DEFAULT_FAVORITES
        }
        val parsed = raw.split(",")
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
            .toSet()
        return parsed.ifEmpty { DEFAULT_FAVORITES }
    }

    fun getFavoriteTeamsCsv(context: Context): String {
        return getFavoriteTeams(context).sorted().joinToString(",")
    }

    fun saveFavoriteTeamsCsv(context: Context, csv: String): Set<String> {
        val cleaned = csv.split(",")
            .map { it.trim().uppercase() }
            .filter { it.isNotEmpty() }
            .toSet()
            .ifEmpty { DEFAULT_FAVORITES }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_FAVORITES, cleaned.joinToString(",")).apply()
        return cleaned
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
