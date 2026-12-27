package com.pambayun.nbawidget.data

import android.content.Context
import android.graphics.Bitmap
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
import kotlin.coroutines.coroutineContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

object FootballRepository {
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 12000
    private const val LOGO_TARGET_PX = 72
    private const val MINIFACE_TARGET_PX = 96

    private val requestNonce = AtomicInteger(0)
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Byte-sized memory caches (team/league logos + player minifaces) to prevent flicker
    // without letting full-resolution downloads accumulate in the heap.
    private val logoMemoryCache = object : LruCache<String, Bitmap>(3 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = BitmapSampler.cacheSizeKb(value)
    }
    private val minifaceMemoryCache = object : LruCache<String, Bitmap>(4 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = BitmapSampler.cacheSizeKb(value)
    }

    private fun cacheDir(context: Context): File =
        File(context.filesDir, "football_cache").apply { mkdirs() }

    private fun gamesCacheDir(context: Context): File =
        File(cacheDir(context), "football_games").apply { mkdirs() }

    private fun logosCacheDir(context: Context): File =
        File(cacheDir(context), "logos").apply { mkdirs() }

    private fun minifacesCacheDir(context: Context): File =
        File(cacheDir(context), "minifaces").apply { mkdirs() }

    private fun scheduleFile(context: Context, league: FootballLeague): File =
        File(cacheDir(context), league.scheduleFileName)

    private fun standingsFile(context: Context, league: FootballLeague): File =
        File(cacheDir(context), league.standingsFileName)

    private fun gameDetailFile(context: Context, eventId: String): File =
        File(gamesCacheDir(context), "$eventId.json")

    private fun espnLineupsCacheDir(context: Context): File =
        File(cacheDir(context), "espn_lineups").apply { mkdirs() }

    private fun espnLineupFile(context: Context, eventId: String): File =
        File(espnLineupsCacheDir(context), "$eventId.json")

    private fun applyCachedEspnLineups(context: Context, detail: FootballGameDetail): FootballGameDetail {
        val file = espnLineupFile(context, detail.eventId)
        if (!file.exists() || file.length() == 0L) return FootballLineupSync.alignToMatch(detail)
        val cacheEpoch = file.lastModified() / 1000L
        if (detail.updatedAtEpoch > 0L && cacheEpoch > 0L && detail.updatedAtEpoch > cacheEpoch && !detail.stale && !detail.fromCache) {
            return FootballLineupSync.alignToMatch(detail)
        }
        val json = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        if (json.isNullOrBlank()) return FootballLineupSync.alignToMatch(detail)
        return applyEspnMatchRefresh(detail, json)
    }

    private fun applyEspnMatchRefresh(detail: FootballGameDetail, summaryJson: String): FootballGameDetail {
        val synced = FootballLineupSync.applyEspnSummary(detail, summaryJson)
        val enriched = runCatching {
            FootballEspnSummaryParser.merge(synced, summaryJson)
        }.getOrDefault(synced)
        return FootballLineupSync.alignToMatch(enriched)
    }

    private data class CachedPrepared(
        val stamp: String,
        val prepared: PreparedFootballMatch
    )

    private val preparedMemory = LruCache<String, CachedPrepared>(32)

    private fun uclKnockoutFile(context: Context): File =
        File(cacheDir(context), "ucl_knockout.json")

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
        AtomicFiles.writeText(target, content)
    }

    private fun loadCachedRepoSchedule(context: Context, league: FootballLeague): FootballScheduleFeed? {
        val text = AtomicFiles.readText(scheduleFile(context, league)) ?: return null
        return runCatching {
            FootballJsonParser.parseSchedule(text, fromCache = true)
        }.getOrNull()
    }

    fun loadCachedSchedule(context: Context, league: FootballLeague): FootballScheduleFeed? {
        val repoFeed = loadCachedRepoSchedule(context, league) ?: return null
        val overrideSnap = LiveOverrideStore.loadSnapshot(context, league.key)
        return LiveOverrideStore.mergeFootballSchedule(repoFeed, overrideSnap)
    }

    suspend fun loadCachedScheduleAsync(context: Context, league: FootballLeague): FootballScheduleFeed? =
        withContext(Dispatchers.Default) {
            loadScheduleForWidget(context, league) ?: loadCachedSchedule(context, league)
        }

    suspend fun loadScheduleForWidgetAsync(
        context: Context,
        league: FootballLeague
    ): FootballScheduleFeed? = withContext(Dispatchers.Default) {
        loadScheduleForWidget(context, league)
    }

    suspend fun loadCachedStandingsAsync(context: Context, league: FootballLeague): FootballStandingsFeed? =
        withContext(Dispatchers.Default) {
            loadCachedStandings(context, league)
        }

    suspend fun loadCachedUclKnockoutAsync(context: Context): UclKnockoutFeed? =
        withContext(Dispatchers.Default) {
            loadCachedUclKnockout(context)
        }

    /**
     * Widget-safe disk hydrate: repository cache first, then the last durable widget snapshot.
     * Never depends on an in-memory schedule that disappears when the widget process restarts.
     */
    fun loadScheduleForWidget(context: Context, league: FootballLeague): FootballScheduleFeed? {
        val peeked = runCatching {
            com.pambayun.nbawidget.widget.WidgetDiskSnapshot.peekFootballSchedule(context, league)
        }.getOrNull()
        val cached = runCatching { loadCachedSchedule(context, league) }.getOrNull()
        val snapshot = peeked ?: runCatching {
            com.pambayun.nbawidget.widget.WidgetDiskSnapshot.loadFootballSchedule(context, league)
        }.getOrNull()
        return com.pambayun.nbawidget.widget.WidgetDiskSnapshot.pickFootballFeed(cached, snapshot)
            ?: peeked
    }

    fun persistScheduleForWidget(context: Context, league: FootballLeague, feed: FootballScheduleFeed) {
        com.pambayun.nbawidget.widget.WidgetDiskSnapshot.saveFootballSchedule(context, league, feed)
    }

    fun loadCachedStandings(context: Context, league: FootballLeague): FootballStandingsFeed? {
        val file = standingsFile(context, league)
        if (!file.exists()) return null
        return runCatching {
            FootballJsonParser.parseStandings(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    private fun loadCachedRepoGameDetail(context: Context, eventId: String): FootballGameDetail? {
        val file = gameDetailFile(context, eventId)
        if (!file.exists()) return null
        return runCatching {
            FootballJsonParser.parseGameDetail(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedGameDetail(
        context: Context,
        eventId: String,
        leagueKeyHint: String? = null
    ): FootballGameDetail? {
        return loadPreparedCachedGameDetailBlocking(context, eventId, leagueKeyHint)?.detail
    }

    suspend fun loadPreparedCachedGameDetail(
        context: Context,
        eventId: String,
        leagueKeyHint: String? = null
    ): PreparedFootballMatch? = withContext(Dispatchers.Default) {
        loadPreparedCachedGameDetailBlocking(context, eventId, leagueKeyHint)
    }

    private fun loadPreparedCachedGameDetailBlocking(
        context: Context,
        eventId: String,
        leagueKeyHint: String?
    ): PreparedFootballMatch? {
        val stamp = detailCacheStamp(context, eventId, leagueKeyHint)
        preparedMemory.get(eventId)?.let { cached ->
            if (cached.stamp == stamp) return cached.prepared
        }
        val repoDetail = loadCachedRepoGameDetail(context, eventId) ?: return null
        val scope = repoDetail.leagueKey.ifBlank { leagueKeyHint.orEmpty().ifBlank { FootballLeague.EPL.key } }
        val overrideSnap = LiveOverrideStore.loadSnapshot(context, scope)
        val merged = LiveOverrideStore.mergeFootballGameDetail(repoDetail, overrideSnap)
        val aligned = applyCachedEspnLineups(context, merged)
        return rememberPrepared(context, aligned, leagueKeyHint)
    }

    private fun rememberPrepared(
        context: Context,
        detail: FootballGameDetail,
        leagueKeyHint: String?
    ): PreparedFootballMatch {
        val prepared = PreparedFootballMatch.from(detail)
        val stamp = detailCacheStamp(context, detail.eventId, leagueKeyHint ?: detail.leagueKey)
        preparedMemory.put(detail.eventId, CachedPrepared(stamp, prepared))
        return prepared
    }

    private fun detailCacheStamp(context: Context, eventId: String, leagueKeyHint: String?): String {
        val gameStamp = gameDetailFile(context, eventId).takeIf { it.exists() }?.lastModified() ?: 0L
        val espnStamp = espnLineupFile(context, eventId).takeIf { it.exists() }?.lastModified() ?: 0L
        val scope = leagueKeyHint.orEmpty().ifBlank { FootballLeague.EPL.key }
        val overrideEpoch = LiveOverrideStore.loadSnapshot(context, scope)
            ?.entries
            ?.firstOrNull { it.eventId == eventId }
            ?.fetchedAtEpoch
            ?: 0L
        return "$gameStamp:$espnStamp:$overrideEpoch"
    }

    fun loadCachedUclKnockout(context: Context): UclKnockoutFeed? {
        val file = uclKnockoutFile(context)
        if (!file.exists()) return null
        return runCatching {
            FootballJsonParser.parseUclKnockout(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    suspend fun fetchSchedule(
        context: Context,
        league: FootballLeague,
        forceRefresh: Boolean = false,
        applyLiveFallback: Boolean = true
    ): FootballScheduleFeed? = RefreshCoordinator.withLockOrFallback(
        key = "fb-schedule-${league.key}",
        fallback = { loadScheduleForWidget(context, league) }
    ) {
        withContext(Dispatchers.IO) {
            if (forceRefresh) {
                clearHttpResponseCache()
            }
            val url = buildFreshUrl(league.scheduleFileName, forceRefresh)
            val body = httpGetText(url, forceNoCache = true)
            var repoFeed: FootballScheduleFeed? = null
            if (!body.isNullOrBlank()) {
                val parsed = withContext(Dispatchers.Default) {
                    runCatching { FootballJsonParser.parseSchedule(body, fromCache = false) }.getOrNull()
                }
                if (parsed != null) {
                    writeTextAtomic(scheduleFile(context, league), body)
                    repoFeed = parsed
                    prefetchScheduleLogos(context, league, parsed)
                }
            }
            val baseFeed = repoFeed ?: loadCachedRepoSchedule(context, league)
                ?: return@withContext loadScheduleForWidget(context, league)
            val existingOverride = LiveOverrideStore.loadSnapshot(context, league.key)
            val merged = LiveOverrideStore.mergeFootballSchedule(baseFeed, existingOverride)
            persistScheduleForWidget(context, league, merged)
            if (applyLiveFallback) {
                applyFootballLiveFallbackLocked(context, league, merged, forceRefresh)
            } else {
                merged
            }
        }
    }

    suspend fun applyFootballLiveFallback(
        context: Context,
        league: FootballLeague,
        feed: FootballScheduleFeed,
        forceRefresh: Boolean = false
    ): FootballScheduleFeed = RefreshCoordinator.withLockOrFallback(
        key = "fb-live-${league.key}",
        fallback = { feed }
    ) {
        withContext(Dispatchers.IO) {
            applyFootballLiveFallbackLocked(context, league, feed, forceRefresh)
        }
    }

    private suspend fun applyFootballLiveFallbackLocked(
        context: Context,
        league: FootballLeague,
        baseFeed: FootballScheduleFeed,
        forceRefresh: Boolean
    ): FootballScheduleFeed {
        val shouldFetchLive = EspnLiveFallbackClient.shouldFetchFootballLive(
            feed = baseFeed,
            forceRefresh = forceRefresh
        )
        if (shouldFetchLive) {
            coroutineContext.ensureActive()
            val liveResult = EspnLiveFallbackClient.fetchFootballScoreboardOverrides(league, baseFeed)
            if (liveResult.success && liveResult.entries.isNotEmpty()) {
                val savedSnap = LiveOverrideStore.saveSnapshot(
                    context = context,
                    scope = league.key,
                    newEntries = liveResult.entries,
                    fetchedAtEpoch = liveResult.fetchedAtEpoch
                )
                val mergedLive = LiveOverrideStore.mergeFootballSchedule(
                    repoFeed = baseFeed,
                    snapshot = savedSnap,
                    nowEpoch = liveResult.fetchedAtEpoch,
                    overrideFetchFailed = false
                )
                persistScheduleForWidget(context, league, mergedLive)
                return mergedLive
            } else if (!liveResult.success) {
                val failedSnap = LiveOverrideStore.markLastFetchFailed(context, league.key)
                val mergedFailed = LiveOverrideStore.mergeFootballSchedule(
                    repoFeed = baseFeed,
                    snapshot = failedSnap,
                    overrideFetchFailed = true
                )
                persistScheduleForWidget(context, league, mergedFailed)
                return mergedFailed
            }
        }

        val existingOverride = LiveOverrideStore.loadSnapshot(context, league.key)
        val merged = LiveOverrideStore.mergeFootballSchedule(baseFeed, existingOverride)
        persistScheduleForWidget(context, league, merged)
        return merged
    }

    private fun prefetchScheduleLogos(
        context: Context,
        league: FootballLeague,
        feed: FootballScheduleFeed
    ) {
        repoScope.launch {
            warmScheduleLogos(context, league, feed)
        }
    }

    suspend fun warmScheduleLogos(
        context: Context,
        league: FootballLeague,
        feed: FootballScheduleFeed
    ) = withContext(Dispatchers.IO) {
        runCatching { downloadAndCacheLogo(context, "league_${league.key}", feed.leagueLogoUrl) }
        val seen = HashSet<String>()
        (feed.games + feed.recentResults).forEach { game ->
            listOf(game.home, game.away).forEach { team ->
                val code = team.code.trim()
                val key = "${league.key}_$code"
                if (code.isNotBlank() && seen.add(key)) {
                    runCatching { loadOrFetchLogoBitmap(context, key, team.logo) }
                }
            }
        }
    }

    suspend fun fetchStandings(
        context: Context,
        league: FootballLeague,
        forceRefresh: Boolean = false
    ): FootballStandingsFeed? = RefreshCoordinator.withLockOrFallback(
        key = "fb-standings-${league.key}",
        fallback = { loadCachedStandings(context, league) }
    ) {
        withContext(Dispatchers.IO) {
            if (forceRefresh) {
                clearHttpResponseCache()
            }
            val url = buildFreshUrl(league.standingsFileName, forceRefresh)
            val body = httpGetText(url, forceNoCache = true)
            if (!body.isNullOrBlank()) {
                val parsed = withContext(Dispatchers.Default) {
                    runCatching { FootballJsonParser.parseStandings(body, fromCache = false) }.getOrNull()
                }
                if (parsed != null) {
                    writeTextAtomic(standingsFile(context, league), body)
                    repoScope.launch {
                        runCatching { downloadAndCacheLogo(context, "league_${league.key}", parsed.leagueLogoUrl) }
                    }
                    return@withContext parsed
                }
            }
            loadCachedStandings(context, league)
        }
    }

    suspend fun fetchUclKnockout(
        context: Context,
        forceRefresh: Boolean = false
    ): UclKnockoutFeed? = RefreshCoordinator.withLockOrFallback(
        key = "fb-ucl-knockout",
        fallback = { loadCachedUclKnockout(context) }
    ) {
        withContext(Dispatchers.IO) {
            if (forceRefresh) {
                clearHttpResponseCache()
            }
            val url = buildFreshUrl("ucl_knockout.json", forceRefresh)
            val body = httpGetText(url, forceNoCache = true)
            if (!body.isNullOrBlank()) {
                val parsed = withContext(Dispatchers.Default) {
                    runCatching { FootballJsonParser.parseUclKnockout(body, fromCache = false) }.getOrNull()
                }
                if (parsed != null) {
                    writeTextAtomic(uclKnockoutFile(context), body)
                    repoScope.launch {
                        val allTies = parsed.rounds.playoffs + parsed.rounds.roundOf16 +
                            parsed.rounds.quarterFinals + parsed.rounds.semiFinals + parsed.rounds.finalTie
                        allTies.forEach { tie ->
                            runCatching { downloadAndCacheLogo(context, "ucl_${tie.home.code}", tie.home.logo) }
                            runCatching { downloadAndCacheLogo(context, "ucl_${tie.away.code}", tie.away.logo) }
                        }
                    }
                    return@withContext parsed
                }
            }
            loadCachedUclKnockout(context)
        }
    }

    suspend fun fetchGameDetail(
        context: Context,
        eventId: String,
        forceRefresh: Boolean = false,
        leagueKeyHint: String? = null
    ): FootballGameDetail? = fetchPreparedGameDetail(context, eventId, forceRefresh, leagueKeyHint)?.detail

    suspend fun fetchPreparedGameDetail(
        context: Context,
        eventId: String,
        forceRefresh: Boolean = false,
        leagueKeyHint: String? = null
    ): PreparedFootballMatch? = RefreshCoordinator.withLockOrFallback(
        key = "fb-detail-$eventId",
        fallback = { loadPreparedCachedGameDetailBlocking(context, eventId, leagueKeyHint) }
    ) {
        withContext(Dispatchers.IO) {
        if (forceRefresh) {
            clearHttpResponseCache()
        }
        val url = buildFreshUrl("football_games/$eventId.json", forceRefresh)
        val body = httpGetText(url, forceNoCache = true)
        var repoDetail: FootballGameDetail? = null
        if (!body.isNullOrBlank()) {
            val parsed = withContext(Dispatchers.Default) {
                runCatching { FootballJsonParser.parseGameDetail(body, fromCache = false) }.getOrNull()
            }
            if (parsed != null) {
                writeTextAtomic(gameDetailFile(context, eventId), body)
                repoDetail = parsed
                repoScope.launch {
                    runCatching { downloadAndCacheLogo(context, "league_${parsed.leagueKey}", parsed.leagueLogoUrl) }
                    runCatching { downloadAndCacheLogo(context, "${parsed.leagueKey}_${parsed.home.code}", parsed.home.logo) }
                    runCatching { downloadAndCacheLogo(context, "${parsed.leagueKey}_${parsed.away.code}", parsed.away.logo) }
                }
            }
        }
        val baseDetail = repoDetail ?: loadCachedRepoGameDetail(context, eventId) ?: return@withContext null
        val league = FootballLeague.fromKey(baseDetail.leagueKey.ifBlank { leagueKeyHint.orEmpty() })

        val nowEpoch = FeedStatusHelper.nowEpochSeconds()
        val normStatus = FeedStatusHelper.normalizeStatus(baseDetail.status)
        val inActiveWindow = baseDetail.kickoffEpoch > 0L &&
            nowEpoch >= baseDetail.kickoffEpoch - 5L * 60L &&
            nowEpoch <= baseDetail.kickoffEpoch + 18L * 3600L
        val shouldTryEspn = baseDetail.fromCache ||
            baseDetail.stale ||
            normStatus == FeedStatusHelper.STATUS_LIVE ||
            (normStatus != FeedStatusHelper.STATUS_FINAL && inActiveWindow)

        val shouldFetchSummary = shouldTryEspn &&
            (forceRefresh || baseDetail.stale || baseDetail.fromCache || normStatus == FeedStatusHelper.STATUS_LIVE)

        var summaryJson: String? = null
        val mergedDetail = if (shouldFetchSummary) {
            summaryJson = EspnLiveFallbackClient.fetchFootballSummaryJson(league, eventId)
            val summaryEntry = summaryJson?.let {
                EspnLiveFallbackClient.parseSummaryJson(it, eventId, isBasketball = false, fetchedAtEpoch = nowEpoch)
            }
            if (summaryEntry != null) {
                val savedSnap = LiveOverrideStore.saveSnapshot(
                    context = context,
                    scope = league.key,
                    newEntries = listOf(summaryEntry),
                    fetchedAtEpoch = nowEpoch
                )
                LiveOverrideStore.mergeFootballGameDetail(
                    detail = baseDetail,
                    snapshot = savedSnap,
                    nowEpoch = nowEpoch,
                    overrideFetchFailed = false
                )
            } else {
                val existingOverride = LiveOverrideStore.loadSnapshot(context, league.key)
                LiveOverrideStore.mergeFootballGameDetail(baseDetail, existingOverride, nowEpoch = nowEpoch)
            }
        } else {
            val existingOverride = LiveOverrideStore.loadSnapshot(context, league.key)
            LiveOverrideStore.mergeFootballGameDetail(baseDetail, existingOverride, nowEpoch = nowEpoch)
        }

        val mergedStatus = FeedStatusHelper.normalizeStatus(mergedDetail.status)
        val shouldEnrichEvents = forceRefresh || mergedStatus == FeedStatusHelper.STATUS_LIVE
        if (summaryJson.isNullOrBlank() && shouldEnrichEvents) {
            summaryJson = EspnLiveFallbackClient.fetchFootballSummaryJson(league, eventId)
        }
        val refreshed = if (!summaryJson.isNullOrBlank()) {
            writeTextAtomic(espnLineupFile(context, eventId), summaryJson)
            applyEspnMatchRefresh(mergedDetail, summaryJson)
        } else {
            applyCachedEspnLineups(context, mergedDetail)
        }
        rememberPrepared(context, refreshed, leagueKeyHint)
        }
    }

    fun peekCachedLogoBitmap(cacheKey: String): Bitmap? {
        if (cacheKey.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        return logoMemoryCache.get(safeKey)?.takeIf { !it.isRecycled }
    }

    fun getCachedLogoBitmap(context: Context, cacheKey: String): Bitmap? {
        peekCachedLogoBitmap(cacheKey)?.let { return it }
        if (cacheKey.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        val file = File(logosCacheDir(context), "$safeKey.png")
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            BitmapSampler.decodeFile(file, LOGO_TARGET_PX)?.also { logoMemoryCache.put(safeKey, it) }
        }.getOrNull()
    }

    suspend fun loadOrFetchLogoBitmap(
        context: Context,
        cacheKey: String,
        logoUrl: String
    ): Bitmap? = withContext(Dispatchers.IO) {
        getCachedLogoBitmap(context, cacheKey)?.let { return@withContext it }
        downloadAndCacheLogo(context, cacheKey, logoUrl)
    }

    private suspend fun downloadAndCacheLogo(context: Context, cacheKey: String, logoUrl: String): Bitmap? {
        if (cacheKey.isBlank() || logoUrl.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        logoMemoryCache.get(safeKey)?.let { if (!it.isRecycled) return it }
        val target = File(logosCacheDir(context), "$safeKey.png")
        if (target.exists() && target.length() > 0L) {
            return runCatching {
                BitmapSampler.decodeFile(target, LOGO_TARGET_PX)?.also { logoMemoryCache.put(safeKey, it) }
            }.getOrNull()
        }
        val bytes = httpGetBytes(logoUrl) ?: return null
        return runCatching {
            val scaled = BitmapSampler.decodeBytes(bytes, LOGO_TARGET_PX) ?: return@runCatching null
            FileOutputStream(target).use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            logoMemoryCache.put(safeKey, scaled)
            scaled
        }.getOrNull()
    }

    fun peekCachedMinifaceBitmap(cacheKey: String): Bitmap? {
        if (cacheKey.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        return minifaceMemoryCache.get(safeKey)?.takeIf { !it.isRecycled }
    }

    fun getCachedMinifaceBitmap(context: Context, cacheKey: String): Bitmap? {
        peekCachedMinifaceBitmap(cacheKey)?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        if (cacheKey.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        val file = File(minifacesCacheDir(context), "$safeKey.png")
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            BitmapSampler.decodeFile(file, MINIFACE_TARGET_PX)?.also { minifaceMemoryCache.put(safeKey, it) }
        }.getOrNull()
    }

    suspend fun loadOrFetchMinifaceBitmap(
        context: Context,
        cacheKey: String,
        imageUrl: String
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (cacheKey.isBlank() || imageUrl.isBlank()) return@withContext null
        getCachedMinifaceBitmap(context, cacheKey)?.let { return@withContext it }
        val safeKey = sanitizeCacheKey(cacheKey)
        val target = File(minifacesCacheDir(context), "$safeKey.png")
        val bytes = httpGetBytes(imageUrl) ?: return@withContext null
        runCatching {
            val decoded = BitmapSampler.decodeBytes(bytes, MINIFACE_TARGET_PX * 2) ?: return@runCatching null
            val circular = cropCircle(decoded, MINIFACE_TARGET_PX)
            if (circular !== decoded) decoded.recycle()
            FileOutputStream(target).use { out ->
                circular.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            minifaceMemoryCache.put(safeKey, circular)
            circular
        }.getOrNull()
    }

    suspend fun loadOrFetchMinifaceForPlayer(
        context: Context,
        player: FootballLineupPlayer
    ): Bitmap? {
        val headshot = player.headshotUrl?.takeIf { it.isNotBlank() }
        if (headshot != null) {
            loadOrFetchMinifaceBitmap(context, "${player.cacheKey}_hs", headshot)?.let { return it }
        }
        val jerseyImg = player.jerseyImageUrl?.takeIf { it.isNotBlank() }
        if (jerseyImg != null) {
            loadOrFetchMinifaceBitmap(context, "${player.cacheKey}_jr", jerseyImg)?.let { return it }
        }
        return null
    }

    private fun cropCircle(src: Bitmap, targetSize: Int): Bitmap {
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat())
        canvas.drawOval(rect, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val side = minOf(src.width, src.height)
        val left = ((src.width - side) / 2).coerceAtLeast(0)
        val srcRect = Rect(left, 0, left + side, side.coerceAtMost(src.height))
        canvas.drawBitmap(src, srcRect, rect, paint)
        return output
    }

    private fun sanitizeCacheKey(raw: String): String {
        return raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64)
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
                setRequestProperty("User-Agent", "NBA-Football-Widget-Android/1.0")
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
