package com.pambayun.nbawidget.data

import android.content.Context
import java.util.Locale

object FootballPreferences {
    private const val PREFS_NAME = "football_widget_prefs"
    private const val KEY_FAVORITES = "football_favorite_clubs"
    private const val KEY_FAVORITE_GAMES = "football_favorite_games"
    private const val KEY_PINNED_GAMES_PREFIX = "football_pinned_games_"
    private const val KEY_PINNED_CLUB_PREFIX = "football_pinned_club_"
    private const val KEY_SCHEDULE_FAVORITES_ONLY = "football_schedule_favorites_only"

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

    fun getFavoriteGames(context: Context): Set<String> {
        return readCsvSet(context, KEY_FAVORITE_GAMES)
    }

    fun saveFavoriteGames(context: Context, eventIds: Set<String>): Set<String> {
        return writeCsvSet(context, KEY_FAVORITE_GAMES, eventIds)
    }

    fun toggleFavoriteGame(context: Context, eventId: String): Boolean {
        val id = eventId.trim()
        if (id.isEmpty()) return false
        val current = getFavoriteGames(context).toMutableSet()
        val nowFavorite = if (current.contains(id)) {
            current.remove(id)
            false
        } else {
            current.add(id)
            true
        }
        saveFavoriteGames(context, current)
        return nowFavorite
    }

    fun getPinnedGames(context: Context, leagueKey: String): Set<String> {
        return readCsvSet(context, KEY_PINNED_GAMES_PREFIX + leagueKey.trim().lowercase(Locale.US))
    }

    fun savePinnedGames(context: Context, leagueKey: String, eventIds: Set<String>): Set<String> {
        return writeCsvSet(context, KEY_PINNED_GAMES_PREFIX + leagueKey.trim().lowercase(Locale.US), eventIds)
    }

    fun togglePinnedGame(context: Context, leagueKey: String, eventId: String): Boolean {
        val id = eventId.trim()
        if (id.isEmpty()) return false
        val current = getPinnedGames(context, leagueKey).toMutableSet()
        val nowPinned = if (current.contains(id)) {
            current.remove(id)
            false
        } else {
            current.add(id)
            true
        }
        savePinnedGames(context, leagueKey, current)
        return nowPinned
    }

    fun getPinnedClub(context: Context, leagueKey: String): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_PINNED_CLUB_PREFIX + leagueKey.trim().lowercase(Locale.US), "")
            .orEmpty()
            .trim()
            .uppercase(Locale.US)
    }

    fun savePinnedClub(context: Context, leagueKey: String, clubCode: String): String {
        val code = clubCode.trim().uppercase(Locale.US)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PINNED_CLUB_PREFIX + leagueKey.trim().lowercase(Locale.US), code)
            .apply()
        return code
    }

    fun clearWidgetPin(context: Context, leagueKey: String) {
        val key = leagueKey.trim().lowercase(Locale.US)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PINNED_GAMES_PREFIX + key, "")
            .putString(KEY_PINNED_CLUB_PREFIX + key, "")
            .apply()
    }

    fun isScheduleFavoritesOnly(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_SCHEDULE_FAVORITES_ONLY, false)
    }

    fun saveScheduleFavoritesOnly(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_SCHEDULE_FAVORITES_ONLY, enabled).apply()
    }

    fun isFavoriteOrPinnedGame(
        context: Context,
        leagueKey: String,
        eventId: String,
        homeCode: String,
        awayCode: String
    ): Boolean {
        val favClubs = getFavoriteClubs(context)
        val home = homeCode.trim().uppercase(Locale.US)
        val away = awayCode.trim().uppercase(Locale.US)
        if (favClubs.contains(home) || favClubs.contains(away)) return true
        if (getFavoriteGames(context).contains(eventId)) return true
        if (getPinnedGames(context, leagueKey).contains(eventId)) return true
        val pinnedClub = getPinnedClub(context, leagueKey)
        return pinnedClub.isNotEmpty() && (pinnedClub == home || pinnedClub == away)
    }

    private fun readCsvSet(context: Context, key: String): Set<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(key, null)
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun writeCsvSet(context: Context, key: String, values: Set<String>): Set<String> {
        val cleaned = values.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(key, cleaned.sorted().joinToString(",")).apply()
        return cleaned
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
