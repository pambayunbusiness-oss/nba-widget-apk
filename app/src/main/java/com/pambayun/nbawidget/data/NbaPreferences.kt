package com.pambayun.nbawidget.data

import android.content.Context
import java.util.Locale

object NbaPreferences {
    private const val PREFS_NAME = "nba_widget_prefs"
    private const val KEY_FAVORITES = "favorite_teams"
    private const val KEY_WIDGET_ROW_COUNT = "widget_row_count"
    private const val KEY_WIDGET_BG_COLOR = "widget_bg_color_hex"
    private const val KEY_WIDGET_OPACITY = "widget_opacity_pct"
    private const val KEY_DATA_SAVER = "data_saver_mode"

    data class WidgetColorPreset(val key: String, val label: String, val hex: String)

    val WIDGET_COLOR_PRESETS = listOf(
        WidgetColorPreset("obsidian", "Hitam OLED", "#000000"),
        WidgetColorPreset("purple", "Ungu Gelap", "#140A24"),
        WidgetColorPreset("midnight", "Biru Malam", "#0A192F"),
        WidgetColorPreset("emerald", "Emerald", "#0A1F18"),
        WidgetColorPreset("slate", "Slate", "#1E293B"),
        WidgetColorPreset("maroon", "Maroon", "#240B14")
    )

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
