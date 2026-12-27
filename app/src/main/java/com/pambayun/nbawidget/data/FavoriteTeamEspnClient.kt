package com.pambayun.nbawidget.data

import com.pambayun.nbawidget.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.coroutineContext

/**
 * Fetches extra competition schedules for the favorite-team widget.
 * Prefers a GitHub JSON feed when present, then ESPN public scoreboards.
 */
object FavoriteTeamEspnClient {
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 12000
    private const val LOOKBACK_DAYS = 10
    private const val LOOKAHEAD_DAYS = 90
    private const val MAX_DATES_PER_COMPETITION = 80
    private const val SCOREBOARD_URL =
        "https://site.api.espn.com/apis/site/v2/sports/soccer/%s/scoreboard"

    private val WIB_TZ: TimeZone = TimeZone.getTimeZone("Asia/Jakarta")
    private val DAYS_ID = arrayOf("Minggu", "Senin", "Selasa", "Rabu", "Kamis", "Jumat", "Sabtu")
    private val MONTHS_ID = arrayOf(
        "Jan", "Feb", "Mar", "Apr", "Mei", "Jun",
        "Jul", "Agu", "Sep", "Okt", "Nov", "Des"
    )

    suspend fun refreshCompetition(
        context: android.content.Context,
        competition: FavoriteTeamCompetition,
        forceRefresh: Boolean
    ): FootballScheduleFeed? = withContext(Dispatchers.IO) {
        val github = fetchGithubFeed(competition, forceRefresh)
        if (github != null) {
            FavoriteTeamScheduleStore.saveRaw(context, competition, github)
            return@withContext FavoriteTeamScheduleStore.parseFeed(github, competition, fromCache = false)
        }
        val espnJson = fetchEspnScheduleJson(competition) ?: return@withContext FavoriteTeamScheduleStore.loadFeed(
            context,
            competition
        )
        FavoriteTeamScheduleStore.saveRaw(context, competition, espnJson)
        FavoriteTeamScheduleStore.parseFeed(espnJson, competition, fromCache = false)
            ?: FavoriteTeamScheduleStore.loadFeed(context, competition)
    }

    private fun fetchGithubFeed(
        competition: FavoriteTeamCompetition,
        forceRefresh: Boolean
    ): String? {
        val ts = System.currentTimeMillis()
        val flag = if (forceRefresh) "&fresh=1" else ""
        val url = "${BuildConfig.FEED_BASE_URL}${competition.scheduleFileName}?t=$ts$flag"
        val body = httpGetText(url) ?: return null
        val parsed = FavoriteTeamScheduleStore.parseFeed(body, competition, fromCache = false)
        return if (parsed != null && (parsed.games.isNotEmpty() || parsed.recentResults.isNotEmpty())) {
            body
        } else {
            null
        }
    }

    private suspend fun fetchEspnScheduleJson(competition: FavoriteTeamCompetition): String? {
        val base = SCOREBOARD_URL.format(competition.slug)
        val today = httpGetText(base) ?: return null
        val root = runCatching { JSONObject(today) }.getOrNull() ?: return null
        val events = linkedMapOf<String, JSONObject>()
        collectEvents(root, events)

        val dates = extractDates(root).take(MAX_DATES_PER_COMPETITION)
        if (dates.isNotEmpty()) {
            val semaphore = Semaphore(6)
            coroutineScope {
                dates.map { date ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            coroutineContext.ensureActive()
                            val dayBody = httpGetText("$base?dates=$date") ?: return@withPermit
                            val dayRoot = runCatching { JSONObject(dayBody) }.getOrNull() ?: return@withPermit
                            synchronized(events) {
                                collectEvents(dayRoot, events)
                            }
                        }
                    }
                }.awaitAll()
            }
        }

        val parsedGames = events.values.mapNotNull { parseEvent(it, competition) }
        if (parsedGames.isEmpty()) return null
        val upcoming = parsedGames.filter { it.optString("status") != FeedStatusHelper.STATUS_FINAL }
            .sortedBy { it.optLong("kickoffEpoch", Long.MAX_VALUE) }
        val recent = parsedGames.filter { it.optString("status") == FeedStatusHelper.STATUS_FINAL }
            .sortedByDescending { it.optLong("kickoffEpoch", 0L) }
            .take(40)
        val updatedAt = formatUpdatedAtWib()
        return JSONObject().apply {
            put("league", competition.slug)
            put("league_key", competition.key)
            put("league_name", competition.displayName)
            put("league_logo_url", competition.defaultLogoUrl)
            put("league_logo_dark_url", competition.defaultLogoDarkUrl)
            put("updatedAt", updatedAt)
            put("timezone", "Asia/Jakarta")
            put("season", "2026-27")
            put("totalUpcoming", upcoming.size)
            put("totalRecent", recent.size)
            put("games", JSONArray().also { arr -> upcoming.forEach { arr.put(it) } })
            put("recentResults", JSONArray().also { arr -> recent.forEach { arr.put(it) } })
        }.toString()
    }

    private fun collectEvents(root: JSONObject, target: MutableMap<String, JSONObject>) {
        val arr = root.optJSONArray("events") ?: return
        for (i in 0 until arr.length()) {
            val event = arr.optJSONObject(i) ?: continue
            val id = event.optString("id").trim()
            if (id.isNotEmpty()) target[id] = event
        }
    }

    private fun extractDates(root: JSONObject): List<String> {
        val league = root.optJSONArray("leagues")?.optJSONObject(0) ?: return fallbackDates()
        val calendar = league.optJSONArray("calendar") ?: return fallbackDates()
        val now = Calendar.getInstance(WIB_TZ)
        val start = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -LOOKBACK_DAYS) }
        val end = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, LOOKAHEAD_DAYS) }
        val dates = linkedSetOf<String>()
        val isoFmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = WIB_TZ }

        for (i in 0 until calendar.length()) {
            when (val item = calendar.opt(i)) {
                is String -> parseIsoDate(item)?.let { date ->
                    if (!date.before(start.time) && !date.after(end.time)) {
                        dates.add(isoFmt.format(date))
                    }
                }
                is JSONObject -> collectNestedDates(item, start.time, end.time, isoFmt, dates)
            }
        }
        dates.add(isoFmt.format(now.time))
        if (dates.size <= 2) {
            dates.addAll(fallbackDates())
        }
        return dates.sorted()
    }

    private fun collectNestedDates(
        node: JSONObject,
        start: Date,
        end: Date,
        isoFmt: SimpleDateFormat,
        dates: MutableSet<String>
    ) {
        val entries = node.optJSONArray("entries")
        if (entries != null) {
            for (i in 0 until entries.length()) {
                entries.optJSONObject(i)?.let { collectNestedDates(it, start, end, isoFmt, dates) }
            }
        }
        val startDate = parseIsoDate(node.optString("startDate"))
        val endDate = parseIsoDate(node.optString("endDate"))
        if (startDate == null || endDate == null) return
        val cursor = Calendar.getInstance(WIB_TZ).apply { time = maxOfDate(startDate, start) }
        val stop = minOfDate(endDate, end)
        while (!cursor.time.after(stop) && dates.size < MAX_DATES_PER_COMPETITION) {
            dates.add(isoFmt.format(cursor.time))
            cursor.add(Calendar.DAY_OF_YEAR, 1)
        }
    }

    private fun fallbackDates(): List<String> {
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = WIB_TZ }
        val cursor = Calendar.getInstance(WIB_TZ).apply { add(Calendar.DAY_OF_YEAR, -LOOKBACK_DAYS) }
        val end = Calendar.getInstance(WIB_TZ).apply { add(Calendar.DAY_OF_YEAR, LOOKAHEAD_DAYS) }
        val dates = mutableListOf<String>()
        while (!cursor.after(end) && dates.size < MAX_DATES_PER_COMPETITION) {
            dates.add(fmt.format(cursor.time))
            cursor.add(Calendar.DAY_OF_YEAR, 1)
        }
        return dates
    }

    private fun parseEvent(event: JSONObject, competition: FavoriteTeamCompetition): JSONObject? {
        val eventId = event.optString("id").trim()
        if (eventId.isEmpty()) return null
        val comp = event.optJSONArray("competitions")?.optJSONObject(0) ?: return null
        val competitors = comp.optJSONArray("competitors") ?: return null
        var homeObj: JSONObject? = null
        var awayObj: JSONObject? = null
        for (i in 0 until competitors.length()) {
            val c = competitors.optJSONObject(i) ?: continue
            when (c.optString("homeAway")) {
                "home" -> homeObj = c
                "away" -> awayObj = c
            }
        }
        if (homeObj == null || awayObj == null) return null
        val statusObj = comp.optJSONObject("status") ?: event.optJSONObject("status") ?: JSONObject()
        val type = statusObj.optJSONObject("type") ?: JSONObject()
        val normalized = FeedStatusHelper.normalizeEspnStatus(
            state = type.optString("state"),
            name = type.optString("name"),
            detail = type.optString("detail"),
            shortDetail = type.optString("shortDetail")
        )
        val iso = comp.optString("date").ifBlank { event.optString("date") }
        val epoch = parseIsoToEpochSeconds(iso)
        val kickoff = formatKickoff(epoch)
        val home = parseTeam(homeObj)
        val away = parseTeam(awayObj)
        val penHome = optScore(homeObj, "shootoutScore")
        val penAway = optScore(awayObj, "shootoutScore")
        val statusText = FeedStatusHelper.formatEspnDisplayStatus(
            isBasketball = false,
            normalizedStatus = normalized,
            statusName = type.optString("name"),
            shortDetail = type.optString("shortDetail"),
            detail = type.optString("detail"),
            period = statusObj.optInt("period", 0),
            clock = statusObj.optString("displayClock")
        ).ifBlank { type.optString("shortDetail").ifBlank { normalized } }

        return JSONObject().apply {
            put("eventId", eventId)
            put("league", competition.slug)
            put("league_key", competition.key)
            put("league_name", competition.displayName)
            put("league_logo_url", competition.defaultLogoUrl)
            put("home", home)
            put("away", away)
            put("status", normalized)
            put("statusText", statusText)
            put("matchClock", statusObj.optString("displayClock"))
            put("kickoffWib", kickoff.full)
            put("kickoffTimeWib", kickoff.timeWib)
            put("kickoffTimeShortWib", kickoff.timeShort)
            put("kickoffDateWib", kickoff.dateIso)
            put("kickoffDateShortWib", kickoff.dateShort)
            put("kickoffDayWib", kickoff.dayName)
            put("kickoffIso", iso)
            put("kickoffEpoch", epoch)
            put("venue", comp.optJSONObject("venue")?.optString("fullName").orEmpty())
            put("round", comp.optJSONObject("round")?.optString("name").orEmpty())
            put("detailFile", "football_games/$eventId.json")
            put("hasOdds", (comp.optJSONArray("odds")?.length() ?: 0) > 0)
            put("hasLineup", false)
            if (penHome != null) put("penHome", penHome)
            if (penAway != null) put("penAway", penAway)
            if (penHome != null && penAway != null) {
                put("displayScore", "${home.optString("score")} ($penHome) : ${away.optString("score")} ($penAway)")
            }
        }
    }

    private fun parseTeam(competitor: JSONObject): JSONObject {
        val team = competitor.optJSONObject("team") ?: JSONObject()
        val code = team.optString("abbreviation").uppercase(Locale.US)
        val logos = team.optJSONArray("logos")
        val logo = team.optString("logo").ifBlank {
            logos?.optJSONObject(0)?.optString("href").orEmpty()
        }
        return JSONObject().apply {
            put("code", code)
            put("name", team.optString("displayName").ifBlank { team.optString("name").ifBlank { code } })
            put("shortName", team.optString("shortDisplayName").ifBlank { code })
            put("logo", logo)
            put("score", competitor.opt("score")?.toString()?.ifBlank { "0" } ?: "0")
            put("record", "")
            put("form", competitor.optString("form"))
        }
    }

    private fun optScore(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        return when (raw) {
            is Number -> raw.toInt()
            else -> raw.toString().toDoubleOrNull()?.toInt()
        }
    }

    private data class KickoffParts(
        val full: String,
        val timeWib: String,
        val timeShort: String,
        val dateIso: String,
        val dateShort: String,
        val dayName: String
    )

    private fun formatKickoff(epochSeconds: Long): KickoffParts {
        if (epochSeconds <= 0L) {
            return KickoffParts("", "", "", "", "", "")
        }
        val date = Date(epochSeconds * 1000L)
        val cal = Calendar.getInstance(WIB_TZ).apply { time = date }
        val dayName = DAYS_ID[(cal.get(Calendar.DAY_OF_WEEK) - 1).coerceIn(0, 6)]
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val month = MONTHS_ID[(cal.get(Calendar.MONTH)).coerceIn(0, 11)]
        val timeShort = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = WIB_TZ }.format(date)
        val dateIso = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = WIB_TZ }.format(date)
        val dateShort = SimpleDateFormat("dd/MM/yy", Locale.US).apply { timeZone = WIB_TZ }.format(date)
        return KickoffParts(
            full = "$day $month $timeShort WIB",
            timeWib = "$timeShort WIB",
            timeShort = timeShort,
            dateIso = dateIso,
            dateShort = dateShort,
            dayName = dayName
        )
    }

    private fun formatUpdatedAtWib(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm 'WIB'", Locale.US).apply {
            timeZone = WIB_TZ
        }.format(Date())
    }

    private fun parseIsoDate(raw: String?): Date? {
        val epoch = parseIsoToEpochSeconds(raw.orEmpty())
        return if (epoch > 0L) Date(epoch * 1000L) else null
    }

    private fun parseIsoToEpochSeconds(iso: String): Long {
        if (iso.isBlank()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssX",
            "yyyy-MM-dd'T'HH:mmX",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm'Z'",
            "yyyy-MM-dd"
        )
        for (pattern in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(iso)
                if (parsed != null) return parsed.time / 1000L
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    private fun maxOfDate(a: Date, b: Date): Date = if (a.after(b)) a else b
    private fun minOfDate(a: Date, b: Date): Date = if (a.before(b)) a else b

    private fun httpGetText(urlString: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", "NBA-Football-Widget-Android/1.0")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-cache")
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
