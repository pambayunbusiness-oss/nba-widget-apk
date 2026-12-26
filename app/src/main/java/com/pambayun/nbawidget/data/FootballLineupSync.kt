package com.pambayun.nbawidget.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Keeps starter XI and bench tied to the correct club, player id, name, and shirt number.
 * Repo JSON is aligned to the match home/away codes. A fresh ESPN summary replaces a side
 * only when that roster belongs to the same club and still has a full XI.
 */
object FootballLineupSync {

    fun alignToMatch(detail: FootballGameDetail): FootballGameDetail {
        val aligned = alignSides(detail.lineups, detail.home.code, detail.away.code)
        val home = aligned.home?.let { normalizeTeam(it, detail.home.code, detail.home.name) }
        val away = aligned.away?.let { normalizeTeam(it, detail.away.code, detail.away.name) }
        val deduped = dropCrossSideDuplicates(home, away)
        return detail.copy(
            lineups = FootballLineups(
                available = detail.lineups.available ||
                    deduped.first?.starters?.isNotEmpty() == true ||
                    deduped.second?.starters?.isNotEmpty() == true,
                home = deduped.first,
                away = deduped.second
            )
        )
    }

    fun applyEspnSummary(detail: FootballGameDetail, summaryJson: String): FootballGameDetail {
        val parsed = parseEspnLineups(summaryJson) ?: return alignToMatch(detail)
        val homeEspn = sideForClub(parsed, detail.home.code, preferHome = true)
        val awayEspn = sideForClub(parsed, detail.away.code, preferHome = false)
        val home = chooseSide(detail.lineups.home, homeEspn, detail.home.code, detail.home.name)
        val away = chooseSide(detail.lineups.away, awayEspn, detail.away.code, detail.away.name)
        return alignToMatch(
            detail.copy(
                lineups = FootballLineups(
                    available = home?.starters?.isNotEmpty() == true || away?.starters?.isNotEmpty() == true,
                    home = home,
                    away = away
                )
            )
        )
    }

    private fun chooseSide(
        feed: FootballTeamLineup?,
        espn: FootballTeamLineup?,
        clubCode: String,
        clubName: String
    ): FootballTeamLineup? {
        if (espn != null && espn.starters.size >= 11 && clubMatches(espn.teamCode, clubCode)) {
            return espn.copy(
                teamCode = clubCode.ifBlank { espn.teamCode },
                teamName = espn.teamName.ifBlank { clubName },
                manager = espn.manager?.takeIf { it.isNotBlank() } ?: feed?.manager
            )
        }
        return feed
    }

    private fun sideForClub(
        parsed: FootballLineups,
        clubCode: String,
        preferHome: Boolean
    ): FootballTeamLineup? {
        val home = parsed.home
        val away = parsed.away
        if (clubCode.isNotBlank()) {
            if (home != null && clubMatches(home.teamCode, clubCode)) return home
            if (away != null && clubMatches(away.teamCode, clubCode)) return away
        }
        return if (preferHome) home else away
    }

    private fun alignSides(
        lineups: FootballLineups,
        homeCode: String,
        awayCode: String
    ): FootballLineups {
        var home = lineups.home
        var away = lineups.away
        val homeIsAwayClub = home != null && clubMatches(home.teamCode, awayCode) && !clubMatches(home.teamCode, homeCode)
        val awayIsHomeClub = away != null && clubMatches(away.teamCode, homeCode) && !clubMatches(away.teamCode, awayCode)
        if (homeIsAwayClub && awayIsHomeClub) {
            val swapped = home
            home = away
            away = swapped
        } else if (homeIsAwayClub && (away == null || !clubMatches(away.teamCode, awayCode))) {
            away = home
            home = null
        } else if (awayIsHomeClub && (home == null || !clubMatches(home.teamCode, homeCode))) {
            home = away
            away = null
        }
        return lineups.copy(home = home, away = away)
    }

    private fun normalizeTeam(
        team: FootballTeamLineup,
        clubCode: String,
        clubName: String
    ): FootballTeamLineup {
        val uniqueStarters = dedupe(team.starters).map { it.copy(starter = true) }
            .sortedWith(compareBy<FootballLineupPlayer> { it.formationPlace ?: 99 }.thenBy { it.name })
        val placed = uniqueStarters.filter { (it.formationPlace ?: 0) in 1..11 }
        val starters = (if (placed.size >= 11) placed else uniqueStarters).take(11)
        val overflow = uniqueStarters.filter { candidate -> starters.none { identityKey(it) == identityKey(candidate) } }
        val starterIds = starters.mapNotNull { it.athleteId?.takeIf { id -> id.isNotBlank() } }.toSet()
        val starterKeys = starters.map { identityKey(it) }.toSet()
        val bench = dedupe(overflow + team.substitutes)
            .filter { player ->
                val id = player.athleteId?.takeIf { it.isNotBlank() }
                if (id != null) id !in starterIds else identityKey(player) !in starterKeys
            }
            .map { it.copy(starter = false, formationPlace = null, coordX = null, coordY = null) }
        val formation = FootballPitchLayout.resolvedFormation(starters, team.formation)
        return team.copy(
            teamCode = clubCode.ifBlank { team.teamCode },
            teamName = team.teamName.ifBlank { clubName },
            formation = formation,
            starters = FootballPitchLayout.withComputedCoords(starters, formation),
            substitutes = bench
        )
    }

    private fun dropCrossSideDuplicates(
        home: FootballTeamLineup?,
        away: FootballTeamLineup?
    ): Pair<FootballTeamLineup?, FootballTeamLineup?> {
        if (home == null || away == null) return home to away
        val homeIds = (home.starters + home.substitutes).mapNotNull { it.athleteId?.takeIf { id -> id.isNotBlank() } }.toSet()
        if (homeIds.isEmpty()) return home to away
        fun strip(team: FootballTeamLineup): FootballTeamLineup {
            return team.copy(
                starters = team.starters.filter { it.athleteId.isNullOrBlank() || it.athleteId !in homeIds },
                substitutes = team.substitutes.filter { it.athleteId.isNullOrBlank() || it.athleteId !in homeIds }
            )
        }
        return home to strip(away)
    }

    private fun dedupe(players: List<FootballLineupPlayer>): List<FootballLineupPlayer> {
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<FootballLineupPlayer>()
        for (player in players) {
            val key = identityKey(player)
            if (!seen.add(key)) continue
            out.add(player)
        }
        return out
    }

    private fun identityKey(player: FootballLineupPlayer): String {
        val id = player.athleteId?.trim().orEmpty()
        if (id.isNotEmpty()) return "id:$id"
        return "name:${player.name.ifBlank { player.shortName }.lowercase(Locale.US)}|${player.jersey}"
    }

    private fun clubMatches(teamCode: String, clubCode: String): Boolean {
        if (teamCode.isBlank() || clubCode.isBlank()) return false
        return teamCode.equals(clubCode, ignoreCase = true)
    }

    private fun parseEspnLineups(summaryJson: String): FootballLineups? {
        return runCatching {
            val root = JSONObject(summaryJson)
            val rosters = root.optJSONArray("rosters") ?: return@runCatching null
            var home: FootballTeamLineup? = null
            var away: FootballTeamLineup? = null
            for (i in 0 until rosters.length()) {
                val roster = rosters.optJSONObject(i) ?: continue
                val side = roster.optString("homeAway", "").lowercase(Locale.US)
                val team = parseEspnTeam(roster) ?: continue
                when (side) {
                    "home" -> home = team
                    "away" -> away = team
                }
            }
            if (home == null && away == null) null
            else FootballLineups(available = true, home = home, away = away)
        }.getOrNull()
    }

    private fun parseEspnTeam(roster: JSONObject): FootballTeamLineup? {
        val teamObj = roster.optJSONObject("team") ?: JSONObject()
        val teamCode = teamObj.optString("abbreviation", "").trim().uppercase(Locale.US)
        val teamName = teamObj.optString("displayName", teamObj.optString("name", "")).trim()
        val formation = roster.optString("formation", "").trim().ifBlank { null }
        val manager = parseEspnManager(roster)
        val players = roster.optJSONArray("roster") ?: return null
        val starters = mutableListOf<FootballLineupPlayer>()
        val bench = mutableListOf<FootballLineupPlayer>()
        for (i in 0 until players.length()) {
            val entry = players.optJSONObject(i) ?: continue
            val player = parseEspnPlayer(entry) ?: continue
            if (player.starter) starters.add(player) else bench.add(player)
        }
        if (starters.isEmpty() && bench.isEmpty()) return null
        return FootballTeamLineup(
            teamCode = teamCode,
            teamName = teamName,
            formation = formation,
            manager = manager,
            starters = starters,
            substitutes = bench
        )
    }

    private fun parseEspnManager(roster: JSONObject): String? {
        val coach = roster.optJSONArray("coach")?.optJSONObject(0)
            ?: roster.optJSONObject("coach")
        val name = coach?.optString("displayName", coach.optString("name", ""))?.trim().orEmpty()
        return name.ifBlank { null }
    }

    private fun parseEspnPlayer(entry: JSONObject): FootballLineupPlayer? {
        val athlete = entry.optJSONObject("athlete") ?: JSONObject()
        val athleteId = athlete.optString("id", "").trim().ifBlank { null }
        val name = athlete.optString("displayName", athlete.optString("fullName", "")).trim()
        val shortName = athlete.optString("shortName", name).trim().ifBlank { name }
        if (name.isBlank() && shortName.isBlank() && athleteId == null) return null
        val jersey = entry.optString("jersey", "").trim().ifBlank {
            athlete.optString("jersey", "").trim()
        }
        val posObj = entry.optJSONObject("position")
        val position = posObj?.optString("abbreviation", "")?.trim().orEmpty()
        val positionName = posObj?.optString("displayName", posObj.optString("name", position))?.trim().orEmpty()
        val starter = entry.optBoolean("starter", false)
        val formationPlace = entry.optString("formationPlace", "").trim().toIntOrNull()
            ?: entry.optInt("formationPlace", -1).takeIf { it > 0 }
        return FootballLineupPlayer(
            athleteId = athleteId,
            name = name.ifBlank { shortName },
            shortName = shortName.ifBlank { name },
            jersey = jersey,
            position = position,
            positionName = positionName.ifBlank { position },
            starter = starter,
            active = entry.optBoolean("active", false),
            subbedIn = entry.optBoolean("subbedIn", false),
            subbedOut = entry.optBoolean("subbedOut", false),
            subMinute = null,
            formationPlace = if (starter) formationPlace else null,
            coordX = null,
            coordY = null,
            rating = parseEspnRating(entry.optJSONArray("stats")),
            headshotUrl = athlete.optJSONObject("headshot")?.optString("href")?.trim()?.ifBlank { null },
            jerseyImageUrl = null,
            stats = parseEspnStats(entry.optJSONArray("stats"))
        )
    }

    private fun parseEspnRating(stats: JSONArray?): Float? {
        if (stats == null) return null
        for (i in 0 until stats.length()) {
            val stat = stats.optJSONObject(i) ?: continue
            val key = stat.optString("name", "")
            if (key != "rating" && key != "playerRating") continue
            val value = stat.optDouble("value", Double.NaN)
            if (!value.isNaN() && value > 0.0 && value <= 10.0) return value.toFloat()
        }
        return null
    }

    private fun parseEspnStats(stats: JSONArray?): FootballPlayerStats {
        if (stats == null) return FootballPlayerStats()
        val map = mutableMapOf<String, Int>()
        for (i in 0 until stats.length()) {
            val stat = stats.optJSONObject(i) ?: continue
            val key = stat.optString("name", "")
            if (key.isBlank()) continue
            map[key] = stat.optDouble("value", 0.0).toInt()
        }
        fun first(vararg keys: String): Int = keys.firstNotNullOfOrNull { map[it] } ?: 0
        return FootballPlayerStats(
            goals = first("totalGoals", "goals"),
            assists = first("goalAssists", "assists"),
            yellowCards = first("yellowCards"),
            redCards = first("redCards"),
            shots = first("totalShots", "shots"),
            shotsOnTarget = first("shotsOnTarget"),
            saves = first("saves"),
            foulsCommitted = first("foulsCommitted"),
            foulsSuffered = first("foulsSuffered")
        )
    }
}
