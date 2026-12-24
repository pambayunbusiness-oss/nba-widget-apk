package com.pambayun.nbawidget.data

import org.json.JSONArray
import org.json.JSONObject

object NbaJsonParser {

    fun parseSchedule(jsonText: String, fromCache: Boolean): ScheduleFeed {
        val root = JSONObject(jsonText)
        val updatedAt = root.optString("updatedAt", "")
        val timezone = root.optString("timezone", "Asia/Jakarta")
        val favorites = parseStringList(root.optJSONArray("favorites"))

        val gamesArray = root.optJSONArray("games") ?: JSONArray()
        val games = mutableListOf<ScheduleGame>()
        for (i in 0 until gamesArray.length()) {
            val g = gamesArray.optJSONObject(i) ?: continue
            val eventId = g.optString("eventId", "")
            if (eventId.isEmpty()) continue
            games.add(
                ScheduleGame(
                    eventId = eventId,
                    away = parseTeam(g.optJSONObject("away")),
                    home = parseTeam(g.optJSONObject("home")),
                    status = g.optString("status", "PRE"),
                    statusText = g.optString("statusText", ""),
                    tipoffWib = g.optString("tipoffWib", ""),
                    tipoffTimeWib = g.optString("tipoffTimeWib", g.optString("statusText", "")),
                    venue = g.optString("venue", ""),
                    isFavorite = g.optBoolean("isFavorite", false),
                    detailFile = g.optString("detailFile", "games/$eventId.json")
                )
            )
        }

        return ScheduleFeed(
            updatedAt = updatedAt,
            timezone = timezone,
            favorites = favorites,
            games = games.take(10),
            fromCache = fromCache
        )
    }

    fun parseSeasonResults(jsonText: String, fromCache: Boolean): SeasonResultsFeed {
        val root = JSONObject(jsonText)
        val season = root.optString("season", "2026-27")
        val seasonStart = root.optString("seasonStart", "2026-10-20")
        val updatedAt = root.optString("updatedAt", "")
        val months = parseStringList(root.optJSONArray("months"))
        val gamesArray = root.optJSONArray("games") ?: JSONArray()
        val games = mutableListOf<SeasonGameSummary>()
        for (i in 0 until gamesArray.length()) {
            val g = gamesArray.optJSONObject(i) ?: continue
            val eventId = g.optString("eventId", "")
            if (eventId.isEmpty()) continue
            games.add(
                SeasonGameSummary(
                    eventId = eventId,
                    dateWib = g.optString("dateWib", ""),
                    timeWib = g.optString("timeWib", ""),
                    tipoffWib = g.optString("tipoffWib", ""),
                    tipoffEpoch = g.optLong("tipoffEpoch", 0L),
                    away = parseTeam(g.optJSONObject("away")),
                    home = parseTeam(g.optJSONObject("home")),
                    status = g.optString("status", "FINAL"),
                    statusText = g.optString("statusText", "Final"),
                    venue = g.optString("venue", ""),
                    hasBoxScore = g.optBoolean("hasBoxScore", false),
                    detailFile = g.optString("detailFile", "games/$eventId.json")
                )
            )
        }
        return SeasonResultsFeed(
            season = season,
            seasonStart = seasonStart,
            updatedAt = updatedAt,
            totalGames = root.optInt("totalGames", games.size),
            months = months,
            games = games,
            fromCache = fromCache
        )
    }

    fun parseGameDetail(jsonText: String, fromCache: Boolean): GameDetail {
        val root = JSONObject(jsonText)
        val statsObj = root.optJSONObject("teamStats")
        val boxObj = root.optJSONObject("boxScore")
        return GameDetail(
            eventId = root.optString("eventId", ""),
            updatedAt = root.optString("updatedAt", ""),
            status = root.optString("status", "PRE"),
            statusText = root.optString("statusText", ""),
            tipoffWib = root.optString("tipoffWib", ""),
            venue = root.optString("venue", ""),
            away = parseTeam(root.optJSONObject("away")),
            home = parseTeam(root.optJSONObject("home")),
            awayStats = parseTeamStats(statsObj?.optJSONObject("away")),
            homeStats = parseTeamStats(statsObj?.optJSONObject("home")),
            awayBoxScore = parseBoxScoreList(boxObj?.optJSONArray("away")),
            homeBoxScore = parseBoxScoreList(boxObj?.optJSONArray("home")),
            playByPlay = parsePlayList(root.optJSONArray("playByPlay")),
            fromCache = fromCache
        )
    }

    private fun parseTeam(obj: JSONObject?): TeamInfo {
        if (obj == null) return TeamInfo("", "", "", "", "0", "")
        val code = obj.optString("code", "")
        return TeamInfo(
            code = code,
            name = obj.optString("name", code),
            shortName = obj.optString("shortName", code),
            logo = obj.optString("logo", ""),
            score = obj.optString("score", "0"),
            record = obj.optString("record", "")
        )
    }

    private fun parseTeamStats(obj: JSONObject?): TeamStats {
        if (obj == null) return TeamStats()
        return TeamStats(
            rebounds = obj.optString("rebounds", "-"),
            assists = obj.optString("assists", "-"),
            steals = obj.optString("steals", "-"),
            blocks = obj.optString("blocks", "-"),
            turnovers = obj.optString("turnovers", "-"),
            fgPct = obj.optString("fgPct", "-"),
            threePct = obj.optString("threePct", "-"),
            ftPct = obj.optString("ftPct", "-"),
            fgMadeAtt = obj.optString("fgMadeAtt", "-"),
            threeMadeAtt = obj.optString("threeMadeAtt", "-"),
            ftMadeAtt = obj.optString("ftMadeAtt", "-")
        )
    }

    private fun parseBoxScoreList(arr: JSONArray?): List<PlayerBoxScore> {
        if (arr == null) return emptyList()
        val list = mutableListOf<PlayerBoxScore>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            list.add(
                PlayerBoxScore(
                    name = p.optString("name", "-"),
                    position = p.optString("position", ""),
                    starter = p.optBoolean("starter", false),
                    dnp = p.optBoolean("dnp", false),
                    min = p.optString("min", "-"),
                    pts = p.optString("pts", "-"),
                    reb = p.optString("reb", "-"),
                    ast = p.optString("ast", "-"),
                    stl = p.optString("stl", "-"),
                    blk = p.optString("blk", "-"),
                    fg = p.optString("fg", "-"),
                    threePt = p.optString("threePt", "-"),
                    ft = p.optString("ft", "-")
                )
            )
        }
        return list
    }

    private fun parsePlayList(arr: JSONArray?): List<PlayEvent> {
        if (arr == null) return emptyList()
        val list = mutableListOf<PlayEvent>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            list.add(
                PlayEvent(
                    sequence = p.optInt("sequence", 0),
                    period = p.optInt("period", 0),
                    periodLabel = p.optString("periodLabel", ""),
                    clock = p.optString("clock", ""),
                    text = p.optString("text", ""),
                    awayScore = p.optInt("awayScore", 0),
                    homeScore = p.optInt("homeScore", 0),
                    scoringPlay = p.optBoolean("scoringPlay", false),
                    team = p.optString("team", "")
                )
            )
        }
        return list
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim().uppercase()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }
}
