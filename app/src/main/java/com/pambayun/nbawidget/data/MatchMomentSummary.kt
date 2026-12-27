package com.pambayun.nbawidget.data

import java.util.Locale

/**
 * Builds a compact 1-line Live Momentum / Key Moments summary from match-detail
 * data that is already loaded (NBA play-by-play, football key events / scorers).
 */
object MatchMomentSummary {

    private val SECOND_YELLOW_RE = Regex(
        """(?:second yellow card to|red card to)\s+(.+?)(?:\s+\(|$)""",
        RegexOption.IGNORE_CASE
    )
    private val CARD_NAME_RE = Regex(
        """^(.+?)\s+\(""",
        RegexOption.IGNORE_CASE
    )
    private val GOAL_SCORER_RE = Regex(
        """(?:Goal!\s*)?(?:.+?\.\s+)?(.+?)\s+\(""",
        RegexOption.IGNORE_CASE
    )
    private val QUARTER_RE = Regex(
        """\b(Q[1-4]|OT\d*|OT)\b""",
        RegexOption.IGNORE_CASE
    )

    fun nbaLine(detail: GameDetail): String {
        val status = FeedStatusHelper.normalizeStatus(detail.status)
        if (status == FeedStatusHelper.STATUS_PRE && detail.playByPlay.isEmpty()) return ""

        val plays = chronologicalPlays(detail.playByPlay)
        val parts = mutableListOf<String>()

        if (plays.isNotEmpty()) {
            scoringRunLabel(plays, detail.away.code, detail.home.code)?.let { parts.add(it) }
            val leadChanges = countLeadChanges(plays)
            parts.add("$leadChanges ganti unggul")
            quarterLabel(plays, detail)?.let { parts.add(it) }
        } else {
            quarterFallback(detail)?.let { parts.add(it) }
        }

        if (parts.isEmpty()) return ""
        return "Momentum • ${parts.joinToString(" • ")}"
    }

    fun footballLine(detail: FootballGameDetail): String {
        val status = FeedStatusHelper.normalizeStatus(detail.status)
        if (status == FeedStatusHelper.STATUS_PRE &&
            detail.keyEvents.isEmpty() &&
            detail.goalScorers.isEmpty()
        ) {
            return ""
        }

        val latestGoal = latestGoal(detail)
        val latestRed = latestRedCard(detail)
        val latestPenalty = latestPenalty(detail)
        val parts = mutableListOf<String>()
        latestGoal?.let { parts.add(it) }
        latestRed?.let { parts.add(it) }
        val latestGoalIsPenalty = latestGoal?.contains("(P)") == true
        if (latestPenalty != null && !latestGoalIsPenalty) {
            parts.add(latestPenalty)
        }
        if (parts.isEmpty()) return ""
        return "Momen • ${parts.joinToString(" • ")}"
    }

    fun footballShareLines(detail: FootballGameDetail?): List<String> {
        if (detail == null) return emptyList()
        val moments = mutableListOf<Pair<Int, String>>()
        detail.goalScorers.forEach { scorer ->
            val name = scorer.shortName.ifBlank { FootballMatchEvents.toShortName(scorer.playerName) }
            val minute = FootballMatchEvents.formatMinute(scorer.minute).ifBlank { scorer.minute }
            val marks = buildList {
                if (scorer.penalty) add("P")
                if (scorer.ownGoal) add("OG")
            }
            val suffix = if (marks.isEmpty()) "" else " (${marks.joinToString(",")})"
            val line = listOf("Gol", scorer.team, name, minute).filter { it.isNotBlank() }.joinToString(" ") + suffix
            moments.add(FootballMatchEvents.minuteSortKey(scorer.minute) to line)
        }
        if (moments.isEmpty()) {
            detail.keyEvents.filter { isGoalEvent(it) }.forEach { event ->
                val name = extractGoalName(event) ?: event.team
                val minute = FootballMatchEvents.formatMinute(event.clock).ifBlank { event.clock }
                val marks = buildList {
                    if (isPenaltyEvent(event)) add("P")
                    if (isOwnGoalEvent(event)) add("OG")
                }
                val suffix = if (marks.isEmpty()) "" else " (${marks.joinToString(",")})"
                val line = listOf("Gol", event.team, name, minute).filter { it.isNotBlank() }.joinToString(" ") + suffix
                moments.add(event.sequence to line)
            }
        }
        detail.keyEvents.filter { isRedCardEvent(it) }.forEach { event ->
            val name = extractCardName(event.text).ifBlank { event.team }
            val short = FootballMatchEvents.toShortName(name)
            val minute = FootballMatchEvents.formatMinute(event.clock).ifBlank { event.clock }
            val line = listOf("Merah", event.team, short, minute).filter { it.isNotBlank() }.joinToString(" ")
            moments.add((FootballMatchEvents.minuteSortKey(event.clock).takeIf { it > 0 } ?: event.sequence) to line)
        }
        val ordered = moments
            .distinctBy { it.second }
            .sortedBy { it.first }
            .map { it.second }
            .filter { it.isNotBlank() }
        if (ordered.isEmpty()) return emptyList()
        return if (ordered.size <= 3) ordered else ordered.takeLast(3)
    }

    fun nbaShareLines(detail: GameDetail?): List<String> {
        if (detail == null) return emptyList()
        val plays = chronologicalPlays(detail.playByPlay).filter { it.scoringPlay }
        if (plays.isNotEmpty()) {
            val picked = if (plays.size <= 3) plays else plays.takeLast(3)
            return picked.map { play ->
                val clock = play.clock.ifBlank { play.periodLabel.ifBlank { "Q${play.period}" } }
                val team = play.team.ifBlank { "" }
                val text = play.text.trim().replace(Regex("\\s+"), " ").take(72)
                listOf(clock, team, text.ifBlank { "${play.awayScore}-${play.homeScore}" })
                    .filter { it.isNotBlank() }
                    .joinToString(" • ")
            }
        }
        val summary = nbaLine(detail).removePrefix("Momentum • ").trim()
        return if (summary.isBlank()) emptyList() else listOf(summary)
    }

    fun nbaSignature(detail: GameDetail): String {
        val last = detail.playByPlay.maxByOrNull { it.sequence }
        return listOf(
            detail.eventId,
            detail.status,
            detail.statusText,
            detail.away.score,
            detail.home.score,
            detail.playByPlay.size.toString(),
            last?.sequence?.toString().orEmpty(),
            last?.awayScore?.toString().orEmpty(),
            last?.homeScore?.toString().orEmpty(),
            last?.clock.orEmpty()
        ).joinToString("|")
    }

    fun footballSignature(detail: FootballGameDetail): String {
        val lastEvent = detail.keyEvents.maxByOrNull { it.sequence }
        val lastGoal = detail.goalScorers.lastOrNull()
        return listOf(
            detail.eventId,
            detail.status,
            detail.matchClock,
            detail.home.score,
            detail.away.score,
            detail.keyEvents.size.toString(),
            lastEvent?.sequence?.toString().orEmpty(),
            lastEvent?.type.orEmpty(),
            lastEvent?.clock.orEmpty(),
            detail.goalScorers.size.toString(),
            lastGoal?.playerName.orEmpty(),
            lastGoal?.minute.orEmpty()
        ).joinToString("|")
    }

    private fun chronologicalPlays(plays: List<PlayEvent>): List<PlayEvent> {
        if (plays.size <= 1) return plays
        val sequenced = plays.any { it.sequence != 0 }
        return if (sequenced) {
            plays.sortedBy { it.sequence }
        } else if (plays.first().period > plays.last().period) {
            plays.asReversed()
        } else {
            plays
        }
    }

    private fun scoringRunLabel(
        plays: List<PlayEvent>,
        awayCode: String,
        homeCode: String
    ): String? {
        var prevAway = plays.first().awayScore
        var prevHome = plays.first().homeScore
        var runSide: Char? = null
        var runPts = 0
        for (i in 1 until plays.size) {
            val play = plays[i]
            val dAway = (play.awayScore - prevAway).coerceAtLeast(0)
            val dHome = (play.homeScore - prevHome).coerceAtLeast(0)
            prevAway = play.awayScore
            prevHome = play.homeScore
            when {
                dAway > 0 && dHome == 0 -> {
                    if (runSide == 'A') runPts += dAway else {
                        runSide = 'A'
                        runPts = dAway
                    }
                }
                dHome > 0 && dAway == 0 -> {
                    if (runSide == 'H') runPts += dHome else {
                        runSide = 'H'
                        runPts = dHome
                    }
                }
            }
        }
        if (runSide == null || runPts <= 0) return null
        val code = if (runSide == 'A') awayCode else homeCode
        return "$code run $runPts-0"
    }

    private fun countLeadChanges(plays: List<PlayEvent>): Int {
        var lastLeader: Char? = null
        var changes = 0
        plays.forEach { play ->
            val leader = when {
                play.awayScore > play.homeScore -> 'A'
                play.homeScore > play.awayScore -> 'H'
                else -> null
            }
            if (leader != null) {
                if (lastLeader != null && leader != lastLeader) changes += 1
                lastLeader = leader
            }
        }
        return changes
    }

    private fun quarterLabel(plays: List<PlayEvent>, detail: GameDetail): String? {
        val last = plays.last()
        val period = last.period
        if (period <= 0) return quarterFallback(detail)
        val label = last.periodLabel.ifBlank {
            if (period in 1..4) "Q$period" else "OT${period - 4}"
        }
        val periodPlays = plays.filter { it.period == period }
        if (periodPlays.isEmpty()) return quarterFallback(detail)
        val previous = plays.lastOrNull { it.period in 1 until period }
        val startsAtTipoff = plays.first().period <= 1 && period == 1
        val baseAway = previous?.awayScore ?: if (startsAtTipoff) 0 else periodPlays.first().awayScore
        val baseHome = previous?.homeScore ?: if (startsAtTipoff) 0 else periodPlays.first().homeScore
        val qAway = (last.awayScore - baseAway).coerceAtLeast(0)
        val qHome = (last.homeScore - baseHome).coerceAtLeast(0)
        return "$label ${detail.away.code} $qAway-$qHome ${detail.home.code}"
    }

    private fun quarterFallback(detail: GameDetail): String? {
        val fromStatus = QUARTER_RE.find(detail.statusText)?.value?.uppercase(Locale.US)
        val score = "${detail.away.score}-${detail.home.score}"
        return when {
            !fromStatus.isNullOrBlank() -> "$fromStatus $score"
            FeedStatusHelper.normalizeStatus(detail.status) == FeedStatusHelper.STATUS_FINAL ->
                "Final $score"
            else -> null
        }
    }

    private fun latestGoal(detail: FootballGameDetail): String? {
        val scorer = detail.goalScorers.maxByOrNull { FootballMatchEvents.minuteSortKey(it.minute) }
        if (scorer != null) {
            val name = scorer.shortName.ifBlank { FootballMatchEvents.toShortName(scorer.playerName) }
            val minute = FootballMatchEvents.formatMinute(scorer.minute).ifBlank { scorer.minute }
            val marks = buildList {
                if (scorer.penalty) add("P")
                if (scorer.ownGoal) add("OG")
            }
            val suffix = if (marks.isEmpty()) "" else " (${marks.joinToString(",")})"
            val team = scorer.team.ifBlank { "" }
            return listOf("Gol", team, name, minute).filter { it.isNotBlank() }.joinToString(" ") + suffix
        }
        val event = detail.keyEvents
            .filter { isGoalEvent(it) }
            .maxByOrNull { it.sequence }
            ?: return null
        val name = extractGoalName(event) ?: event.team
        val minute = FootballMatchEvents.formatMinute(event.clock).ifBlank { event.clock }
        val marks = buildList {
            if (isPenaltyEvent(event)) add("P")
            if (isOwnGoalEvent(event)) add("OG")
        }
        val suffix = if (marks.isEmpty()) "" else " (${marks.joinToString(",")})"
        return listOf("Gol", event.team, name, minute).filter { it.isNotBlank() }.joinToString(" ") + suffix
    }

    private fun latestRedCard(detail: FootballGameDetail): String? {
        val event = detail.keyEvents
            .filter { isRedCardEvent(it) }
            .maxByOrNull { it.sequence }
            ?: return null
        val name = extractCardName(event.text).ifBlank { event.team }
        val short = FootballMatchEvents.toShortName(name)
        val minute = FootballMatchEvents.formatMinute(event.clock).ifBlank { event.clock }
        return listOf("Merah", event.team, short, minute).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun latestPenalty(detail: FootballGameDetail): String? {
        val scorer = detail.goalScorers
            .filter { it.penalty }
            .maxByOrNull { FootballMatchEvents.minuteSortKey(it.minute) }
        if (scorer != null) {
            val name = scorer.shortName.ifBlank { FootballMatchEvents.toShortName(scorer.playerName) }
            val minute = FootballMatchEvents.formatMinute(scorer.minute).ifBlank { scorer.minute }
            return listOf("Penalti", scorer.team, name, minute).filter { it.isNotBlank() }.joinToString(" ")
        }
        val event = detail.keyEvents
            .filter { isPenaltyEvent(it) }
            .maxByOrNull { it.sequence }
            ?: return null
        val name = extractGoalName(event) ?: extractCardName(event.text).ifBlank { event.team }
        val minute = FootballMatchEvents.formatMinute(event.clock).ifBlank { event.clock }
        return listOf("Penalti", event.team, name, minute).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun isGoalEvent(ev: FootballKeyEvent): Boolean {
        val type = ev.type.lowercase(Locale.US)
        if (type.contains("shootout") || type.contains("cancel")) return false
        if (type.contains("own-goal") || type.contains("own_goal")) return true
        if (type.contains("penalty") && (type.contains("scored") || ev.scoringPlay)) return true
        if (type.startsWith("goal") || type.contains("goal---")) return true
        return ev.scoringPlay && (ev.text.contains("goal", ignoreCase = true) || type.contains("goal"))
    }

    private fun isOwnGoalEvent(ev: FootballKeyEvent): Boolean {
        val type = ev.type.lowercase(Locale.US)
        return type.contains("own-goal") || type.contains("own_goal") ||
            ev.text.contains("own goal", ignoreCase = true)
    }

    private fun isPenaltyEvent(ev: FootballKeyEvent): Boolean {
        val type = ev.type.lowercase(Locale.US)
        return type.contains("penalty") ||
            ev.text.contains("converts the penalty", ignoreCase = true) ||
            (ev.text.contains("penalty", ignoreCase = true) && ev.scoringPlay)
    }

    private fun isRedCardEvent(ev: FootballKeyEvent): Boolean {
        val type = ev.type.lowercase(Locale.US)
        if (type.contains("red-card") || type.contains("red_card") || type == "red") return true
        val text = ev.text.lowercase(Locale.US)
        return text.contains("red card") || text.contains("second yellow card")
    }

    private fun extractGoalName(ev: FootballKeyEvent): String? {
        val text = ev.text.trim()
        GOAL_SCORER_RE.find(text)?.groupValues?.getOrNull(1)?.trim()?.let { candidate ->
            val cleaned = candidate.substringAfterLast(". ").trim()
            if (cleaned.isNotBlank() && !cleaned.contains("Goal", ignoreCase = true)) {
                return FootballMatchEvents.toShortName(cleaned)
            }
        }
        return extractCardName(text).takeIf { it.isNotBlank() }?.let { FootballMatchEvents.toShortName(it) }
    }

    private fun extractCardName(text: String): String {
        val clean = text.trim()
        SECOND_YELLOW_RE.find(clean)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }?.let {
            return it.trimEnd('.')
        }
        CARD_NAME_RE.find(clean)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }?.let {
            return it
        }
        return ""
    }
}
