package com.pambayun.nbawidget.data

import android.content.Context
import java.util.Locale

object NbaPreferences {
    private const val PREFS_NAME = "nba_widget_prefs"
    private const val KEY_FAVORITES = "favorite_teams"
    private const val KEY_FAVORITE_GAMES = "favorite_games"
    private const val KEY_PINNED_GAMES = "pinned_games"
    private const val KEY_PINNED_TEAM = "pinned_team"
    private const val KEY_SCHEDULE_FAVORITES_ONLY = "schedule_favorites_only"
    private const val KEY_WIDGET_ROW_COUNT = "widget_row_count"
    private const val KEY_WIDGET_BG_COLOR = "widget_bg_color_hex"
    private const val KEY_WIDGET_OPACITY = "widget_opacity_pct"
    private const val KEY_DATA_SAVER = "data_saver_mode"
    private const val KEY_WIDGET_LAYOUT_PRESET = "widget_layout_preset"

    data class WidgetColorPreset(val key: String, val label: String, val hex: String)

    data class WidgetLayoutPreset(
        val key: String,
        val label: String,
        val rowCount: Int,
        val opacity: Int,
        val colorHex: String
    )

    val WIDGET_COLOR_PRESETS = listOf(
        WidgetColorPreset("obsidian", "Hitam OLED", "#000000"),
        WidgetColorPreset("purple", "Ungu Gelap", "#140A24"),
        WidgetColorPreset("midnight", "Biru Malam", "#0A192F"),
        WidgetColorPreset("emerald", "Emerald", "#0A1F18"),
        WidgetColorPreset("slate", "Slate", "#1E293B"),
        WidgetColorPreset("maroon", "Maroon", "#240B14")
    )

    val WIDGET_LAYOUT_PRESETS = listOf(
        WidgetLayoutPreset("compact_score", "Compact Score", 3, 88, "#000000"),
        WidgetLayoutPreset("live_ticker", "Live Ticker", 7, 80, "#0A192F"),
        WidgetLayoutPreset("standings_peek", "Standings Peek", 5, 85, "#140A24")
    )

    const val DEFAULT_WIDGET_LAYOUT_PRESET = "custom"

    const val DEFAULT_WIDGET_BG_COLOR = "#000000"
    const val DEFAULT_WIDGET_OPACITY = 70 // 0 = full transparent, 100 = solid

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

    fun getFavoriteGames(context: Context): Set<String> {
        return readCsvSet(context, KEY_FAVORITE_GAMES, uppercase = false)
    }

    fun saveFavoriteGames(context: Context, eventIds: Set<String>): Set<String> {
        return writeCsvSet(context, KEY_FAVORITE_GAMES, eventIds, uppercase = false)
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

    fun getPinnedGames(context: Context): Set<String> {
        return readCsvSet(context, KEY_PINNED_GAMES, uppercase = false)
    }

    fun savePinnedGames(context: Context, eventIds: Set<String>): Set<String> {
        return writeCsvSet(context, KEY_PINNED_GAMES, eventIds, uppercase = false)
    }

    fun togglePinnedGame(context: Context, eventId: String): Boolean {
        val id = eventId.trim()
        if (id.isEmpty()) return false
        val current = getPinnedGames(context).toMutableSet()
        val nowPinned = if (current.contains(id)) {
            current.remove(id)
            false
        } else {
            current.add(id)
            true
        }
        savePinnedGames(context, current)
        return nowPinned
    }

    fun getPinnedTeam(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_PINNED_TEAM, "").orEmpty().trim().uppercase(Locale.US)
    }

    fun savePinnedTeam(context: Context, teamCode: String): String {
        val code = teamCode.trim().uppercase(Locale.US)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_PINNED_TEAM, code).apply()
        return code
    }

    fun clearWidgetPin(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PINNED_GAMES, "")
            .putString(KEY_PINNED_TEAM, "")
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
        eventId: String,
        awayCode: String,
        homeCode: String
    ): Boolean {
        val favTeams = getFavoriteTeams(context)
        val away = awayCode.trim().uppercase(Locale.US)
        val home = homeCode.trim().uppercase(Locale.US)
        if (favTeams.contains(away) || favTeams.contains(home)) return true
        if (getFavoriteGames(context).contains(eventId)) return true
        if (getPinnedGames(context).contains(eventId)) return true
        val pinnedTeam = getPinnedTeam(context)
        return pinnedTeam.isNotEmpty() && (pinnedTeam == away || pinnedTeam == home)
    }

    private fun readCsvSet(context: Context, key: String, uppercase: Boolean): Set<String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(key, null)
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(",")
            .map { value ->
                val trimmed = value.trim()
                if (uppercase) trimmed.uppercase(Locale.US) else trimmed
            }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun writeCsvSet(
        context: Context,
        key: String,
        values: Set<String>,
        uppercase: Boolean
    ): Set<String> {
        val cleaned = values.map { value ->
            val trimmed = value.trim()
            if (uppercase) trimmed.uppercase(Locale.US) else trimmed
        }.filter { it.isNotEmpty() }.toSet()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(key, cleaned.sorted().joinToString(",")).apply()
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

    fun getWidgetBgColorHex(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_WIDGET_BG_COLOR, DEFAULT_WIDGET_BG_COLOR).orEmpty().trim()
        return if (saved.matches(Regex("^#[0-9A-Fa-f]{6}$"))) saved.uppercase(Locale.US) else DEFAULT_WIDGET_BG_COLOR
    }

    fun saveWidgetBgColorHex(context: Context, hex: String): String {
        val normalized = hex.trim().let { if (it.startsWith("#")) it else "#$it" }.uppercase(Locale.US)
        val valid = if (normalized.matches(Regex("^#[0-9A-F]{6}$"))) normalized else DEFAULT_WIDGET_BG_COLOR
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_WIDGET_BG_COLOR, valid).apply()
        return valid
    }

    fun isDataSaverEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DATA_SAVER, false)
    }

    fun saveDataSaverEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_DATA_SAVER, enabled).apply()
    }

    fun getWidgetOpacity(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_WIDGET_OPACITY, DEFAULT_WIDGET_OPACITY).coerceIn(0, 100)
    }

    fun saveWidgetOpacity(context: Context, percent: Int): Int {
        val valid = percent.coerceIn(0, 100)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_WIDGET_OPACITY, valid).apply()
        return valid
    }

    fun getWidgetLayoutPreset(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_WIDGET_LAYOUT_PRESET, DEFAULT_WIDGET_LAYOUT_PRESET).orEmpty().trim()
        return if (WIDGET_LAYOUT_PRESETS.any { it.key == saved }) saved else DEFAULT_WIDGET_LAYOUT_PRESET
    }

    fun saveWidgetLayoutPreset(context: Context, key: String): String {
        val valid = if (WIDGET_LAYOUT_PRESETS.any { it.key == key }) key else DEFAULT_WIDGET_LAYOUT_PRESET
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_WIDGET_LAYOUT_PRESET, valid).apply()
        return valid
    }

    fun applyWidgetLayoutPreset(context: Context, key: String): WidgetLayoutPreset? {
        val preset = WIDGET_LAYOUT_PRESETS.firstOrNull { it.key == key } ?: run {
            saveWidgetLayoutPreset(context, DEFAULT_WIDGET_LAYOUT_PRESET)
            return null
        }
        saveWidgetLayoutPreset(context, preset.key)
        saveWidgetRowCount(context, preset.rowCount)
        saveWidgetOpacity(context, preset.opacity)
        saveWidgetBgColorHex(context, preset.colorHex)
        return preset
    }

    fun markWidgetLayoutCustom(context: Context) {
        saveWidgetLayoutPreset(context, DEFAULT_WIDGET_LAYOUT_PRESET)
    }

    /**
     * Monotonic nonce appended to RemoteViewsService intent URIs on forced refreshes so
     * aggressive launchers (e.g. Infinix XOS) always drop recycled adapter instances.
     */
    fun getWidgetRefreshNonce(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_WIDGET_REFRESH_NONCE, 0)
    }

    fun bumpWidgetRefreshNonce(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val next = (prefs.getInt(KEY_WIDGET_REFRESH_NONCE, 0) + 1).coerceAtLeast(1)
        prefs.edit().putInt(KEY_WIDGET_REFRESH_NONCE, next).commit()
        return next
    }

    private const val KEY_WIDGET_REFRESH_NONCE = "widget_refresh_nonce"
}
