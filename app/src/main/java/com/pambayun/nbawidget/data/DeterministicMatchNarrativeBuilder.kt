package com.pambayun.nbawidget.data

/**
 * Last-resort builder from facts already on the match card: score, goal-minute flow,
 * cards, status, and cached standings. Always emits four balanced Indonesian blocks
 * and never invents players, assists, stats, or ranks that are absent from the payload.
 */
class DeterministicMatchNarrativeBuilder : MatchNarrativeProvider {
    override val id: String = "deterministic"

    override suspend fun load(request: MatchNarrativeRequest): MatchNarrative? {
        return build(request)
    }

    fun build(request: MatchNarrativeRequest): MatchNarrative {
        val facts = MatchNarrativeFacts.from(request)
        val blocks = listOf(
            MatchNarrativeBlock(MatchNarrativeBlockId.OPENING, MatchNarrativeCopy.opening(request, facts)),
            MatchNarrativeBlock(MatchNarrativeBlockId.TURNING_POINT, MatchNarrativeCopy.tactical(request, facts)),
            MatchNarrativeBlock(MatchNarrativeBlockId.PRESSURE, MatchNarrativeCopy.crucial(request, facts)),
            MatchNarrativeBlock(MatchNarrativeBlockId.OUTCOME, MatchNarrativeCopy.outcome(request, facts))
        )
        return MatchNarrative(
            eventId = request.eventId,
            source = id,
            signature = request.signature(),
            verified = true,
            blocks = blocks,
            evidenceCorpus = facts.corpus(request)
        )
    }
}

internal data class MatchNarrativeGoalTick(
    val minute: String,
    val homeAfter: Int,
    val awayAfter: Int,
    val homeGoal: Boolean,
    val firstHalf: Boolean,
    val late: Boolean
)

internal data class MatchNarrativeCardTick(
    val who: String,
    val teamLabel: String,
    val minute: String
)

internal class MatchNarrativeFacts(
    val detail: FootballGameDetail?,
    val status: String,
    val homeScore: String,
    val awayScore: String,
    val clock: String,
    val statusLabel: String,
    val goals: List<MatchNarrativeGoalTick>,
    val redCards: List<MatchNarrativeCardTick>,
    val yellowCards: List<MatchNarrativeCardTick>,
    val homePoss: String?,
    val awayPoss: String?,
    val homeSot: String?,
    val awaySot: String?,
    val homeShots: String?,
    val awayShots: String?,
    val homeSaves: String?,
    val awaySaves: String?,
    val homeRank: Int?,
    val awayRank: Int?,
    val winningGoal: MatchNarrativeGoalTick?
) {
    fun rankLine(request: MatchNarrativeRequest): String? {
        if (homeRank == null && awayRank == null) return null
        val parts = mutableListOf<String>()
        if (homeRank != null) parts.add("${request.homeName} peringkat $homeRank")
        if (awayRank != null) parts.add("${request.awayName} peringkat $awayRank")
        return parts.joinToString(", ") + "."
    }

    fun homeGoals(): Int = goals.count { it.homeGoal }

    fun awayGoals(): Int = goals.count { !it.homeGoal }

    fun bothTeamsScored(): Boolean = homeGoals() > 0 && awayGoals() > 0

    fun isDraw(): Boolean {
        val home = homeScore.toIntOrNull() ?: 0
        val away = awayScore.toIntOrNull() ?: 0
        return home == away
    }

    fun isScoreless(): Boolean {
        val home = homeScore.toIntOrNull() ?: 0
        val away = awayScore.toIntOrNull() ?: 0
        return home == 0 && away == 0
    }

    fun competitionStage(): String? {
        val d = detail ?: return null
        val bits = listOf(
            FootballCompetitionLabels.roundCaption(d.knockoutStage, d.leagueKey, d.leagueName),
            FootballCompetitionLabels.roundCaption(d.round, d.leagueKey, d.leagueName),
            d.leg?.let { "Leg $it" }.orEmpty()
        )
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        if (bits.isEmpty()) return null
        val agg = if (d.aggHome != null && d.aggAway != null) " Agregat ${d.aggHome}-${d.aggAway}." else ""
        return "Fase kompetisi: ${bits.joinToString(" • ")}.$agg"
    }

    fun corpus(request: MatchNarrativeRequest): String {
        return listOf(
            request.homeName, request.awayName, homeScore, awayScore, status, clock,
            detail?.keyEvents.orEmpty().joinToString(" ") { "${it.type} ${it.text}" },
            homeRank?.let { "peringkat klasemen $it" }.orEmpty(),
            awayRank?.let { "peringkat klasemen $it" }.orEmpty()
        ).joinToString(" ")
    }

    companion object {
        fun from(request: MatchNarrativeRequest): MatchNarrativeFacts {
            val detail = request.resolvedDetail
            val status = FeedStatusHelper.normalizeStatus(detail?.status ?: request.status)
            val homeScore = (detail?.home?.score ?: request.homeScore).ifBlank { "0" }
            val awayScore = (detail?.away?.score ?: request.awayScore).ifBlank { "0" }
            val clock = detail?.matchClock?.ifBlank { detail.statusText } ?: request.statusText
            val goals = scoreChanges(request, detail)
            val ranks = loadRanks(request)
            return MatchNarrativeFacts(
                detail = detail,
                status = status,
                homeScore = homeScore,
                awayScore = awayScore,
                clock = clock,
                statusLabel = clock.ifBlank { status },
                goals = goals,
                redCards = cards(request, detail, red = true),
                yellowCards = cards(request, detail, red = false),
                homePoss = usable(detail?.homeStats?.possession),
                awayPoss = usable(detail?.awayStats?.possession),
                homeSot = usable(detail?.homeStats?.shotsOnTarget),
                awaySot = usable(detail?.awayStats?.shotsOnTarget),
                homeShots = usable(detail?.homeStats?.shots),
                awayShots = usable(detail?.awayStats?.shots),
                homeSaves = usable(detail?.homeStats?.saves),
                awaySaves = usable(detail?.awayStats?.saves),
                homeRank = ranks.first,
                awayRank = ranks.second,
                winningGoal = winningGoal(goals, homeScore, awayScore, status)
            )
        }

        private fun scoreChanges(
            request: MatchNarrativeRequest,
            detail: FootballGameDetail?
        ): List<MatchNarrativeGoalTick> {
            val goals = detail?.goalScorers.orEmpty().sortedBy { FootballMatchEvents.minuteSortKey(it.minute) }
            if (goals.isEmpty()) return emptyList()
            var home = 0
            var away = 0
            return goals.map { goal ->
                val homeGoal = goal.team.equals(request.homeCode, true) ||
                    goal.team.equals(detail?.home?.code.orEmpty(), true)
                if (homeGoal) home += 1 else away += 1
                val minute = FootballMatchEvents.formatMinute(goal.minute).ifBlank { goal.minute }
                val key = FootballMatchEvents.minuteSortKey(goal.minute)
                MatchNarrativeGoalTick(
                    minute = minute,
                    homeAfter = home,
                    awayAfter = away,
                    homeGoal = homeGoal,
                    firstHalf = key <= 45 * 100 + 15,
                    late = key >= 80 * 100
                )
            }
        }

        private fun winningGoal(
            goals: List<MatchNarrativeGoalTick>,
            homeScore: String,
            awayScore: String,
            status: String
        ): MatchNarrativeGoalTick? {
            if (status != FeedStatusHelper.STATUS_FINAL) return null
            val home = homeScore.toIntOrNull() ?: 0
            val away = awayScore.toIntOrNull() ?: 0
            if (home == away || goals.isEmpty()) return null
            val winnerHome = home > away
            return goals.lastOrNull { tick ->
                tick.homeGoal == winnerHome && (
                    (winnerHome && tick.homeAfter > tick.awayAfter && tick.homeAfter - 1 <= tick.awayAfter) ||
                        (!winnerHome && tick.awayAfter > tick.homeAfter && tick.awayAfter - 1 <= tick.homeAfter)
                    )
            } ?: goals.lastOrNull { it.homeGoal == winnerHome }
        }

        private fun cards(
            request: MatchNarrativeRequest,
            detail: FootballGameDetail?,
            red: Boolean
        ): List<MatchNarrativeCardTick> {
            val events = detail?.keyEvents.orEmpty()
            return events.mapNotNull { ev ->
                val blob = "${ev.type} ${ev.text}".lowercase()
                val isRed = blob.contains("red-card") || blob.contains("red card") || blob.contains("second yellow")
                val isYellow = blob.contains("yellow-card") || blob.contains("yellow card")
                if (red && !isRed) return@mapNotNull null
                if (!red && (!isYellow || isRed)) return@mapNotNull null
                val who = PERSON_RE.find(ev.text.trim())?.groupValues?.getOrNull(1)?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: teamLabel(request, ev.team)
                MatchNarrativeCardTick(
                    who = who,
                    teamLabel = teamLabel(request, ev.team),
                    minute = FootballMatchEvents.formatMinute(ev.clock).ifBlank { ev.clock.ifBlank { "?" } }
                )
            }
        }

        private fun loadRanks(request: MatchNarrativeRequest): Pair<Int?, Int?> {
            val key = request.resolvedDetail?.leagueKey?.ifBlank { request.leagueKey } ?: request.leagueKey
            val normalized = key.trim().lowercase()
            if (normalized == "uel" || normalized.contains("europa")) return null to null
            val league = FootballLeague.fromKey(normalized)
            val feed = runCatching {
                FootballRepository.loadCachedStandings(request.context.applicationContext, league)
            }.getOrNull()
            return findRank(feed, request.homeCode, request.homeName) to
                findRank(feed, request.awayCode, request.awayName)
        }

        private fun findRank(feed: FootballStandingsFeed?, code: String, name: String): Int? {
            val entries = feed?.groups.orEmpty().flatMap { it.entries }
            val match = entries.firstOrNull { entry ->
                entry.team.code.equals(code, true) ||
                    FootballMatchEvents.namesMatch(entry.team.name, name) ||
                    FootballMatchEvents.namesMatch(entry.team.shortName, name)
            }
            return match?.rank?.takeIf { it > 0 }
        }

        private fun teamLabel(request: MatchNarrativeRequest, code: String): String {
            return when {
                code.equals(request.homeCode, true) -> request.homeName
                code.equals(request.awayCode, true) -> request.awayName
                else -> code.ifBlank { "salah satu tim" }
            }
        }

        private fun usable(raw: String?): String? {
            val value = raw?.trim().orEmpty()
            return value.takeIf { it.isNotBlank() && it != "-" }
        }

        private val PERSON_RE = Regex("""^(.+?)\s+\(""")
    }
}
