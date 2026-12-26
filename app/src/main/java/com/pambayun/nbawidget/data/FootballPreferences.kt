package com.pambayun.nbawidget.data

import android.content.Context
import java.util.Locale

object FootballPreferences {
    private const val PREFS_NAME = "football_widget_prefs"
    private const val KEY_FAVORITES = "football_favorite_clubs"

    // No hardcoded default favorite clubs: empty on fresh install until user taps star ★
    val DEFAULT_FAVORITES: Set<String> = emptySet()

    fun getFavoriteClubs(context: Context): Set<String> {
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

    fun saveFavoriteClubs(context: Context, clubs: Set<String>): Set<String> {
        val cleaned = clubs.map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_FAVORITES, cleaned.sorted().joinToString(",")).apply()
        return cleaned
    }

    fun saveFavoriteClubsCsv(context: Context, csv: String): Set<String> {
        val cleaned = csv.split(",")
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()
        return saveFavoriteClubs(context, cleaned)
    }

    fun toggleFavoriteClub(context: Context, clubCode: String): Boolean {
        val code = clubCode.trim().uppercase(Locale.US)
        if (code.isEmpty()) return false
        val current = getFavoriteClubs(context).toMutableSet()
        val nowFavorite = if (current.contains(code)) {
            current.remove(code)
            false
        } else {
            current.add(code)
            true
        }
        saveFavoriteClubs(context, current)
        return nowFavorite
    }

    // Shared widget visual settings with NBA widget so customization is consistent across XOS widgets
    fun getWidgetRowCount(context: Context): Int = NbaPreferences.getWidgetRowCount(context)
    fun saveWidgetRowCount(context: Context, count: Int): Int = NbaPreferences.saveWidgetRowCount(context, count)

    fun getWidgetBgColorHex(context: Context): String = NbaPreferences.getWidgetBgColorHex(context)
    fun saveWidgetBgColorHex(context: Context, hex: String): String = NbaPreferences.saveWidgetBgColorHex(context, hex)

    fun getWidgetOpacity(context: Context): Int = NbaPreferences.getWidgetOpacity(context)
    fun saveWidgetOpacity(context: Context, percent: Int): Int = NbaPreferences.saveWidgetOpacity(context, percent)

    fun getWidgetLayoutPreset(context: Context): String = NbaPreferences.getWidgetLayoutPreset(context)
    fun saveWidgetLayoutPreset(context: Context, key: String): String = NbaPreferences.saveWidgetLayoutPreset(context, key)
    fun applyWidgetLayoutPreset(context: Context, key: String) = NbaPreferences.applyWidgetLayoutPreset(context, key)
    fun markWidgetLayoutCustom(context: Context) = NbaPreferences.markWidgetLayoutCustom(context)
}
