package com.pambayun.nbawidget.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Shared status normalization, feed timestamp parsing, freshness/staleness evaluation,
 * and priority ordering utilities for both NBA and Football feeds/widgets.
 */
object FeedStatusHelper {

    const val STATUS_LIVE = "LIVE"
    const val STATUS_FINAL = "FINAL"
    const val STATUS_PRE = "PRE"

    // GitHub Actions feeds run roughly every 30 min; give a small buffer before flagging stale.
    const val GENERAL_STALE_AFTER_SEC = 60L * 60L          // 60 minutes
    const val LIVE_STALE_AFTER_SEC = 35L * 60L             // 35 minutes
    const val POST_KICKOFF_GRACE_SEC = 5L * 60L            // 5 minutes after kickoff
    const val NBA_MAX_EXPECTED_DURATION_SEC = 3L * 3600L + 30L * 60L      // 3.5 hours
    const val FOOTBALL_MAX_EXPECTED_DURATION_SEC = 2L * 3600L + 30L * 60L // 2.5 hours

    private val WIB_TZ: TimeZone = TimeZone.getTimeZone("Asia/Jakarta")
    private val MONTHS_ID = arrayOf(
        "Jan", "Feb", "Mar", "Apr", "Mei", "Jun",
        "Jul", "Agu", "Sep", "Okt", "Nov", "Des"
    )

    enum class MatchState {
        LIVE_FRESH,
        LIVE_STALE,
        FINAL,
        PRE_UPCOMING,
        PRE_PAST_KICKOFF_STALE
    }

    data class MatchFreshness(
        val state: MatchState,
        val normalizedStatus: String,
        val isStale: Boolean,
        val isCached: Boolean,
        val feedUpdatedEpoch: Long
    )

    /**
     * Normalizes heterogeneous ESPN/feed status strings into LIVE, FINAL, or PRE.
     */
    fun normalizeStatus(raw: String?): String {
        val cleaned = raw.orEmpty().trim().uppercase(Locale.US)
        return when {
            cleaned.isEmpty() -> STATUS_PRE
            cleaned in setOf(
                "LIVE", "IN", "IN_PROGRESS", "IN-PROGRESS", "INPROGRESS",
                "HALFTIME", "HT", "OT", "END OF PERIOD", "DELAYED"
            ) -> STATUS_LIVE
            cleaned.startsWith("LIVE") || cleaned.contains("HALF") ||
                cleaned.contains("Q1") || cleaned.contains("Q2") ||
                cleaned.contains("Q3") || cleaned.contains("Q4") -> STATUS_LIVE
            cleaned in setOf(
                "FINAL", "POST", "FT", "AET", "PEN", "FULL TIME", "FULL_TIME",
                "FULL-TIME", "FINISHED", "COMPLETED", "RESULT"
            ) -> STATUS_FINAL
            cleaned.startsWith("FINAL") || cleaned.startsWith("FT") -> STATUS_FINAL
            else -> STATUS_PRE
        }
    }

    /**
     * Feed status priority:
     * 0 = LIVE / in-progress
     * 1 = FINAL / post
     * 2 = PRE / upcoming schedule
     */
    fun statusPriority(status: String): Int = when (normalizeStatus(status)) {
        STATUS_LIVE -> 0
        STATUS_FINAL -> 1
        else -> 2
    }

    fun nowEpochSeconds(): Long = System.currentTimeMillis() / 1000L

    /**
     * Parses feed updatedAt strings in ISO-8601 (offset or UTC) or "YYYY-MM-DD HH:mm WIB" format.
     * Safe for Android minSdk 24 (no java.time dependency).
     */
    fun parseUpdatedAtEpochSeconds(raw: String?): Long {
        val text = raw.orEmpty().trim()
        if (text.isEmpty()) return 0L

        // Normalize ISO-8601 fractional seconds and trailing Z for SimpleDateFormat compatibility.
        val normalizedIso = text
            .replace(Regex("""\.\d+(?=(Z|[+-]\d{2}:?\d{2})$)"""), "")
            .let { if (it.endsWith("Z")) it.dropLast(1) + "+00:00" else it }

        val isoPatterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mmXXX",
            "yyyy-MM-dd'T'HH:mm:ssX",
            "yyyy-MM-dd'T'HH:mmX"
        )
        for (pattern in isoPatterns) {
            runCatching {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                sdf.parse(normalizedIso)?.time?.let { return it / 1000L }
            }
        }

        // Handle "2026-12-26 09:18 WIB" / "2026-12-26 09:18:30 WIB" / "2026-12-26 09:18"
        val cleanedWib = text.replace(Regex("""\s*WIB\s*$""", RegexOption.IGNORE_CASE), "").trim()
        val wibPatterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm"
        )
        for (pattern in wibPatterns) {
            runCatching {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = WIB_TZ
                }
                sdf.parse(cleanedWib)?.time?.let { return it / 1000L }
            }
        }
        return 0L
    }

    /**
     * Evaluates whether an entire feed should be considered stale based on explicit flag,
     * update timestamp age, and whether it claims to have LIVE games.
     */
    fun isFeedStale(
        updatedAtEpoch: Long,
        explicitStale: Boolean,
        hasLiveGames: Boolean,
        nowEpoch: Long = nowEpochSeconds()
    ): Boolean {
        if (explicitStale) return true
        if (updatedAtEpoch <= 0L) return true
        val ageSec = (nowEpoch - updatedAtEpoch).coerceAtLeast(0L)
        val threshold = if (hasLiveGames) LIVE_STALE_AFTER_SEC else GENERAL_STALE_AFTER_SEC
        return ageSec > threshold
    }

    /**
     * Evaluates freshness of an individual match so frozen LIVE quarters/minutes or
     * past-kickoff PRE games are clearly flagged instead of looking live/upcoming forever.
     */
    fun evaluateMatchFreshness(
        rawStatus: String,
        startEpoch: Long,
        feedUpdatedAtEpoch: Long,
        explicitFeedStale: Boolean,
        fromCache: Boolean,
        isBasketball: Boolean,
        nowEpoch: Long = nowEpochSeconds()
    ): MatchFreshness {
        val status = normalizeStatus(rawStatus)
        val feedAgeSec = if (feedUpdatedAtEpoch > 0L) (nowEpoch - feedUpdatedAtEpoch).coerceAtLeast(0L) else Long.MAX_VALUE
        val maxDuration = if (isBasketball) NBA_MAX_EXPECTED_DURATION_SEC else FOOTBALL_MAX_EXPECTED_DURATION_SEC

        return when (status) {
            STATUS_FINAL -> MatchFreshness(
                state = MatchState.FINAL,
                normalizedStatus = STATUS_FINAL,
                isStale = false,
                isCached = fromCache,
                feedUpdatedEpoch = feedUpdatedAtEpoch
            )
            STATUS_LIVE -> {
                val pastExpectedEnd = startEpoch > 0L && (nowEpoch - startEpoch) > maxDuration
                val noRecentUpdate = explicitFeedStale || fromCache || feedUpdatedAtEpoch <= 0L || feedAgeSec > LIVE_STALE_AFTER_SEC
                val stalledAfterKickoff = pastExpectedEnd && (feedUpdatedAtEpoch <= 0L || feedAgeSec > 20L * 60L)
                val stale = noRecentUpdate || stalledAfterKickoff
                MatchFreshness(
                    state = if (stale) MatchState.LIVE_STALE else MatchState.LIVE_FRESH,
                    normalizedStatus = STATUS_LIVE,
                    isStale = stale,
                    isCached = fromCache,
                    feedUpdatedEpoch = feedUpdatedAtEpoch
                )
            }
            else -> {
                val pastKickoff = startEpoch > 0L && nowEpoch > (startEpoch + POST_KICKOFF_GRACE_SEC)
                val feedPredatesKickoff = feedUpdatedAtEpoch <= 0L || feedUpdatedAtEpoch <= startEpoch || feedAgeSec > LIVE_STALE_AFTER_SEC
                val stalePastKickoff = pastKickoff && (explicitFeedStale || fromCache || feedPredatesKickoff)
                MatchFreshness(
                    state = if (stalePastKickoff) MatchState.PRE_PAST_KICKOFF_STALE else MatchState.PRE_UPCOMING,
                    normalizedStatus = STATUS_PRE,
                    isStale = stalePastKickoff,
                    isCached = fromCache,
                    feedUpdatedEpoch = feedUpdatedAtEpoch
                )
            }
        }
    }

    /**
     * Formats an accurate WIB display timestamp for the app header/meta labels.
     * Includes date when the feed is from a previous/different day than today WIB.
     */
    fun formatFeedTimestampWib(
        rawUpdatedAt: String,
        updatedAtEpoch: Long = parseUpdatedAtEpochSeconds(rawUpdatedAt),
        compact: Boolean = false,
        nowEpoch: Long = nowEpochSeconds()
    ): String {
        val epoch = if (updatedAtEpoch > 0L) updatedAtEpoch else parseUpdatedAtEpochSeconds(rawUpdatedAt)
        if (epoch <= 0L) {
            return rawUpdatedAt.replace("T", " ").replace(Regex("""\+\d{2}:\d{2}$"""), "").trim().take(16)
                .let { if (it.isBlank()) "" else if (it.contains("WIB", true)) it else "$it WIB" }
        }
        val feedDate = Date(epoch * 1000L)
        val nowDate = Date(nowEpoch * 1000L)
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = WIB_TZ }
        val sameDay = dayFmt.format(feedDate) == dayFmt.format(nowDate)
        val timeStr = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = WIB_TZ }.format(feedDate)

        return if (compact) {
            if (sameDay) {
                "$timeStr WIB"
            } else {
                val dm = SimpleDateFormat("dd/MM", Locale.US).apply { timeZone = WIB_TZ }.format(feedDate)
                "$dm $timeStr"
            }
        } else {
            if (sameDay) {
                "Hari ini $timeStr WIB"
            } else {
                val dayNum = SimpleDateFormat("d", Locale.US).apply { timeZone = WIB_TZ }.format(feedDate)
                val monthIdx = (SimpleDateFormat("M", Locale.US).apply { timeZone = WIB_TZ }.format(feedDate).toIntOrNull() ?: 1)
                    .coerceIn(1, 12) - 1
                "$dayNum ${MONTHS_ID[monthIdx]} $timeStr WIB"
            }
        }
    }

    /**
     * Compact status header label for widgets, clearly distinguishing fresh feed vs cache vs stale.
     */
    fun buildWidgetHeaderLabel(
        rawUpdatedAt: String,
        updatedAtEpoch: Long,
        fromCache: Boolean,
        isStale: Boolean,
        isSyncing: Boolean = false
    ): String {
        if (isSyncing) return "Memuat..."
        val ts = formatFeedTimestampWib(rawUpdatedAt, updatedAtEpoch, compact = true)
        return when {
            ts.isBlank() && fromCache -> "Cache"
            ts.isBlank() -> "Belum sync"
            fromCache -> "Cache $ts"
            isStale -> "Stale $ts"
            else -> "Upd $ts"
        }
    }

    /**
     * App header label showing actual feed timestamp plus cache/stale tags.
     */
    fun buildAppHeaderStatus(
        prefix: String,
        rawUpdatedAt: String,
        updatedAtEpoch: Long,
        fromCache: Boolean,
        isStale: Boolean
    ): String {
        val ts = formatFeedTimestampWib(rawUpdatedAt, updatedAtEpoch, compact = false)
        val tag = when {
            fromCache && isStale -> " • Cache (Stale)"
            fromCache -> " • Cache"
            isStale -> " • Stale"
            else -> ""
        }
        return if (ts.isNotBlank()) {
            "$prefix$ts$tag"
        } else {
            if (fromCache) "Cache offline • menunggu feed" else "WIB • Menunggu sinkronisasi..."
        }
    }
}
