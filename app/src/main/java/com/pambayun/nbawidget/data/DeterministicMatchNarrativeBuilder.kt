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
            MatchNarrativeBlock(MatchNarrativeBlockId.OPENING, opening(request, facts)),
            MatchNarrativeBlock(MatchNarrativeBlockId.TURNING_POINT, tactical(request, facts)),
            MatchNarrativeBlock(MatchNarrativeBlockId.PRESSURE, crucial(request, facts)),
            MatchNarrativeBlock(MatchNarrativeBlockId.OUTCOME, outcome(request, facts))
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

    private fun opening(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String {
        if (facts.status == FeedStatusHelper.STATUS_PRE) {
            val venue = request.venue.ifBlank { facts.detail?.venue.orEmpty() }
            val where = if (venue.isNotBlank()) " di $venue" else ""
            return "${request.homeName} vs ${request.awayName}$where belum dimulai. Belum ada gol pembuka atau momentum babak pertama yang tercatat."
        }
        val firstHalf = facts.goals.filter { it.firstHalf }
        val first = facts.goals.firstOrNull()
        val parts = mutableListOf<String>()
        if (first != null) {
            val leader = if (first.homeAfter > first.awayAfter) request.homeName else request.awayName
            parts.add("$leader mencetak gol pembuka pada ${first.minute} (${first.homeAfter}-${first.awayAfter}).")
        } else {
            parts.add("Tidak ada gol pembuka yang tercatat di umpan data.")
        }
        val homeFh = firstHalf.count { it.homeGoal }
        val awayFh = firstHalf.count { !it.homeGoal }
        when {
            homeFh > 0 && awayFh > 0 ->
                parts.add("Babak pertama mencatat gol dari kedua tim: ${request.homeName} $homeFh, ${request.awayName} $awayFh.")
            homeFh > 0 && first?.homeGoal == true && facts.goals.any { !it.homeGoal } ->
                parts.add("${request.awayName} merespons setelah tertinggal, sementara ${request.homeName} sempat unggul lebih dulu.")
            awayFh > 0 && first?.homeGoal == false && facts.goals.any { it.homeGoal } ->
                parts.add("${request.homeName} merespons setelah tertinggal, sementara ${request.awayName} sempat unggul lebih dulu.")
            homeFh > 0 && awayFh == 0 ->
                parts.add("${request.homeName} menguasai momentum awal; ${request.awayName} belum membalas dengan gol di babak pertama.")
            awayFh > 0 && homeFh == 0 ->
                parts.add("${request.awayName} menguasai momentum awal; ${request.homeName} belum membalas dengan gol di babak pertama.")
            facts.goals.isNotEmpty() ->
                parts.add("Gol tercatat setelah turun minum; babak pertama tidak menyisakan gol di umpan data.")
            else ->
                parts.add("Kedua tim belum mencatatkan gol; momentum awal hanya bisa dibaca dari skor ${facts.homeScore}-${facts.awayScore}.")
        }
        return parts.joinToString(" ")
    }

    private fun tactical(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String {
        if (facts.status == FeedStatusHelper.STATUS_PRE) {
            return "Duel taktis ${request.homeName} dan ${request.awayName} belum berjalan. Pola permainan dan peluang emas belum tersedia sebelum kick-off."
        }
        val parts = mutableListOf<String>()
        val homePoss = facts.homePoss
        val awayPoss = facts.awayPoss
        if (homePoss != null && awayPoss != null) {
            val homeVal = homePoss.filter { it.isDigit() || it == '.' }.toDoubleOrNull()
            val awayVal = awayPoss.filter { it.isDigit() || it == '.' }.toDoubleOrNull()
            val pattern = when {
                homeVal != null && awayVal != null && homeVal >= awayVal + 8 ->
                    "${request.homeName} lebih banyak menguasai bola"
                homeVal != null && awayVal != null && awayVal >= homeVal + 8 ->
                    "${request.awayName} lebih banyak menguasai bola"
                else -> "Penguasaan bola relatif berimbang"
            }
            parts.add("$pattern ($homePoss untuk ${request.homeName}, $awayPoss untuk ${request.awayName}).")
        }
        val homeSot = facts.homeSot
        val awaySot = facts.awaySot
        if (homeSot != null && awaySot != null) {
            parts.add("Tembakan tepat sasaran ${request.homeName} $homeSot dan ${request.awayName} $awaySot.")
        }
        val homeShots = facts.homeShots
        val awayShots = facts.awayShots
        if (homeSot == null && awaySot == null && homeShots != null && awayShots != null) {
            parts.add("Total tembakan ${request.homeName} $homeShots dan ${request.awayName} $awayShots.")
        }
        val homeGoals = facts.goals.count { it.homeGoal }
        val awayGoals = facts.goals.count { !it.homeGoal }
        if (homeGoals > 0 && awayGoals > 0) {
            parts.add("Ancaman berjalan dua arah: ${request.homeName} $homeGoals gol, ${request.awayName} $awayGoals gol.")
        } else if (homeGoals > 0) {
            parts.add("${request.homeName} lebih berbahaya di papan skor; ${request.awayName} belum mencetak gol.")
        } else if (awayGoals > 0) {
            parts.add("${request.awayName} lebih berbahaya di papan skor; ${request.homeName} belum mencetak gol.")
        }
        if (parts.isEmpty()) {
            parts.add(
                "Umpan data belum memuat penguasaan bola atau tembakan. Duel ${request.homeName} vs ${request.awayName} hanya tercatat lewat skor ${facts.homeScore}-${facts.awayScore}."
            )
        }
        return parts.take(3).joinToString(" ")
    }

    private fun crucial(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String {
        if (facts.status == FeedStatusHelper.STATUS_PRE) {
            return "Belum ada momen krusial, kartu, atau gol penentu karena laga belum dimulai."
        }
        val parts = mutableListOf<String>()
        facts.redCards.take(2).forEach { card ->
            parts.add("Kartu merah untuk ${card.who} (${card.teamLabel}) pada ${card.minute}.")
        }
        if (facts.redCards.isEmpty()) {
            facts.yellowCards.take(2).forEach { card ->
                parts.add("Kartu kuning untuk ${card.who} (${card.teamLabel}) pada ${card.minute}.")
            }
        }
        val homeSaves = facts.homeSaves
        val awaySaves = facts.awaySaves
        if (homeSaves != null && awaySaves != null) {
            parts.add("Penyelamatan kiper tercatat ${request.homeName} $homeSaves dan ${request.awayName} $awaySaves.")
        }
        val winner = facts.winningGoal
        if (winner != null && facts.status == FeedStatusHelper.STATUS_FINAL) {
            val team = if (winner.homeGoal) request.homeName else request.awayName
            parts.add("Gol penentu $team datang pada ${winner.minute}.")
        }
        val late = facts.goals.lastOrNull { it.late }
        if (late != null) {
            val team = if (late.homeGoal) request.homeName else request.awayName
            parts.add("Drama menit akhir: gol $team pada ${late.minute}.")
        }
        if (facts.clock.contains("+")) {
            parts.add("Laga memasuki injury time hingga ${facts.clock}.")
        }
        if (parts.isEmpty()) {
            parts.add(
                "Tidak ada kartu, penyelamatan, atau gol menit akhir yang tercatat. Status ${facts.statusLabel} dengan skor ${facts.homeScore}-${facts.awayScore}."
            )
        }
        return parts.take(3).joinToString(" ")
    }

    private fun outcome(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String {
        if (facts.status == FeedStatusHelper.STATUS_PRE) {
            val ranks = facts.rankLine(request)
            return if (ranks != null) {
                "Laga belum dimulai. Konteks klasemen saat ini: $ranks"
            } else {
                "Laga ${request.homeName} vs ${request.awayName} belum dimulai; dampak klasemen belum bisa dihitung."
            }
        }
        val home = facts.homeScore.toIntOrNull() ?: 0
        val away = facts.awayScore.toIntOrNull() ?: 0
        val result = when {
            facts.status == FeedStatusHelper.STATUS_FINAL && home > away ->
                "${request.homeName} menutup laga dengan kemenangan ${facts.homeScore}-${facts.awayScore} atas ${request.awayName}."
            facts.status == FeedStatusHelper.STATUS_FINAL && away > home ->
                "${request.awayName} menutup laga dengan kemenangan ${facts.awayScore}-${facts.homeScore} atas ${request.homeName}."
            facts.status == FeedStatusHelper.STATUS_FINAL ->
                "Laga berakhir imbang ${facts.homeScore}-${facts.awayScore}; kedua tim berbagi hasil."
            else ->
                "Skor berjalan ${facts.homeScore}-${facts.awayScore}${if (facts.clock.isNotBlank()) " pada ${facts.clock}" else ""}."
        }
        val extra = mutableListOf(result)
        when {
            facts.clock.startsWith("120") || facts.clock.contains("ET", ignoreCase = true) ->
                extra.add("Hasil dicapai setelah extra time.")
            facts.detail?.penHome != null && facts.detail.penAway != null ->
                extra.add("Adu penalti ${facts.detail.penHome}-${facts.detail.penAway}.")
        }
        val stage = facts.competitionStage()
        if (stage != null) extra.add(stage)
        val ranks = facts.rankLine(request)
        extra.add(
            ranks ?: "Posisi klasemen kedua tim belum tersedia di cache, jadi dampak tabel tidak disebutkan."
        )
        return extra.joinToString(" ")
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

    fun competitionStage(): String? {
        val d = detail ?: return null
        val bits = listOf(d.knockoutStage, d.round, d.leg?.let { "leg $it" }.orEmpty())
            .map { it.trim() }
            .filter { it.isNotBlank() }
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
