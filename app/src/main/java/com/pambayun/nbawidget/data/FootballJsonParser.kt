package com.pambayun.nbawidget.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object FootballJsonParser {

    private val WIB_TZ: TimeZone = TimeZone.getTimeZone("Asia/Jakarta")
    private val DAYS_ID = arrayOf("Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu")

    fun parseSchedule(jsonText: String, fromCache: Boolean): FootballScheduleFeed {
        val root = JSONObject(jsonText)
        val leagueKey = optCleanString(root, "league_key").ifBlank { "epl" }
        val fallbackLeague = FootballLeague.fromKey(leagueKey)
        val updatedAt = optCleanString(root, "updatedAt")
        val updatedAtEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(updatedAt)
        val explicitStale = root.optBoolean("stale", false)

        val games = sortUpcoming(
            parseGameList(root.optJSONArray("games"), fallbackLeague, updatedAt, updatedAtEpoch, explicitStale, fromCache)
        )
        val recentResults = sortRecent(
            parseGameList(root.optJSONArray("recentResults"), fallbackLeague, updatedAt, updatedAtEpoch, explicitStale, fromCache)
        )
        val hasLive = games.any { FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE } ||
            recentResults.any { FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE }

        return FootballScheduleFeed(
            league = optCleanString(root, "league").ifBlank { fallbackLeague.slug },
            leagueKey = leagueKey,
            leagueName = optCleanString(root, "league_name").ifBlank { fallbackLeague.displayName },
            leagueLogoUrl = optCleanString(root, "league_logo_url").ifBlank { fallbackLeague.defaultLogoUrl },
            leagueLogoDarkUrl = optCleanString(root, "league_logo_dark_url").ifBlank { fallbackLeague.defaultLogoDarkUrl },
            updatedAt = updatedAt,
            timezone = optCleanString(root, "timezone").ifBlank { "Asia/Jakarta" },
            season = optCleanString(root, "season").ifBlank { "2026-27" },
            totalUpcoming = root.optInt("totalUpcoming", games.size),
            totalRecent = root.optInt("totalRecent", recentResults.size),
            games = games,
            recentResults = recentResults,
            fromCache = fromCache,
            stale = FeedStatusHelper.isFeedStale(updatedAtEpoch, explicitStale, hasLive),
            updatedAtEpoch = updatedAtEpoch,
            fetchedAtEpochMs = System.currentTimeMillis()
        )
    }

    fun parseStandings(jsonText: String, fromCache: Boolean): FootballStandingsFeed {
        val root = JSONObject(jsonText)
        val leagueKey = optCleanString(root, "league_key").ifBlank { "epl" }
        val fallbackLeague = FootballLeague.fromKey(leagueKey)
        val updatedAt = optCleanString(root, "updatedAt")
        val updatedAtEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(updatedAt)
        val explicitStale = root.optBoolean("stale", false)

        val groupsArr = root.optJSONArray("groups") ?: JSONArray()
        val groups = mutableListOf<FootballStandingGroup>()
        for (i in 0 until groupsArr.length()) {
            val g = groupsArr.optJSONObject(i) ?: continue
            val entriesArr = g.optJSONArray("entries") ?: JSONArray()
            val entries = mutableListOf<FootballStandingEntry>()
            for (j in 0 until entriesArr.length()) {
                val e = entriesArr.optJSONObject(j) ?: continue
                entries.add(
                    FootballStandingEntry(
                        rank = e.optInt("rank", j + 1),
                        rankChange = e.optInt("rankChange", 0),
                        team = parseTeam(e.optJSONObject("team")),
                        played = e.optInt("played", 0),
                        wins = e.optInt("wins", 0),
                        draws = e.optInt("draws", 0),
                        losses = e.optInt("losses", 0),
                        goalsFor = e.optInt("goalsFor", 0),
                        goalsAgainst = e.optInt("goalsAgainst", 0),
                        goalDiff = optCleanString(e, "goalDiff").ifBlank { "0" },
                        points = e.optInt("points", 0),
                        note = optNullableString(e, "note"),
                        noteColor = optNullableString(e, "noteColor")
                    )
                )
            }
            groups.add(
                FootballStandingGroup(
                    name = optCleanString(g, "name").ifBlank { fallbackLeague.displayName },
                    entries = entries.sortedBy { it.rank }
                )
            )
        }

        return FootballStandingsFeed(
            league = optCleanString(root, "league").ifBlank { fallbackLeague.slug },
            leagueKey = leagueKey,
            leagueName = optCleanString(root, "league_name").ifBlank { fallbackLeague.displayName },
            leagueLogoUrl = optCleanString(root, "league_logo_url").ifBlank { fallbackLeague.defaultLogoUrl },
            leagueLogoDarkUrl = optCleanString(root, "league_logo_dark_url").ifBlank { fallbackLeague.defaultLogoDarkUrl },
            updatedAt = updatedAt,
            season = optCleanString(root, "season").ifBlank { "2026-27" },
            groups = groups,
            fromCache = fromCache,
            stale = FeedStatusHelper.isFeedStale(updatedAtEpoch, explicitStale, hasLiveGames = false),
            updatedAtEpoch = updatedAtEpoch,
            fetchedAtEpochMs = System.currentTimeMillis()
        )
    }

    fun parseGameDetail(jsonText: String, fromCache: Boolean): FootballGameDetail {
        val root = JSONObject(jsonText)
        val leagueKey = optCleanString(root, "league_key").ifBlank { "epl" }
        val fallbackLeague = FootballLeague.fromKey(leagueKey)
        val statsObj = root.optJSONObject("teamStats")
        val attendance = if (root.has("attendance") && !root.isNull("attendance")) {
            root.optInt("attendance").takeIf { it > 0 }
        } else null
        val updatedAt = optCleanString(root, "updatedAt")
        val updatedAtEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(updatedAt)
        val explicitStale = root.optBoolean("stale", false)
        val status = FeedStatusHelper.normalizeStatus(optCleanString(root, "status"))
        val kickoffEpoch = root.optLong("kickoffEpoch", 0L)
        val freshness = FeedStatusHelper.evaluateMatchFreshness(
            rawStatus = status,
            startEpoch = kickoffEpoch,
            feedUpdatedAtEpoch = updatedAtEpoch,
            explicitFeedStale = explicitStale,
            fromCache = fromCache,
            isBasketball = false
        )

        val keyEvents = parseKeyEvents(root.optJSONArray("keyEvents") ?: root.optJSONArray("events"))
        val parsed = FootballGameDetail(
            eventId = optCleanString(root, "eventId"),
            league = optCleanString(root, "league").ifBlank { fallbackLeague.slug },
            leagueKey = leagueKey,
            leagueName = optCleanString(root, "league_name").ifBlank { fallbackLeague.displayName },
            leagueLogoUrl = optCleanString(root, "league_logo_url").ifBlank { fallbackLeague.defaultLogoUrl },
            leagueLogoDarkUrl = optCleanString(root, "league_logo_dark_url").ifBlank { fallbackLeague.defaultLogoDarkUrl },
            updatedAt = updatedAt,
            timezone = optCleanString(root, "timezone").ifBlank { "Asia/Jakarta" },
            status = status,
            statusText = optCleanString(root, "statusText"),
            matchClock = optCleanString(root, "matchClock"),
            kickoffWib = optCleanString(root, "kickoffWib"),
            kickoffIso = optCleanString(root, "kickoffIso"),
            kickoffEpoch = kickoffEpoch,
            venue = optCleanString(root, "venue"),
            attendance = attendance,
            round = optCleanString(root, "round"),
            knockoutStage = optCleanString(root, "knockoutStage"),
            leg = optNullableInt(root, "leg"),
            aggHome = optNullableInt(root, "aggHome"),
            aggAway = optNullableInt(root, "aggAway"),
            penHome = optNullableInt(root, "penHome"),
            penAway = optNullableInt(root, "penAway"),
            winnerCode = optNullableString(root, "winnerCode"),
            note = optNullableString(root, "note"),
            displayScore = optNullableString(root, "displayScore"),
            home = parseTeam(root.optJSONObject("home")),
            away = parseTeam(root.optJSONObject("away")),
            homeStats = parseTeamStats(statsObj?.optJSONObject("home")),
            awayStats = parseTeamStats(statsObj?.optJSONObject("away")),
            lineups = parseLineups(root.optJSONObject("lineups"), keyEvents),
            odds = parseOdds(root.optJSONObject("odds")),
            h2h = parseH2h(root.optJSONObject("h2h")),
            keyEvents = keyEvents,
            fromCache = fromCache,
            stale = freshness.isStale,
            updatedAtEpoch = updatedAtEpoch,
            fetchedAtEpochMs = System.currentTimeMillis()
        )
        return FootballLineupSync.alignToMatch(FootballMatchEvents.enrichFromFeed(parsed, root))
    }

    fun parseUclKnockout(jsonText: String, fromCache: Boolean): UclKnockoutFeed {
        val root = JSONObject(jsonText)
        val updatedAt = optCleanString(root, "updatedAt")
        val updatedAtEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(updatedAt)
        val explicitStale = root.optBoolean("stale", false)
        val roundsObj = root.optJSONObject("rounds")
        val rounds = UclKnockoutRounds(
            playoffs = parseKnockoutTies(roundsObj?.optJSONArray("playoffs"), "knockout-round-playoffs"),
            roundOf16 = parseKnockoutTies(roundsObj?.optJSONArray("roundOf16"), "round-of-16"),
            quarterFinals = parseKnockoutTies(roundsObj?.optJSONArray("quarterFinals"), "quarterfinals"),
            semiFinals = parseKnockoutTies(roundsObj?.optJSONArray("semiFinals"), "semifinals"),
            finalTie = parseKnockoutTies(roundsObj?.optJSONArray("final"), "final")
        )
        return UclKnockoutFeed(
            league = optCleanString(root, "league").ifBlank { "uefa.champions" },
            leagueKey = optCleanString(root, "league_key").ifBlank { "ucl" },
            leagueName = optCleanString(root, "league_name").ifBlank { "UEFA Champions League" },
            updatedAt = updatedAt,
            season = optCleanString(root, "season").ifBlank { "2026-27" },
            stage = optCleanString(root, "stage").ifBlank { "league-phase" },
            active = root.optBoolean("active", rounds.hasMainBracket()),
            hasPlayoffs = root.optBoolean("hasPlayoffs", rounds.playoffs.isNotEmpty()),
            message = optCleanString(root, "message").ifBlank {
                "Masih League Phase. Bracket fase gugur aktif mulai babak 16 Besar (Round of 16)."
            },
            rounds = rounds,
            fromCache = fromCache,
            stale = FeedStatusHelper.isFeedStale(updatedAtEpoch, explicitStale, hasLiveGames = false),
            updatedAtEpoch = updatedAtEpoch,
            fetchedAtEpochMs = System.currentTimeMillis()
        )
    }

    private fun parseKnockoutTies(arr: JSONArray?, defaultRound: String): List<UclKnockoutTie> {
        if (arr == null) return emptyList()
        val list = mutableListOf<UclKnockoutTie>()
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val legsArr = t.optJSONArray("legs")
            val legs = mutableListOf<UclKnockoutLeg>()
            if (legsArr != null) {
                for (j in 0 until legsArr.length()) {
                    val l = legsArr.optJSONObject(j) ?: continue
                    legs.add(
                        UclKnockoutLeg(
                            eventId = optCleanString(l, "eventId"),
                            leg = optNullableInt(l, "leg"),
                            homeCode = optCleanString(l, "homeCode"),
                            awayCode = optCleanString(l, "awayCode"),
                            homeScore = optCleanString(l, "homeScore").ifBlank { "0" },
                            awayScore = optCleanString(l, "awayScore").ifBlank { "0" },
                            status = optCleanString(l, "status").ifBlank { "PRE" },
                            statusText = optCleanString(l, "statusText"),
                            kickoffWib = optCleanString(l, "kickoffWib")
                        )
                    )
                }
            }
            list.add(
                UclKnockoutTie(
                    tieId = optCleanString(t, "tieId").ifBlank { "${defaultRound}_${i + 1}" },
                    eventId = optCleanString(t, "eventId"),
                    round = optCleanString(t, "round").ifBlank { defaultRound },
                    slot = t.optInt("slot", i + 1),
                    home = parseTeam(t.optJSONObject("home")),
                    away = parseTeam(t.optJSONObject("away")),
                    isTwoLeg = t.optBoolean("isTwoLeg", defaultRound != "final"),
                    aggHome = optNullableInt(t, "aggHome"),
                    aggAway = optNullableInt(t, "aggAway"),
                    penHome = optNullableInt(t, "penHome"),
                    penAway = optNullableInt(t, "penAway"),
                    displayScore = optCleanString(t, "displayScore").ifBlank { "VS" },
                    status = optCleanString(t, "status").ifBlank { "PRE" },
                    statusText = optCleanString(t, "statusText"),
                    winnerCode = optNullableString(t, "winnerCode"),
                    note = optNullableString(t, "note"),
                    kickoffWib = optCleanString(t, "kickoffWib"),
                    legs = legs
                )
            )
        }
        return list.sortedBy { it.slot }
    }

    /**
     * Strict feed status priority:
     * 0 = LIVE / in-progress (fresh LIVE before stale LIVE, then earliest kickoff)
     * 1 = FINAL / post (newest finished first)
     * 2 = PRE / upcoming schedule (nearest kickoff first)
     */
    fun sortUpcoming(games: List<FootballGame>): List<FootballGame> {
        val nowEpoch = FeedStatusHelper.nowEpochSeconds()
        return games.sortedWith { a, b ->
            val pa = FeedStatusHelper.statusPriority(a.status)
            val pb = FeedStatusHelper.statusPriority(b.status)
            if (pa != pb) return@sortedWith pa.compareTo(pb)

            when (pa) {
                0 -> {
                    val fa = FeedStatusHelper.evaluateMatchFreshness(
                        a.status, a.kickoffEpoch, a.feedUpdatedAtEpoch, a.feedStale, a.fromCache,
                        isBasketball = false, nowEpoch = nowEpoch
                    )
                    val fb = FeedStatusHelper.evaluateMatchFreshness(
                        b.status, b.kickoffEpoch, b.feedUpdatedAtEpoch, b.feedStale, b.fromCache,
                        isBasketball = false, nowEpoch = nowEpoch
                    )
                    if (fa.isStale != fb.isStale) return@sortedWith if (fa.isStale) 1 else -1
                    val ea = if (a.kickoffEpoch > 0L) a.kickoffEpoch else Long.MAX_VALUE
                    val eb = if (b.kickoffEpoch > 0L) b.kickoffEpoch else Long.MAX_VALUE
                    ea.compareTo(eb).takeIf { it != 0 } ?: a.eventId.compareTo(b.eventId)
                }
                1 -> {
                    val ea = if (a.kickoffEpoch > 0L) a.kickoffEpoch else Long.MIN_VALUE
                    val eb = if (b.kickoffEpoch > 0L) b.kickoffEpoch else Long.MIN_VALUE
                    eb.compareTo(ea).takeIf { it != 0 } ?: a.eventId.compareTo(b.eventId)
                }
                else -> {
                    val ea = if (a.kickoffEpoch > 0L) a.kickoffEpoch else Long.MAX_VALUE
                    val eb = if (b.kickoffEpoch > 0L) b.kickoffEpoch else Long.MAX_VALUE
                    ea.compareTo(eb).takeIf { it != 0 } ?: a.eventId.compareTo(b.eventId)
                }
            }
        }
    }

    fun sortRecent(games: List<FootballGame>): List<FootballGame> {
        return games.sortedWith(
            compareBy<FootballGame> { FeedStatusHelper.statusPriority(it.status) }
                .thenByDescending { it.kickoffEpoch }
                .thenBy { it.eventId }
        )
    }

    private fun parseGameList(
        arr: JSONArray?,
        fallbackLeague: FootballLeague,
        feedUpdatedAt: String,
        feedUpdatedAtEpoch: Long,
        feedStale: Boolean,
        fromCache: Boolean
    ): List<FootballGame> {
        if (arr == null) return emptyList()
        val list = mutableListOf<FootballGame>()
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            val eventId = optCleanString(g, "eventId")
            if (eventId.isEmpty()) continue

            val kickoffIso = optCleanString(g, "kickoffIso")
            var epoch = g.optLong("kickoffEpoch", 0L)
            if (epoch <= 0L && kickoffIso.isNotBlank()) {
                epoch = parseIsoToEpochSeconds(kickoffIso)
            }

            var dateWib = optCleanString(g, "kickoffDateWib")
            var dateShort = optCleanString(g, "kickoffDateShortWib")
            var dayWib = optCleanString(g, "kickoffDayWib")
            var timeShort = optCleanString(g, "kickoffTimeShortWib")
            val timeWib = optCleanString(g, "kickoffTimeWib").ifBlank { optCleanString(g, "statusText") }

            if (epoch > 0L && (dateWib.isBlank() || dateShort.isBlank() || dayWib.isBlank() || timeShort.isBlank())) {
                val derived = formatEpochWib(epoch)
                if (dateWib.isBlank()) dateWib = derived.dateIso
                if (dateShort.isBlank()) dateShort = derived.dateShort
                if (dayWib.isBlank()) dayWib = derived.dayName
                if (timeShort.isBlank()) timeShort = derived.timeShort
            }

            val itemUpdatedAt = optCleanString(g, "updatedAt").ifBlank { feedUpdatedAt }
            val itemUpdatedEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(itemUpdatedAt)
                .takeIf { it > 0L } ?: feedUpdatedAtEpoch

            list.add(
                FootballGame(
                    eventId = eventId,
                    league = optCleanString(g, "league").ifBlank { fallbackLeague.slug },
                    leagueKey = optCleanString(g, "league_key").ifBlank { fallbackLeague.key },
                    leagueName = optCleanString(g, "league_name").ifBlank { fallbackLeague.displayName },
                    leagueLogoUrl = optCleanString(g, "league_logo_url").ifBlank { fallbackLeague.defaultLogoUrl },
                    home = parseTeam(g.optJSONObject("home")),
                    away = parseTeam(g.optJSONObject("away")),
                    status = FeedStatusHelper.normalizeStatus(optCleanString(g, "status")),
                    statusText = optCleanString(g, "statusText"),
                    matchClock = optCleanString(g, "matchClock"),
                    kickoffWib = optCleanString(g, "kickoffWib"),
                    kickoffTimeWib = timeWib,
                    kickoffTimeShortWib = timeShort,
                    kickoffDateWib = dateWib,
                    kickoffDateShortWib = dateShort,
                    kickoffDayWib = dayWib,
                    kickoffIso = kickoffIso,
                    kickoffEpoch = epoch,
                    venue = optCleanString(g, "venue"),
                    round = optCleanString(g, "round"),
                    detailFile = optCleanString(g, "detailFile").ifBlank { "football_games/$eventId.json" },
                    hasOdds = g.optBoolean("hasOdds", false),
                    hasLineup = g.optBoolean("hasLineup", false),
                    feedUpdatedAt = itemUpdatedAt,
                    feedUpdatedAtEpoch = itemUpdatedEpoch,
                    feedStale = feedStale || g.optBoolean("stale", false),
                    fromCache = fromCache,
                    penHome = optNullableInt(g, "penHome"),
                    penAway = optNullableInt(g, "penAway"),
                    displayScore = optCleanString(g, "displayScore"),
                    note = optCleanString(g, "note")
                )
            )
        }
        return list
    }

    private fun parseTeam(obj: JSONObject?): FootballTeamInfo {
        if (obj == null) return FootballTeamInfo("", "", "", "", "0")
        val code = optCleanString(obj, "code")
        return FootballTeamInfo(
            code = code,
            name = optCleanString(obj, "name").ifBlank { code },
            shortName = optCleanString(obj, "shortName").ifBlank { code },
            logo = optCleanString(obj, "logo"),
            score = optCleanString(obj, "score").ifBlank { "0" },
            record = optCleanString(obj, "record"),
            form = optCleanString(obj, "form")
        )
    }

    private fun parseTeamStats(obj: JSONObject?): FootballTeamStats {
        if (obj == null) return FootballTeamStats()
        return FootballTeamStats(
            possession = optCleanString(obj, "possession").ifBlank { "-" },
            shots = optCleanString(obj, "shots").ifBlank { "-" },
            shotsOnTarget = optCleanString(obj, "shotsOnTarget").ifBlank { "-" },
            corners = optCleanString(obj, "corners").ifBlank { "-" },
            fouls = optCleanString(obj, "fouls").ifBlank { "-" },
            yellowCards = optCleanString(obj, "yellowCards").ifBlank { "-" },
            redCards = optCleanString(obj, "redCards").ifBlank { "-" },
            offsides = optCleanString(obj, "offsides").ifBlank { "-" },
            saves = optCleanString(obj, "saves").ifBlank { "-" },
            passes = optCleanString(obj, "passes").ifBlank { "-" },
            passAccuracy = optCleanString(obj, "passAccuracy").ifBlank { "-" },
            accuratePasses = optCleanString(obj, "accuratePasses").ifBlank { "-" }
        )
    }

    private fun parseLineups(obj: JSONObject?, keyEvents: List<FootballKeyEvent> = emptyList()): FootballLineups {
        if (obj == null) return FootballLineups()
        val subClockByName = buildSubClockByPlayerName(keyEvents)
        return FootballLineups(
            available = obj.optBoolean("available", false),
            home = parseTeamLineup(obj.optJSONObject("home"), subClockByName),
            away = parseTeamLineup(obj.optJSONObject("away"), subClockByName)
        )
    }

    private fun parseTeamLineup(
        obj: JSONObject?,
        subClockByName: Map<String, String>
    ): FootballTeamLineup? {
        if (obj == null) return null
        val starters = parseLineupPlayers(obj.optJSONArray("starters"), subClockByName)
        val substitutes = parseLineupPlayers(obj.optJSONArray("substitutes"), subClockByName)
        return FootballTeamLineup(
            teamCode = optCleanString(obj, "teamCode"),
            teamName = optCleanString(obj, "teamName"),
            formation = optNullableString(obj, "formation"),
            manager = optNullableString(obj, "manager"),
            starters = starters,
            substitutes = substitutes
        )
    }

    private fun parseLineupPlayers(
        arr: JSONArray?,
        subClockByName: Map<String, String>
    ): List<FootballLineupPlayer> {
        if (arr == null) return emptyList()
        val list = mutableListOf<FootballLineupPlayer>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val st = p.optJSONObject("stats")
            val name = optCleanString(p, "name")
            val shortName = optCleanString(p, "shortName").ifBlank { name }
            val subbedIn = p.optBoolean("subbedIn", false)
            var subMinute = extractSubMinuteFromPlayerJson(p)
            if (subbedIn && subMinute.isNullOrBlank()) {
                subMinute = findSubClockFallback(name, shortName, subClockByName)
            }
            list.add(
                FootballLineupPlayer(
                    athleteId = optNullableString(p, "athlete_id"),
                    name = name,
                    shortName = shortName,
                    jersey = optCleanString(p, "jersey"),
                    position = optCleanString(p, "position"),
                    positionName = optCleanString(p, "positionName"),
                    starter = p.optBoolean("starter", false),
                    active = p.optBoolean("active", false),
                    subbedIn = subbedIn,
                    subbedOut = p.optBoolean("subbedOut", false),
                    subMinute = subMinute,
                    formationPlace = if (p.has("formationPlace") && !p.isNull("formationPlace")) p.optInt("formationPlace") else null,
                    coordX = optNullableFloat(p, "coordX"),
                    coordY = optNullableFloat(p, "coordY"),
                    rating = optNullableFloat(p, "rating"),
                    headshotUrl = optNullableString(p, "headshot_url"),
                    jerseyImageUrl = optNullableString(p, "jersey_image_url"),
                    stats = if (st != null) {
                        FootballPlayerStats(
                            goals = st.optInt("goals", 0),
                            assists = st.optInt("assists", 0),
                            yellowCards = st.optInt("yellowCards", 0),
                            redCards = st.optInt("redCards", 0),
                            shots = st.optInt("shots", 0),
                            shotsOnTarget = st.optInt("shotsOnTarget", 0),
                            saves = st.optInt("saves", 0),
                            foulsCommitted = st.optInt("foulsCommitted", 0),
                            foulsSuffered = st.optInt("foulsSuffered", 0)
                        )
                    } else FootballPlayerStats()
                )
            )
        }
        return list
    }

    private fun extractSubMinuteFromPlayerJson(p: JSONObject): String? {
        for (key in listOf("subMinute", "subClock", "subbedInMinute", "substitutionMinute", "substitutionClock")) {
            val raw = optCleanString(p, key)
            if (raw.isNotBlank()) return normalizeSubClock(raw)
        }
        val plays = p.optJSONArray("plays") ?: return null
        for (i in 0 until plays.length()) {
            val pl = plays.optJSONObject(i) ?: continue
            if (!pl.optBoolean("substitution", false)) continue
            val clockObj = pl.optJSONObject("clock")
            val raw = clockObj?.let { optCleanString(it, "displayValue") }
                ?: optCleanString(pl, "clock")
            if (raw.isNotBlank()) return normalizeSubClock(raw)
        }
        return null
    }

    private fun buildSubClockByPlayerName(keyEvents: List<FootballKeyEvent>): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val regex = Regex("""substitution[^.]*\.\s*(.+?)\s+replaces\s+""", RegexOption.IGNORE_CASE)
        keyEvents.forEach { ev ->
            val clock = normalizeSubClock(ev.clock)
            if (clock.isBlank()) return@forEach
            val isSub = ev.type.contains("sub", ignoreCase = true) ||
                ev.text.contains("substitution", ignoreCase = true)
            if (!isSub) return@forEach
            val match = regex.find(ev.text) ?: return@forEach
            val normIn = normalizePlayerToken(match.groupValues[1])
            if (normIn.isNotBlank()) {
                map.putIfAbsent(normIn, clock)
            }
        }
        return map
    }

    private fun findSubClockFallback(
        name: String,
        shortName: String,
        subClockByName: Map<String, String>
    ): String? {
        if (subClockByName.isEmpty()) return null
        val normFull = normalizePlayerToken(name)
        if (normFull.isNotBlank()) {
            subClockByName[normFull]?.let { return it }
            val parts = normFull.split(" ")
            val last = parts.lastOrNull().orEmpty()
            if (last.length >= 4) {
                val lastMatches = subClockByName.entries.filter { (k, _) ->
                    val kParts = k.split(" ")
                    kParts.lastOrNull() == last && (
                        parts.size < 2 || kParts.isEmpty() ||
                            kParts.first().firstOrNull() == parts.first().firstOrNull()
                        )
                }
                if (lastMatches.size == 1) return lastMatches.first().value
            }
        }
        val normShort = normalizePlayerToken(shortName)
        if (normShort.isNotBlank()) {
            subClockByName[normShort]?.let { return it }
        }
        return null
    }

    private fun normalizeSubClock(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return ""
        return if (clean.all { it.isDigit() }) "${clean}'" else clean
    }

    private fun normalizePlayerToken(raw: String): String {
        val decomposed = java.text.Normalizer.normalize(raw.trim().lowercase(Locale.US), java.text.Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun parseOdds(obj: JSONObject?): FootballOdds? {
        if (obj == null) return null
        val spreadObj = obj.optJSONObject("spread")
        val ouObj = obj.optJSONObject("overUnder")
        val parsed = FootballOdds(
            provider = optNullableString(obj, "provider"),
            format = "decimal",
            details = optNullableString(obj, "details"),
            home = normalizeDecimalOdds(optCleanString(obj, "home")),
            draw = normalizeDecimalOdds(optCleanString(obj, "draw")),
            away = normalizeDecimalOdds(optCleanString(obj, "away")),
            homeFavorite = obj.optBoolean("homeFavorite", false),
            awayFavorite = obj.optBoolean("awayFavorite", false),
            spread = if (spreadObj != null) {
                FootballSpreadOdds(
                    line = optNullableString(spreadObj, "line"),
                    homeOdds = normalizeDecimalOdds(optCleanString(spreadObj, "homeOdds")),
                    awayOdds = normalizeDecimalOdds(optCleanString(spreadObj, "awayOdds"))
                )
            } else FootballSpreadOdds(),
            overUnder = if (ouObj != null) {
                FootballOverUnderOdds(
                    total = optNullableString(ouObj, "total"),
                    overOdds = normalizeDecimalOdds(optCleanString(ouObj, "overOdds")),
                    underOdds = normalizeDecimalOdds(optCleanString(ouObj, "underOdds"))
                )
            } else FootballOverUnderOdds()
        )
        return if (parsed.hasAnyData()) parsed else null
    }

    private fun normalizeDecimalOdds(raw: String): String? {
        val dec = NbaJsonParser.toDecimalOdds(raw)
        return dec.ifBlank { null }
    }

    private fun parseH2h(obj: JSONObject?): FootballH2h? {
        if (obj == null) return null
        val arr = obj.optJSONArray("meetings") ?: JSONArray()
        val meetings = mutableListOf<FootballH2hMeeting>()
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val h = m.optJSONObject("home")
            val a = m.optJSONObject("away")
            meetings.add(
                FootballH2hMeeting(
                    eventId = optCleanString(m, "eventId"),
                    dateIso = optCleanString(m, "dateIso"),
                    dateWib = optCleanString(m, "dateWib"),
                    competition = optCleanString(m, "competition"),
                    home = FootballH2hTeamScore(
                        code = h?.let { optCleanString(it, "code") } ?: "",
                        name = h?.let { optCleanString(it, "name") } ?: "",
                        score = h?.let { optCleanString(it, "score") } ?: "-"
                    ),
                    away = FootballH2hTeamScore(
                        code = a?.let { optCleanString(it, "code") } ?: "",
                        name = a?.let { optCleanString(it, "name") } ?: "",
                        score = a?.let { optCleanString(it, "score") } ?: "-"
                    )
                )
            )
        }
        if (meetings.isEmpty()) return null
        return FootballH2h(
            title = optCleanString(obj, "title"),
            summary = optNullableString(obj, "summary"),
            seriesScore = optNullableString(obj, "seriesScore"),
            totalMeetings = obj.optInt("totalMeetings", meetings.size),
            homeWins = obj.optInt("homeWins", 0),
            draws = obj.optInt("draws", 0),
            awayWins = obj.optInt("awayWins", 0),
            meetings = meetings
        )
    }

    private fun parseKeyEvents(arr: JSONArray?): List<FootballKeyEvent> {
        if (arr == null) return emptyList()
        val list = mutableListOf<FootballKeyEvent>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            list.add(
                FootballKeyEvent(
                    sequence = e.optInt("sequence", i + 1),
                    period = e.optInt("period", 0),
                    clock = optCleanString(e, "clock"),
                    type = optCleanString(e, "type"),
                    text = optCleanString(e, "text"),
                    scoringPlay = e.optBoolean("scoringPlay", false),
                    team = optCleanString(e, "team")
                )
            )
        }
        return list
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

    private fun optNullableString(obj: JSONObject, key: String): String? {
        return optCleanString(obj, key).ifBlank { null }
    }

    private fun optNullableInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val s = optCleanString(obj, key)
        return s.toIntOrNull() ?: s.toDoubleOrNull()?.toInt()
    }

    private fun optNullableFloat(obj: JSONObject, key: String): Float? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val d = obj.optDouble(key, Double.NaN)
        return if (d.isNaN() || d.isInfinite()) null else d.toFloat()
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
