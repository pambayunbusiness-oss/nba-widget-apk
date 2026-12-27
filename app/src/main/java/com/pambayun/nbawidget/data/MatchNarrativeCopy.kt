package com.pambayun.nbawidget.data

/**
 * Editorial Indonesian copy for the four Share Match Card narrative blocks.
 * Uses only facts already present on the match payload and never dumps the
 * raw scorer list that already appears under PENCETAK GOL.
 */
internal object MatchNarrativeCopy {

    fun opening(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String {
        if (facts.status == FeedStatusHelper.STATUS_PRE) {
            val venue = request.venue.ifBlank { facts.detail?.venue.orEmpty() }
            val where = if (venue.isNotBlank()) " di $venue" else ""
            return "${request.homeName} dan ${request.awayName} belum memulai laga$where. Babak pertama masih menunggu kick-off."
        }
        val firstHalf = facts.goals.filter { it.firstHalf }
        val lastFh = firstHalf.lastOrNull()
        val homeFh = firstHalf.count { it.homeGoal }
        val awayFh = firstHalf.count { !it.homeGoal }
        val parts = mutableListOf<String>()
        when {
            lastFh == null && facts.goals.isEmpty() && facts.isScoreless() ->
                parts.add(
                    "Babak pertama berjalan ketat tanpa gol. ${request.homeName} dan ${request.awayName} saling menjaga, dan skor tetap imbang."
                )
            lastFh == null && facts.goals.isNotEmpty() ->
                parts.add(
                    "Babak pertama tertutup tanpa gol. ${request.homeName} dan ${request.awayName} baru saling menghukum setelah turun minum."
                )
            lastFh == null ->
                parts.add(
                    "Babak pertama belum menyisakan gol. ${request.homeName} dan ${request.awayName} masih mencari celah masing-masing."
                )
            homeFh > 0 && awayFh > 0 ->
                parts.add(
                    "Babak pertama sudah hidup karena ${request.homeName} dan ${request.awayName} sama-sama mencetak gol. Skor turun minum ${lastFh.homeAfter}-${lastFh.awayAfter}."
                )
            homeFh > 0 ->
                parts.add(
                    "${request.homeName} lebih dulu menekan dan unggul di babak pertama. ${request.awayName} tetap mencari gol balasan hingga turun minum."
                )
            else ->
                parts.add(
                    "${request.awayName} lebih dulu menekan dan unggul di babak pertama. ${request.homeName} sebagai tuan rumah tetap mencari jalan untuk menyamakan skor."
                )
        }
        if (facts.isDraw() && homeFh > 0 && awayFh > 0) {
            parts.add("Sejak awal, laga sudah bernuansa saling membalas.")
        } else if (facts.isScoreless() && facts.status == FeedStatusHelper.STATUS_FINAL) {
            parts.add("Kedua tim gagal menembus pertahanan lawan sejak babak pembuka.")
        }
        return parts.joinToString(" ")
    }

    fun tactical(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String {
        if (facts.status == FeedStatusHelper.STATUS_PRE) {
            return "Duel taktis ${request.homeName} dan ${request.awayName} belum berjalan. Pola permainan kedua tim baru terbaca setelah kick-off."
        }
        val parts = mutableListOf<String>()
        val possession = possessionSentence(request, facts)
        if (possession != null) parts.add(possession)
        val chance = chanceSentence(request, facts)
        if (chance != null) parts.add(chance)
        when {
            facts.isScoreless() ->
                parts.add(
                    "Kedua tim saling menekan tanpa mampu menembus pertahanan. Duel lebih banyak terjadi di lini tengah."
                )
            facts.bothTeamsScored() && facts.isDraw() ->
                parts.add(
                    "Laga berjalan saling membalas: setiap kali satu tim unggul, ${request.homeName} maupun ${request.awayName} segera merespons."
                )
            facts.bothTeamsScored() ->
                parts.add(
                    "Ancaman datang dari dua arah. ${request.homeName} dan ${request.awayName} sama-sama mampu menembus pertahanan lawan."
                )
            facts.homeGoals() > 0 ->
                parts.add(
                    "${request.homeName} lebih tajam di kotak penalti, sementara ${request.awayName} masih mencari ritme serangan."
                )
            facts.awayGoals() > 0 ->
                parts.add(
                    "${request.awayName} lebih tajam di kotak penalti, sementara ${request.homeName} masih mencari ritme serangan."
                )
        }
        if (parts.isEmpty()) {
            parts.add(
                "Jalannya laga melibatkan ${request.homeName} dan ${request.awayName} dari awal hingga akhir, dengan skor ${facts.homeScore}-${facts.awayScore} sebagai penanda duel."
            )
        }
        return parts.take(3).joinToString(" ")
    }

    fun crucial(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String {
        if (facts.status == FeedStatusHelper.STATUS_PRE) {
            return "Belum ada momen krusial karena ${request.homeName} vs ${request.awayName} belum dimulai."
        }
        val parts = mutableListOf<String>()
        facts.redCards.take(2).forEach { card ->
            parts.add("Kartu merah untuk ${card.who} (${card.teamLabel}) pada ${card.minute} mengubah keseimbangan laga.")
        }
        if (facts.redCards.isEmpty()) {
            val homeYellow = facts.yellowCards.firstOrNull { it.teamLabel == request.homeName }
            val awayYellow = facts.yellowCards.firstOrNull { it.teamLabel == request.awayName }
            if (homeYellow != null && awayYellow != null) {
                parts.add("Kedua tim sama-sama menerima kartu kuning, tanda duel yang berjalan keras.")
            } else {
                facts.yellowCards.take(1).forEach { card ->
                    parts.add("Kartu kuning untuk ${card.who} (${card.teamLabel}) pada ${card.minute}.")
                }
            }
        }
        saveSentence(request, facts)?.let { parts.add(it) }
        missedChanceSentence(request, facts)?.let { parts.add(it) }
        if (!facts.isDraw()) {
            val winner = facts.winningGoal
            if (winner != null && facts.status == FeedStatusHelper.STATUS_FINAL) {
                val team = if (winner.homeGoal) request.homeName else request.awayName
                val other = if (winner.homeGoal) request.awayName else request.homeName
                parts.add("Gol penentu $team datang pada ${winner.minute}, sementara $other tetap menekan hingga akhir.")
            }
        } else if (facts.goals.any { it.late }) {
            parts.add("Menit akhir tetap menegangkan karena kedua tim masih berburu gol kemenangan.")
        }
        val late = facts.goals.lastOrNull { it.late }
        if (late != null && !facts.isDraw()) {
            val team = if (late.homeGoal) request.homeName else request.awayName
            parts.add("Drama menit akhir melibatkan gol $team pada ${late.minute}.")
        }
        if (facts.clock.contains("+")) {
            parts.add("Laga memasuki injury time hingga ${facts.clock}.")
        }
        if (parts.isEmpty()) {
            parts.add(
                if (facts.isDraw()) {
                    "Tidak ada kartu merah yang tercatat. ${request.homeName} dan ${request.awayName} sama-sama menjaga peluang hingga peluit akhir."
                } else {
                    "Momen krusial terbaca dari jalannya skor ${facts.homeScore}-${facts.awayScore}, dengan kontribusi kedua tim hingga ${facts.statusLabel}."
                }
            )
        }
        return parts.take(3).joinToString(" ")
    }

    fun outcome(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String {
        val competition = FootballCompetitionLabels.shareLabel(
            request.resolvedDetail?.leagueKey?.ifBlank { request.leagueKey } ?: request.leagueKey,
            request.resolvedDetail?.leagueName.orEmpty(),
            request.resolvedDetail?.round.orEmpty()
        )
        if (facts.status == FeedStatusHelper.STATUS_PRE) {
            val ranks = facts.rankLine(request)
            return if (ranks != null) {
                "Laga belum dimulai. Konteks $competition saat ini: $ranks"
            } else {
                "Laga ${request.homeName} vs ${request.awayName} belum dimulai. Konteks kompetisi: $competition."
            }
        }
        val home = facts.homeScore.toIntOrNull() ?: 0
        val away = facts.awayScore.toIntOrNull() ?: 0
        val extra = mutableListOf<String>()
        when {
            facts.status == FeedStatusHelper.STATUS_FINAL && home > away ->
                extra.add(
                    "${request.homeName} menutup laga dengan kemenangan ${facts.homeScore}-${facts.awayScore}. ${request.awayName} tetap memberi perlawanan hingga akhir, meski poin penuh jatuh ke tuan rumah."
                )
            facts.status == FeedStatusHelper.STATUS_FINAL && away > home ->
                extra.add(
                    "${request.awayName} menutup laga dengan kemenangan ${facts.awayScore}-${facts.homeScore}. ${request.homeName} tetap terlibat hingga peluit akhir, meski kemenangan milik tim tamu."
                )
            facts.status == FeedStatusHelper.STATUS_FINAL && facts.isScoreless() ->
                extra.add(
                    "Laga berakhir 0-0. Kebuntuan bertahan membuat ${request.homeName} dan ${request.awayName} sama-sama pulang dengan satu poin."
                )
            facts.status == FeedStatusHelper.STATUS_FINAL ->
                extra.add(
                    "Laga berakhir imbang ${facts.homeScore}-${facts.awayScore}. ${request.homeName} dan ${request.awayName} berbagi poin setelah saling menekan dan gagal mengunci kemenangan."
                )
            else ->
                extra.add(
                    "Skor berjalan ${facts.homeScore}-${facts.awayScore}${if (facts.clock.isNotBlank()) " pada ${facts.clock}" else ""}. Kedua tim masih punya andil dalam sisa laga."
                )
        }
        when {
            facts.clock.startsWith("120") || facts.clock.contains("ET", ignoreCase = true) ->
                extra.add("Hasil dicapai setelah extra time.")
            facts.detail?.penHome != null && facts.detail.penAway != null ->
                extra.add("Adu penalti ${facts.detail.penHome}-${facts.detail.penAway}.")
        }
        facts.competitionStage()?.let { extra.add(it) }
        facts.rankLine(request)?.let { extra.add(it) }
            ?: extra.add("Konteks kompetisi: $competition.")
        return extra.joinToString(" ")
    }

    private fun possessionSentence(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String? {
        val homeVal = numeric(facts.homePoss) ?: return null
        val awayVal = numeric(facts.awayPoss) ?: return null
        return when {
            homeVal >= awayVal + 8 ->
                "${request.homeName} lebih banyak memegang bola, sementara ${request.awayName} lebih mengandalkan transisi."
            awayVal >= homeVal + 8 ->
                "${request.awayName} lebih banyak memegang bola, sementara ${request.homeName} lebih mengandalkan transisi."
            else ->
                "Penguasaan bola relatif berimbang, dan duel di lini tengah berjalan ketat."
        }
    }

    private fun chanceSentence(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String? {
        val homeSot = numeric(facts.homeSot)
        val awaySot = numeric(facts.awaySot)
        if (homeSot != null && awaySot != null) {
            return when {
                homeSot >= awaySot + 2 ->
                    "${request.homeName} lebih sering mengancam gawang, sementara ${request.awayName} tetap menciptakan peluang."
                awaySot >= homeSot + 2 ->
                    "${request.awayName} lebih sering mengancam gawang, sementara ${request.homeName} tetap menciptakan peluang."
                else ->
                    "Kedua tim sama-sama mengarahkan tembakan ke gawang dan menjaga tekanan masing-masing."
            }
        }
        val homeShots = numeric(facts.homeShots)
        val awayShots = numeric(facts.awayShots)
        if (homeShots != null && awayShots != null) {
            return when {
                homeShots >= awayShots + 4 ->
                    "${request.homeName} lebih rajin melepas tembakan, sementara ${request.awayName} tetap mencari celah."
                awayShots >= homeShots + 4 ->
                    "${request.awayName} lebih rajin melepas tembakan, sementara ${request.homeName} tetap mencari celah."
                else ->
                    "Volume tembakan kedua tim relatif berimbang."
            }
        }
        return null
    }

    private fun saveSentence(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String? {
        val homeSaves = numeric(facts.homeSaves)
        val awaySaves = numeric(facts.awaySaves)
        if (homeSaves == null || awaySaves == null) return null
        return when {
            homeSaves > 0 && awaySaves > 0 && homeSaves >= awaySaves + 2 ->
                "Kiper ${request.homeName} beberapa kali menyelamatkan gawang saat ${request.awayName} menekan, dan kiper tamu juga mencatat penyelamatan."
            homeSaves > 0 && awaySaves > 0 && awaySaves >= homeSaves + 2 ->
                "Kiper ${request.awayName} beberapa kali menyelamatkan gawang saat ${request.homeName} menekan, dan kiper tuan rumah juga mencatat penyelamatan."
            homeSaves > 0 && awaySaves > 0 ->
                "${request.homeName} dan ${request.awayName} sama-sama mengandalkan penyelamatan kiper untuk menjaga skor."
            homeSaves > 0 ->
                "Kiper ${request.homeName} mencatat penyelamatan saat ${request.awayName} menekan."
            awaySaves > 0 ->
                "Kiper ${request.awayName} mencatat penyelamatan saat ${request.homeName} menekan."
            else -> null
        }
    }

    private fun missedChanceSentence(request: MatchNarrativeRequest, facts: MatchNarrativeFacts): String? {
        val homeShots = numeric(facts.homeShots)
        val awayShots = numeric(facts.awayShots)
        val homeSot = numeric(facts.homeSot)
        val awaySot = numeric(facts.awaySot)
        if (homeShots == null || awayShots == null || homeSot == null || awaySot == null) return null
        val homeMissed = homeShots > homeSot
        val awayMissed = awayShots > awaySot
        return when {
            homeMissed && awayMissed ->
                "Kedua sisi juga menyia-nyiakan peluang: tidak semua tembakan ${request.homeName} maupun ${request.awayName} mengarah tepat sasaran."
            homeMissed ->
                "${request.homeName} masih menyia-nyiakan sebagian peluang tembakannya."
            awayMissed ->
                "${request.awayName} masih menyia-nyiakan sebagian peluang tembakannya."
            else -> null
        }
    }

    private fun numeric(raw: String?): Double? {
        val value = raw?.filter { it.isDigit() || it == '.' }.orEmpty()
        return value.toDoubleOrNull()
    }
}
