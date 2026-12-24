package com.pambayun.nbawidget.data

import android.content.Context

object NbaPreferences {
    private const val PREFS_NAME = "nba_widget_prefs"
    private const val KEY_FAVORITES = "favorite_teams"
    val DEFAULT_FAVORITES = setOf("OKC", "BOS")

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
}
