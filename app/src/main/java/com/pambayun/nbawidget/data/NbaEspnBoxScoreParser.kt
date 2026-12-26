package com.pambayun.nbawidget.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Parses ESPN NBA summary `boxscore.players` payloads used by the direct-to-ESPN live fallback.
 * Team rows are matched by teamId first, then canonical abbreviation / homeAway.
 */
object NbaEspnBoxScoreParser {

    data class ParsedBoxScore(
        val away: List<PlayerBoxScore>,
        val home: List<PlayerBoxScore>,
        val parseFailed: Boolean,
        val rosterPresent: Boolean
    ) {
        val hasPlayers: Boolean get() = away.isNotEmpty() || home.isNotEmpty()
    }

    data class ParsedTeamStats(
        val away: TeamStats,
        val home: TeamStats,
        val parseFailed: Boolean
    )

    fun looksLikeEspnSummary(root: JSONObject): Boolean {
        return root.has("boxscore") || (root.has("header") && root.has("plays"))
    }

    fun parseBoxScore(
        root: JSONObject,
        awayCode: String,
        homeCode: String,
        awayTeamId: String = "",
        homeTeamId: String = ""
    ): ParsedBoxScore {
        val boxscore = root.optJSONObject("boxscore")
            ?: return ParsedBoxScore(emptyList(), emptyList(), parseFailed = false, rosterPresent = false)
        val players = boxscore.optJSONArray("players")
            ?: return ParsedBoxScore(emptyList(), emptyList(), parseFailed = false, rosterPresent = false)
        if (players.length() == 0) {
            return ParsedBoxScore(emptyList(), emptyList(), parseFailed = false, rosterPresent = false)
        }

        val idMap = teamIdSideMap(root, awayTeamId, homeTeamId)
        val canonAway = canonicalNbaCode(awayCode)
        val canonHome = canonicalNbaCode(homeCode)

        var away = emptyList<PlayerBoxScore>()
        var home = emptyList<PlayerBoxScore>()
        var matched = 0
        var failedGroups = 0

        for (i in 0 until players.length()) {
            val teamEntry = players.optJSONObject(i) ?: continue
            val side = resolveSide(teamEntry, idMap, canonAway, canonHome) ?: continue
            val parsed = parseTeamPlayers(teamEntry)
            if (parsed == null) {
                failedGroups++
                continue
            }
            matched++
            if (side == "away") away = parsed else home = parsed
        }

        val parseFailed = matched == 0 && (failedGroups > 0 || players.length() > 0)
        return ParsedBoxScore(
            away = away,
            home = home,
            parseFailed = parseFailed,
            rosterPresent = matched > 0
        )
    }

    fun parseTeamStats(
        root: JSONObject,
        awayCode: String,
        homeCode: String,
        awayTeamId: String = "",
        homeTeamId: String = ""
    ): ParsedTeamStats {
        val boxscore = root.optJSONObject("boxscore")
            ?: return ParsedTeamStats(TeamStats(), TeamStats(), parseFailed = false)
        val teams = boxscore.optJSONArray("teams")
            ?: return ParsedTeamStats(TeamStats(), TeamStats(), parseFailed = false)

        val idMap = teamIdSideMap(root, awayTeamId, homeTeamId)
        val canonAway = canonicalNbaCode(awayCode)
        val canonHome = canonicalNbaCode(homeCode)
        var away = TeamStats()
        var home = TeamStats()
        var matched = 0

        for (i in 0 until teams.length()) {
            val teamEntry = teams.optJSONObject(i) ?: continue
            val side = resolveSide(teamEntry, idMap, canonAway, canonHome) ?: continue
            val stats = parseEspnTeamStats(teamEntry.optJSONArray("statistics"))
            matched++
            if (side == "away") away = stats else home = stats
        }
        return ParsedTeamStats(away, home, parseFailed = teams.length() > 0 && matched == 0)
    }

    fun parsePlayByPlay(root: JSONObject, maxPlays: Int = 80): List<PlayEvent> {
        val raw = root.optJSONArray("plays") ?: return emptyList()
        val out = mutableListOf<PlayEvent>()
        for (i in raw.length() - 1 downTo 0) {
            val p = raw.optJSONObject(i) ?: continue
            val text = p.optString("text", "").trim()
            if (text.isEmpty()) continue
            val periodObj = p.optJSONObject("period")
            val periodNum = periodObj?.optInt("number", 0) ?: p.optInt("period", 0)
            val periodLabel = when {
                periodNum in 1..4 -> "Q$periodNum"
                periodNum > 4 -> "OT${periodNum - 4}"
                else -> periodObj?.optString("displayValue", "").orEmpty()
            }
            val clockObj = p.optJSONObject("clock")
            val clock = clockObj?.optString("displayValue", "")?.trim()
                ?: p.optString("clock", "").trim()
            val teamObj = p.optJSONObject("team")
            val seq = p.optString("sequenceNumber", "").toIntOrNull()
                ?: p.optInt("sequenceNumber", 0)
            out.add(
                PlayEvent(
                    sequence = seq,
                    period = periodNum,
                    periodLabel = periodLabel,
                    clock = clock,
                    text = text,
                    awayScore = p.optInt("awayScore", 0),
                    homeScore = p.optInt("homeScore", 0),
                    scoringPlay = p.optBoolean("scoringPlay", false),
                    team = canonicalNbaCode(teamObj?.optString("abbreviation", "").orEmpty())
                )
            )
            if (out.size >= maxPlays) break
        }
        return out
    }

    fun headerTeamIds(root: JSONObject): Pair<String, String> {
        val competitors = root.optJSONObject("header")
            ?.optJSONArray("competitions")
            ?.optJSONObject(0)
            ?.optJSONArray("competitors")
            ?: return "" to ""
        var awayId = ""
        var homeId = ""
        for (i in 0 until competitors.length()) {
            val c = competitors.optJSONObject(i) ?: continue
            val team = c.optJSONObject("team")
            val id = team?.optString("id", "")?.trim().orEmpty()
                .ifBlank { c.optString("id", "").trim() }
            when (c.optString("homeAway", "").lowercase(Locale.US)) {
                "away" -> awayId = id
                "home" -> homeId = id
            }
        }
        return awayId to homeId
    }

    fun canonicalNbaCode(raw: String): String {
        val code = raw.trim().uppercase(Locale.US)
        return TEAM_CODE_ALIASES[code] ?: code
    }

    fun normalizeCountingStat(raw: String, dnp: Boolean, shooting: Boolean = false): String {
        val cleaned = raw.trim()
        if (dnp) {
            return if (cleaned.isEmpty() || cleaned == "-" || cleaned.equals("DNP", true)) {
                if (shooting) "-" else "-"
            } else cleaned
        }
        if (cleaned.isEmpty() || cleaned == "-" || cleaned.equals("null", true)) {
            return if (shooting) "0-0" else "0"
        }
        return cleaned
    }

    fun normalizeMinutes(raw: String, dnp: Boolean): String {
        if (dnp) return "DNP"
        val cleaned = raw.trim()
        if (cleaned.isEmpty() || cleaned == "-" || cleaned.equals("null", true)) return "0"
        if (cleaned.equals("DNP", true)) return "DNP"
        return cleaned
    }

    fun normalizeOptionalStat(raw: String, dnp: Boolean): String {
        if (dnp) return "-"
        val cleaned = raw.trim()
        if (cleaned.isEmpty() || cleaned == "-" || cleaned.equals("null", true) || cleaned.equals("DNP", true)) {
            return "-"
        }
        return cleaned
    }

    private fun parseTeamPlayers(teamEntry: JSONObject): List<PlayerBoxScore>? {
        val groups = teamEntry.optJSONArray("statistics") ?: return emptyList()
        if (groups.length() == 0) return emptyList()
        val group = groups.optJSONObject(0) ?: return null
        val index = buildStatIndex(group)
        val athletes = group.optJSONArray("athletes") ?: return emptyList()
        val out = mutableListOf<PlayerBoxScore>()
        for (i in 0 until athletes.length()) {
            val row = athletes.optJSONObject(i) ?: continue
            val athlete = row.optJSONObject("athlete") ?: JSONObject()
            val athleteId = clean(athlete, "id")
            val jersey = clean(athlete, "jersey")
            val headshotUrl = headshotUrl(athlete, athleteId)
            val dnp = row.optBoolean("didNotPlay", false)
            val statsList = stringList(row.optJSONArray("stats"))
            val name = clean(athlete, "shortName")
                .ifBlank { clean(athlete, "displayName") }
                .ifBlank { "-" }
            val position = athlete.optJSONObject("position")
                ?.optString("abbreviation", "")
                ?.trim()
                .orEmpty()
            if (dnp && statsList.isEmpty()) {
                out.add(
                    PlayerBoxScore(
                        name = name,
                        position = position,
                        starter = row.optBoolean("starter", false),
                        dnp = true,
                        min = "DNP",
                        pts = "-",
                        reb = "-",
                        ast = "-",
                        stl = "-",
                        blk = "-",
                        fg = "-",
                        threePt = "-",
                        ft = "-",
                        athleteId = athleteId,
                        headshotUrl = headshotUrl,
                        jersey = jersey,
                        pf = "-",
                        tov = "-",
                        oreb = "-",
                        dreb = "-",
                        plusMinus = "-"
                    )
                )
                continue
            }
            out.add(
                PlayerBoxScore(
                    name = name,
                    position = position,
                    starter = row.optBoolean("starter", false),
                    dnp = dnp,
                    min = normalizeMinutes(statValue(statsList, index, "MIN", "minutes"), dnp),
                    pts = normalizeCountingStat(statValue(statsList, index, "PTS", "points"), dnp),
                    reb = normalizeCountingStat(statValue(statsList, index, "REB", "rebounds"), dnp),
                    ast = normalizeCountingStat(statValue(statsList, index, "AST", "assists"), dnp),
                    stl = normalizeCountingStat(statValue(statsList, index, "STL", "steals"), dnp),
                    blk = normalizeCountingStat(statValue(statsList, index, "BLK", "blocks"), dnp),
                    fg = normalizeCountingStat(
                        statValue(statsList, index, "FG", "fieldGoalsMade-fieldGoalsAttempted"),
                        dnp,
                        shooting = true
                    ),
                    threePt = normalizeCountingStat(
                        statValue(statsList, index, "3PT", "threePointFieldGoalsMade-threePointFieldGoalsAttempted"),
                        dnp,
                        shooting = true
                    ),
                    ft = normalizeCountingStat(
                        statValue(statsList, index, "FT", "freeThrowsMade-freeThrowsAttempted"),
                        dnp,
                        shooting = true
                    ),
                    athleteId = athleteId,
                    headshotUrl = headshotUrl,
                    jersey = jersey,
                    pf = normalizeOptionalStat(statValue(statsList, index, "PF", "fouls"), dnp),
                    tov = normalizeOptionalStat(
                        statValue(statsList, index, "TO", "turnovers").ifBlank {
                            statValue(statsList, index, "TOV", "turnovers")
                        },
                        dnp
                    ),
                    oreb = normalizeOptionalStat(statValue(statsList, index, "OREB", "offensiveRebounds"), dnp),
                    dreb = normalizeOptionalStat(statValue(statsList, index, "DREB", "defensiveRebounds"), dnp),
                    plusMinus = normalizeOptionalStat(statValue(statsList, index, "+/-", "plusMinus"), dnp)
                )
            )
        }
        return out
    }

    private fun parseEspnTeamStats(arr: JSONArray?): TeamStats {
        if (arr == null) return TeamStats()
        val map = HashMap<String, String>()
        for (i in 0 until arr.length()) {
            val stat = arr.optJSONObject(i) ?: continue
            val name = stat.optString("name", "").trim()
            if (name.isEmpty()) continue
            val value = stat.optString("displayValue", "").trim().ifBlank { "-" }
            map[name] = value
        }
        fun pct(key: String): String {
            val raw = map[key] ?: return "-"
            if (raw == "-" || raw.isBlank()) return "-"
            return if (raw.endsWith("%")) raw else "$raw%"
        }
        return TeamStats(
            rebounds = map["totalRebounds"] ?: map["rebounds"] ?: "-",
            assists = map["assists"] ?: "-",
            steals = map["steals"] ?: "-",
            blocks = map["blocks"] ?: "-",
            turnovers = map["totalTurnovers"] ?: map["turnovers"] ?: "-",
            fgPct = pct("fieldGoalPct"),
            threePct = pct("threePointFieldGoalPct"),
            ftPct = pct("freeThrowPct"),
            fgMadeAtt = map["fieldGoalsMade-fieldGoalsAttempted"] ?: "-",
            threeMadeAtt = map["threePointFieldGoalsMade-threePointFieldGoalsAttempted"] ?: "-",
            ftMadeAtt = map["freeThrowsMade-freeThrowsAttempted"] ?: "-"
        )
    }

    private fun resolveSide(
        teamEntry: JSONObject,
        idMap: Map<String, String>,
        awayCode: String,
        homeCode: String
    ): String? {
        val homeAway = teamEntry.optString("homeAway", "").trim().lowercase(Locale.US)
        if (homeAway == "away" || homeAway == "home") return homeAway

        val team = teamEntry.optJSONObject("team") ?: JSONObject()
        val teamId = team.optString("id", "").trim()
        if (teamId.isNotBlank()) {
            idMap[teamId]?.let { return it }
        }
        val abbr = canonicalNbaCode(team.optString("abbreviation", ""))
        if (abbr.isNotBlank() && abbr == awayCode) return "away"
        if (abbr.isNotBlank() && abbr == homeCode) return "home"
        return null
    }

    private fun teamIdSideMap(
        root: JSONObject,
        awayTeamId: String,
        homeTeamId: String
    ): Map<String, String> {
        val map = HashMap<String, String>()
        if (awayTeamId.isNotBlank()) map[awayTeamId] = "away"
        if (homeTeamId.isNotBlank()) map[homeTeamId] = "home"
        val (headerAway, headerHome) = headerTeamIds(root)
        if (headerAway.isNotBlank()) map[headerAway] = "away"
        if (headerHome.isNotBlank()) map[headerHome] = "home"
        return map
    }

    private fun buildStatIndex(group: JSONObject): Map<String, Int> {
        val index = HashMap<String, Int>()
        fun ingest(arr: JSONArray?, transform: (String) -> String) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val key = transform(arr.optString(i, "").trim())
                if (key.isNotEmpty() && !index.containsKey(key)) {
                    index[key] = i
                }
            }
        }
        ingest(group.optJSONArray("labels")) { it.uppercase(Locale.US) }
        ingest(group.optJSONArray("names")) { it.uppercase(Locale.US) }
        ingest(group.optJSONArray("keys")) { it }
        return index
    }

    private fun statValue(
        stats: List<String>,
        index: Map<String, Int>,
        label: String,
        key: String
    ): String {
        val pos = index[label] ?: index[key] ?: return ""
        if (pos < 0 || pos >= stats.size) return ""
        return stats[pos]
    }

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val raw = arr.opt(i)
            val text = when (raw) {
                null, JSONObject.NULL -> ""
                is Number -> {
                    val d = raw.toDouble()
                    if (d % 1.0 == 0.0) d.toLong().toString() else raw.toString()
                }
                else -> raw.toString()
            }.trim()
            out.add(text)
        }
        return out
    }

    private fun headshotUrl(athlete: JSONObject, athleteId: String): String {
        val headshot = athlete.opt("headshot")
        val fromObj = when (headshot) {
            is JSONObject -> headshot.optString("href", "").trim()
            is String -> headshot.trim()
            else -> ""
        }
        if (fromObj.isNotBlank()) return fromObj
        return if (athleteId.isNotBlank() && athleteId.all { it.isDigit() }) {
            "https://a.espncdn.com/i/headshots/nba/players/full/$athleteId.png"
        } else {
            ""
        }
    }

    private fun clean(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val raw = obj.opt(key) ?: return ""
        val str = when (raw) {
            is Double -> if (raw % 1.0 == 0.0) raw.toLong().toString() else raw.toString()
            is Float -> if (raw % 1f == 0f) raw.toLong().toString() else raw.toString()
            else -> raw.toString()
        }.trim()
        return if (str.equals("null", ignoreCase = true)) "" else str
    }

    private val TEAM_CODE_ALIASES = mapOf(
        "WAS" to "WSH",
        "WSH" to "WSH",
        "NYK" to "NY",
        "NY" to "NY",
        "SAS" to "SA",
        "SA" to "SA",
        "GSW" to "GS",
        "GS" to "GS",
        "NOP" to "NO",
        "NO" to "NO",
        "UTA" to "UTAH",
        "UTAH" to "UTAH",
        "PHO" to "PHX",
        "PHX" to "PHX",
        "BRK" to "BKN",
        "BKN" to "BKN",
        "CHO" to "CHA",
        "CHA" to "CHA"
    )
}
