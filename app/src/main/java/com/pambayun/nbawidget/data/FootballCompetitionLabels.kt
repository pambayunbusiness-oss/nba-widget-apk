package com.pambayun.nbawidget.data

/**
 * Maps raw competition slugs, ESPN league codes, and season-round tokens
 * to editorial labels for Share Match Card and match-detail metadata.
 */
object FootballCompetitionLabels {

    const val DEFAULT_SEASON = "2026-27"

    private val SEASON_PREFIX = Regex("""(?i)^(\d{4}-\d{2})(?:-|$)""")
    private val RAW_TOKEN = Regex("""(?i)^[a-z0-9]+(?:[._-][a-z0-9]+)+$""")

    fun shareLabel(
        leagueKey: String,
        leagueName: String = "",
        round: String = ""
    ): String {
        val name = leagueDisplayName(leagueKey, leagueName, round)
        val season = seasonLabel(round, leagueName, leagueKey)
        return "$name • Musim $season"
    }

    fun leagueDisplayName(
        leagueKey: String,
        leagueName: String = "",
        round: String = ""
    ): String {
        val blob = listOf(leagueKey, leagueName, round)
            .joinToString(" ")
            .trim()
            .lowercase()
        return when {
            blob.contains("europa") || tokenEquals(leagueKey, "uel") || tokenEquals(leagueName, "uel") ->
                "UEFA Europa League"
            blob.contains("champions") || tokenEquals(leagueKey, "ucl") ||
                tokenEquals(leagueName, "ucl") || blob.contains("uefa.champions") ->
                "UEFA Champions League"
            blob.contains("serie") || tokenEquals(leagueKey, "seriea") ||
                tokenEquals(leagueName, "seriea") || blob.contains("ita.1") ->
                "Serie A"
            blob.contains("premier") || blob.contains("english-premier") ||
                tokenEquals(leagueKey, "epl") || tokenEquals(leagueName, "epl") ||
                blob.contains("eng.1") ->
                "Premier League"
            leagueName.isNotBlank() && !looksLikeRawSlug(leagueName) -> leagueName.trim()
            else -> "Premier League"
        }
    }

    fun seasonLabel(vararg rawValues: String): String {
        rawValues.forEach { raw ->
            val match = SEASON_PREFIX.find(raw.trim())
            val season = match?.groupValues?.getOrNull(1)
            if (!season.isNullOrBlank()) return season
        }
        return DEFAULT_SEASON
    }

    fun roundCaption(
        round: String,
        leagueKey: String = "",
        leagueName: String = ""
    ): String {
        val raw = round.trim()
        if (raw.isBlank()) return ""
        if (isSeasonCompetitionSlug(raw)) {
            return "Musim ${seasonLabel(raw, leagueName, leagueKey)}"
        }
        val key = raw.lowercase().replace('_', '-').replace(' ', '-')
        return when (key) {
            "league-phase", "leaguephase" -> "League Phase"
            "knockout-round-playoffs", "playoffs", "playoff" -> "Playoff"
            "round-of-16", "roundof16", "rd-of-16" -> "16 Besar"
            "quarterfinals", "quarter-finals", "quarterfinal" -> "Perempat Final"
            "semifinals", "semi-finals", "semifinal" -> "Semifinal"
            "final" -> "Final"
            else -> if (looksLikeRawSlug(raw)) {
                shareLabel(leagueKey, leagueName.ifBlank { raw }, raw)
            } else {
                raw
            }
        }
    }

    fun looksLikeRawSlug(raw: String): Boolean {
        val value = raw.trim()
        if (value.isBlank()) return false
        val lower = value.lowercase()
        if (lower in KNOWN_CODES) return true
        if (isSeasonCompetitionSlug(lower)) return true
        return RAW_TOKEN.matches(lower) && (lower.contains('-') || lower.contains('.') || lower.contains('_'))
    }

    fun isSeasonCompetitionSlug(raw: String): Boolean {
        val lower = raw.trim().lowercase()
        if (!SEASON_PREFIX.containsMatchIn(lower)) return false
        return lower.contains("premier") ||
            lower.contains("serie") ||
            lower.contains("champions") ||
            lower.contains("europa") ||
            lower.contains("league")
    }

    private fun tokenEquals(raw: String, expected: String): Boolean {
        return raw.trim().equals(expected, ignoreCase = true)
    }

    private val KNOWN_CODES = setOf(
        "eng.1", "ita.1", "uefa.champions", "uefa.europa",
        "epl", "seriea", "ucl", "uel"
    )
}
