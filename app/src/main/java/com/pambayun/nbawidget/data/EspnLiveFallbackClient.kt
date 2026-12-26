package com.pambayun.nbawidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

/**
 * Direct-to-ESPN public API fallback client for live scores, status, period/quarter, and clock/minute.
 * Always executes on Dispatchers.IO with cache-busting query params and no-cache headers.
 */
object EspnLiveFallbackClient {

    private const val CONNECT_TIMEOUT_MS = 6000
    private const val READ_TIMEOUT_MS = 9000
    private const val NBA_SCOREBOARD_BASE =
        "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/scoreboard"
    private const val NBA_SUMMARY_BASE =
        "https://site.api.espn.com/apis/site/v2/sports/basketball/nba/summary"
    private const val SOCCER_SCOREBOARD_BASE =
        "https://site.api.espn.com/apis/site/v2/sports/soccer/%s/scoreboard"
    private const val SOCCER_SUMMARY_BASE =
        "https://site.api.espn.com/apis/site/v2/sports/soccer/%s/summary"

    private const val LOOKAHEAD_GRACE_SEC = 5L * 60L
    private const val LOOKBACK_WINDOW_SEC = 18L * 3600L

    private val requestNonce = AtomicInteger(0)

    data class LiveFetchResult(
        val success: Boolean,
        val entries: List<LiveOverrideStore.LiveOverrideEntry>,
        val fetchedAtEpoch: Long
    )

    fun shouldFetchNbaLive(
        feed: ScheduleFeed?,
        forceRefresh: Boolean,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds()
    ): Boolean {
        if (feed == null) return false
        if (feed.fromCache || feed.stale) return true
        val hasLive = feed.games.any {
            FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE
        }
        if (hasLive) return true
        if (FeedStatusHelper.isFeedStale(feed.updatedAtEpoch, feed.stale, hasLiveGames = false, nowEpoch = nowEpoch)) {
            return true
        }
        val hasActiveWindowGame = feed.games.any { g ->
            val st = FeedStatusHelper.normalizeStatus(g.status)
            st != FeedStatusHelper.STATUS_FINAL &&
                g.tipoffEpoch > 0L &&
                nowEpoch >= g.tipoffEpoch - LOOKAHEAD_GRACE_SEC &&
                nowEpoch <= g.tipoffEpoch + LOOKBACK_WINDOW_SEC
        }
        return hasActiveWindowGame || (forceRefresh && feed.games.any { it.tipoffEpoch > 0L && nowEpoch >= it.tipoffEpoch - 30L * 60L && nowEpoch <= it.tipoffEpoch + LOOKBACK_WINDOW_SEC })
    }

    fun shouldFetchFootballLive(
        feed: FootballScheduleFeed?,
        forceRefresh: Boolean,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds()
    ): Boolean {
        if (feed == null) return false
        if (feed.fromCache || feed.stale) return true
        val hasLive = feed.games.any {
            FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE
        }
        if (hasLive) return true
        if (FeedStatusHelper.isFeedStale(feed.updatedAtEpoch, feed.stale, hasLiveGames = false, nowEpoch = nowEpoch)) {
            return true
        }
        val hasActiveWindowGame = feed.games.any { g ->
            val st = FeedStatusHelper.normalizeStatus(g.status)
            st != FeedStatusHelper.STATUS_FINAL &&
                g.kickoffEpoch > 0L &&
                nowEpoch >= g.kickoffEpoch - LOOKAHEAD_GRACE_SEC &&
                nowEpoch <= g.kickoffEpoch + LOOKBACK_WINDOW_SEC
        }
        return hasActiveWindowGame || (forceRefresh && feed.games.any { it.kickoffEpoch > 0L && nowEpoch >= it.kickoffEpoch - 30L * 60L && nowEpoch <= it.kickoffEpoch + LOOKBACK_WINDOW_SEC })
    }

    suspend fun fetchNbaScoreboardOverrides(
        repoFeed: ScheduleFeed?,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds()
    ): LiveFetchResult = withContext(Dispatchers.IO) {
        val urls = LinkedHashSet<String>()
        urls.add(buildCacheBustedUrl(NBA_SCOREBOARD_BASE))

        // Query UTC & US/Eastern dates covering now and any active/past-tipoff non-final games
        val dateTokens = LinkedHashSet<String>()
        dateTokens.add(formatDateYmd(nowEpoch, "UTC"))
        dateTokens.add(formatDateYmd(nowEpoch, "America/New_York"))
        repoFeed?.games?.forEach { g ->
            val st = FeedStatusHelper.normalizeStatus(g.status)
            val inWindow = g.tipoffEpoch > 0L &&
                nowEpoch >= g.tipoffEpoch - 30L * 60L &&
                nowEpoch <= g.tipoffEpoch + LOOKBACK_WINDOW_SEC
            if (st == FeedStatusHelper.STATUS_LIVE || (st != FeedStatusHelper.STATUS_FINAL && inWindow)) {
                dateTokens.add(formatDateYmd(g.tipoffEpoch, "UTC"))
                dateTokens.add(formatDateYmd(g.tipoffEpoch, "America/New_York"))
            }
        }
        dateTokens.take(3).forEach { ymd ->
            urls.add(buildCacheBustedUrl("$NBA_SCOREBOARD_BASE?dates=$ymd"))
        }

        fetchScoreboardUrls(urls, isBasketball = true, fetchedAtEpoch = nowEpoch)
    }

    suspend fun fetchFootballScoreboardOverrides(
        league: FootballLeague,
        repoFeed: FootballScheduleFeed?,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds()
    ): LiveFetchResult = withContext(Dispatchers.IO) {
        val baseUrl = String.format(Locale.US, SOCCER_SCOREBOARD_BASE, league.slug)
        val urls = LinkedHashSet<String>()
        urls.add(buildCacheBustedUrl(baseUrl))

        val dateTokens = LinkedHashSet<String>()
        val todayUtc = formatDateYmd(nowEpoch, "UTC")
        repoFeed?.games?.forEach { g ->
            val st = FeedStatusHelper.normalizeStatus(g.status)
            val inWindow = g.kickoffEpoch > 0L &&
                nowEpoch >= g.kickoffEpoch - 30L * 60L &&
                nowEpoch <= g.kickoffEpoch + LOOKBACK_WINDOW_SEC
            if (st == FeedStatusHelper.STATUS_LIVE || (st != FeedStatusHelper.STATUS_FINAL && inWindow)) {
                val ymd = formatDateYmd(g.kickoffEpoch, "UTC")
                if (ymd != todayUtc) dateTokens.add(ymd)
            }
        }
        dateTokens.take(2).forEach { ymd ->
            urls.add(buildCacheBustedUrl("$baseUrl?dates=$ymd"))
        }

        fetchScoreboardUrls(urls, isBasketball = false, fetchedAtEpoch = nowEpoch)
    }

    suspend fun fetchNbaSummaryOverride(
        eventId: String,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds()
    ): LiveOverrideStore.LiveOverrideEntry? = withContext(Dispatchers.IO) {
        val body = fetchNbaSummaryJson(eventId) ?: return@withContext null
        parseSummaryJson(body, eventId, isBasketball = true, fetchedAtEpoch = nowEpoch)
    }

    /**
     * Raw ESPN NBA summary JSON used to refresh live score/clock and player box scores.
     */
    suspend fun fetchNbaSummaryJson(eventId: String): String? = withContext(Dispatchers.IO) {
        if (eventId.isBlank()) return@withContext null
        val url = buildCacheBustedUrl("$NBA_SUMMARY_BASE?event=$eventId")
        httpGetNoCache(url)
    }

    suspend fun fetchFootballSummaryOverride(
        league: FootballLeague,
        eventId: String,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds()
    ): LiveOverrideStore.LiveOverrideEntry? = withContext(Dispatchers.IO) {
        val body = fetchFootballSummaryJson(league, eventId) ?: return@withContext null
        parseSummaryJson(body, eventId, isBasketball = false, fetchedAtEpoch = nowEpoch)
    }

    /**
     * Raw ESPN soccer summary JSON used to refresh the live score, starting XI, bench,
     * substitutions, and goal scorers. Kept separate from the score override parser.
     */
    suspend fun fetchFootballSummaryJson(
        league: FootballLeague,
        eventId: String
    ): String? = withContext(Dispatchers.IO) {
        if (eventId.isBlank()) return@withContext null
        val baseUrl = String.format(Locale.US, SOCCER_SUMMARY_BASE, league.slug)
        val url = buildCacheBustedUrl("$baseUrl?event=$eventId")
        httpGetNoCache(url)
    }

    private suspend fun fetchScoreboardUrls(
        urls: Collection<String>,
        isBasketball: Boolean,
        fetchedAtEpoch: Long
    ): LiveFetchResult {
        var anyOk = false
        val byKey = LinkedHashMap<String, LiveOverrideStore.LiveOverrideEntry>()
        for (url in urls) {
            coroutineContext.ensureActive()
            val body = httpGetNoCache(url) ?: continue
            val parsed = runCatching {
                parseScoreboardJson(body, isBasketball = isBasketball, fetchedAtEpoch = fetchedAtEpoch)
            }.getOrNull() ?: continue
            anyOk = true
            parsed.forEach { entry ->
                val key = entry.eventId.ifBlank { "${entry.homeCode}__${entry.awayCode}" }
                byKey[key] = entry
            }
        }
        return LiveFetchResult(
            success = anyOk,
            entries = byKey.values.toList(),
            fetchedAtEpoch = fetchedAtEpoch
        )
    }

    /**
     * Parses an ESPN public scoreboard JSON payload into normalized LiveOverrideEntry objects.
     * Pure function safe for JVM unit tests.
     */
    fun parseScoreboardJson(
        jsonText: String,
        isBasketball: Boolean,
        fetchedAtEpoch: Long
    ): List<LiveOverrideStore.LiveOverrideEntry> {
        val root = JSONObject(jsonText)
        val events = root.optJSONArray("events") ?: return emptyList()
        val out = mutableListOf<LiveOverrideStore.LiveOverrideEntry>()

        for (i in 0 until events.length()) {
            val ev = events.optJSONObject(i) ?: continue
            val eventId = ev.optString("id", "").trim()
            val comp = ev.optJSONArray("competitions")?.optJSONObject(0) ?: continue
            val competitors = comp.optJSONArray("competitors") ?: continue

            var homeObj: JSONObject? = null
            var awayObj: JSONObject? = null
            for (j in 0 until competitors.length()) {
                val c = competitors.optJSONObject(j) ?: continue
                when (c.optString("homeAway", "").lowercase(Locale.US)) {
                    "home" -> homeObj = c
                    "away" -> awayObj = c
                }
            }
            if (homeObj == null || awayObj == null) continue

            val statusObj = comp.optJSONObject("status") ?: ev.optJSONObject("status") ?: JSONObject()
            val typeObj = statusObj.optJSONObject("type") ?: JSONObject()
            val state = typeObj.optString("state", "")
            val statusName = typeObj.optString("name", "")
            val shortDetail = typeObj.optString("shortDetail", "")
            val detail = typeObj.optString("detail", "")
            val period = statusObj.optInt("period", 0)
            val displayClock = statusObj.optString("displayClock", "").trim()

            val normalizedStatus = FeedStatusHelper.normalizeEspnStatus(
                state = state,
                name = statusName,
                detail = detail,
                shortDetail = shortDetail
            )
            val displayStatusText = FeedStatusHelper.formatEspnDisplayStatus(
                isBasketball = isBasketball,
                normalizedStatus = normalizedStatus,
                statusName = statusName,
                shortDetail = shortDetail,
                detail = detail,
                period = period,
                clock = displayClock
            )

            val homeTeam = homeObj.optJSONObject("team") ?: JSONObject()
            val awayTeam = awayObj.optJSONObject("team") ?: JSONObject()
            val homeCode = homeTeam.optString("abbreviation", "").trim().uppercase(Locale.US)
            val awayCode = awayTeam.optString("abbreviation", "").trim().uppercase(Locale.US)
            val homeName = homeTeam.optString("displayName", homeTeam.optString("name", "")).trim()
            val awayName = awayTeam.optString("displayName", awayTeam.optString("name", "")).trim()

            val homeScore = extractScore(homeObj)
            val awayScore = extractScore(awayObj)

            out.add(
                LiveOverrideStore.LiveOverrideEntry(
                    eventId = eventId,
                    homeCode = homeCode,
                    awayCode = awayCode,
                    homeName = homeName,
                    awayName = awayName,
                    homeScore = homeScore,
                    awayScore = awayScore,
                    status = normalizedStatus,
                    rawStatus = statusName,
                    statusState = state,
                    statusText = displayStatusText,
                    period = period,
                    clock = displayClock,
                    fetchedAtEpoch = fetchedAtEpoch,
                    source = LiveOverrideStore.SOURCE_ESPN_SCOREBOARD
                )
            )
        }
        return out
    }

    /**
     * Parses an ESPN public summary JSON payload for a single match/game detail override.
     */
    fun parseSummaryJson(
        jsonText: String,
        fallbackEventId: String,
        isBasketball: Boolean,
        fetchedAtEpoch: Long
    ): LiveOverrideStore.LiveOverrideEntry? {
        return runCatching {
            val root = JSONObject(jsonText)
            val header = root.optJSONObject("header") ?: return@runCatching null
            val eventId = header.optString("id", fallbackEventId).trim().ifBlank { fallbackEventId }
            val comp = header.optJSONArray("competitions")?.optJSONObject(0) ?: return@runCatching null
            val competitors = comp.optJSONArray("competitors") ?: return@runCatching null

            var homeObj: JSONObject? = null
            var awayObj: JSONObject? = null
            for (j in 0 until competitors.length()) {
                val c = competitors.optJSONObject(j) ?: continue
                when (c.optString("homeAway", "").lowercase(Locale.US)) {
                    "home" -> homeObj = c
                    "away" -> awayObj = c
                }
            }
            if (homeObj == null || awayObj == null) return@runCatching null

            val statusObj = comp.optJSONObject("status") ?: JSONObject()
            val typeObj = statusObj.optJSONObject("type") ?: JSONObject()
            val state = typeObj.optString("state", "")
            val statusName = typeObj.optString("name", "")
            val shortDetail = typeObj.optString("shortDetail", "")
            val detail = typeObj.optString("detail", "")
            val period = statusObj.optInt("period", 0)
            val displayClock = statusObj.optString("displayClock", "").trim()

            val normalizedStatus = FeedStatusHelper.normalizeEspnStatus(
                state = state,
                name = statusName,
                detail = detail,
                shortDetail = shortDetail
            )
            val displayStatusText = FeedStatusHelper.formatEspnDisplayStatus(
                isBasketball = isBasketball,
                normalizedStatus = normalizedStatus,
                statusName = statusName,
                shortDetail = shortDetail,
                detail = detail,
                period = period,
                clock = displayClock
            )

            val homeTeam = homeObj.optJSONObject("team") ?: JSONObject()
            val awayTeam = awayObj.optJSONObject("team") ?: JSONObject()

            LiveOverrideStore.LiveOverrideEntry(
                eventId = eventId,
                homeCode = homeTeam.optString("abbreviation", "").trim().uppercase(Locale.US),
                awayCode = awayTeam.optString("abbreviation", "").trim().uppercase(Locale.US),
                homeName = homeTeam.optString("displayName", homeTeam.optString("name", "")).trim(),
                awayName = awayTeam.optString("displayName", awayTeam.optString("name", "")).trim(),
                homeScore = extractScore(homeObj),
                awayScore = extractScore(awayObj),
                status = normalizedStatus,
                rawStatus = statusName,
                statusState = state,
                statusText = displayStatusText,
                period = period,
                clock = displayClock,
                fetchedAtEpoch = fetchedAtEpoch,
                source = LiveOverrideStore.SOURCE_ESPN_SUMMARY
            )
        }.getOrNull()
    }

    private fun extractScore(competitor: JSONObject): String {
        val raw = competitor.opt("score") ?: return "0"
        return when (raw) {
            is JSONObject -> raw.optString("displayValue", raw.optString("value", "0")).trim().ifBlank { "0" }
            is Double -> if (raw % 1.0 == 0.0) raw.toLong().toString() else raw.toString()
            else -> raw.toString().trim().let { if (it.isBlank() || it.equals("null", true)) "0" else it }
        }
    }

    private fun buildCacheBustedUrl(base: String): String {
        val sep = if (base.contains("?")) "&" else "?"
        val ts = System.currentTimeMillis()
        val nonce = requestNonce.incrementAndGet()
        return "$base${sep}t=$ts&r=$nonce"
    }

    private fun formatDateYmd(epochSeconds: Long, tzId: String): String {
        val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(tzId)
        }
        return sdf.format(Date(epochSeconds * 1000L))
    }

    private suspend fun httpGetNoCache(urlString: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            coroutineContext.ensureActive()
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                defaultUseCaches = false
                setRequestProperty("User-Agent", "KontolBalado-Android/1.0")
                setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                setRequestProperty("Pragma", "no-cache")
                setRequestProperty("Expires", "0")
            }
            coroutineContext.ensureActive()
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            } else {
                null
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
