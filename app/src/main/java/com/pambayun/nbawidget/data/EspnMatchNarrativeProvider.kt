package com.pambayun.nbawidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * ESPN fallback: non-goal key events, key stats, commentary extras, and table ranks
 * when those facts are actually present in the loaded detail, cache, or summary payload.
 */
class EspnMatchNarrativeProvider : MatchNarrativeProvider {
    override val id: String = "espn"

    override suspend fun load(request: MatchNarrativeRequest): MatchNarrative? {
        val summary = request.session.espnSummaryJson ?: withTimeoutOrNull(ESPN_TIMEOUT_MS) {
            fetchSummary(request)
        }?.also { request.session.espnSummaryJson = it }
        return withContext(Dispatchers.Default) {
            buildFromFacts(request, summary)
        }
    }

    private suspend fun fetchSummary(request: MatchNarrativeRequest): String? {
        if (request.eventId.isBlank()) return null
        val slug = espnSlug(
            request.resolvedDetail?.leagueKey?.ifBlank { request.leagueKey } ?: request.leagueKey
        )
        val url = "https://site.api.espn.com/apis/site/v2/sports/soccer/$slug/summary?event=${request.eventId}"
        return MatchNarrativeHttp.getText(url)
    }

    private fun buildFromFacts(request: MatchNarrativeRequest, summaryJson: String?): MatchNarrative? {
        val detail = request.resolvedDetail
        val extras = summaryJson?.let { parseSummaryExtras(it, request) } ?: EspnNarrativeExtras()
        val events = mergeEvents(detail?.keyEvents.orEmpty(), extras.keyEvents)
        val commentary = extras.commentary
        val corpus = buildCorpus(detail, events, commentary, extras, request)
        val facts = collectFacts(request, detail, events, commentary, extras)
        if (!facts.hasAnyNarrativeFact()) return null

        val blocks = mutableListOf<MatchNarrativeBlock>()
        openingBlock(request, facts)?.let { blocks.add(it) }
        turningBlock(facts)?.let { blocks.add(it) }
        pressureBlock(facts)?.let { blocks.add(it) }
        outcomeBlock(request, facts)?.let { blocks.add(it) }
        if (blocks.isEmpty()) return null
        return MatchNarrative(
            eventId = request.eventId,
            source = id,
            signature = request.signature(),
            verified = true,
            blocks = blocks,
            evidenceCorpus = corpus
        )
    }

    private fun openingBlock(request: MatchNarrativeRequest, facts: EspnNarrativeFacts): MatchNarrativeBlock? {
        val status = FeedStatusHelper.normalizeStatus(request.resolvedDetail?.status ?: request.status)
        if (status == FeedStatusHelper.STATUS_PRE) {
            return MatchNarrativeBlock(
                MatchNarrativeBlockId.OPENING,
                "${request.homeName} vs ${request.awayName} belum dimulai. Belum ada gol pembuka atau momentum babak pertama yang tercatat."
            )
        }
        val first = facts.scoreChanges.firstOrNull()
        val firstHalf = facts.scoreChanges.filter { FootballMatchEvents.minuteSortKey(it.minute) <= 45 * 100 + 15 }
        val parts = mutableListOf<String>()
        if (first != null) {
            val leader = if (first.homeScore > first.awayScore) request.homeName else request.awayName
            parts.add("$leader mencetak gol pembuka pada ${first.minute} (${first.homeScore}-${first.awayScore}).")
        } else {
            parts.add("Tidak ada gol pembuka yang tercatat di umpan data.")
        }
        val lastFh = firstHalf.lastOrNull()
        when {
            lastFh != null && lastFh.homeScore > 0 && lastFh.awayScore > 0 ->
                parts.add("Babak pertama mencatat gol dari kedua tim; skor turun minum ${lastFh.homeScore}-${lastFh.awayScore}.")
            lastFh != null && lastFh.homeScore > lastFh.awayScore ->
                parts.add("${request.homeName} unggul di babak pertama; ${request.awayName} masih mencari gol balasan.")
            lastFh != null && lastFh.awayScore > lastFh.homeScore ->
                parts.add("${request.awayName} unggul di babak pertama; ${request.homeName} masih mencari gol balasan.")
            facts.scoreChanges.isNotEmpty() ->
                parts.add("Gol tercatat setelah turun minum; babak pertama tidak menyisakan gol di umpan data.")
            facts.possessionLine != null -> parts.add(facts.possessionLine)
            else ->
                parts.add("Kedua tim belum mencatatkan gol; skor ${request.homeScore}-${request.awayScore}.")
        }
        return MatchNarrativeBlock(MatchNarrativeBlockId.OPENING, parts.joinToString(" "))
    }

    private fun turningBlock(facts: EspnNarrativeFacts): MatchNarrativeBlock? {
        val parts = mutableListOf<String>()
        facts.statsPressure?.let { parts.add(it) }
        facts.possessionLine?.let { if (facts.statsPressure == null) parts.add(it) }
        facts.equalizer?.let { parts.add(it) }
        facts.comeback?.let { parts.add(it) }
        facts.penaltyNote?.let { parts.add(it) }
        if (parts.isEmpty()) return null
        return MatchNarrativeBlock(MatchNarrativeBlockId.TURNING_POINT, parts.take(3).joinToString(" "))
    }

    private fun pressureBlock(facts: EspnNarrativeFacts): MatchNarrativeBlock? {
        val parts = mutableListOf<String>()
        facts.redCardNote?.let { parts.add(it) }
        facts.woodworkNote?.let { parts.add(it) }
        facts.varNote?.let { parts.add(it) }
        facts.missedPenaltyNote?.let { parts.add(it) }
        facts.lineClearNote?.let { parts.add(it) }
        facts.lateSaveNote?.let { parts.add(it) }
        facts.assistNote?.let { parts.add(it) }
        if (parts.isEmpty()) return null
        return MatchNarrativeBlock(MatchNarrativeBlockId.PRESSURE, parts.take(3).joinToString(" "))
    }

    private fun outcomeBlock(request: MatchNarrativeRequest, facts: EspnNarrativeFacts): MatchNarrativeBlock? {
        val detail = request.resolvedDetail
        val status = FeedStatusHelper.normalizeStatus(detail?.status ?: request.status)
        val homeScore = (detail?.home?.score ?: request.homeScore).ifBlank { "0" }
        val awayScore = (detail?.away?.score ?: request.awayScore).ifBlank { "0" }
        val clock = detail?.matchClock.orEmpty()
        val result = when {
            status == FeedStatusHelper.STATUS_PRE -> return null
            homeScore == awayScore && status == FeedStatusHelper.STATUS_FINAL ->
                "Laga berakhir imbang $homeScore-$awayScore; kedua tim berbagi hasil."
            homeScore.toIntOrNull() ?: 0 > (awayScore.toIntOrNull() ?: 0) &&
                status == FeedStatusHelper.STATUS_FINAL ->
                "${request.homeName} menang $homeScore-$awayScore atas ${request.awayName}."
            awayScore.toIntOrNull() ?: 0 > (homeScore.toIntOrNull() ?: 0) &&
                status == FeedStatusHelper.STATUS_FINAL ->
                "${request.awayName} menang $awayScore-$homeScore atas ${request.homeName}."
            else -> "Skor sementara $homeScore-$awayScore${if (clock.isNotBlank()) " ($clock)" else ""}."
        }
        val injury = injuryTimeNote(clock)
        val ranks = facts.rankNote
        val text = listOfNotNull(result, injury, ranks).joinToString(" ")
        return MatchNarrativeBlock(MatchNarrativeBlockId.OUTCOME, text)
    }

    private fun collectFacts(
        request: MatchNarrativeRequest,
        detail: FootballGameDetail?,
        events: List<FootballKeyEvent>,
        commentary: List<EspnCommentaryItem>,
        extras: EspnNarrativeExtras
    ): EspnNarrativeFacts {
        val scoreChanges = reconstructScoreChanges(request, detail, events)
        val equalizer = scoreChanges.firstOrNull { change ->
            change.homeScore == change.awayScore && change.homeScore > 0
        }?.let { "Skor imbang ${it.homeScore}-${it.awayScore} pada ${it.minute}." }
        val comeback = detectComeback(request, scoreChanges)
        val penaltyNote = events.firstOrNull { isMissedPenalty(it).not() && isPenaltyEvent(it) && isGoalEvent(it) }
            ?.let { ev ->
                val team = teamLabel(request, ev.team)
                "Penalti untuk $team pada ${minuteOf(ev)} mengubah jalannya laga."
            }
        val red = events.firstOrNull { isRedCard(it) }
        val redCardNote = red?.let { ev ->
            val name = extractPerson(ev.text)
            val who = name ?: teamLabel(request, ev.team)
            "Kartu merah untuk $who pada ${minuteOf(ev)}."
        }
        val assistNote = firstAssist(events, detail)?.let { (assist, minute) ->
            "Assist tercatat atas nama $assist pada $minute."
        }
        val woodwork = commentary.firstOrNull { isWoodwork(it) } ?: events.map {
            EspnCommentaryItem(it.clock, it.type, it.text)
        }.firstOrNull { isWoodwork(it) }
        val woodworkNote = woodwork?.let { item ->
            val name = extractPerson(item.text)
            if (name != null) "$name membentur tiang/mistar pada ${minuteLabel(item.clock)}."
            else "Ada tembakan yang membentur tiang/mistar pada ${minuteLabel(item.clock)}."
        }
        val varNote = (commentary + events.map { EspnCommentaryItem(it.clock, it.type, it.text) })
            .firstOrNull { isVar(it) }
            ?.let { "VAR/gol dianulir tercatat pada ${minuteLabel(it.clock)}." }
        val missedPen = events.firstOrNull { isMissedPenalty(it) }
            ?: commentary.firstOrNull { isMissedPenaltyText(it.text) }?.let {
                FootballKeyEvent(0, 0, it.clock, it.type, it.text, false, "")
            }
        val missedPenaltyNote = missedPen?.let { ev ->
            val name = extractPerson(ev.text)
            if (name != null) "Penalti gagal oleh $name pada ${minuteOf(ev)}."
            else "Ada penalti yang gagal pada ${minuteOf(ev)}."
        }
        val lineClear = commentary.firstOrNull { isLineClear(it.text) }
        val lineClearNote = lineClear?.let {
            "Sapuan garis tercatat pada ${minuteLabel(it.clock)}."
        }
        val lateSave = commentary.lastOrNull { isLateSave(it) }
        val lateSaveNote = lateSave?.let { item ->
            val keeper = extractSavedBy(item.text)
            if (keeper != null) "$keeper mencatat penyelamatan pada ${minuteLabel(item.clock)}."
            else "Ada penyelamatan penting pada ${minuteLabel(item.clock)}."
        }
        val statsPressure = statsLine(detail, extras)
        val rankNote = rankLine(request, extras)
        val possessionLine = possessionLine(detail, extras)
        return EspnNarrativeFacts(
            scoreChanges = scoreChanges,
            equalizer = equalizer,
            comeback = comeback,
            penaltyNote = penaltyNote,
            redCardNote = redCardNote,
            assistNote = assistNote,
            woodworkNote = woodworkNote,
            varNote = varNote,
            missedPenaltyNote = missedPenaltyNote,
            lineClearNote = lineClearNote,
            lateSaveNote = lateSaveNote,
            statsPressure = statsPressure,
            rankNote = rankNote,
            possessionLine = possessionLine
        )
    }

    private fun reconstructScoreChanges(
        request: MatchNarrativeRequest,
        detail: FootballGameDetail?,
        events: List<FootballKeyEvent>
    ): List<ScoreChange> {
        val goals = detail?.goalScorers.orEmpty().sortedBy { FootballMatchEvents.minuteSortKey(it.minute) }
        val changes = mutableListOf<ScoreChange>()
        var home = 0
        var away = 0
        if (goals.isNotEmpty()) {
            goals.forEach { goal ->
                if (codesMatch(goal.team, request.homeCode) ||
                    codesMatch(goal.team, detail?.home?.code.orEmpty())
                ) home += 1 else away += 1
                changes.add(
                    ScoreChange(
                        minute = FootballMatchEvents.formatMinute(goal.minute).ifBlank { goal.minute },
                        homeScore = home,
                        awayScore = away
                    )
                )
            }
            return changes
        }
        events.filter { isGoalEvent(it) }.sortedBy { it.sequence }.forEach { ev ->
            if (codesMatch(ev.team, request.homeCode)) home += 1 else away += 1
            changes.add(ScoreChange(minuteOf(ev), home, away))
        }
        return changes
    }

    private fun detectComeback(request: MatchNarrativeRequest, changes: List<ScoreChange>): String? {
        if (changes.size < 2) return null
        var homeTrailed = false
        var awayTrailed = false
        changes.forEach { change ->
            if (change.homeScore < change.awayScore) homeTrailed = true
            if (change.awayScore < change.homeScore) awayTrailed = true
        }
        val last = changes.last()
        return when {
            homeTrailed && last.homeScore > last.awayScore ->
                "${request.homeName} membalikkan keadaan menjadi ${last.homeScore}-${last.awayScore}."
            awayTrailed && last.awayScore > last.homeScore ->
                "${request.awayName} membalikkan keadaan menjadi ${last.awayScore}-${last.homeScore}."
            else -> null
        }
    }

    private fun firstAssist(
        events: List<FootballKeyEvent>,
        detail: FootballGameDetail?
    ): Pair<String, String>? {
        events.filter { isGoalEvent(it) }.forEach { ev ->
            extractAssist(ev.text)?.let { return it to minuteOf(ev) }
        }
        val lineupAssist = listOfNotNull(detail?.lineups?.home, detail?.lineups?.away)
            .flatMap { it.starters + it.substitutes }
            .firstOrNull { it.stats.assists > 0 }
        return lineupAssist?.let {
            val name = it.shortName.ifBlank { it.name }
            name to ""
        }?.takeIf { it.first.isNotBlank() && it.second.isNotBlank() }
    }

    private fun statsLine(detail: FootballGameDetail?, extras: EspnNarrativeExtras): String? {
        val home = detail?.homeStats
        val away = detail?.awayStats
        val homePoss = usable(home?.possession) ?: usable(extras.homePossession)
        val awayPoss = usable(away?.possession) ?: usable(extras.awayPossession)
        val homeSot = usable(home?.shotsOnTarget) ?: usable(extras.homeShotsOnTarget)
        val awaySot = usable(away?.shotsOnTarget) ?: usable(extras.awayShotsOnTarget)
        val xg = extras.xgLine
        val parts = mutableListOf<String>()
        if (homePoss != null && awayPoss != null) {
            parts.add("Penguasaan bola $homePoss-$awayPoss")
        }
        if (homeSot != null && awaySot != null) {
            parts.add("tembakan tepat sasaran $homeSot-$awaySot")
        }
        if (!xg.isNullOrBlank()) parts.add(xg)
        if (parts.isEmpty()) return null
        return parts.joinToString(", ") + "."
    }

    private fun possessionLine(detail: FootballGameDetail?, extras: EspnNarrativeExtras): String? {
        val homePoss = usable(detail?.homeStats?.possession) ?: usable(extras.homePossession) ?: return null
        val awayPoss = usable(detail?.awayStats?.possession) ?: usable(extras.awayPossession) ?: return null
        return "Penguasaan bola $homePoss untuk tuan rumah dan $awayPoss untuk tamu."
    }

    private fun rankLine(request: MatchNarrativeRequest, extras: EspnNarrativeExtras): String? {
        val leagueKey = request.resolvedDetail?.leagueKey ?: request.leagueKey
        val isUel = leagueKey.trim().lowercase().let { it == "uel" || it.contains("europa") }
        val local = if (isUel) {
            null
        } else {
            FootballRepository.loadCachedStandings(
                request.context.applicationContext,
                FootballLeague.fromKey(leagueKey)
            )
        }
        val homeRank = extras.homeRank ?: findRank(local, request.homeCode, request.homeName)
        val awayRank = extras.awayRank ?: findRank(local, request.awayCode, request.awayName)
        if (homeRank == null && awayRank == null) return null
        val parts = mutableListOf<String>()
        if (homeRank != null) parts.add("${request.homeName} peringkat $homeRank")
        if (awayRank != null) parts.add("${request.awayName} peringkat $awayRank")
        return parts.joinToString(", ") + "."
    }

    private fun findRank(feed: FootballStandingsFeed?, code: String, name: String): Int? {
        val entries = feed?.groups.orEmpty().flatMap { it.entries }
        val match = entries.firstOrNull { entry ->
            codesMatch(entry.team.code, code) ||
                FootballMatchEvents.namesMatch(entry.team.name, name) ||
                FootballMatchEvents.namesMatch(entry.team.shortName, name)
        }
        return match?.rank?.takeIf { it > 0 }
    }

    private fun parseSummaryExtras(json: String, request: MatchNarrativeRequest): EspnNarrativeExtras {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return EspnNarrativeExtras()
        val commentary = parseCommentary(root.optJSONArray("commentary"))
        val keyEvents = parseEspnEvents(root.optJSONArray("keyEvents"))
        val stats = parseBoxStats(root)
        val ranks = parseRanks(root, request)
        return EspnNarrativeExtras(
            commentary = commentary,
            keyEvents = keyEvents,
            homePossession = stats.homePossession,
            awayPossession = stats.awayPossession,
            homeShotsOnTarget = stats.homeShotsOnTarget,
            awayShotsOnTarget = stats.awayShotsOnTarget,
            xgLine = stats.xgLine,
            homeRank = ranks.first,
            awayRank = ranks.second
        )
    }

    private fun parseCommentary(arr: JSONArray?): List<EspnCommentaryItem> {
        if (arr == null) return emptyList()
        val out = mutableListOf<EspnCommentaryItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val text = obj.optString("text").trim()
            if (text.isBlank()) continue
            val clock = obj.optJSONObject("time")?.optString("displayValue").orEmpty()
                .ifBlank { obj.optJSONObject("play")?.optJSONObject("clock")?.optString("displayValue").orEmpty() }
            val type = obj.optJSONObject("play")?.optJSONObject("type")?.optString("type").orEmpty()
            out.add(EspnCommentaryItem(clock, type, text))
        }
        return out
    }

    private fun parseEspnEvents(arr: JSONArray?): List<FootballKeyEvent> {
        if (arr == null) return emptyList()
        val out = mutableListOf<FootballKeyEvent>()
        for (i in 0 until arr.length()) {
            val ev = arr.optJSONObject(i) ?: continue
            val typeObj = ev.optJSONObject("type")
            val type = (typeObj?.optString("type") ?: ev.optString("type")).trim().lowercase(Locale.US)
            val text = ev.optString("text", ev.optString("shortText")).trim()
            val clock = ev.optJSONObject("clock")?.optString("displayValue").orEmpty()
            val team = ev.optJSONObject("team")?.optString("abbreviation").orEmpty().uppercase(Locale.US)
            out.add(
                FootballKeyEvent(
                    sequence = i + 1,
                    period = ev.optJSONObject("period")?.optInt("number", 0) ?: 0,
                    clock = clock,
                    type = type,
                    text = text,
                    scoringPlay = ev.optBoolean("scoringPlay", false),
                    team = team
                )
            )
        }
        return out
    }

    private fun parseBoxStats(root: JSONObject): EspnNarrativeExtras {
        val teams = root.optJSONObject("boxscore")?.optJSONArray("teams") ?: return EspnNarrativeExtras()
        var homePoss: String? = null
        var awayPoss: String? = null
        var homeSot: String? = null
        var awaySot: String? = null
        var homeXg: String? = null
        var awayXg: String? = null
        for (i in 0 until teams.length()) {
            val team = teams.optJSONObject(i) ?: continue
            val side = team.optString("homeAway").lowercase(Locale.US)
            val stats = team.optJSONArray("statistics") ?: continue
            val map = mutableMapOf<String, String>()
            for (j in 0 until stats.length()) {
                val st = stats.optJSONObject(j) ?: continue
                val name = st.optString("name")
                val value = st.optString("displayValue").ifBlank { st.opt("value")?.toString().orEmpty() }
                if (name.isNotBlank() && value.isNotBlank()) map[name] = value
            }
            val poss = map["possessionPct"] ?: map["possession"]
            val sot = map["shotsOnTarget"]
            val xg = map["expectedGoals"] ?: map["expectedGoalsOnTarget"]
            if (side == "home") {
                homePoss = poss; homeSot = sot; homeXg = xg
            } else if (side == "away") {
                awayPoss = poss; awaySot = sot; awayXg = xg
            }
        }
        val xgLine = if (!homeXg.isNullOrBlank() && !awayXg.isNullOrBlank()) "xG $homeXg-$awayXg" else null
        return EspnNarrativeExtras(
            homePossession = homePoss,
            awayPossession = awayPoss,
            homeShotsOnTarget = homeSot,
            awayShotsOnTarget = awaySot,
            xgLine = xgLine
        )
    }

    private fun parseRanks(root: JSONObject, request: MatchNarrativeRequest): Pair<Int?, Int?> {
        val groups = root.optJSONObject("standings")?.optJSONArray("groups") ?: return null to null
        var home: Int? = null
        var away: Int? = null
        for (i in 0 until groups.length()) {
            val entries = groups.optJSONObject(i)?.optJSONObject("standings")?.optJSONArray("entries") ?: continue
            for (j in 0 until entries.length()) {
                val entry = entries.optJSONObject(j) ?: continue
                val team = entry.optString("team")
                val rank = rankFromStats(entry.optJSONArray("stats")) ?: continue
                if (teamMatches(team, request.homeName, request.homeCode)) home = rank
                if (teamMatches(team, request.awayName, request.awayCode)) away = rank
            }
        }
        return home to away
    }

    private fun rankFromStats(arr: JSONArray?): Int? {
        if (arr == null) return null
        for (i in 0 until arr.length()) {
            val st = arr.optJSONObject(i) ?: continue
            if (st.optString("name") == "rank") {
                return st.optString("displayValue").toIntOrNull() ?: st.optInt("value").takeIf { it > 0 }
            }
        }
        return null
    }

    private fun mergeEvents(
        local: List<FootballKeyEvent>,
        remote: List<FootballKeyEvent>
    ): List<FootballKeyEvent> {
        return if (remote.size > local.size) remote else local.ifEmpty { remote }
    }

    private fun buildCorpus(
        detail: FootballGameDetail?,
        events: List<FootballKeyEvent>,
        commentary: List<EspnCommentaryItem>,
        extras: EspnNarrativeExtras,
        request: MatchNarrativeRequest
    ): String {
        return buildString {
            append(request.homeName).append(' ').append(request.awayName)
            events.forEach { append(' ').append(it.type).append(' ').append(it.text) }
            commentary.forEach { append(' ').append(it.type).append(' ').append(it.text) }
            extras.xgLine?.let { append(' ').append(it) }
            extras.homeRank?.let { append(" rank ").append(it).append(" peringkat klasemen") }
            extras.awayRank?.let { append(" rank ").append(it).append(" peringkat klasemen") }
            if (rankLine(request, extras) != null) append(" peringkat klasemen rank")
            detail?.goalScorers?.forEach { append(' ').append(it.minute) }
        }
    }

    private fun injuryTimeNote(clock: String): String? {
        val clean = clock.trim()
        if (clean.contains("+")) return "Injury time tercatat hingga $clean."
        if (clean.startsWith("120") || clean.contains("ET", ignoreCase = true)) {
            return "Laga berlanjut ke extra time ($clean)."
        }
        return null
    }

    private fun isGoalEvent(ev: FootballKeyEvent): Boolean {
        val type = ev.type.lowercase(Locale.US)
        if (type.contains("shootout") || type.contains("cancel") || type.contains("miss")) return false
        return type.contains("goal") || (ev.scoringPlay && ev.text.contains("goal", true))
    }

    private fun isPenaltyEvent(ev: FootballKeyEvent): Boolean {
        val type = ev.type.lowercase(Locale.US)
        return type.contains("penalty") || ev.text.contains("penalty", true)
    }

    private fun isMissedPenalty(ev: FootballKeyEvent): Boolean {
        val blob = "${ev.type} ${ev.text}".lowercase(Locale.US)
        return blob.contains("penalty") && (blob.contains("miss") || blob.contains("saved") || blob.contains("fail"))
    }

    private fun isMissedPenaltyText(text: String): Boolean {
        val blob = text.lowercase(Locale.US)
        return blob.contains("penalty") && (blob.contains("miss") || blob.contains("saved") || blob.contains("fail"))
    }

    private fun isRedCard(ev: FootballKeyEvent): Boolean {
        val blob = "${ev.type} ${ev.text}".lowercase(Locale.US)
        return blob.contains("red-card") || blob.contains("red card") || blob.contains("second yellow")
    }

    private fun isWoodwork(item: EspnCommentaryItem): Boolean {
        val blob = "${item.type} ${item.text}".lowercase(Locale.US)
        return blob.contains("woodwork") ||
            blob.contains("hit the post") ||
            blob.contains("shot-hit-woodwork") ||
            (blob.contains("hits the") && (blob.contains("post") || blob.contains("crossbar")))
    }

    private fun isVar(item: EspnCommentaryItem): Boolean {
        val blob = "${item.type} ${item.text}".lowercase(Locale.US)
        return blob.contains("var") || blob.contains("disallow") || blob.contains("goal cancelled") ||
            blob.contains("no goal")
    }

    private fun isLineClear(text: String): Boolean {
        val blob = text.lowercase(Locale.US)
        return blob.contains("cleared off the line") || blob.contains("line clearance") ||
            blob.contains("off the line")
    }

    private fun isLateSave(item: EspnCommentaryItem): Boolean {
        val blob = "${item.type} ${item.text}".lowercase(Locale.US)
        val minute = FootballMatchEvents.minuteSortKey(item.clock)
        return blob.contains("saved") && minute >= 80 * 100
    }

    private fun extractAssist(text: String): String? {
        val match = ASSIST_RE.find(text) ?: return null
        return match.groupValues.getOrNull(1)?.trim()?.trimEnd('.')?.takeIf { it.isNotBlank() }
    }

    private fun extractPerson(text: String): String? {
        val match = PERSON_RE.find(text.trim()) ?: return null
        return match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractSavedBy(text: String): String? {
        val match = SAVED_BY_RE.find(text) ?: return extractPerson(text)
        return match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun minuteOf(ev: FootballKeyEvent): String =
        FootballMatchEvents.formatMinute(ev.clock).ifBlank { ev.clock.ifBlank { "?" } }

    private fun minuteLabel(clock: String): String =
        FootballMatchEvents.formatMinute(clock).ifBlank { clock.ifBlank { "laga" } }

    private fun teamLabel(request: MatchNarrativeRequest, code: String): String {
        return when {
            codesMatch(code, request.homeCode) -> request.homeName
            codesMatch(code, request.awayCode) -> request.awayName
            else -> code.ifBlank { "salah satu tim" }
        }
    }

    private fun codesMatch(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        return a.trim().equals(b.trim(), ignoreCase = true)
    }

    private fun teamMatches(team: String, name: String, code: String): Boolean {
        val hay = FootballMatchEvents.normalizePlayerToken(team)
        val n = FootballMatchEvents.normalizePlayerToken(name)
        val c = FootballMatchEvents.normalizePlayerToken(code)
        return (n.length >= 3 && hay.contains(n)) || (c.length >= 3 && hay == c)
    }

    private fun usable(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        return value.takeIf { it.isNotBlank() && it != "-" }
    }

    private data class ScoreChange(val minute: String, val homeScore: Int, val awayScore: Int)

    private data class EspnCommentaryItem(val clock: String, val type: String, val text: String)

    private data class EspnNarrativeExtras(
        val commentary: List<EspnCommentaryItem> = emptyList(),
        val keyEvents: List<FootballKeyEvent> = emptyList(),
        val homePossession: String? = null,
        val awayPossession: String? = null,
        val homeShotsOnTarget: String? = null,
        val awayShotsOnTarget: String? = null,
        val xgLine: String? = null,
        val homeRank: Int? = null,
        val awayRank: Int? = null
    )

    private data class EspnNarrativeFacts(
        val scoreChanges: List<ScoreChange>,
        val equalizer: String?,
        val comeback: String?,
        val penaltyNote: String?,
        val redCardNote: String?,
        val assistNote: String?,
        val woodworkNote: String?,
        val varNote: String?,
        val missedPenaltyNote: String?,
        val lineClearNote: String?,
        val lateSaveNote: String?,
        val statsPressure: String?,
        val rankNote: String?,
        val possessionLine: String?
    ) {
        fun hasAnyNarrativeFact(): Boolean {
            return scoreChanges.isNotEmpty() ||
                listOf(
                    equalizer, comeback, penaltyNote, redCardNote, assistNote, woodworkNote,
                    varNote, missedPenaltyNote, lineClearNote, lateSaveNote, statsPressure,
                    rankNote, possessionLine
                ).any { !it.isNullOrBlank() }
        }
    }

    companion object {
        const val ESPN_TIMEOUT_MS = 2800L
        private fun espnSlug(leagueKey: String): String {
            val key = leagueKey.trim().lowercase()
            if (key == "uel" || key.contains("europa")) return "uefa.europa"
            return FootballLeague.fromKey(leagueKey).slug
        }
        private val ASSIST_RE = Regex("""Assisted by\s+(.+?)(?:\s+with|\s+following|[.]|$)""", RegexOption.IGNORE_CASE)
        private val PERSON_RE = Regex("""^(.+?)\s+\(""")
        private val SAVED_BY_RE = Regex("""saved .* by\s+(.+?)(?:\s+\(|[.]|$)""", RegexOption.IGNORE_CASE)
    }
}
