package com.pambayun.nbawidget.data

/**
 * Last-resort builder from facts already on the match card: score, goal-minute flow,
 * period/status, injury/extra time, and winner/draw. Never repeats the raw scorer list.
 */
class DeterministicMatchNarrativeBuilder : MatchNarrativeProvider {
    override val id: String = "deterministic"

    override suspend fun load(request: MatchNarrativeRequest): MatchNarrative? {
        return build(request)
    }

    fun build(request: MatchNarrativeRequest): MatchNarrative {
        val detail = request.resolvedDetail
        val status = FeedStatusHelper.normalizeStatus(detail?.status ?: request.status)
        val homeScore = (detail?.home?.score ?: request.homeScore).ifBlank { "0" }
        val awayScore = (detail?.away?.score ?: request.awayScore).ifBlank { "0" }
        val clock = detail?.matchClock?.ifBlank { detail.statusText } ?: request.statusText
        val blocks = mutableListOf<MatchNarrativeBlock>()

        opening(request, detail, status, homeScore, awayScore)?.let { blocks.add(it) }
        turning(request, detail)?.let { blocks.add(it) }
        pressure(detail, clock, status)?.let { blocks.add(it) }
        outcome(request, detail, status, homeScore, awayScore, clock)?.let { blocks.add(it) }

        if (blocks.isEmpty()) {
            blocks.add(
                MatchNarrativeBlock(
                    MatchNarrativeBlockId.OUTCOME,
                    "${request.homeName} $homeScore-$awayScore ${request.awayName}."
                )
            )
        }
        return MatchNarrative(
            eventId = request.eventId,
            source = id,
            signature = request.signature(),
            verified = true,
            blocks = blocks.take(4),
            evidenceCorpus = listOf(
                request.homeName, request.awayName, homeScore, awayScore, status, clock,
                detail?.keyEvents.orEmpty().joinToString(" ") { "${it.type} ${it.text}" }
            ).joinToString(" ")
        )
    }

    private fun opening(
        request: MatchNarrativeRequest,
        detail: FootballGameDetail?,
        status: String,
        homeScore: String,
        awayScore: String
    ): MatchNarrativeBlock? {
        if (status == FeedStatusHelper.STATUS_PRE) {
            val venue = request.venue.ifBlank { detail?.venue.orEmpty() }
            val where = if (venue.isNotBlank()) " di $venue" else ""
            return MatchNarrativeBlock(
                MatchNarrativeBlockId.OPENING,
                "${request.homeName} vs ${request.awayName}$where belum dimulai."
            )
        }
        val changes = scoreChanges(request, detail)
        val first = changes.firstOrNull()
        val text = if (first != null) {
            val leader = if (first.home > first.away) request.homeName else request.awayName
            "$leader membuka keunggulan pada ${first.minute} (${first.home}-${first.away})."
        } else {
            "${request.homeName} $homeScore-$awayScore ${request.awayName} tanpa gol tercatat di umpan data."
        }
        return MatchNarrativeBlock(MatchNarrativeBlockId.OPENING, text)
    }

    private fun turning(
        request: MatchNarrativeRequest,
        detail: FootballGameDetail?
    ): MatchNarrativeBlock? {
        val changes = scoreChanges(request, detail)
        if (changes.size < 2) return null
        val equalizer = changes.firstOrNull { it.home == it.away && it.home > 0 }
        var homeTrailed = false
        var awayTrailed = false
        changes.forEach {
            if (it.home < it.away) homeTrailed = true
            if (it.away < it.home) awayTrailed = true
        }
        val last = changes.last()
        val text = when {
            homeTrailed && last.home > last.away ->
                "${request.homeName} merespons dan membalikkan skor menjadi ${last.home}-${last.away} pada ${last.minute}."
            awayTrailed && last.away > last.home ->
                "${request.awayName} merespons dan membalikkan skor menjadi ${last.away}-${last.home} pada ${last.minute}."
            equalizer != null ->
                "Ada titik balik saat skor menjadi imbang ${equalizer.home}-${equalizer.away} pada ${equalizer.minute}."
            else -> {
                val second = changes[1]
                "Setelah gol pembuka, skor bergerak menjadi ${second.home}-${second.away} pada ${second.minute}."
            }
        }
        return MatchNarrativeBlock(MatchNarrativeBlockId.TURNING_POINT, text)
    }

    private fun pressure(
        detail: FootballGameDetail?,
        clock: String,
        status: String
    ): MatchNarrativeBlock? {
        if (detail == null || status == FeedStatusHelper.STATUS_PRE) return null
        val parts = mutableListOf<String>()
        val red = detail.keyEvents.firstOrNull { ev ->
            val blob = "${ev.type} ${ev.text}".lowercase()
            blob.contains("red-card") || blob.contains("red card") || blob.contains("second yellow")
        }
        if (red != null) {
            val minute = FootballMatchEvents.formatMinute(red.clock).ifBlank { red.clock }
            parts.add("Kartu merah tercatat pada $minute.")
        }
        val homePoss = detail.homeStats.possession.takeIf { it.isNotBlank() && it != "-" }
        val awayPoss = detail.awayStats.possession.takeIf { it.isNotBlank() && it != "-" }
        val homeSot = detail.homeStats.shotsOnTarget.takeIf { it.isNotBlank() && it != "-" }
        val awaySot = detail.awayStats.shotsOnTarget.takeIf { it.isNotBlank() && it != "-" }
        if (homePoss != null && awayPoss != null) {
            parts.add("Penguasaan bola $homePoss-$awayPoss.")
        } else if (homeSot != null && awaySot != null) {
            parts.add("Tembakan tepat sasaran $homeSot-$awaySot.")
        }
        if (clock.contains("+")) {
            parts.add("Laga memasuki injury time hingga $clock.")
        }
        if (parts.isEmpty()) return null
        return MatchNarrativeBlock(MatchNarrativeBlockId.PRESSURE, parts.take(2).joinToString(" "))
    }

    private fun outcome(
        request: MatchNarrativeRequest,
        detail: FootballGameDetail?,
        status: String,
        homeScore: String,
        awayScore: String,
        clock: String
    ): MatchNarrativeBlock? {
        if (status == FeedStatusHelper.STATUS_PRE) return null
        val home = homeScore.toIntOrNull() ?: 0
        val away = awayScore.toIntOrNull() ?: 0
        val result = when {
            status == FeedStatusHelper.STATUS_FINAL && home > away ->
                "${request.homeName} menutup laga dengan kemenangan $homeScore-$awayScore."
            status == FeedStatusHelper.STATUS_FINAL && away > home ->
                "${request.awayName} menutup laga dengan kemenangan $awayScore-$homeScore."
            status == FeedStatusHelper.STATUS_FINAL ->
                "Laga berakhir imbang $homeScore-$awayScore."
            else ->
                "Skor berjalan $homeScore-$awayScore${if (clock.isNotBlank()) " pada $clock" else ""}."
        }
        val extra = when {
            clock.startsWith("120") || clock.contains("ET", ignoreCase = true) ->
                "Hasil dicapai setelah extra time."
            detail?.penHome != null && detail.penAway != null ->
                "Adu penalti ${detail.penHome}-${detail.penAway}."
            else -> null
        }
        return MatchNarrativeBlock(
            MatchNarrativeBlockId.OUTCOME,
            listOfNotNull(result, extra).joinToString(" ")
        )
    }

    private fun scoreChanges(
        request: MatchNarrativeRequest,
        detail: FootballGameDetail?
    ): List<ScoreTick> {
        val goals = detail?.goalScorers.orEmpty().sortedBy { FootballMatchEvents.minuteSortKey(it.minute) }
        if (goals.isEmpty()) return emptyList()
        var home = 0
        var away = 0
        return goals.map { goal ->
            if (goal.team.equals(request.homeCode, true) ||
                goal.team.equals(detail?.home?.code.orEmpty(), true)
            ) home += 1 else away += 1
            ScoreTick(
                minute = FootballMatchEvents.formatMinute(goal.minute).ifBlank { goal.minute },
                home = home,
                away = away
            )
        }
    }

    private data class ScoreTick(val minute: String, val home: Int, val away: Int)
}
