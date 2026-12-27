package com.pambayun.nbawidget.data

import android.content.Context

/**
 * Structured short blocks for the Share Match Card section
 * "Jalan Pertandingan & Momen Kunci".
 */
enum class MatchNarrativeBlockId(val title: String) {
    OPENING("Babak Pertama"),
    TURNING_POINT("Saling Tekan & Duel Taktis"),
    PRESSURE("Momen Krusial & Gol Penentu"),
    OUTCOME("Dampak & Konteks")
}

data class MatchNarrativeBlock(
    val id: MatchNarrativeBlockId,
    val text: String
) {
    val title: String get() = id.title
}

data class MatchNarrative(
    val eventId: String,
    val source: String,
    val signature: String,
    val verified: Boolean,
    val blocks: List<MatchNarrativeBlock>,
    val evidenceCorpus: String = ""
) {
    fun isUsable(): Boolean = verified && blocks.any { it.text.isNotBlank() }

    fun shareLines(): List<String> {
        return blocks
            .filter { it.text.isNotBlank() }
            .sortedBy { it.id.ordinal }
            .take(4)
            .map { block -> "${block.title}: ${block.text.trim()}" }
    }

    fun orderedBlocks(): List<MatchNarrativeBlock> {
        return MatchNarrativeBlockId.values().mapNotNull { id ->
            blocks.firstOrNull { it.id == id && it.text.isNotBlank() }
        }
    }
}

data class MatchNarrativeSession(
    var espnSummaryJson: String? = null,
    var secondaryJson: String? = null,
    var rssXml: String? = null
)

data class MatchNarrativeRequest(
    val context: Context,
    val eventId: String,
    val leagueKey: String,
    val detail: FootballGameDetail?,
    val prepared: PreparedFootballMatch?,
    val homeName: String,
    val awayName: String,
    val homeCode: String,
    val awayCode: String,
    val homeScore: String,
    val awayScore: String,
    val status: String,
    val statusText: String,
    val venue: String,
    val session: MatchNarrativeSession = MatchNarrativeSession()
) {
    val resolvedDetail: FootballGameDetail?
        get() = detail ?: prepared?.detail

    fun signature(): String {
        val d = resolvedDetail
        return listOf(
            eventId,
            d?.status ?: status,
            d?.matchClock.orEmpty(),
            d?.home?.score ?: homeScore,
            d?.away?.score ?: awayScore,
            d?.keyEvents?.size?.toString() ?: "0",
            d?.goalScorers?.size?.toString() ?: "0",
            d?.updatedAtEpoch?.toString() ?: "0",
            "share-v2"
        ).joinToString("|")
    }
}
