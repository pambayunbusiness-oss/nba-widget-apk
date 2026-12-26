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
    private val WHITESPACE_RE = Regex("""\s+""")
    private val QUARTER_RE = Regex("""\bQ[1-4]\b""")
    private val OVERTIME_RE = Regex("""^\d+OT$""")
    private val FOOTBALL_CLOCK_RE = Regex("""^\d+'(\+\d+')?$""")
    private val ISO_FRACTION_RE = Regex("""\.\d+(?=(Z|[+-]\d{2}:?\d{2})$)""")
    private val WIB_SUFFIX_RE = Regex("""\s*WIB\s*$""", RegexOption.IGNORE_CASE)
    private val OFFSET_SUFFIX_RE = Regex("""\+\d{2}:\d{2}$""")
    private val dayFmt = threadLocalFormat("yyyy-MM-dd", WIB_TZ)
    private val timeFmt = threadLocalFormat("HH:mm", WIB_TZ)
    private val dayMonthFmt = threadLocalFormat("dd/MM", WIB_TZ)
    private val dayNumFmt = threadLocalFormat("d", WIB_TZ)
    private val monthNumFmt = threadLocalFormat("M", WIB_TZ)
    private val isoUtcFmt = threadLocalFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", TimeZone.getTimeZone("UTC"))

    private fun threadLocalFormat(pattern: String, zone: TimeZone): ThreadLocal<SimpleDateFormat> {
        return object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat {
                return SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = zone
                }
            }
        }
    }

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
     * Case-insensitive and safe for halftime, end-of-period, overtime, stoppage time, and delays.
     */
    fun normalizeStatus(raw: String?): String {
        val cleaned = raw.orEmpty()
            .trim()
            .uppercase(Locale.US)
            .replace('-', '_')
            .replace(WHITESPACE_RE, "_")
            .removePrefix("STATUS_")
        if (cleaned.isEmpty()) return STATUS_PRE

        // Postponed / canceled / abandoned must not show as LIVE
        if (cleaned in setOf(
                "POSTPONED", "CANCELED", "CANCELLED", "ABANDONED",
                "SCHEDULED", "PRE", "TBD", "NOT_STARTED"
            )
        ) {
            return STATUS_PRE
        }

        // Check FINAL states BEFORE LIVE so FINAL_OT / FT_AET / FINAL_PEN never match OT/ET
        if (cleaned in setOf(
                "FINAL", "POST", "FT", "AET", "PEN", "PENS", "FT_PENS", "FT_PEN",
                "FULL_TIME", "FULLTIME", "FINAL_OT", "FINAL_AET", "FINAL_PEN", "FINAL_SO",
                "FT_OT", "FT_AET", "FINAL/OT", "FINAL/2OT", "FINAL/3OT", "FULL_PEN",
                "FINISHED", "COMPLETED", "RESULT", "ENDED"
            ) ||
            cleaned.startsWith("FINAL") ||
            cleaned.startsWith("FULL_TIME") ||
            cleaned.startsWith("FT_") ||
            cleaned.startsWith("FT/") ||
            cleaned.startsWith("FT(")
        ) {
            return STATUS_FINAL
        }

        // Live, in-progress, breaks, halftime, overtime, extra time, shootout, and delays
        if (cleaned in setOf(
                "LIVE", "IN", "IN_PROGRESS", "INPROGRESS", "PLAY_IN_PROGRESS",
                "FIRST_HALF", "SECOND_HALF", "HALFTIME", "HALF_TIME", "HT", "HALF",
                "OVERTIME", "OT", "2OT", "3OT", "4OT", "EXTRA_TIME", "ET",
                "END_PERIOD", "END_OF_PERIOD", "END_OF_REGULATION", "END_OF_HALF",
                "END_OF_1ST", "END_OF_2ND", "END_OF_3RD", "END_OF_4TH",
                "END_Q1", "END_Q2", "END_Q3", "END_Q4",
                "SHOOTOUT", "PENALTY_SHOOTOUT", "PENALTIES",
                "DELAYED", "RAIN_DELAY", "WEATHER_DELAY", "INTERRUPTED", "SUSPENDED",
                "Q1", "Q2", "Q3", "Q4", "1H", "2H", "1ST", "2ND", "3RD", "4TH"
            ) ||
            cleaned.startsWith("LIVE") ||
            cleaned.contains("IN_PROGRESS") ||
            cleaned.contains("INPROGRESS") ||
            cleaned.contains("HALFTIME") ||
            cleaned.contains("HALF_TIME") ||
            cleaned.contains("FIRST_HALF") ||
            cleaned.contains("SECOND_HALF") ||
            cleaned.contains("OVERTIME") ||
            cleaned.contains("EXTRA_TIME") ||
            cleaned.contains("END_OF_") ||
            cleaned.contains("END_PERIOD") ||
            cleaned.contains("SHOOTOUT") ||
            cleaned.contains("HALF") ||
            QUARTER_RE.containsMatchIn(cleaned) ||
            OVERTIME_RE.matches(cleaned) ||
            FOOTBALL_CLOCK_RE.matches(cleaned)
        ) {
            return STATUS_LIVE
        }

        return STATUS_PRE
    }

    /**
     * Normalizes structured ESPN status fields (state + name + detail + shortDetail).
     * Guarantees state="in" (including halftime, end-of-period, OT, delays) stays LIVE.
     */
    fun normalizeEspnStatus(
        state: String?,
        name: String? = null,
        detail: String? = null,
        shortDetail: String? = null
    ): String {
        val st = state.orEmpty().trim().lowercase(Locale.US)
        val nm = name.orEmpty().trim().uppercase(Locale.US)
        val det = detail.orEmpty().trim().uppercase(Locale.US)
        val sdet = shortDetail.orEmpty().trim().uppercase(Locale.US)

        if (nm.contains("POSTPONED") || nm.contains("CANCEL") || nm.contains("ABANDONED") ||
            sdet == "PPD" || sdet == "CANC" || det.contains("POSTPONED") || det.contains("CANCEL")
        ) {
            return STATUS_PRE
        }

        if (st == "post") {
            return STATUS_FINAL
        }
        if (st == "in" || st == "live") {
            val fromName = normalizeStatus(nm)
            return if (fromName == STATUS_FINAL) STATUS_FINAL else STATUS_LIVE
        }
        if (st == "pre") {
            // Still check name/shortDetail in case a feed mislabels an active match as "pre"
            val fromName = normalizeStatus(nm)
            if (fromName == STATUS_LIVE || fromName == STATUS_FINAL) return fromName
            return STATUS_PRE
        }

        // Fallback when ESPN state is missing
        listOf(nm, sdet, det).forEach { candidate ->
            val normalized = normalizeStatus(candidate)
            if (normalized != STATUS_PRE) return normalized
        }
        return STATUS_PRE
    }

    /**
     * Formats a clean display clock/status text from ESPN live scoreboard/summary fields.
     */
    fun formatEspnDisplayStatus(
        isBasketball: Boolean,
        normalizedStatus: String,
        statusName: String?,
        shortDetail: String?,
        detail: String?,
        period: Int,
        clock: String?
    ): String {
        val nm = statusName.orEmpty().trim().uppercase(Locale.US)
        val sd = shortDetail.orEmpty().trim()
        val dt = detail.orEmpty().trim()
        val clk = clock.orEmpty().trim()

        if (normalizedStatus == STATUS_FINAL) {
            return if (isBasketball) {
                when {
                    sd.isNotBlank() && sd.contains("OT", ignoreCase = true) -> sd
                    dt.isNotBlank() && dt.contains("OT", ignoreCase = true) -> dt
                    else -> "Final"
                }
            } else {
                when {
                    nm.contains("PEN") || sd.contains("PEN", ignoreCase = true) -> "FT (Pen)"
                    nm.contains("AET") || sd.contains("AET", ignoreCase = true) -> "FT (AET)"
                    sd.isNotBlank() -> sd
                    else -> "FT"
                }
            }
        }

        if (normalizedStatus == STATUS_PRE) {
            return when {
                nm.contains("POSTPONED") || sd.equals("PPD", ignoreCase = true) -> "Ditunda"
                nm.contains("CANCEL") || sd.equals("CANC", ignoreCase = true) -> "Dibatalkan"
                sd.isNotBlank() -> sd
                else -> ""
            }
        }

        // STATUS_LIVE
        val isHalftime = nm.contains("HALFTIME") ||
            sd.equals("HT", ignoreCase = true) ||
            sd.equals("Halftime", ignoreCase = true) ||
            dt.equals("Halftime", ignoreCase = true)
        if (isHalftime) return "HT"

        val isEndPeriod = nm.contains("END_PERIOD") || nm.contains("END_OF_PERIOD") ||
            sd.startsWith("End", ignoreCase = true) || dt.startsWith("End", ignoreCase = true)
        if (isEndPeriod) {
            return when {
                sd.isNotBlank() -> sd
                dt.isNotBlank() -> dt
                period > 0 && isBasketball -> if (period <= 4) "End Q$period" else "End ${if (period == 5) "OT" else "${period - 4}OT"}"
                else -> "Jeda"
            }
        }

        if (nm.contains("DELAY") || nm.contains("SUSPEND") || nm.contains("INTERRUPT")) {
            return sd.ifBlank { "Delayed" }
        }

        if (isBasketball) {
            val periodLabel = when {
                period in 1..4 -> "Q$period"
                period == 5 -> "OT"
                period > 5 -> "${period - 4}OT"
                else -> ""
            }
            return when {
                periodLabel.isNotBlank() && clk.isNotBlank() && clk != "0:00" && clk != "0.0" -> "$periodLabel $clk"
                sd.isNotBlank() -> sd
                periodLabel.isNotBlank() && clk.isNotBlank() -> "$periodLabel $clk"
                periodLabel.isNotBlank() -> periodLabel
                clk.isNotBlank() -> clk
                else -> "LIVE"
            }
        } else {
            return when {
                clk.isNotBlank() && clk != "0'" && clk != "0" -> if (clk.contains("'")) clk else "${clk}'"
                sd.isNotBlank() -> sd
                dt.isNotBlank() -> dt
                nm.contains("EXTRA_TIME") -> "ET"
                nm.contains("SHOOTOUT") || nm.contains("PEN") -> "PEN"
                else -> "LIVE"
            }
        }
    }

    fun formatIsoUtc(epochSeconds: Long): String {
        return isoUtcFmt.get()!!.format(Date(epochSeconds * 1000L))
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
            .replace(ISO_FRACTION_RE, "")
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
        val cleanedWib = text.replace(WIB_SUFFIX_RE, "").trim()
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
            return rawUpdatedAt.replace("T", " ").replace(OFFSET_SUFFIX_RE, "").trim().take(16)
                .let { if (it.isBlank()) "" else if (it.contains("WIB", true)) it else "$it WIB" }
        }
        val feedDate = Date(epoch * 1000L)
        val nowDate = Date(nowEpoch * 1000L)
        val sameDay = dayFmt.get()!!.format(feedDate) == dayFmt.get()!!.format(nowDate)
        val timeStr = timeFmt.get()!!.format(feedDate)

        return if (compact) {
            if (sameDay) {
                "$timeStr WIB"
            } else {
                val dm = dayMonthFmt.get()!!.format(feedDate)
                "$dm $timeStr"
            }
        } else {
            if (sameDay) {
                "Hari ini $timeStr WIB"
            } else {
                val dayNum = dayNumFmt.get()!!.format(feedDate)
                val monthIdx = (monthNumFmt.get()!!.format(feedDate).toIntOrNull() ?: 1)
                    .coerceIn(1, 12) - 1
                "$dayNum ${MONTHS_ID[monthIdx]} $timeStr WIB"
            }
        }
    }

    /**
     * Compact status header label for widgets, clearly distinguishing fresh feed, live ESPN override,
     * cache, and stale states.
     */
    fun buildWidgetHeaderLabel(
        rawUpdatedAt: String,
        updatedAtEpoch: Long,
        fromCache: Boolean,
        isStale: Boolean,
        isSyncing: Boolean = false,
        isLiveOverride: Boolean = false
    ): String {
        if (isSyncing) return "Memuat..."
        val ts = formatFeedTimestampWib(rawUpdatedAt, updatedAtEpoch, compact = true)
        return when {
            ts.isBlank() && fromCache -> "Cache"
            ts.isBlank() -> "Belum sync"
            fromCache && isStale -> "Cache $ts"
            fromCache -> "Cache $ts"
            isStale -> "Stale $ts"
            isLiveOverride -> "Live $ts"
            else -> "Upd $ts"
        }
    }

    /**
     * App header label showing actual feed timestamp plus live override / cache / stale tags.
     */
    fun buildAppHeaderStatus(
        prefix: String,
        rawUpdatedAt: String,
        updatedAtEpoch: Long,
        fromCache: Boolean,
        isStale: Boolean,
        isLiveOverride: Boolean = false
    ): String {
        val ts = formatFeedTimestampWib(rawUpdatedAt, updatedAtEpoch, compact = false)
        val tag = when {
            fromCache && isStale -> " • Cache (Stale)"
            fromCache -> " • Cache"
            isStale -> " • Stale"
            isLiveOverride -> " • Live ESPN"
            else -> ""
        }
        return if (ts.isNotBlank()) {
            "$prefix$ts$tag"
        } else {
            if (fromCache) "Cache offline • menunggu feed" else "WIB • Menunggu sinkronisasi..."
        }
    }
}
