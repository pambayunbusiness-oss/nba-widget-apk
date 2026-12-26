package com.pambayun.nbawidget.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Looper
import android.util.LruCache
import com.pambayun.nbawidget.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

object NbaRepository {
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 12000
    private const val LOGO_TARGET_PX = 72
    private const val HEADSHOT_TARGET_PX = 96
    private const val HEADSHOT_DECODE_PX = 192
    private const val ESPN_NBA_STANDINGS_URL =
        "https://site.api.espn.com/apis/v2/sports/basketball/nba/standings"

    private val requestNonce = AtomicInteger(0)
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class CachedNbaDetail(
        val stamp: String,
        val detail: GameDetail
    )

    private data class CachedLiveBoxScore(
        val eventId: String,
        val fetchedAtEpoch: Long,
        val away: List<PlayerBoxScore>,
        val home: List<PlayerBoxScore>,
        val awayStats: TeamStats,
        val homeStats: TeamStats,
        val playByPlay: List<PlayEvent>,
        val parseFailed: Boolean
    ) {
        fun hasPlayers(): Boolean = away.isNotEmpty() || home.isNotEmpty()
    }

    private val detailMemory = LruCache<String, CachedNbaDetail>(32)

    // Memory caches prevent flicker while scrolling RecyclerViews
    private val logoMemoryCache = object : LruCache<String, Bitmap>(64) {}
    private val headshotMemoryCache = object : LruCache<String, Bitmap>(120) {}

    private fun cacheDir(context: Context): File =
        File(context.filesDir, "nba_cache").apply { mkdirs() }

    private fun gamesCacheDir(context: Context): File =
        File(cacheDir(context), "games").apply { mkdirs() }

    private fun logosCacheDir(context: Context): File =
        File(cacheDir(context), "logos").apply { mkdirs() }

    private fun headshotsCacheDir(context: Context): File =
        File(cacheDir(context), "headshots").apply { mkdirs() }

    private fun scheduleFile(context: Context): File =
        File(cacheDir(context), "schedule.json")

    private fun seasonResultsFile(context: Context): File =
        File(cacheDir(context), "season_results.json")

    private fun standingsFile(context: Context): File =
        File(cacheDir(context), "nba_standings.json")

    private fun gameDetailFile(context: Context, eventId: String): File =
        File(gamesCacheDir(context), "$eventId.json")

    private fun liveBoxScoreFile(context: Context, eventId: String): File =
        File(gamesCacheDir(context), "$eventId.boxscore.json")

    private fun clearHttpResponseCache() {
        // Requests already send no-cache headers. Deleting the process HttpResponseCache
        // while other refreshes are in flight can race and crash overlapping Segarkan calls.
    }

    private fun buildFreshUrl(relativePath: String, forceRefresh: Boolean): String {
        val ts = System.currentTimeMillis()
        val nonce = requestNonce.incrementAndGet()
        val flag = if (forceRefresh) "&fresh=1" else ""
        return "${BuildConfig.FEED_BASE_URL}$relativePath?t=$ts&r=$nonce$flag"
    }

    private fun writeTextAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        runCatching {
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure {
            runCatching { tmp.delete() }
            runCatching { target.writeText(content, Charsets.UTF_8) }
        }
    }

    private fun loadCachedRepoSchedule(context: Context): ScheduleFeed? {
        val file = scheduleFile(context)
        if (!file.exists()) return null
        return runCatching {
            NbaJsonParser.parseSchedule(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedSchedule(context: Context): ScheduleFeed? {
        val repoFeed = loadCachedRepoSchedule(context) ?: return null
        val overrideSnap = LiveOverrideStore.loadSnapshot(context, LiveOverrideStore.SCOPE_NBA)
        return LiveOverrideStore.mergeNbaSchedule(repoFeed, overrideSnap)
    }

    suspend fun loadCachedScheduleAsync(context: Context): ScheduleFeed? =
        withContext(Dispatchers.Default) {
            loadCachedSchedule(context)
        }

    suspend fun loadCachedSeasonResultsAsync(context: Context): SeasonResultsFeed? =
        withContext(Dispatchers.Default) {
            loadCachedSeasonResults(context)
        }

    /**
     * Widget-safe disk hydrate: repository cache first, then the last durable widget snapshot.
     * Never depends on an in-memory schedule that disappears when the widget process restarts.
     */
    fun loadScheduleForWidget(context: Context): ScheduleFeed? {
        val cached = runCatching { loadCachedSchedule(context) }.getOrNull()
        val snapshot = runCatching {
            com.pambayun.nbawidget.widget.WidgetDiskSnapshot.loadNbaSchedule(context)
        }.getOrNull()
        val picked = com.pambayun.nbawidget.widget.WidgetDiskSnapshot.pickNbaFeed(cached, snapshot)
        if (picked != null && (picked.games.isNotEmpty() || picked.playoffs.isNotEmpty())) {
            com.pambayun.nbawidget.widget.WidgetDiskSnapshot.saveNbaSchedule(context, picked)
        }
        return picked
    }

    fun persistScheduleForWidget(context: Context, feed: ScheduleFeed) {
        com.pambayun.nbawidget.widget.WidgetDiskSnapshot.saveNbaSchedule(context, feed)
    }

    fun loadCachedSeasonResults(context: Context): SeasonResultsFeed? {
        val file = seasonResultsFile(context)
        if (!file.exists()) return null
        return runCatching {
            NbaJsonParser.parseSeasonResults(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedStandings(context: Context): NbaStandingsFeed? {
        val file = standingsFile(context)
        if (!file.exists()) return null
        return runCatching {
            NbaJsonParser.parseStandings(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()?.takeIf { it.groups.any { group -> group.entries.isNotEmpty() } }
    }

    suspend fun loadCachedStandingsAsync(context: Context): NbaStandingsFeed? =
        withContext(Dispatchers.Default) {
            loadCachedStandings(context)
        }

    private fun loadCachedRepoGameDetail(context: Context, eventId: String): GameDetail? {
        val file = gameDetailFile(context, eventId)
        if (!file.exists()) return null
        return runCatching {
            NbaJsonParser.parseGameDetail(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedGameDetail(context: Context, eventId: String): GameDetail? {
        val stamp = nbaDetailStamp(context, eventId)
        detailMemory.get(eventId)?.let { cached ->
            if (cached.stamp == stamp) return cached.detail
        }
        val repoDetail = loadCachedRepoGameDetail(context, eventId) ?: return null
        val overrideSnap = LiveOverrideStore.loadSnapshot(context, LiveOverrideStore.SCOPE_NBA)
        val scored = LiveOverrideStore.mergeNbaGameDetail(repoDetail, overrideSnap)
        val merged = mergeCachedLiveBoxScore(context, scored)
        detailMemory.put(eventId, CachedNbaDetail(nbaDetailStamp(context, eventId), merged))
        return merged
    }

    suspend fun loadCachedGameDetailAsync(context: Context, eventId: String): GameDetail? =
        withContext(Dispatchers.Default) {
            loadCachedGameDetail(context, eventId)
        }

    private fun nbaDetailStamp(context: Context, eventId: String): String {
        val fileStamp = gameDetailFile(context, eventId).takeIf { it.exists() }?.lastModified() ?: 0L
        val boxStamp = liveBoxScoreFile(context, eventId).takeIf { it.exists() }?.lastModified() ?: 0L
        val overrideEpoch = LiveOverrideStore.loadSnapshot(context, LiveOverrideStore.SCOPE_NBA)
            ?.entries
            ?.firstOrNull { it.eventId == eventId }
            ?.fetchedAtEpoch
            ?: 0L
        return "$fileStamp:$boxStamp:$overrideEpoch"
    }

    suspend fun fetchSchedule(
        context: Context,
        forceRefresh: Boolean = false,
        applyLiveFallback: Boolean = true
    ): ScheduleFeed? = RefreshCoordinator.withLock("nba-schedule") {
        withContext(Dispatchers.IO) {
            if (forceRefresh) {
                clearHttpResponseCache()
            }
            val url = buildFreshUrl("schedule.json", forceRefresh)
            val body = httpGetText(url, forceNoCache = true)
            var repoFeed: ScheduleFeed? = null
            if (!body.isNullOrBlank()) {
                val parsed = withContext(Dispatchers.Default) {
                    runCatching { NbaJsonParser.parseSchedule(body, fromCache = false) }.getOrNull()
                }
                if (parsed != null) {
                    writeTextAtomic(scheduleFile(context), body)
                    repoFeed = parsed
                    prefetchScheduleLogos(context, parsed)
                }
            }
            val baseFeed = repoFeed ?: loadCachedRepoSchedule(context) ?: return@withContext null
            val existingOverride = LiveOverrideStore.loadSnapshot(context, LiveOverrideStore.SCOPE_NBA)
            val merged = LiveOverrideStore.mergeNbaSchedule(baseFeed, existingOverride)
            persistScheduleForWidget(context, merged)
            if (applyLiveFallback) {
                applyNbaLiveFallbackLocked(context, merged, forceRefresh)
            } else {
                merged
            }
        }
    }

    suspend fun applyNbaLiveFallback(
        context: Context,
        feed: ScheduleFeed,
        forceRefresh: Boolean = false
    ): ScheduleFeed = RefreshCoordinator.withLock("nba-live") {
        withContext(Dispatchers.IO) {
            applyNbaLiveFallbackLocked(context, feed, forceRefresh)
        }
    }

    private suspend fun applyNbaLiveFallbackLocked(
        context: Context,
        baseFeed: ScheduleFeed,
        forceRefresh: Boolean
    ): ScheduleFeed {
        val shouldFetchLive = EspnLiveFallbackClient.shouldFetchNbaLive(
            feed = baseFeed,
            forceRefresh = forceRefresh
        )
        if (shouldFetchLive) {
            coroutineContext.ensureActive()
            val liveResult = EspnLiveFallbackClient.fetchNbaScoreboardOverrides(baseFeed)
            if (liveResult.success && liveResult.entries.isNotEmpty()) {
                val savedSnap = LiveOverrideStore.saveSnapshot(
                    context = context,
                    scope = LiveOverrideStore.SCOPE_NBA,
                    newEntries = liveResult.entries,
                    fetchedAtEpoch = liveResult.fetchedAtEpoch
                )
                val mergedLive = LiveOverrideStore.mergeNbaSchedule(
                    repoFeed = baseFeed,
                    snapshot = savedSnap,
                    nowEpoch = liveResult.fetchedAtEpoch,
                    overrideFetchFailed = false
                )
                persistScheduleForWidget(context, mergedLive)
                return mergedLive
            } else if (!liveResult.success) {
                val failedSnap = LiveOverrideStore.markLastFetchFailed(context, LiveOverrideStore.SCOPE_NBA)
                val mergedFailed = LiveOverrideStore.mergeNbaSchedule(
                    repoFeed = baseFeed,
                    snapshot = failedSnap,
                    overrideFetchFailed = true
                )
                persistScheduleForWidget(context, mergedFailed)
                return mergedFailed
            }
        }

        val existingOverride = LiveOverrideStore.loadSnapshot(context, LiveOverrideStore.SCOPE_NBA)
        val merged = LiveOverrideStore.mergeNbaSchedule(baseFeed, existingOverride)
        persistScheduleForWidget(context, merged)
        return merged
    }

    private fun prefetchScheduleLogos(context: Context, feed: ScheduleFeed) {
        repoScope.launch {
            feed.games.take(15).forEach { game ->
                runCatching { downloadAndCacheLogo(context, game.away.code, game.away.logo) }
                runCatching { downloadAndCacheLogo(context, game.home.code, game.home.logo) }
            }
        }
    }

    suspend fun fetchSeasonResults(
        context: Context,
        forceRefresh: Boolean = false
    ): SeasonResultsFeed? = RefreshCoordinator.withLock("nba-season-results") {
        withContext(Dispatchers.IO) {
            if (forceRefresh) {
                clearHttpResponseCache()
            }
            val url = buildFreshUrl("season_results.json", forceRefresh)
            val body = httpGetText(url, forceNoCache = true)
            if (!body.isNullOrBlank()) {
                val parsed = withContext(Dispatchers.Default) {
                    runCatching { NbaJsonParser.parseSeasonResults(body, fromCache = false) }.getOrNull()
                }
                if (parsed != null) {
                    writeTextAtomic(seasonResultsFile(context), body)
                    return@withContext parsed
                }
            }
            loadCachedSeasonResults(context)
        }
    }

    suspend fun fetchStandings(
        context: Context,
        forceRefresh: Boolean = false,
        preferEspn: Boolean = false
    ): NbaStandingsFeed? = RefreshCoordinator.withLock("nba-standings") {
        withContext(Dispatchers.IO) {
        if (forceRefresh) {
            clearHttpResponseCache()
        }

        var feedResult: NbaStandingsFeed? = null
        if (!preferEspn) {
            val url = buildFreshUrl("nba_standings.json", forceRefresh)
            val body = httpGetText(url, forceNoCache = true)
            if (!body.isNullOrBlank()) {
                val parsed = withContext(Dispatchers.Default) {
                    runCatching { NbaJsonParser.parseStandings(body, fromCache = false) }.getOrNull()
                }
                if (parsed != null && parsed.groups.any { it.entries.isNotEmpty() }) {
                    writeTextAtomic(standingsFile(context), NbaStandingsParser.toNormalizedJson(parsed))
                    feedResult = parsed
                }
            }
        }

        val shouldFetchEspn = preferEspn || forceRefresh || feedResult == null
        if (shouldFetchEspn) {
            coroutineContext.ensureActive()
            val espnBody = httpGetText(ESPN_NBA_STANDINGS_URL, forceNoCache = true)
            if (!espnBody.isNullOrBlank()) {
                val parsedEspn = withContext(Dispatchers.Default) {
                    runCatching { NbaJsonParser.parseStandings(espnBody, fromCache = false) }.getOrNull()
                }
                if (parsedEspn != null && parsedEspn.groups.any { it.entries.isNotEmpty() }) {
                    writeTextAtomic(standingsFile(context), NbaStandingsParser.toNormalizedJson(parsedEspn))
                    parsedEspn.groups.forEach { group ->
                        group.entries.forEach { entry ->
                            repoScope.launch {
                                runCatching { downloadAndCacheLogo(context, entry.team.code, entry.team.logo) }
                            }
                        }
                    }
                    return@withContext parsedEspn
                }
            }
        }

        feedResult ?: loadCachedStandings(context)
        }
    }

    suspend fun fetchGameDetail(
        context: Context,
        eventId: String,
        forceRefresh: Boolean = false
    ): GameDetail? = RefreshCoordinator.withLock("nba-detail-$eventId") {
        withContext(Dispatchers.IO) {
        if (forceRefresh) {
            clearHttpResponseCache()
        }
        val url = buildFreshUrl("games/$eventId.json", forceRefresh)
        val body = httpGetText(url, forceNoCache = true)
        var repoDetail: GameDetail? = null
        if (!body.isNullOrBlank()) {
            val parsed = withContext(Dispatchers.Default) {
                runCatching { NbaJsonParser.parseGameDetail(body, fromCache = false) }.getOrNull()
            }
            if (parsed != null) {
                writeTextAtomic(gameDetailFile(context, eventId), body)
                repoDetail = parsed
                repoScope.launch {
                    runCatching { downloadAndCacheLogo(context, parsed.away.code, parsed.away.logo) }
                    runCatching { downloadAndCacheLogo(context, parsed.home.code, parsed.home.logo) }
                }
            }
        }
        val cachedPlayers = withContext(Dispatchers.Default) {
            loadLiveBoxScoreCache(context, eventId)
        }
        val cachedRepoDetail = if (repoDetail == null) {
            withContext(Dispatchers.Default) { loadCachedRepoGameDetail(context, eventId) }
        } else {
            null
        }
        val baseDetail = mergeBoxScorePreferFilled(
            primary = repoDetail ?: cachedRepoDetail ?: return@withContext null,
            cached = cachedPlayers
        )

        val nowEpoch = FeedStatusHelper.nowEpochSeconds()
        val normStatus = FeedStatusHelper.normalizeStatus(baseDetail.status)
        val inActiveWindow = baseDetail.tipoffEpoch > 0L &&
            nowEpoch >= baseDetail.tipoffEpoch - 5L * 60L &&
            nowEpoch <= baseDetail.tipoffEpoch + 18L * 3600L
        val emptyBox = !baseDetail.hasBoxScorePlayers()
        val missingExtendedBox = baseDetail.hasBoxScorePlayers() && !baseDetail.hasEspnExtendedBoxScore()
        val shouldTryEspn = forceRefresh ||
            baseDetail.fromCache ||
            baseDetail.stale ||
            emptyBox ||
            missingExtendedBox ||
            normStatus == FeedStatusHelper.STATUS_LIVE ||
            (normStatus != FeedStatusHelper.STATUS_FINAL && inActiveWindow)

        var working = baseDetail
        if (shouldTryEspn) {
            coroutineContext.ensureActive()
            val summaryJson = EspnLiveFallbackClient.fetchNbaSummaryJson(eventId)
            if (!summaryJson.isNullOrBlank()) {
                val summaryEntry = withContext(Dispatchers.Default) {
                    EspnLiveFallbackClient.parseSummaryJson(
                        jsonText = summaryJson,
                        fallbackEventId = eventId,
                        isBasketball = true,
                        fetchedAtEpoch = nowEpoch
                    )
                }
                if (summaryEntry != null) {
                    val savedSnap = LiveOverrideStore.saveSnapshot(
                        context = context,
                        scope = LiveOverrideStore.SCOPE_NBA,
                        newEntries = listOf(summaryEntry),
                        fetchedAtEpoch = nowEpoch
                    )
                    working = withContext(Dispatchers.Default) {
                        LiveOverrideStore.mergeNbaGameDetail(
                            detail = working,
                            snapshot = savedSnap,
                            nowEpoch = nowEpoch,
                            overrideFetchFailed = false
                        )
                    }
                }
                working = mergeEspnSummaryBoxScore(
                    context = context,
                    eventId = eventId,
                    detail = working,
                    summaryJson = summaryJson,
                    fetchedAtEpoch = nowEpoch,
                    previousCache = cachedPlayers
                )
                detailMemory.put(eventId, CachedNbaDetail(nbaDetailStamp(context, eventId), working))
                return@withContext working
            }
        }

        val existingOverride = LiveOverrideStore.loadSnapshot(context, LiveOverrideStore.SCOPE_NBA)
        val merged = withContext(Dispatchers.Default) {
            mergeCachedLiveBoxScore(
                context,
                LiveOverrideStore.mergeNbaGameDetail(working, existingOverride, nowEpoch = nowEpoch)
            )
        }
        detailMemory.put(eventId, CachedNbaDetail(nbaDetailStamp(context, eventId), merged))
        merged
        }
    }

    private suspend fun mergeEspnSummaryBoxScore(
        context: Context,
        eventId: String,
        detail: GameDetail,
        summaryJson: String,
        fetchedAtEpoch: Long,
        previousCache: CachedLiveBoxScore?
    ): GameDetail = withContext(Dispatchers.Default) {
        val root = runCatching { JSONObject(summaryJson) }.getOrNull()
            ?: return@withContext detail.copy(boxScoreParseFailed = !detail.hasBoxScorePlayers())
        val parsedBox = NbaEspnBoxScoreParser.parseBoxScore(
            root = root,
            awayCode = detail.away.code,
            homeCode = detail.home.code
        )
        val parsedStats = NbaEspnBoxScoreParser.parseTeamStats(
            root = root,
            awayCode = detail.away.code,
            homeCode = detail.home.code
        )
        val parsedPlays = NbaEspnBoxScoreParser.parsePlayByPlay(root)

        val nextAway = when {
            parsedBox.away.isNotEmpty() -> parsedBox.away
            detail.awayBoxScore.isNotEmpty() -> detail.awayBoxScore
            previousCache?.away?.isNotEmpty() == true -> previousCache.away
            else -> emptyList()
        }
        val nextHome = when {
            parsedBox.home.isNotEmpty() -> parsedBox.home
            detail.homeBoxScore.isNotEmpty() -> detail.homeBoxScore
            previousCache?.home?.isNotEmpty() == true -> previousCache.home
            else -> emptyList()
        }
        val nextAwayStats = if (parsedStats.away.hasAnyData()) parsedStats.away else {
            if (detail.awayStats.hasAnyData()) detail.awayStats else previousCache?.awayStats ?: detail.awayStats
        }
        val nextHomeStats = if (parsedStats.home.hasAnyData()) parsedStats.home else {
            if (detail.homeStats.hasAnyData()) detail.homeStats else previousCache?.homeStats ?: detail.homeStats
        }
        val nextPlays = when {
            parsedPlays.size >= detail.playByPlay.size && parsedPlays.isNotEmpty() -> parsedPlays
            detail.playByPlay.isNotEmpty() -> detail.playByPlay
            previousCache?.playByPlay?.isNotEmpty() == true -> previousCache.playByPlay
            else -> parsedPlays
        }
        val parseFailed = parsedBox.parseFailed && nextAway.isEmpty() && nextHome.isEmpty()
        val merged = detail.copy(
            awayBoxScore = nextAway,
            homeBoxScore = nextHome,
            awayStats = nextAwayStats,
            homeStats = nextHomeStats,
            playByPlay = nextPlays,
            boxScoreParseFailed = parseFailed
        )
        if (nextAway.isNotEmpty() || nextHome.isNotEmpty() || parsedPlays.isNotEmpty()) {
            saveLiveBoxScoreCache(
                context = context,
                cache = CachedLiveBoxScore(
                    eventId = eventId,
                    fetchedAtEpoch = fetchedAtEpoch,
                    away = nextAway,
                    home = nextHome,
                    awayStats = nextAwayStats,
                    homeStats = nextHomeStats,
                    playByPlay = nextPlays,
                    parseFailed = parseFailed
                )
            )
        }
        merged
    }

    private fun mergeCachedLiveBoxScore(context: Context, detail: GameDetail): GameDetail {
        return mergeBoxScorePreferFilled(detail, loadLiveBoxScoreCache(context, detail.eventId))
    }

    private fun mergeBoxScorePreferFilled(
        primary: GameDetail,
        cached: CachedLiveBoxScore?
    ): GameDetail {
        if (cached == null) return primary
        val useCachedPlayers = !primary.hasBoxScorePlayers() && cached.hasPlayers()
        val newerLivePlayers = cached.hasPlayers() &&
            cached.fetchedAtEpoch >= primary.updatedAtEpoch &&
            FeedStatusHelper.normalizeStatus(primary.status) != FeedStatusHelper.STATUS_FINAL
        val cachedHasExtended = cached.hasPlayers() &&
            (cached.away + cached.home).any { it.hasEspnExtendedStats() }
        val fillExtendedFromCache = cachedHasExtended &&
            primary.hasBoxScorePlayers() &&
            !primary.hasEspnExtendedBoxScore()
        if (!useCachedPlayers && !newerLivePlayers && !fillExtendedFromCache) {
            if (primary.hasBoxScorePlayers()) return primary
            return primary.copy(boxScoreParseFailed = cached.parseFailed)
        }
        return primary.copy(
            awayBoxScore = if (cached.away.isNotEmpty()) cached.away else primary.awayBoxScore,
            homeBoxScore = if (cached.home.isNotEmpty()) cached.home else primary.homeBoxScore,
            awayStats = if (cached.awayStats.hasAnyData()) cached.awayStats else primary.awayStats,
            homeStats = if (cached.homeStats.hasAnyData()) cached.homeStats else primary.homeStats,
            playByPlay = if (cached.playByPlay.size >= primary.playByPlay.size) cached.playByPlay else primary.playByPlay,
            boxScoreParseFailed = false
        )
    }

    private val liveBoxMemory = LruCache<String, CachedLiveBoxScore>(32)

    private fun loadLiveBoxScoreCache(context: Context, eventId: String): CachedLiveBoxScore? {
        liveBoxMemory.get(eventId)?.let { return it }
        val file = liveBoxScoreFile(context, eventId)
        if (!file.exists()) return null
        val parsed = runCatching {
            deserializeLiveBoxScore(eventId, file.readText(Charsets.UTF_8))
        }.getOrNull()
        if (parsed != null) liveBoxMemory.put(eventId, parsed)
        return parsed
    }

    private fun saveLiveBoxScoreCache(context: Context, cache: CachedLiveBoxScore) {
        liveBoxMemory.put(cache.eventId, cache)
        writeTextAtomic(liveBoxScoreFile(context, cache.eventId), serializeLiveBoxScore(cache))
    }

    private fun serializeLiveBoxScore(cache: CachedLiveBoxScore): String {
        fun players(list: List<PlayerBoxScore>): JSONArray {
            val arr = JSONArray()
            list.forEach { p ->
                arr.put(
                    JSONObject().apply {
                        put("athleteId", p.athleteId)
                        put("headshotUrl", p.headshotUrl)
                        put("jersey", p.jersey)
                        put("name", p.name)
                        put("position", p.position)
                        put("starter", p.starter)
                        put("dnp", p.dnp)
                        put("min", p.min)
                        put("pts", p.pts)
                        put("reb", p.reb)
                        put("ast", p.ast)
                        put("stl", p.stl)
                        put("blk", p.blk)
                        put("fg", p.fg)
                        put("threePt", p.threePt)
                        put("ft", p.ft)
                        put("pf", p.pf)
                        put("tov", p.tov)
                        put("oreb", p.oreb)
                        put("dreb", p.dreb)
                        put("plusMinus", p.plusMinus)
                    }
                )
            }
            return arr
        }
        fun stats(s: TeamStats) = JSONObject().apply {
            put("rebounds", s.rebounds)
            put("assists", s.assists)
            put("steals", s.steals)
            put("blocks", s.blocks)
            put("turnovers", s.turnovers)
            put("fgPct", s.fgPct)
            put("threePct", s.threePct)
            put("ftPct", s.ftPct)
            put("fgMadeAtt", s.fgMadeAtt)
            put("threeMadeAtt", s.threeMadeAtt)
            put("ftMadeAtt", s.ftMadeAtt)
        }
        fun plays(list: List<PlayEvent>): JSONArray {
            val arr = JSONArray()
            list.forEach { p ->
                arr.put(
                    JSONObject().apply {
                        put("sequence", p.sequence)
                        put("period", p.period)
                        put("periodLabel", p.periodLabel)
                        put("clock", p.clock)
                        put("text", p.text)
                        put("awayScore", p.awayScore)
                        put("homeScore", p.homeScore)
                        put("scoringPlay", p.scoringPlay)
                        put("team", p.team)
                    }
                )
            }
            return arr
        }
        return JSONObject().apply {
            put("eventId", cache.eventId)
            put("fetchedAtEpoch", cache.fetchedAtEpoch)
            put("parseFailed", cache.parseFailed)
            put("away", players(cache.away))
            put("home", players(cache.home))
            put("awayStats", stats(cache.awayStats))
            put("homeStats", stats(cache.homeStats))
            put("playByPlay", plays(cache.playByPlay))
        }.toString()
    }

    private fun deserializeLiveBoxScore(eventId: String, jsonText: String): CachedLiveBoxScore {
        val root = JSONObject(jsonText)
        return CachedLiveBoxScore(
            eventId = root.optString("eventId", eventId),
            fetchedAtEpoch = root.optLong("fetchedAtEpoch", 0L),
            away = NbaJsonParser.parseGameDetail(
                JSONObject().put("boxScore", JSONObject().put("away", root.optJSONArray("away") ?: JSONArray())).toString(),
                fromCache = true
            ).awayBoxScore,
            home = NbaJsonParser.parseGameDetail(
                JSONObject().put("boxScore", JSONObject().put("home", root.optJSONArray("home") ?: JSONArray())).toString(),
                fromCache = true
            ).homeBoxScore,
            awayStats = parseCachedTeamStats(root.optJSONObject("awayStats")),
            homeStats = parseCachedTeamStats(root.optJSONObject("homeStats")),
            playByPlay = parseCachedPlays(root.optJSONArray("playByPlay")),
            parseFailed = root.optBoolean("parseFailed", false)
        )
    }

    private fun parseCachedTeamStats(obj: JSONObject?): TeamStats {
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

    private fun parseCachedPlays(arr: JSONArray?): List<PlayEvent> {
        if (arr == null) return emptyList()
        val out = mutableListOf<PlayEvent>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            out.add(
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
        return out
    }

    fun peekCachedLogoBitmap(teamCode: String): Bitmap? {
        if (teamCode.isBlank()) return null
        val key = teamCode.uppercase()
        return logoMemoryCache.get(key)?.takeIf { !it.isRecycled }
    }

    fun getCachedLogoBitmap(context: Context, teamCode: String): Bitmap? {
        peekCachedLogoBitmap(teamCode)?.let { return it }
        if (teamCode.isBlank()) return null
        val key = teamCode.uppercase()
        val file = File(logosCacheDir(context), "$key.png")
        if (!file.exists()) return null
        return runCatching {
            decodeSampledFile(file, LOGO_TARGET_PX)?.also { logoMemoryCache.put(key, it) }
        }.getOrNull()
    }

    suspend fun loadOrFetchLogoBitmap(
        context: Context,
        teamCode: String,
        logoUrl: String
    ): Bitmap? = withContext(Dispatchers.IO) {
        getCachedLogoBitmap(context, teamCode)?.let { return@withContext it }
        downloadAndCacheLogo(context, teamCode, logoUrl)
    }

    private suspend fun downloadAndCacheLogo(context: Context, teamCode: String, logoUrl: String): Bitmap? {
        if (teamCode.isBlank() || logoUrl.isBlank()) return null
        val key = teamCode.uppercase()
        logoMemoryCache.get(key)?.let { if (!it.isRecycled) return it }
        val target = File(logosCacheDir(context), "$key.png")
        if (target.exists() && target.length() > 0L) {
            return runCatching {
                decodeSampledFile(target, LOGO_TARGET_PX)?.also { logoMemoryCache.put(key, it) }
            }.getOrNull()
        }
        val bytes = httpGetBytes(logoUrl) ?: return null
        return runCatching {
            val decoded = decodeSampledBytes(bytes, LOGO_TARGET_PX) ?: return@runCatching null
            val scaled = if (decoded.width > LOGO_TARGET_PX || decoded.height > LOGO_TARGET_PX) {
                Bitmap.createScaledBitmap(decoded, LOGO_TARGET_PX, LOGO_TARGET_PX, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
            FileOutputStream(target).use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            logoMemoryCache.put(key, scaled)
            scaled
        }.getOrNull()
    }

    fun peekCachedHeadshotBitmap(cacheKey: String): Bitmap? {
        if (cacheKey.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        return headshotMemoryCache.get(safeKey)?.takeIf { !it.isRecycled }
    }

    fun getCachedHeadshotBitmap(context: Context, cacheKey: String): Bitmap? {
        peekCachedHeadshotBitmap(cacheKey)?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        if (cacheKey.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        val file = File(headshotsCacheDir(context), "$safeKey.png")
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            decodeSampledFile(file, HEADSHOT_TARGET_PX)?.also { headshotMemoryCache.put(safeKey, it) }
        }.getOrNull()
    }

    suspend fun loadOrFetchHeadshotBitmap(
        context: Context,
        cacheKey: String,
        headshotUrl: String
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (cacheKey.isBlank() || headshotUrl.isBlank()) return@withContext null
        getCachedHeadshotBitmap(context, cacheKey)?.let { return@withContext it }
        val safeKey = sanitizeCacheKey(cacheKey)
        val target = File(headshotsCacheDir(context), "$safeKey.png")
        val bytes = httpGetBytes(headshotUrl) ?: return@withContext null
        runCatching {
            val decoded = decodeSampledBytes(bytes, HEADSHOT_DECODE_PX) ?: return@runCatching null
            val circular = cropHeadshotCircle(decoded, HEADSHOT_TARGET_PX)
            if (circular !== decoded) decoded.recycle()
            FileOutputStream(target).use { out ->
                circular.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            headshotMemoryCache.put(safeKey, circular)
            circular
        }.getOrNull()
    }

    private fun cropHeadshotCircle(src: Bitmap, targetSize: Int): Bitmap {
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat())
        canvas.drawOval(rect, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)

        // ESPN NBA headshots are landscape transparent PNGs centered on shoulders+head.
        // Bias slightly upward so the face fills the circle cleanly.
        val side = minOf(src.width, src.height)
        val left = ((src.width - side) / 2).coerceAtLeast(0)
        val top = 0
        val srcRect = Rect(left, top, left + side, (top + side).coerceAtMost(src.height))
        canvas.drawBitmap(src, srcRect, rect, paint)
        return output
    }

    private fun sanitizeCacheKey(raw: String): String {
        return raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48)
    }

    private fun decodeSampledBytes(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, targetPx, targetPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun decodeSampledFile(file: File, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, targetPx, targetPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun calculateInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            var halfHeight = height / 2
            var halfWidth = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private suspend fun httpGetText(urlString: String, forceNoCache: Boolean = false): String? {
        val bytes = httpGetBytes(urlString, forceNoCache = forceNoCache) ?: return null
        return String(bytes, Charsets.UTF_8)
    }

    private suspend fun httpGetBytes(urlString: String, forceNoCache: Boolean = false): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            coroutineContext.ensureActive()
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                defaultUseCaches = false
                setRequestProperty("User-Agent", "NBA-Widget-Android/1.2")
                if (forceNoCache) {
                    setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                    setRequestProperty("Pragma", "no-cache")
                    setRequestProperty("Expires", "0")
                }
            }
            coroutineContext.ensureActive()
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { it.readBytes() }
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
