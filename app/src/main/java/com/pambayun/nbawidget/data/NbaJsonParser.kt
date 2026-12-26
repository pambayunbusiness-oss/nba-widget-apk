package com.pambayun.nbawidget.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object NbaJsonParser {

    private val WIB_TZ: TimeZone = TimeZone.getTimeZone("Asia/Jakarta")
    private val DAYS_ID = arrayOf("Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu")

    fun parseSchedule(jsonText: String, fromCache: Boolean): ScheduleFeed {
        val root = JSONObject(jsonText)
        val updatedAt = root.optString("updatedAt", "")
        val updatedAtEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(updatedAt)
        val explicitStale = root.optBoolean("stale", false)
        val timezone = root.optString("timezone", "Asia/Jakarta")
        val season = root.optString("season", "2026-27")
        val favorites = parseStringList(root.optJSONArray("favorites"))

        val games = sortChronological(
            parseScheduleList(
                arr = root.optJSONArray("games"),
                feedUpdatedAt = updatedAt,
                feedUpdatedAtEpoch = updatedAtEpoch,
                feedStale = explicitStale,
                fromCache = fromCache
            )
        )
        val explicitPlayoffs = parseScheduleList(
            arr = root.optJSONArray("playoffs"),
            feedUpdatedAt = updatedAt,
            feedUpdatedAtEpoch = updatedAtEpoch,
            feedStale = explicitStale,
            fromCache = fromCache
        )
        val playoffs = sortChronological(
            if (explicitPlayoffs.isNotEmpty()) {
                explicitPlayoffs
            } else {
                games.filter { it.seasonType == 3 || it.seasonType == 5 }
            }
        )
        val hasLive = games.any { FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE }
        val isStale = FeedStatusHelper.isFeedStale(updatedAtEpoch, explicitStale, hasLive)

        return ScheduleFeed(
            updatedAt = updatedAt,
            timezone = timezone,
            favorites = favorites,
            games = games,
            playoffs = playoffs,
            season = season,
            totalUpcoming = root.optInt("totalUpcoming", games.size),
            totalPlayoffs = root.optInt("totalPlayoffs", playoffs.size),
            fromCache = fromCache,
            stale = isStale,
            updatedAtEpoch = updatedAtEpoch,
            fetchedAtEpochMs = System.currentTimeMillis()
        )
    }

    /**
     * Strict feed status priority:
     * 0 = LIVE / in-progress (fresh LIVE before stale LIVE, then earliest tipoff)
     * 1 = FINAL / post (most recently finished first)
     * 2 = PRE / upcoming schedule (nearest upcoming first)
     */
    fun sortChronological(games: List<ScheduleGame>): List<ScheduleGame> {
        val nowEpoch = FeedStatusHelper.nowEpochSeconds()
        return games.sortedWith { a, b ->
            val pa = FeedStatusHelper.statusPriority(a.status)
            val pb = FeedStatusHelper.statusPriority(b.status)
            if (pa != pb) return@sortedWith pa.compareTo(pb)

            when (pa) {
                0 -> {
                    val fa = FeedStatusHelper.evaluateMatchFreshness(
                        a.status, a.tipoffEpoch, a.feedUpdatedAtEpoch, a.feedStale, a.fromCache,
                        isBasketball = true, nowEpoch = nowEpoch
                    )
                    val fb = FeedStatusHelper.evaluateMatchFreshness(
                        b.status, b.tipoffEpoch, b.feedUpdatedAtEpoch, b.feedStale, b.fromCache,
                        isBasketball = true, nowEpoch = nowEpoch
                    )
                    if (fa.isStale != fb.isStale) return@sortedWith if (fa.isStale) 1 else -1
                    val ea = if (a.tipoffEpoch > 0L) a.tipoffEpoch else Long.MAX_VALUE
                    val eb = if (b.tipoffEpoch > 0L) b.tipoffEpoch else Long.MAX_VALUE
                    ea.compareTo(eb).takeIf { it != 0 } ?: a.eventId.compareTo(b.eventId)
                }
                1 -> {
                    val ea = if (a.tipoffEpoch > 0L) a.tipoffEpoch else Long.MIN_VALUE
                    val eb = if (b.tipoffEpoch > 0L) b.tipoffEpoch else Long.MIN_VALUE
                    eb.compareTo(ea).takeIf { it != 0 } ?: a.eventId.compareTo(b.eventId)
                }
                else -> {
                    val ea = if (a.tipoffEpoch > 0L) a.tipoffEpoch else Long.MAX_VALUE
                    val eb = if (b.tipoffEpoch > 0L) b.tipoffEpoch else Long.MAX_VALUE
                    ea.compareTo(eb).takeIf { it != 0 } ?: a.eventId.compareTo(b.eventId)
                }
            }
        }
    }

    private fun parseScheduleList(
        arr: JSONArray?,
        feedUpdatedAt: String,
        feedUpdatedAtEpoch: Long,
        feedStale: Boolean,
        fromCache: Boolean
    ): List<ScheduleGame> {
        if (arr == null) return emptyList()
        val games = mutableListOf<ScheduleGame>()
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val eventId = g.optString("eventId", "")
            if (eventId.isEmpty()) continue

            val tipoffIso = g.optString("tipoffIso", "")
            var epoch = g.optLong("tipoffEpoch", 0L)
            if (epoch <= 0L && tipoffIso.isNotBlank()) {
                epoch = parseIsoToEpochSeconds(tipoffIso)
            }

            var dateWib = g.optString("tipoffDateWib", "")
            var dateShort = g.optString("tipoffDateShortWib", "")
            var dayWib = g.optString("tipoffDayWib", "")
            var timeShort = g.optString("tipoffTimeShortWib", "")
            val timeWib = g.optString("tipoffTimeWib", g.optString("statusText", ""))

            if (epoch > 0L && (dateWib.isBlank() || dateShort.isBlank() || dayWib.isBlank() || timeShort.isBlank())) {
                val derived = formatEpochWib(epoch)
                if (dateWib.isBlank()) dateWib = derived.dateIso
                if (dateShort.isBlank()) dateShort = derived.dateShort
                if (dayWib.isBlank()) dayWib = derived.dayName
                if (timeShort.isBlank()) timeShort = derived.timeShort
            } else if (timeShort.isBlank() && timeWib.isNotBlank()) {
                timeShort = timeWib.replace("WIB", "").trim()
            }

            val seasonType = g.optInt("seasonType", 2)
            val seasonTypeLabel = g.optString(
                "seasonTypeLabel",
                when (seasonType) {
                    3 -> "Playoffs"
                    5 -> "Play-In"
                    else -> "Regular Season"
                }
            )
            val rawStatus = g.optString("status", "PRE")
            val status = FeedStatusHelper.normalizeStatus(rawStatus)
            val itemUpdatedAt = g.optString("updatedAt", "").ifBlank { feedUpdatedAt }
            val itemUpdatedEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(itemUpdatedAt)
                .takeIf { it > 0L } ?: feedUpdatedAtEpoch

            games.add(
                ScheduleGame(
                    eventId = eventId,
                    away = parseTeam(g.optJSONObject("away")),
                    home = parseTeam(g.optJSONObject("home")),
                    status = status,
                    statusText = g.optString("statusText", ""),
                    tipoffWib = g.optString("tipoffWib", ""),
                    tipoffTimeWib = timeWib,
                    tipoffTimeShortWib = timeShort,
                    tipoffDateWib = dateWib,
                    tipoffDateShortWib = dateShort,
                    tipoffDayWib = dayWib,
                    tipoffIso = tipoffIso,
                    tipoffEpoch = epoch,
                    venue = g.optString("venue", ""),
                    isFavorite = g.optBoolean("isFavorite", false),
                    detailFile = g.optString("detailFile", "games/$eventId.json"),
                    seasonType = seasonType,
                    seasonTypeLabel = seasonTypeLabel,
                    seriesNote = g.optString("seriesNote", ""),
                    hasOdds = g.optBoolean("hasOdds", false),
                    feedUpdatedAt = itemUpdatedAt,
                    feedUpdatedAtEpoch = itemUpdatedEpoch,
                    feedStale = feedStale || g.optBoolean("stale", false),
                    fromCache = fromCache
                )
            )
        }
        return games
    }

    fun parseSeasonResults(jsonText: String, fromCache: Boolean): SeasonResultsFeed {
        val root = JSONObject(jsonText)
        val season = root.optString("season", "2026-27")
        val seasonStart = root.optString("seasonStart", "2026-10-20")
        val updatedAt = root.optString("updatedAt", "")
        val updatedAtEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(updatedAt)
        val explicitStale = root.optBoolean("stale", false)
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
                    status = FeedStatusHelper.normalizeStatus(g.optString("status", "FINAL")),
                    statusText = g.optString("statusText", "Final"),
                    venue = g.optString("venue", ""),
                    hasBoxScore = g.optBoolean("hasBoxScore", false),
                    detailFile = g.optString("detailFile", "games/$eventId.json"),
                    seasonType = g.optInt("seasonType", 2)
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
            fromCache = fromCache,
            stale = FeedStatusHelper.isFeedStale(updatedAtEpoch, explicitStale, hasLiveGames = false),
            updatedAtEpoch = updatedAtEpoch,
            fetchedAtEpochMs = System.currentTimeMillis()
        )
    }

    fun parseStandings(jsonText: String, fromCache: Boolean): NbaStandingsFeed {
        return NbaStandingsParser.parse(jsonText, fromCache)
    }

    fun parseGameDetail(jsonText: String, fromCache: Boolean): GameDetail {
        val root = JSONObject(jsonText)
        if (NbaEspnBoxScoreParser.looksLikeEspnSummary(root) && !root.has("boxScore") && !root.has("eventId")) {
            parseEspnSummaryDetail(root, fromCache)?.let { return it }
        }
        val statsObj = root.optJSONObject("teamStats")
        val boxObj = root.optJSONObject("boxScore") ?: root.optJSONObject("boxscore")
        val seasonType = root.optInt("seasonType", 2)
        val updatedAt = root.optString("updatedAt", "")
        val updatedAtEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(updatedAt)
        val explicitStale = root.optBoolean("stale", false)
        val status = FeedStatusHelper.normalizeStatus(root.optString("status", "PRE"))
        val tipoffEpoch = root.optLong("tipoffEpoch", 0L)
        val freshness = FeedStatusHelper.evaluateMatchFreshness(
            rawStatus = status,
            startEpoch = tipoffEpoch,
            feedUpdatedAtEpoch = updatedAtEpoch,
            explicitFeedStale = explicitStale,
            fromCache = fromCache,
            isBasketball = true
        )
        val awayTeam = parseTeam(root.optJSONObject("away"))
        val homeTeam = parseTeam(root.optJSONObject("home"))
        var awayBox = parseBoxScoreList(boxObj?.optJSONArray("away"))
        var homeBox = parseBoxScoreList(boxObj?.optJSONArray("home"))
        var parseFailed = false
        if (awayBox.isEmpty() && homeBox.isEmpty() && root.optJSONObject("boxscore") != null) {
            val espnBox = NbaEspnBoxScoreParser.parseBoxScore(
                root = root,
                awayCode = awayTeam.code,
                homeCode = homeTeam.code
            )
            parseFailed = espnBox.parseFailed
            if (espnBox.hasPlayers) {
                awayBox = espnBox.away
                homeBox = espnBox.home
            }
        }
        var awayStats = parseTeamStats(statsObj?.optJSONObject("away"))
        var homeStats = parseTeamStats(statsObj?.optJSONObject("home"))
        if (!awayStats.hasAnyData() && !homeStats.hasAnyData() && root.optJSONObject("boxscore") != null) {
            val espnStats = NbaEspnBoxScoreParser.parseTeamStats(root, awayTeam.code, homeTeam.code)
            if (espnStats.away.hasAnyData() || espnStats.home.hasAnyData()) {
                awayStats = espnStats.away
                homeStats = espnStats.home
            }
        }
        var plays = parsePlayList(root.optJSONArray("playByPlay"))
        if (plays.isEmpty()) {
            plays = NbaEspnBoxScoreParser.parsePlayByPlay(root)
        }

        return GameDetail(
            eventId = root.optString("eventId", ""),
            updatedAt = updatedAt,
            status = status,
            statusText = root.optString("statusText", ""),
            tipoffWib = root.optString("tipoffWib", ""),
            venue = root.optString("venue", ""),
            away = awayTeam,
            home = homeTeam,
            awayStats = awayStats,
            homeStats = homeStats,
            awayBoxScore = awayBox,
            homeBoxScore = homeBox,
            playByPlay = plays,
            odds = parseOdds(root.optJSONObject("odds")),
            seasonType = seasonType,
            seasonTypeLabel = root.optString("seasonTypeLabel", if (seasonType == 3) "Playoffs" else if (seasonType == 5) "Play-In" else "Regular Season"),
            seriesNote = root.optString("seriesNote", ""),
            tipoffEpoch = tipoffEpoch,
            fromCache = fromCache,
            stale = freshness.isStale,
            updatedAtEpoch = updatedAtEpoch,
            fetchedAtEpochMs = System.currentTimeMillis(),
            boxScoreParseFailed = parseFailed
        )
    }

    private fun parseEspnSummaryDetail(root: JSONObject, fromCache: Boolean): GameDetail? {
        val header = root.optJSONObject("header") ?: return null
        val eventId = header.optString("id", "").trim()
        val comp = header.optJSONArray("competitions")?.optJSONObject(0) ?: return null
        val competitors = comp.optJSONArray("competitors") ?: return null
        var homeObj: JSONObject? = null
        var awayObj: JSONObject? = null
        for (i in 0 until competitors.length()) {
            val c = competitors.optJSONObject(i) ?: continue
            when (c.optString("homeAway", "").lowercase(Locale.US)) {
                "home" -> homeObj = c
                "away" -> awayObj = c
            }
        }
        if (homeObj == null || awayObj == null) return null
        val awayTeam = parseEspnCompetitor(awayObj)
        val homeTeam = parseEspnCompetitor(homeObj)
        val statusObj = comp.optJSONObject("status") ?: JSONObject()
        val typeObj = statusObj.optJSONObject("type") ?: JSONObject()
        val status = FeedStatusHelper.normalizeEspnStatus(
            state = typeObj.optString("state", ""),
            name = typeObj.optString("name", ""),
            detail = typeObj.optString("detail", ""),
            shortDetail = typeObj.optString("shortDetail", "")
        )
        val statusText = FeedStatusHelper.formatEspnDisplayStatus(
            isBasketball = true,
            normalizedStatus = status,
            statusName = typeObj.optString("name", ""),
            shortDetail = typeObj.optString("shortDetail", ""),
            detail = typeObj.optString("detail", ""),
            period = statusObj.optInt("period", 0),
            clock = statusObj.optString("displayClock", "").trim()
        )
        val espnBox = NbaEspnBoxScoreParser.parseBoxScore(root, awayTeam.code, homeTeam.code)
        val espnStats = NbaEspnBoxScoreParser.parseTeamStats(root, awayTeam.code, homeTeam.code)
        val nowEpoch = FeedStatusHelper.nowEpochSeconds()
        return GameDetail(
            eventId = eventId,
            updatedAt = FeedStatusHelper.formatIsoUtc(nowEpoch),
            status = status,
            statusText = statusText,
            tipoffWib = "",
            venue = root.optJSONObject("gameInfo")?.optJSONObject("venue")?.optString("fullName", "").orEmpty(),
            away = awayTeam,
            home = homeTeam,
            awayStats = espnStats.away,
            homeStats = espnStats.home,
            awayBoxScore = espnBox.away,
            homeBoxScore = espnBox.home,
            playByPlay = NbaEspnBoxScoreParser.parsePlayByPlay(root),
            odds = parseOdds(root.optJSONObject("odds")),
            fromCache = fromCache,
            stale = false,
            updatedAtEpoch = nowEpoch,
            fetchedAtEpochMs = System.currentTimeMillis(),
            boxScoreParseFailed = espnBox.parseFailed
        )
    }

    private fun parseEspnCompetitor(obj: JSONObject): TeamInfo {
        val team = obj.optJSONObject("team") ?: JSONObject()
        val code = NbaEspnBoxScoreParser.canonicalNbaCode(team.optString("abbreviation", ""))
        val logo = team.optString("logo", "").ifBlank {
            val logos = team.optJSONArray("logos")
            logos?.optJSONObject(0)?.optString("href", "").orEmpty()
        }
        val scoreRaw = obj.opt("score")
        val score = when (scoreRaw) {
            is JSONObject -> scoreRaw.optString("displayValue", scoreRaw.optString("value", "0"))
            is Number -> scoreRaw.toInt().toString()
            else -> scoreRaw?.toString()?.trim().orEmpty()
        }.ifBlank { "0" }
        return TeamInfo(
            code = code,
            name = team.optString("displayName", code),
            shortName = team.optString("shortDisplayName", team.optString("name", code)),
            logo = logo,
            score = score,
            record = ""
        )
    }

    private fun parseOdds(obj: JSONObject?): GameOdds? {
        if (obj == null) return null
        val spreadObj = obj.optJSONObject("spread")
        val mlObj = obj.optJSONObject("moneyline")
        val ouObj = obj.optJSONObject("overUnder")

        val odds = GameOdds(
            provider = optCleanString(obj, "provider"),
            format = "decimal",
            details = optCleanString(obj, "details"),
            spread = if (spreadObj != null) {
                OddsSpread(
                    line = optCleanString(spreadObj, "line"),
                    away = optCleanString(spreadObj, "away"),
                    home = optCleanString(spreadObj, "home"),
                    awayOdds = toDecimalOdds(optCleanString(spreadObj, "awayOdds")),
                    homeOdds = toDecimalOdds(optCleanString(spreadObj, "homeOdds"))
                )
            } else OddsSpread(),
            moneyline = if (mlObj != null) {
                OddsMoneyline(
                    away = toDecimalOdds(optCleanString(mlObj, "away")),
                    home = toDecimalOdds(optCleanString(mlObj, "home")),
                    awayFavorite = mlObj.optBoolean("awayFavorite", false),
                    homeFavorite = mlObj.optBoolean("homeFavorite", false)
                )
            } else OddsMoneyline(),
            overUnder = if (ouObj != null) {
                OddsOverUnder(
                    total = optCleanString(ouObj, "total"),
                    overOdds = toDecimalOdds(optCleanString(ouObj, "overOdds")),
                    underOdds = toDecimalOdds(optCleanString(ouObj, "underOdds"))
                )
            } else OddsOverUnder()
        )
        return if (odds.hasAnyData()) odds else null
    }

    fun toDecimalOdds(raw: String): String {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return ""
        val upper = cleaned.uppercase(Locale.US)
        if (upper in setOf("OFF", "N/A", "NONE", "NULL", "-", "PK")) return ""
        if (upper == "EVEN" || upper == "EV") return "2.00"

        val hasSign = cleaned.startsWith("+") || cleaned.startsWith("-")
        val num = cleaned.replace(",", "").toDoubleOrNull() ?: return ""
        if (num == 0.0) return ""

        val dec = when {
            !hasSign && num > 1.0 && num < 100.0 -> num
            num > 0.0 -> (num / 100.0) + 1.0
            else -> (100.0 / kotlin.math.abs(num)) + 1.0
        }
        return if (dec <= 1.0 || dec.isNaN() || dec.isInfinite()) {
            ""
        } else {
            String.format(Locale.US, "%.2f", dec)
        }
    }

    private fun optCleanString(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val raw = obj.opt(key) ?: return ""
        val str = when (raw) {
            is Double -> if (raw % 1.0 == 0.0) raw.toLong().toString() else raw.toString()
            is Float -> if (raw % 1f == 0f) raw.toLong().toString() else raw.toString()
            else -> raw.toString()
        }.trim()
        return if (str.equals("null", ignoreCase = true)) "" else str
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
            val athleteId = optCleanString(p, "athleteId")
            val rawHeadshot = optCleanString(p, "headshotUrl")
            val headshotUrl = when {
                rawHeadshot.isNotBlank() -> rawHeadshot
                athleteId.isNotBlank() && athleteId.all { it.isDigit() } ->
                    "https://a.espncdn.com/i/headshots/nba/players/full/$athleteId.png"
                else -> ""
            }
            val dnp = p.optBoolean("dnp", false) ||
                optCleanString(p, "min").equals("DNP", ignoreCase = true)
            list.add(
                PlayerBoxScore(
                    name = optCleanString(p, "name").ifBlank { "-" },
                    position = optCleanString(p, "position"),
                    starter = p.optBoolean("starter", false),
                    dnp = dnp,
                    min = NbaEspnBoxScoreParser.normalizeMinutes(optCleanString(p, "min"), dnp),
                    pts = NbaEspnBoxScoreParser.normalizeCountingStat(optCleanString(p, "pts"), dnp),
                    reb = NbaEspnBoxScoreParser.normalizeCountingStat(optCleanString(p, "reb"), dnp),
                    ast = NbaEspnBoxScoreParser.normalizeCountingStat(optCleanString(p, "ast"), dnp),
                    stl = NbaEspnBoxScoreParser.normalizeCountingStat(optCleanString(p, "stl"), dnp),
                    blk = NbaEspnBoxScoreParser.normalizeCountingStat(optCleanString(p, "blk"), dnp),
                    fg = NbaEspnBoxScoreParser.normalizeCountingStat(optCleanString(p, "fg"), dnp, shooting = true),
                    threePt = NbaEspnBoxScoreParser.normalizeCountingStat(optCleanString(p, "threePt"), dnp, shooting = true),
                    ft = NbaEspnBoxScoreParser.normalizeCountingStat(optCleanString(p, "ft"), dnp, shooting = true),
                    athleteId = athleteId,
                    headshotUrl = headshotUrl,
                    jersey = optCleanString(p, "jersey"),
                    pf = NbaEspnBoxScoreParser.normalizeOptionalStat(optCleanString(p, "pf"), dnp),
                    tov = NbaEspnBoxScoreParser.normalizeOptionalStat(
                        optCleanString(p, "tov").ifBlank { optCleanString(p, "to") },
                        dnp
                    ),
                    oreb = NbaEspnBoxScoreParser.normalizeOptionalStat(optCleanString(p, "oreb"), dnp),
                    dreb = NbaEspnBoxScoreParser.normalizeOptionalStat(optCleanString(p, "dreb"), dnp),
                    plusMinus = NbaEspnBoxScoreParser.normalizeOptionalStat(
                        optCleanString(p, "plusMinus").ifBlank { optCleanString(p, "plus_minus") },
                        dnp
                    )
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
            val s = arr.optString(i, "").trim().uppercase(Locale.US)
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun parseIsoToEpochSeconds(iso: String): Long {
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssX",
            "yyyy-MM-dd'T'HH:mmX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm'Z'"
        )
        for (pattern in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(iso)
                if (parsed != null) return parsed.time / 1000L
            } catch (_: Exception) {
                // try next pattern
            }
        }
        return 0L
    }

    private data class WibParts(
        val dateIso: String,
        val dateShort: String,
        val dayName: String,
        val timeShort: String
    )

    private fun formatEpochWib(epochSeconds: Long): WibParts {
        val date = Date(epochSeconds * 1000L)
        val cal = Calendar.getInstance(WIB_TZ).apply { time = date }
        val dayName = DAYS_ID[(cal.get(Calendar.DAY_OF_WEEK) - 1).coerceIn(0, 6)]
        val dateIso = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = WIB_TZ }.format(date)
        val dateShort = SimpleDateFormat("dd/MM/yy", Locale.US).apply { timeZone = WIB_TZ }.format(date)
        val timeShort = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = WIB_TZ }.format(date)
        return WibParts(dateIso, dateShort, dayName, timeShort)
    }
}
