package com.pambayun.nbawidget.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Separate persistence layer for direct-to-ESPN live overrides, isolated from repo_feed JSON files.
 * Guarantees that:
 * 1. repo_feed stays untouched as the primary source for schedule, standings, lineups, manager mapping, and Decimal odds.
 * 2. live_override survives tab resume, widget redraw, and app restart without being overwritten by older repo snapshots.
 * 3. Safe matching uses eventId first, then canonicalized team-pair fallback.
 */
object LiveOverrideStore {

    const val SCOPE_NBA = "nba"
    const val SOURCE_ESPN_SCOREBOARD = "espn_scoreboard"
    const val SOURCE_ESPN_SUMMARY = "espn_summary"

    private const val RETENTION_SECONDS = 24L * 3600L

    data class LiveOverrideEntry(
        val eventId: String,
        val homeCode: String,
        val awayCode: String,
        val homeName: String = "",
        val awayName: String = "",
        val homeScore: String,
        val awayScore: String,
        val status: String,      // Normalized LIVE / FINAL / PRE
        val rawStatus: String,   // e.g. STATUS_IN_PROGRESS, STATUS_HALFTIME, STATUS_FULL_TIME
        val statusState: String, // e.g. "in", "post", "pre"
        val statusText: String,  // e.g. "16'", "HT", "Q3 04:12", "OT 02:11", "FT"
        val period: Int = 0,
        val clock: String = "",
        val fetchedAtEpoch: Long,
        val source: String = SOURCE_ESPN_SCOREBOARD
    )

    data class LiveOverrideSnapshot(
        val scope: String,
        val updatedAtEpoch: Long,
        val updatedAtIso: String,
        val entries: List<LiveOverrideEntry>,
        val lastFetchFailed: Boolean = false
    )

    private val memoryCache = ConcurrentHashMap<String, LiveOverrideSnapshot>()

    private fun storeDir(context: Context): File =
        File(context.filesDir, "shared_live_cache").apply { mkdirs() }

    private fun snapshotFile(context: Context, scope: String): File =
        File(storeDir(context), "${scope}_live_override.json")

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

    /**
     * Merges new ESPN live entries into the existing scope snapshot (never losing newer entries),
     * prunes entries older than 24h, updates memory cache, and writes atomically to disk.
     */
    fun saveSnapshot(
        context: Context,
        scope: String,
        newEntries: List<LiveOverrideEntry>,
        fetchedAtEpoch: Long = FeedStatusHelper.nowEpochSeconds()
    ): LiveOverrideSnapshot = synchronized(this) {
        val existing = loadSnapshot(context, scope)?.entries.orEmpty()
        val byKey = LinkedHashMap<String, LiveOverrideEntry>()
        val cutoff = fetchedAtEpoch - RETENTION_SECONDS

        existing.forEach { entry ->
            if (entry.fetchedAtEpoch >= cutoff) {
                byKey[entryStableKey(entry)] = entry
            }
        }
        newEntries.forEach { entry ->
            val key = entryStableKey(entry)
            val prev = byKey[key]
            if (prev == null || shouldReplaceOverride(prev, entry)) {
                byKey[key] = entry
            }
        }

        val mergedSnapshot = LiveOverrideSnapshot(
            scope = scope,
            updatedAtEpoch = fetchedAtEpoch,
            updatedAtIso = FeedStatusHelper.formatIsoUtc(fetchedAtEpoch),
            entries = byKey.values.toList(),
            lastFetchFailed = false
        )
        memoryCache[scope] = mergedSnapshot
        runCatching {
            writeTextAtomic(snapshotFile(context, scope), serializeSnapshot(mergedSnapshot))
        }
        mergedSnapshot
    }

    /**
     * Marks that the latest ESPN live fetch attempt failed without overwriting the last valid snapshot.
     */
    fun markLastFetchFailed(context: Context, scope: String): LiveOverrideSnapshot? = synchronized(this) {
        val current = loadSnapshot(context, scope) ?: return@synchronized null
        val flagged = current.copy(lastFetchFailed = true)
        memoryCache[scope] = flagged
        flagged
    }

    fun loadSnapshot(context: Context, scope: String): LiveOverrideSnapshot? = synchronized(this) {
        memoryCache[scope]?.let { return@synchronized it }
        val file = snapshotFile(context, scope)
        if (!file.exists()) return@synchronized null
        val parsed = runCatching {
            deserializeSnapshot(file.readText(Charsets.UTF_8))
        }.getOrNull()
        if (parsed != null) {
            memoryCache[scope] = parsed
        }
        parsed
    }

    /**
     * Clear in-memory cache (useful for tests or explicit cache reset).
     */
    fun clearMemoryCache() {
        memoryCache.clear()
    }

    fun serializeSnapshot(snapshot: LiveOverrideSnapshot): String {
        val root = JSONObject()
        root.put("scope", snapshot.scope)
        root.put("updatedAtEpoch", snapshot.updatedAtEpoch)
        root.put("updatedAtIso", snapshot.updatedAtIso)
        root.put("source", "espn_live_override")
        val arr = JSONArray()
        snapshot.entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("eventId", e.eventId)
                    put("homeCode", e.homeCode)
                    put("awayCode", e.awayCode)
                    put("homeName", e.homeName)
                    put("awayName", e.awayName)
                    put("homeScore", e.homeScore)
                    put("awayScore", e.awayScore)
                    put("status", e.status)
                    put("rawStatus", e.rawStatus)
                    put("statusState", e.statusState)
                    put("statusText", e.statusText)
                    put("period", e.period)
                    put("clock", e.clock)
                    put("fetchedAtEpoch", e.fetchedAtEpoch)
                    put("source", e.source)
                }
            )
        }
        root.put("entries", arr)
        return root.toString()
    }

    fun deserializeSnapshot(jsonText: String): LiveOverrideSnapshot {
        val root = JSONObject(jsonText)
        val scope = root.optString("scope", "")
        val updatedAtEpoch = root.optLong("updatedAtEpoch", 0L)
        val updatedAtIso = root.optString("updatedAtIso", "")
        val arr = root.optJSONArray("entries") ?: JSONArray()
        val entries = mutableListOf<LiveOverrideEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val eventId = o.optString("eventId", "")
            val homeCode = o.optString("homeCode", "")
            val awayCode = o.optString("awayCode", "")
            if (eventId.isBlank() && (homeCode.isBlank() || awayCode.isBlank())) continue
            val rawStatus = o.optString("rawStatus", "")
            val statusState = o.optString("statusState", "")
            val status = FeedStatusHelper.normalizeEspnStatus(
                state = statusState,
                name = rawStatus.ifBlank { o.optString("status", "PRE") },
                shortDetail = o.optString("statusText", "")
            )
            entries.add(
                LiveOverrideEntry(
                    eventId = eventId,
                    homeCode = homeCode,
                    awayCode = awayCode,
                    homeName = o.optString("homeName", ""),
                    awayName = o.optString("awayName", ""),
                    homeScore = o.optString("homeScore", "0"),
                    awayScore = o.optString("awayScore", "0"),
                    status = status,
                    rawStatus = rawStatus,
                    statusState = statusState,
                    statusText = o.optString("statusText", ""),
                    period = o.optInt("period", 0),
                    clock = o.optString("clock", ""),
                    fetchedAtEpoch = o.optLong("fetchedAtEpoch", updatedAtEpoch),
                    source = o.optString("source", SOURCE_ESPN_SCOREBOARD)
                )
            )
        }
        return LiveOverrideSnapshot(
            scope = scope,
            updatedAtEpoch = updatedAtEpoch,
            updatedAtIso = updatedAtIso.ifBlank {
                if (updatedAtEpoch > 0L) FeedStatusHelper.formatIsoUtc(updatedAtEpoch) else ""
            },
            entries = entries
        )
    }

    private fun entryStableKey(entry: LiveOverrideEntry): String {
        return entry.eventId.takeIf { it.isNotBlank() }
            ?: "${canonicalTeamCode(entry.homeCode)}__${canonicalTeamCode(entry.awayCode)}"
    }

    private fun shouldReplaceOverride(prev: LiveOverrideEntry, next: LiveOverrideEntry): Boolean {
        // Never downgrade FINAL to PRE/LIVE from an older or simultaneous snapshot
        if (prev.status == FeedStatusHelper.STATUS_FINAL && next.status != FeedStatusHelper.STATUS_FINAL) {
            return next.fetchedAtEpoch > prev.fetchedAtEpoch + 300L
        }
        return next.fetchedAtEpoch >= prev.fetchedAtEpoch
    }

    /**
     * Merges stored ESPN live_override snapshot on top of a repo ScheduleFeed (NBA).
     * Pure function so it can be unit-tested cleanly on JVM.
     */
    fun mergeNbaSchedule(
        repoFeed: ScheduleFeed,
        snapshot: LiveOverrideSnapshot?,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds(),
        overrideFetchFailed: Boolean = false
    ): ScheduleFeed {
        if (snapshot == null || snapshot.entries.isEmpty()) return repoFeed
        val failed = overrideFetchFailed || snapshot.lastFetchFailed
        val byEventId = snapshot.entries.filter { it.eventId.isNotBlank() }.associateBy { it.eventId }
        val byTeamPair = snapshot.entries.associateBy {
            teamPairKey(it.homeCode, it.awayCode)
        }

        var appliedCount = 0
        var appliedFreshLiveCount = 0
        var latestOverrideEpoch = 0L

        fun applyToGame(game: ScheduleGame): ScheduleGame {
            val match = findMatchingOverride(
                eventId = game.eventId,
                homeCode = game.home.code,
                homeName = game.home.name,
                awayCode = game.away.code,
                awayName = game.away.name,
                byEventId = byEventId,
                byTeamPair = byTeamPair,
                allEntries = snapshot.entries
            ) ?: return game

            val repoEpoch = maxOf(game.feedUpdatedAtEpoch, repoFeed.updatedAtEpoch)
            if (!shouldApplyOverrideToRepo(game.status, repoEpoch, game.feedStale, game.tipoffEpoch, match, nowEpoch)) {
                return game
            }

            appliedCount++
            if (match.fetchedAtEpoch > latestOverrideEpoch) latestOverrideEpoch = match.fetchedAtEpoch
            val overrideAge = (nowEpoch - match.fetchedAtEpoch).coerceAtLeast(0L)
            val isOverrideFresh = !failed && overrideAge <= FeedStatusHelper.LIVE_STALE_AFTER_SEC
            if (isOverrideFresh && match.status == FeedStatusHelper.STATUS_LIVE) {
                appliedFreshLiveCount++
            }

            return game.copy(
                home = game.home.copy(score = match.homeScore.ifBlank { game.home.score }),
                away = game.away.copy(score = match.awayScore.ifBlank { game.away.score }),
                status = match.status,
                statusText = match.statusText.ifBlank { game.statusText },
                feedUpdatedAt = FeedStatusHelper.formatIsoUtc(match.fetchedAtEpoch),
                feedUpdatedAtEpoch = match.fetchedAtEpoch,
                feedStale = !isOverrideFresh,
                fromCache = !isOverrideFresh,
                isLiveOverride = true,
                liveOverrideEpoch = match.fetchedAtEpoch
            )
        }

        val mergedGames = NbaJsonParser.sortChronological(repoFeed.games.map(::applyToGame))
        val mergedPlayoffs = NbaJsonParser.sortChronological(repoFeed.playoffs.map(::applyToGame))

        if (appliedCount == 0) return repoFeed

        val effectiveUpdatedEpoch = maxOf(repoFeed.updatedAtEpoch, latestOverrideEpoch)
        val effectiveUpdatedAt = if (latestOverrideEpoch >= repoFeed.updatedAtEpoch && latestOverrideEpoch > 0L) {
            FeedStatusHelper.formatIsoUtc(latestOverrideEpoch)
        } else {
            repoFeed.updatedAt
        }
        val overrideFresh = !failed &&
            latestOverrideEpoch > 0L &&
            (nowEpoch - latestOverrideEpoch).coerceAtLeast(0L) <= FeedStatusHelper.LIVE_STALE_AFTER_SEC
        val hasLive = mergedGames.any { FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE }

        return repoFeed.copy(
            games = mergedGames,
            playoffs = mergedPlayoffs,
            updatedAt = effectiveUpdatedAt,
            updatedAtEpoch = effectiveUpdatedEpoch,
            fromCache = if (overrideFresh) false else repoFeed.fromCache || failed,
            stale = if (overrideFresh) false else FeedStatusHelper.isFeedStale(effectiveUpdatedEpoch, repoFeed.stale || failed, hasLive, nowEpoch),
            liveOverrideApplied = true,
            liveOverrideEpoch = latestOverrideEpoch
        )
    }

    /**
     * Merges stored ESPN live_override snapshot on top of a repo NBA GameDetail.
     * Score/clock updates never wipe teamStats, boxScore, playByPlay, or Decimal odds.
     * Player box scores are filled separately from the ESPN summary payload.
     */
    fun mergeNbaGameDetail(
        detail: GameDetail,
        snapshot: LiveOverrideSnapshot?,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds(),
        overrideFetchFailed: Boolean = false
    ): GameDetail {
        if (snapshot == null || snapshot.entries.isEmpty()) return detail
        val failed = overrideFetchFailed || snapshot.lastFetchFailed
        val byEventId = snapshot.entries.filter { it.eventId.isNotBlank() }.associateBy { it.eventId }
        val byTeamPair = snapshot.entries.associateBy { teamPairKey(it.homeCode, it.awayCode) }
        val match = findMatchingOverride(
            eventId = detail.eventId,
            homeCode = detail.home.code,
            homeName = detail.home.name,
            awayCode = detail.away.code,
            awayName = detail.away.name,
            byEventId = byEventId,
            byTeamPair = byTeamPair,
            allEntries = snapshot.entries
        ) ?: return detail

        if (!shouldApplyOverrideToRepo(detail.status, detail.updatedAtEpoch, detail.stale, detail.tipoffEpoch, match, nowEpoch)) {
            return detail
        }

        val overrideAge = (nowEpoch - match.fetchedAtEpoch).coerceAtLeast(0L)
        val isOverrideFresh = !failed && overrideAge <= FeedStatusHelper.LIVE_STALE_AFTER_SEC
        return detail.copy(
            home = detail.home.copy(score = match.homeScore.ifBlank { detail.home.score }),
            away = detail.away.copy(score = match.awayScore.ifBlank { detail.away.score }),
            status = match.status,
            statusText = match.statusText.ifBlank { detail.statusText },
            updatedAt = FeedStatusHelper.formatIsoUtc(match.fetchedAtEpoch),
            updatedAtEpoch = match.fetchedAtEpoch,
            fromCache = !isOverrideFresh,
            stale = !isOverrideFresh,
            isLiveOverride = true,
            liveOverrideEpoch = match.fetchedAtEpoch
        )
    }

    /**
     * Merges stored ESPN live_override snapshot on top of a repo FootballScheduleFeed.
     * Preserves schedule, standings link, metadata, logos, venue, round, hasOdds, hasLineup.
     */
    fun mergeFootballSchedule(
        repoFeed: FootballScheduleFeed,
        snapshot: LiveOverrideSnapshot?,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds(),
        overrideFetchFailed: Boolean = false
    ): FootballScheduleFeed {
        if (snapshot == null || snapshot.entries.isEmpty()) return repoFeed
        val failed = overrideFetchFailed || snapshot.lastFetchFailed
        val byEventId = snapshot.entries.filter { it.eventId.isNotBlank() }.associateBy { it.eventId }
        val byTeamPair = snapshot.entries.associateBy { teamPairKey(it.homeCode, it.awayCode) }

        var appliedCount = 0
        var latestOverrideEpoch = 0L

        fun applyToGame(game: FootballGame): FootballGame {
            val match = findMatchingOverride(
                eventId = game.eventId,
                homeCode = game.home.code,
                homeName = game.home.name,
                awayCode = game.away.code,
                awayName = game.away.name,
                byEventId = byEventId,
                byTeamPair = byTeamPair,
                allEntries = snapshot.entries
            ) ?: return game

            val repoEpoch = maxOf(game.feedUpdatedAtEpoch, repoFeed.updatedAtEpoch)
            if (!shouldApplyOverrideToRepo(game.status, repoEpoch, game.feedStale, game.kickoffEpoch, match, nowEpoch)) {
                return game
            }

            appliedCount++
            if (match.fetchedAtEpoch > latestOverrideEpoch) latestOverrideEpoch = match.fetchedAtEpoch
            val overrideAge = (nowEpoch - match.fetchedAtEpoch).coerceAtLeast(0L)
            val isOverrideFresh = !failed && overrideAge <= FeedStatusHelper.LIVE_STALE_AFTER_SEC

            val resolvedMatchClock = resolveFootballDisplayClock(match, game.matchClock)

            return game.copy(
                home = game.home.copy(score = match.homeScore.ifBlank { game.home.score }),
                away = game.away.copy(score = match.awayScore.ifBlank { game.away.score }),
                status = match.status,
                statusText = match.statusText.ifBlank { game.statusText },
                matchClock = resolvedMatchClock,
                feedUpdatedAt = FeedStatusHelper.formatIsoUtc(match.fetchedAtEpoch),
                feedUpdatedAtEpoch = match.fetchedAtEpoch,
                feedStale = !isOverrideFresh,
                fromCache = !isOverrideFresh,
                isLiveOverride = true,
                liveOverrideEpoch = match.fetchedAtEpoch
            )
        }

        val mergedGames = FootballJsonParser.sortUpcoming(repoFeed.games.map(::applyToGame))
        val mergedRecent = FootballJsonParser.sortRecent(repoFeed.recentResults.map(::applyToGame))

        if (appliedCount == 0) return repoFeed

        val effectiveUpdatedEpoch = maxOf(repoFeed.updatedAtEpoch, latestOverrideEpoch)
        val effectiveUpdatedAt = if (latestOverrideEpoch >= repoFeed.updatedAtEpoch && latestOverrideEpoch > 0L) {
            FeedStatusHelper.formatIsoUtc(latestOverrideEpoch)
        } else {
            repoFeed.updatedAt
        }
        val overrideFresh = !failed &&
            latestOverrideEpoch > 0L &&
            (nowEpoch - latestOverrideEpoch).coerceAtLeast(0L) <= FeedStatusHelper.LIVE_STALE_AFTER_SEC
        val hasLive = mergedGames.any { FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE }

        return repoFeed.copy(
            games = mergedGames,
            recentResults = mergedRecent,
            updatedAt = effectiveUpdatedAt,
            updatedAtEpoch = effectiveUpdatedEpoch,
            fromCache = if (overrideFresh) false else repoFeed.fromCache || failed,
            stale = if (overrideFresh) false else FeedStatusHelper.isFeedStale(effectiveUpdatedEpoch, repoFeed.stale || failed, hasLive, nowEpoch),
            liveOverrideApplied = true,
            liveOverrideEpoch = latestOverrideEpoch
        )
    }

    /**
     * Merges stored ESPN live_override snapshot on top of a repo FootballGameDetail.
     * Preserves lineups/formations, manager mapping, odds (Decimal 2 decimals), h2h, keyEvents, stats.
     */
    fun mergeFootballGameDetail(
        detail: FootballGameDetail,
        snapshot: LiveOverrideSnapshot?,
        nowEpoch: Long = FeedStatusHelper.nowEpochSeconds(),
        overrideFetchFailed: Boolean = false
    ): FootballGameDetail {
        if (snapshot == null || snapshot.entries.isEmpty()) return detail
        val failed = overrideFetchFailed || snapshot.lastFetchFailed
        val byEventId = snapshot.entries.filter { it.eventId.isNotBlank() }.associateBy { it.eventId }
        val byTeamPair = snapshot.entries.associateBy { teamPairKey(it.homeCode, it.awayCode) }
        val match = findMatchingOverride(
            eventId = detail.eventId,
            homeCode = detail.home.code,
            homeName = detail.home.name,
            awayCode = detail.away.code,
            awayName = detail.away.name,
            byEventId = byEventId,
            byTeamPair = byTeamPair,
            allEntries = snapshot.entries
        ) ?: return detail

        if (!shouldApplyOverrideToRepo(detail.status, detail.updatedAtEpoch, detail.stale, detail.kickoffEpoch, match, nowEpoch)) {
            return detail
        }

        val overrideAge = (nowEpoch - match.fetchedAtEpoch).coerceAtLeast(0L)
        val isOverrideFresh = !failed && overrideAge <= FeedStatusHelper.LIVE_STALE_AFTER_SEC
        return detail.copy(
            home = detail.home.copy(score = match.homeScore.ifBlank { detail.home.score }),
            away = detail.away.copy(score = match.awayScore.ifBlank { detail.away.score }),
            status = match.status,
            statusText = match.statusText.ifBlank { detail.statusText },
            matchClock = resolveFootballDisplayClock(match, detail.matchClock),
            updatedAt = FeedStatusHelper.formatIsoUtc(match.fetchedAtEpoch),
            updatedAtEpoch = match.fetchedAtEpoch,
            fromCache = !isOverrideFresh,
            stale = !isOverrideFresh,
            isLiveOverride = true,
            liveOverrideEpoch = match.fetchedAtEpoch
        )
    }

    private fun resolveFootballDisplayClock(match: LiveOverrideEntry, fallbackClock: String): String {
        val text = match.statusText.trim()
        val upper = text.uppercase(Locale.US)
        // Prefer semantic status labels for halftime, breaks, extra time, penalties, and full time
        if (upper in setOf("HT", "FT", "FT (AET)", "FT (PEN)", "ET", "PEN", "JEDA", "DELAYED")) {
            return text
        }
        return match.clock.ifBlank {
            if (match.status == FeedStatusHelper.STATUS_LIVE || match.status == FeedStatusHelper.STATUS_FINAL) {
                text.ifBlank { fallbackClock }
            } else {
                fallbackClock
            }
        }
    }

    internal fun shouldApplyOverrideToRepo(
        repoStatusRaw: String,
        repoUpdatedEpoch: Long,
        repoStale: Boolean,
        startEpoch: Long,
        override: LiveOverrideEntry,
        nowEpoch: Long
    ): Boolean {
        val repoStatus = FeedStatusHelper.normalizeStatus(repoStatusRaw)
        val overrideStatus = FeedStatusHelper.normalizeStatus(override.status)

        // Never regress a finalized repo result back to PRE/LIVE
        if (repoStatus == FeedStatusHelper.STATUS_FINAL && overrideStatus != FeedStatusHelper.STATUS_FINAL) {
            return false
        }

        // Finished ESPN result wins over a repo snapshot that is still LIVE/PRE, even if the feed file is newer.
        if (overrideStatus == FeedStatusHelper.STATUS_FINAL && repoStatus != FeedStatusHelper.STATUS_FINAL) {
            return true
        }

        // If override is newer than or equal to repo feed -> apply
        if (override.fetchedAtEpoch >= repoUpdatedEpoch) {
            return true
        }

        // Even if repo has a slightly newer file timestamp, if repo is stale or stuck on PRE past kickoff
        // while override actually recorded LIVE progress, keep the override
        val pastKickoff = startEpoch > 0L && nowEpoch > startEpoch + FeedStatusHelper.POST_KICKOFF_GRACE_SEC
        if (overrideStatus == FeedStatusHelper.STATUS_LIVE && repoStatus == FeedStatusHelper.STATUS_PRE && (pastKickoff || repoStale)) {
            return true
        }

        return false
    }

    private fun findMatchingOverride(
        eventId: String,
        homeCode: String,
        homeName: String,
        awayCode: String,
        awayName: String,
        byEventId: Map<String, LiveOverrideEntry>,
        byTeamPair: Map<String, LiveOverrideEntry>,
        allEntries: List<LiveOverrideEntry>
    ): LiveOverrideEntry? {
        if (eventId.isNotBlank()) {
            byEventId[eventId]?.let { return it }
        }
        val codePair = teamPairKey(homeCode, awayCode)
        if (codePair.isNotBlank()) {
            byTeamPair[codePair]?.let { return it }
        }
        val normHomeName = normalizeTeamName(homeName)
        val normAwayName = normalizeTeamName(awayName)
        if (normHomeName.isNotBlank() && normAwayName.isNotBlank()) {
            return allEntries.firstOrNull { entry ->
                val eh = normalizeTeamName(entry.homeName)
                val ea = normalizeTeamName(entry.awayName)
                eh.isNotBlank() && ea.isNotBlank() && eh == normHomeName && ea == normAwayName
            }
        }
        return null
    }

    private fun teamPairKey(homeCode: String, awayCode: String): String {
        val h = canonicalTeamCode(homeCode)
        val a = canonicalTeamCode(awayCode)
        return if (h.isNotBlank() && a.isNotBlank()) "${h}__${a}" else ""
    }

    private fun canonicalTeamCode(raw: String): String {
        val code = raw.trim().uppercase(Locale.US)
        return TEAM_CODE_ALIASES[code] ?: code
    }

    private fun normalizeTeamName(raw: String): String {
        return raw.trim().lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .replace(Regex("""\b(fc|afc|cf|sc|ac|ssc|as|bc)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private val TEAM_CODE_ALIASES = mapOf(
        // NBA common ESPN vs feed variants
        "WSH" to "WAS",
        "NY" to "NYK",
        "SA" to "SAS",
        "GS" to "GSW",
        "NO" to "NOP",
        "UTAH" to "UTA",
        "PHO" to "PHX",
        "BRK" to "BKN",
        "CHO" to "CHA",
        // Football common ESPN vs feed variants
        "MNC" to "MCI",
        "MAN" to "MUN",
        "THS" to "TOT",
        "NOT" to "NFO",
        "BRF" to "BRE",
        "BRI" to "BHA",
        "WES" to "WHU",
        "WLV" to "WOL",
        "LDS" to "LEE",
        "SND" to "SUN"
    )
}
