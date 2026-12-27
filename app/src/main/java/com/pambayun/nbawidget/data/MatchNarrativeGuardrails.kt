package com.pambayun.nbawidget.data

import java.util.Locale

/**
 * Deduplicates the raw "Pencetak gol" list and drops any claim that is not
 * backed by the payload that actually succeeded.
 */
internal object MatchNarrativeGuardrails {

    private val GOAL_LIST_RE = Regex(
        """(?i)\b(pencetak gol|goal scorers?)\b"""
    )
    private val DEBUG_RE = Regex(
        """(?i)(umpan data|di cache|belum tersedia di cache|belum memuat|data belum tersedia|detail belum tersedia)"""
    )
    private val RAW_SLUG_RE = Regex(
        """(?i)\b(?:\d{4}-\d{2}-[a-z0-9-]+|eng\.1|ita\.1|uefa\.champions|uefa\.europa)\b"""
    )
    private val RAW_SCORER_LINE_RE = Regex(
        """(?i)^\s*(gol|goal)\s+[A-Z]{2,4}\s+"""
    )
    private val ASSIST_RE = Regex("""(?i)\b(assist(?:ed)?|umpan)\b""")
    private val BLUNDER_RE = Regex("""(?i)\b(blunder|howler|kesalahan fatal)\b""")
    private val LINE_CLEAR_RE = Regex("""(?i)\b(sapuan garis|line[- ]clearance|cleared off the line)\b""")
    private val WOODWORK_RE = Regex("""(?i)\b(tiang|mistar|woodwork|hit(?:s|ting)? the (?:post|crossbar)|post)\b""")
    private val CARD_RE = Regex("""(?i)\b(kartu merah|kartu kuning|red card|yellow card|second yellow)\b""")
    private val RANK_RE = Regex("""(?i)\b(peringkat|klasemen|rank(?:ed)?|posisi)\b""")
    private val VAR_RE = Regex("""(?i)\b(var|dianulir|disallowed|goal cancelled)\b""")

    fun sanitize(
        narrative: MatchNarrative,
        request: MatchNarrativeRequest
    ): MatchNarrative? {
        val corpus = buildCorpus(narrative, request)
        val scorerTokens = scorerTokens(request)
        val cleaned = narrative.blocks.mapNotNull { block ->
            val text = sanitizeText(block.text, corpus, scorerTokens) ?: return@mapNotNull null
            MatchNarrativeBlock(block.id, text)
        }.distinctBy { it.id }
            .sortedBy { it.id.ordinal }
            .take(4)
        if (cleaned.isEmpty()) return null
        return narrative.copy(blocks = cleaned, evidenceCorpus = corpus)
    }

    fun mentionsUnsupportedClaim(text: String, corpus: String): Boolean {
        val hay = corpus.lowercase(Locale.US)
        fun missing(regex: Regex, vararg evidence: String): Boolean {
            if (!regex.containsMatchIn(text)) return false
            return evidence.none { hay.contains(it) }
        }
        return missing(ASSIST_RE, "assist", "assisted", "umpan") ||
            missing(BLUNDER_RE, "blunder", "howler", "mistake", "error") ||
            missing(LINE_CLEAR_RE, "line", "clearance", "sapuan") ||
            missing(WOODWORK_RE, "post", "crossbar", "woodwork", "tiang", "mistar") ||
            missing(CARD_RE, "card", "kartu", "yellow", "red") ||
            missing(RANK_RE, "rank", "peringkat", "klasemen", "place", "posisi", "points", "poin") ||
            missing(VAR_RE, "var", "disallow", "anulir", "cancel")
    }

    private fun sanitizeText(
        raw: String,
        corpus: String,
        scorerTokens: Set<String>
    ): String? {
        val sentences = splitSentences(raw)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .filterNot { GOAL_LIST_RE.containsMatchIn(it) }
            .filterNot { RAW_SCORER_LINE_RE.containsMatchIn(it) }
            .filterNot { looksLikeRawScorerDump(it, scorerTokens) }
            .filterNot { DEBUG_RE.containsMatchIn(it) }
            .filterNot { RAW_SLUG_RE.containsMatchIn(it) }
            .filterNot { mentionsUnsupportedClaim(it, corpus) }
            .map { clip(it, 280) }
        if (sentences.isEmpty()) return null
        return sentences.take(3).joinToString(" ")
    }

    fun looksIndonesian(text: String): Boolean {
        val hay = " ${text.lowercase(Locale.US)} "
        val markers = listOf(
            " yang ", " dan ", " pada ", " untuk ", " dengan ", " laga", " skor",
            " gol", " menit", " kartu", " belum", " imbang", " menang", " kedua tim",
            " babak", " tuan rumah", " klasemen", " peringkat", " penguasaan",
            " tembakan", " kiper", " mencetak", " unggul", " tercatat",
            " menekan", " berbagi", " musim", " kompetisi", " imbang"
        )
        return markers.count { hay.contains(it) } >= 2
    }

    private fun looksLikeRawScorerDump(text: String, scorerTokens: Set<String>): Boolean {
        if (scorerTokens.isEmpty()) return false
        val hay = FootballMatchEvents.normalizePlayerToken(text)
        val hits = scorerTokens.count { token -> token.length >= 4 && hay.contains(token) }
        val hasMinute = Regex("""\d{1,3}(?:\+\d{1,2})?'""").containsMatchIn(text)
        return hits >= 2 && hasMinute
    }

    private fun scorerTokens(request: MatchNarrativeRequest): Set<String> {
        val detail = request.resolvedDetail ?: return emptySet()
        val names = detail.goalScorers.flatMap { listOf(it.playerName, it.shortName) } +
            request.prepared?.homeScorerLines.orEmpty().map { it.displayName } +
            request.prepared?.awayScorerLines.orEmpty().map { it.displayName }
        return names.map { FootballMatchEvents.normalizePlayerToken(it) }
            .filter { it.isNotBlank() }
            .toSet()
    }

    private fun buildCorpus(narrative: MatchNarrative, request: MatchNarrativeRequest): String {
        val detail = request.resolvedDetail
        return buildString {
            append(narrative.evidenceCorpus)
            append(' ')
            append(request.homeName).append(' ').append(request.awayName).append(' ')
            append(request.homeCode).append(' ').append(request.awayCode).append(' ')
            append(request.homeScore).append(' ').append(request.awayScore).append(' ')
            append(request.status).append(' ').append(request.statusText).append(' ')
            append(request.venue)
            if (detail != null) {
                append(' ').append(detail.matchClock)
                append(' ').append(detail.statusText)
                append(' ').append(detail.homeStats.possession).append(' ').append(detail.awayStats.possession)
                append(' ').append(detail.homeStats.shotsOnTarget).append(' ').append(detail.awayStats.shotsOnTarget)
                append(' ').append(detail.homeStats.saves).append(' ').append(detail.awayStats.saves)
                detail.keyEvents.forEach { ev ->
                    append(' ').append(ev.type).append(' ').append(ev.text).append(' ').append(ev.clock)
                }
                detail.goalScorers.forEach { goal ->
                    append(' ').append(goal.minute).append(' ').append(goal.team)
                    if (goal.penalty) append(" penalty penalti")
                    if (goal.ownGoal) append(" own goal")
                }
                detail.substitutions.forEach { sub ->
                    append(' ').append(sub.playerInName).append(' ').append(sub.playerOutName)
                }
            }
        }
    }

    private fun splitSentences(text: String): List<String> {
        return text.replace('\n', ' ')
            .split(Regex("""(?<=[.!?])\s+"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun clip(text: String, max: Int): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= max) return clean
        return clean.take(max - 1).trimEnd() + "…"
    }
}
