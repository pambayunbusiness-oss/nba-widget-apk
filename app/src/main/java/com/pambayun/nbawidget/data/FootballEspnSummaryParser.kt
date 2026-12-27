package com.pambayun.nbawidget.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Parses ESPN soccer summary payloads for substitutions, lineups, and goal scorers.
 * Used as a Segarkan fallback for both LIVE and FINAL matches.
 */
object FootballEspnSummaryParser {

    fun merge(detail: FootballGameDetail, summaryJson: String): FootballGameDetail {
        val root = runCatching { JSONObject(summaryJson) }.getOrNull() ?: return detail
        val teamIdToCode = buildTeamIdMap(root, detail)
        val espnEvents = parseEspnKeyEvents(root.optJSONArray("keyEvents"), teamIdToCode)
        val mergedEvents = when {
            espnEvents.size >= detail.keyEvents.size && espnEvents.isNotEmpty() -> espnEvents
            detail.keyEvents.isNotEmpty() -> detail.keyEvents
            else -> espnEvents
        }
        val mergedLineups = mergeRosters(detail, root, teamIdToCode)
        val espnStats = parseEspnTeamStats(root)
        val enriched = FootballMatchEvents.enrich(
            detail.copy(
                keyEvents = mergedEvents,
                lineups = mergedLineups,
                homeStats = mergeTeamStats(detail.homeStats, espnStats.first),
                awayStats = mergeTeamStats(detail.awayStats, espnStats.second)
            )
        )
        return enriched
    }

    private fun parseEspnTeamStats(root: JSONObject): Pair<FootballTeamStats, FootballTeamStats> {
        val teams = root.optJSONObject("boxscore")?.optJSONArray("teams") ?: return FootballTeamStats() to FootballTeamStats()
        var home = FootballTeamStats()
        var away = FootballTeamStats()
        for (i in 0 until teams.length()) {
            val team = teams.optJSONObject(i) ?: continue
            val parsed = parseEspnSideStats(team.optJSONArray("statistics"))
            when (team.optString("homeAway", "").trim().lowercase(Locale.US)) {
                "home" -> home = parsed
                "away" -> away = parsed
            }
        }
        return home to away
    }

    private fun parseEspnSideStats(arr: JSONArray?): FootballTeamStats {
        if (arr == null) return FootballTeamStats()
        val map = mutableMapOf<String, String>()
        for (i in 0 until arr.length()) {
            val st = arr.optJSONObject(i) ?: continue
            val name = st.optString("name", "").trim()
            if (name.isBlank()) continue
            val display = st.optString("displayValue", "").trim()
            val value = when {
                display.isNotBlank() && !display.equals("null", ignoreCase = true) -> display
                st.has("value") && !st.isNull("value") -> st.opt("value")?.toString()?.trim().orEmpty()
                else -> ""
            }
            if (value.isNotBlank()) map[name] = value
        }
        fun pick(vararg keys: String): String {
            keys.forEach { key ->
                val raw = map[key]?.trim().orEmpty()
                if (raw.isNotBlank() && raw != "-") return raw
            }
            return "-"
        }
        return FootballTeamStats(
            possession = pick("possessionPct", "possession"),
            shots = pick("totalShots", "shots"),
            shotsOnTarget = pick("shotsOnTarget"),
            corners = pick("wonCorners", "corners"),
            fouls = pick("foulsCommitted", "fouls"),
            yellowCards = pick("yellowCards"),
            redCards = pick("redCards"),
            offsides = pick("offsides"),
            saves = pick("saves"),
            passes = pick("totalPasses", "passes"),
            passAccuracy = pick("passPct", "passAccuracy"),
            accuratePasses = pick("accuratePasses")
        )
    }

    private fun mergeTeamStats(existing: FootballTeamStats, incoming: FootballTeamStats): FootballTeamStats {
        if (!incoming.hasAnyData()) return existing
        if (!existing.hasAnyData()) return incoming
        fun prefer(next: String, prev: String): String =
            next.takeIf { it.isNotBlank() && it != "-" } ?: prev
        return existing.copy(
            possession = prefer(incoming.possession, existing.possession),
            shots = prefer(incoming.shots, existing.shots),
            shotsOnTarget = prefer(incoming.shotsOnTarget, existing.shotsOnTarget),
            corners = prefer(incoming.corners, existing.corners),
            fouls = prefer(incoming.fouls, existing.fouls),
            yellowCards = prefer(incoming.yellowCards, existing.yellowCards),
            redCards = prefer(incoming.redCards, existing.redCards),
            offsides = prefer(incoming.offsides, existing.offsides),
            saves = prefer(incoming.saves, existing.saves),
            passes = prefer(incoming.passes, existing.passes),
            passAccuracy = prefer(incoming.passAccuracy, existing.passAccuracy),
            accuratePasses = prefer(incoming.accuratePasses, existing.accuratePasses)
        )
    }

    private fun parseEspnKeyEvents(
        arr: JSONArray?,
        teamIdToCode: Map<String, String>
    ): List<FootballKeyEvent> {
        if (arr == null) return emptyList()
        val list = mutableListOf<FootballKeyEvent>()
        for (i in 0 until arr.length()) {
            val ev = arr.optJSONObject(i) ?: continue
            val typeObj = ev.optJSONObject("type")
            val clockObj = ev.optJSONObject("clock")
            val periodObj = ev.optJSONObject("period")
            val teamObj = ev.optJSONObject("team")
            var teamCode = teamObj?.optString("abbreviation", "")?.trim()?.uppercase(Locale.US).orEmpty()
            if (teamCode.isBlank()) {
                val teamId = teamObj?.optString("id", "")?.trim().orEmpty()
                if (teamId.isNotBlank()) teamCode = teamIdToCode[teamId].orEmpty()
            }
            val type = (typeObj?.optString("type") ?: typeObj?.optString("text") ?: ev.optString("type"))
                .trim()
                .lowercase(Locale.US)
            val text = ev.optString("text", ev.optString("shortText", "")).trim()
            list.add(
                FootballKeyEvent(
                    sequence = i + 1,
                    period = periodObj?.optInt("number", 0) ?: ev.optInt("period", 0),
                    clock = clockObj?.optString("displayValue", "")?.trim()
                        ?: ev.optString("clock", "").trim(),
                    type = type,
                    text = text,
                    scoringPlay = ev.optBoolean("scoringPlay", false),
                    team = teamCode
                )
            )
        }
        return list
    }

    private fun mergeRosters(
        detail: FootballGameDetail,
        root: JSONObject,
        teamIdToCode: Map<String, String>
    ): FootballLineups {
        val rosters = root.optJSONArray("rosters") ?: return detail.lineups
        var home = detail.lineups.home
        var away = detail.lineups.away
        var available = detail.lineups.available
        for (i in 0 until rosters.length()) {
            val rosterObj = rosters.optJSONObject(i) ?: continue
            val side = rosterObj.optString("homeAway", "").lowercase(Locale.US)
            val parsed = parseEspnTeamLineup(rosterObj, teamIdToCode) ?: continue
            when (side) {
                "home" -> home = mergeTeamLineup(home, parsed)
                "away" -> away = mergeTeamLineup(away, parsed)
            }
            if (parsed.starters.isNotEmpty()) available = true
        }
        return detail.lineups.copy(
            available = available || home?.starters?.isNotEmpty() == true || away?.starters?.isNotEmpty() == true,
            home = home,
            away = away
        )
    }

    private fun mergeTeamLineup(
        existing: FootballTeamLineup?,
        incoming: FootballTeamLineup
    ): FootballTeamLineup {
        if (existing == null) return incoming
        return existing.copy(
            formation = existing.formation?.takeIf { it.isNotBlank() } ?: incoming.formation,
            manager = existing.manager?.takeIf { it.isNotBlank() } ?: incoming.manager,
            starters = mergePlayers(existing.starters, incoming.starters),
            substitutes = mergePlayers(existing.substitutes, incoming.substitutes)
        )
    }

    private fun mergePlayers(
        existing: List<FootballLineupPlayer>,
        incoming: List<FootballLineupPlayer>
    ): List<FootballLineupPlayer> {
        if (existing.isEmpty()) return incoming
        if (incoming.isEmpty()) return existing
        return existing.map { player ->
            val match = incoming.firstOrNull { other ->
                (!player.athleteId.isNullOrBlank() && player.athleteId == other.athleteId) ||
                    FootballMatchEvents.namesMatch(player.name, other.name) ||
                    FootballMatchEvents.namesMatch(player.shortName, other.shortName)
            } ?: return@map player
            player.copy(
                subbedIn = player.subbedIn || match.subbedIn,
                subbedOut = player.subbedOut || match.subbedOut,
                subMinute = player.subMinute?.takeIf { it.isNotBlank() } ?: match.subMinute,
                stats = mergeStats(player.stats, match.stats)
            )
        }
    }

    private fun mergeStats(base: FootballPlayerStats, overlay: FootballPlayerStats): FootballPlayerStats {
        return base.copy(
            goals = maxOf(base.goals, overlay.goals),
            assists = maxOf(base.assists, overlay.assists),
            yellowCards = maxOf(base.yellowCards, overlay.yellowCards),
            redCards = maxOf(base.redCards, overlay.redCards),
            shots = maxOf(base.shots, overlay.shots),
            shotsOnTarget = maxOf(base.shotsOnTarget, overlay.shotsOnTarget),
            saves = maxOf(base.saves, overlay.saves),
            foulsCommitted = maxOf(base.foulsCommitted, overlay.foulsCommitted),
            foulsSuffered = maxOf(base.foulsSuffered, overlay.foulsSuffered)
        )
    }

    private fun parseEspnTeamLineup(
        rosterObj: JSONObject,
        teamIdToCode: Map<String, String>
    ): FootballTeamLineup? {
        val team = rosterObj.optJSONObject("team") ?: JSONObject()
        var code = team.optString("abbreviation", "").trim().uppercase(Locale.US)
        if (code.isBlank()) {
            val id = team.optString("id", "").trim()
            code = teamIdToCode[id].orEmpty()
        }
        val name = team.optString("displayName", team.optString("name", "")).trim()
        val formation = rosterObj.optString("formation", "").trim().ifBlank { null }
        val starters = mutableListOf<FootballLineupPlayer>()
        val substitutes = mutableListOf<FootballLineupPlayer>()
        val roster = rosterObj.optJSONArray("roster") ?: JSONArray()
        for (i in 0 until roster.length()) {
            val entry = roster.optJSONObject(i) ?: continue
            val player = parseEspnPlayer(entry) ?: continue
            if (player.starter) starters.add(player) else substitutes.add(player)
        }
        if (starters.isEmpty() && substitutes.isEmpty()) return null
        return FootballTeamLineup(
            teamCode = code,
            teamName = name,
            formation = formation,
            manager = null,
            starters = starters,
            substitutes = substitutes
        )
    }

    private fun parseEspnPlayer(entry: JSONObject): FootballLineupPlayer? {
        val athlete = entry.optJSONObject("athlete") ?: JSONObject()
        val name = athlete.optString("displayName", athlete.optString("fullName", "")).trim()
        if (name.isBlank()) return null
        val shortName = athlete.optString("shortName", name).trim().ifBlank { name }
        val pos = entry.optJSONObject("position")
        val stats = parseEspnStats(entry.optJSONArray("stats"))
        val subMinute = extractPlayMinute(entry.optJSONArray("plays"))
        return FootballLineupPlayer(
            athleteId = athlete.optString("id", "").trim().ifBlank { null },
            name = name,
            shortName = shortName,
            jersey = entry.optString("jersey", athlete.optString("jersey", "")).trim(),
            position = pos?.optString("abbreviation", "")?.trim().orEmpty(),
            positionName = pos?.optString("displayName", pos.optString("name", ""))?.trim().orEmpty(),
            starter = entry.optBoolean("starter", false),
            active = entry.optBoolean("active", false),
            subbedIn = entry.optBoolean("subbedIn", false),
            subbedOut = entry.optBoolean("subbedOut", false),
            subMinute = subMinute,
            formationPlace = entry.optString("formationPlace", "").toIntOrNull(),
            coordX = null,
            coordY = null,
            rating = null,
            headshotUrl = null,
            jerseyImageUrl = null,
            stats = stats
        )
    }

    private fun parseEspnStats(arr: JSONArray?): FootballPlayerStats {
        if (arr == null) return FootballPlayerStats()
        val map = mutableMapOf<String, Int>()
        for (i in 0 until arr.length()) {
            val st = arr.optJSONObject(i) ?: continue
            val key = st.optString("name", "").trim()
            if (key.isBlank()) continue
            val value = when {
                st.has("value") && !st.isNull("value") -> st.optDouble("value", 0.0).toInt()
                else -> st.optString("displayValue", "0").toIntOrNull() ?: 0
            }
            map[key] = value
        }
        return FootballPlayerStats(
            goals = map["totalGoals"] ?: map["goals"] ?: 0,
            assists = map["goalAssists"] ?: map["assists"] ?: 0,
            yellowCards = map["yellowCards"] ?: 0,
            redCards = map["redCards"] ?: 0,
            shots = map["shots"] ?: map["totalShots"] ?: 0,
            shotsOnTarget = map["shotsOnTarget"] ?: 0,
            saves = map["saves"] ?: 0,
            foulsCommitted = map["foulsCommitted"] ?: 0,
            foulsSuffered = map["foulsSuffered"] ?: 0
        )
    }

    private fun extractPlayMinute(plays: JSONArray?): String? {
        if (plays == null) return null
        for (i in 0 until plays.length()) {
            val pl = plays.optJSONObject(i) ?: continue
            if (!pl.optBoolean("substitution", false)) continue
            val clockObj = pl.optJSONObject("clock")
            val raw = clockObj?.optString("displayValue", "")?.trim()
                ?: pl.optString("clock", "").trim()
            if (raw.isNotBlank()) return FootballMatchEvents.formatMinute(raw)
        }
        return null
    }

    private fun buildTeamIdMap(root: JSONObject, detail: FootballGameDetail): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val header = root.optJSONObject("header")
        val competitors = header?.optJSONArray("competitions")
            ?.optJSONObject(0)
            ?.optJSONArray("competitors")
        if (competitors != null) {
            for (i in 0 until competitors.length()) {
                val c = competitors.optJSONObject(i) ?: continue
                val team = c.optJSONObject("team") ?: continue
                val id = team.optString("id", "").trim()
                val code = team.optString("abbreviation", "").trim().uppercase(Locale.US)
                if (id.isNotBlank() && code.isNotBlank()) map[id] = code
            }
        }
        val rosters = root.optJSONArray("rosters")
        if (rosters != null) {
            for (i in 0 until rosters.length()) {
                val r = rosters.optJSONObject(i) ?: continue
                val team = r.optJSONObject("team") ?: continue
                val id = team.optString("id", "").trim()
                var code = team.optString("abbreviation", "").trim().uppercase(Locale.US)
                if (code.isBlank()) {
                    code = when (r.optString("homeAway", "").lowercase(Locale.US)) {
                        "home" -> detail.home.code
                        "away" -> detail.away.code
                        else -> ""
                    }
                }
                if (id.isNotBlank() && code.isNotBlank()) map.putIfAbsent(id, code)
            }
        }
        return map
    }
}
