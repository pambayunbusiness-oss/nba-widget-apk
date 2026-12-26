package com.pambayun.nbawidget.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/**
 * Derives substitutions and goal scorers from the repo JSON feed
 * (keyEvents / events / substitutions / lineups) and formats them for UI.
 */
object FootballMatchEvents {

    private val SUB_TEXT_RE = Regex(
        """substitution[^.]*\.\s*(.+?)\s+replaces\s+(.+?)\.?$""",
        RegexOption.IGNORE_CASE
    )
    private val OWN_GOAL_RE = Regex(
        """own goal by\s+(.+?)(?:,|\.|$)""",
        RegexOption.IGNORE_CASE
    )
    private val GOAL_SCORER_RE = Regex(
        """(?:Goal!\s*)?(?:.+?\.\s+)?(.+?)\s+\(""",
        RegexOption.IGNORE_CASE
    )
    private val CARD_NAME_RE = Regex(
        """^(.+?)\s+\(""",
        RegexOption.IGNORE_CASE
    )

    fun enrichFromFeed(detail: FootballGameDetail, root: JSONObject? = null): FootballGameDetail {
        val extraSubs = parseSubstitutionArray(
            root?.optJSONArray("substitutions")
                ?: root?.optJSONArray("subs")
        )
        val extraGoals = parseGoalArray(
            root?.optJSONArray("goalScorers")
                ?: root?.optJSONArray("goals")
                ?: root?.optJSONArray("scorers")
        )
        val eventSource = detail.keyEvents.ifEmpty {
            parseFeedEvents(root?.optJSONArray("events") ?: root?.optJSONArray("keyEvents"))
        }
        return enrich(detail.copy(keyEvents = eventSource), extraSubs, extraGoals)
    }

    fun enrich(
        detail: FootballGameDetail,
        extraSubstitutions: List<FootballSubstitution> = emptyList(),
        extraGoals: List<FootballGoalScorer> = emptyList()
    ): FootballGameDetail {
        val substitutions = mergeSubstitutions(
            extraSubstitutions + parseSubstitutionsFromEvents(detail.keyEvents),
            detail.lineups
        )
        val lineups = applySubstitutionsToLineups(detail.lineups, substitutions, detail.keyEvents)
        val goals = mergeGoals(
            extraGoals + parseGoalsFromEvents(detail.keyEvents, lineups, detail.home, detail.away),
            lineups
        )
        return detail.copy(
            lineups = lineups,
            substitutions = substitutions,
            goalScorers = goals
        )
    }

    fun sortBench(substitutes: List<FootballLineupPlayer>): List<FootballLineupPlayer> {
        val entered = substitutes.filter { it.subbedIn }
            .sortedWith(compareBy<FootballLineupPlayer> { minuteSortKey(it.subMinute) }.thenBy { it.shortName.ifBlank { it.name } })
        val unused = substitutes.filter { !it.subbedIn }
        return entered + unused
    }

    fun groupedScorerLines(
        scorers: List<FootballGoalScorer>,
        teamCode: String
    ): List<FootballGoalScorerLine> {
        val teamGoals = scorers.filter { codesMatch(canonicalTeamCode(it.team), canonicalTeamCode(teamCode)) }
        if (teamGoals.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<FootballGoalScorer>>()
        teamGoals.sortedBy { minuteSortKey(it.minute) }.forEach { goal ->
            val key = normalizePlayerToken(goal.athleteId?.takeIf { it.isNotBlank() } ?: goal.playerName.ifBlank { goal.shortName })
            grouped.getOrPut(key) { mutableListOf() }.add(goal)
        }
        return grouped.values.map { goals ->
            val first = goals.first()
            val name = first.shortName.ifBlank { toShortName(first.playerName) }
            val minutes = goals.joinToString(", ") { formatGoalMinute(it) }
            FootballGoalScorerLine(displayName = name, minutesLabel = minutes)
        }
    }

    fun minuteSortKey(raw: String?): Int {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return Int.MAX_VALUE
        val match = Regex("""(\d+)(?:\s*\+\s*(\d+))?""").find(clean) ?: return Int.MAX_VALUE
        val base = match.groupValues[1].toIntOrNull() ?: return Int.MAX_VALUE
        val extra = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        return base * 100 + extra
    }

    fun formatMinute(raw: String?): String {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        return if (clean.all { it.isDigit() }) "${clean}'" else clean
    }

    fun toShortName(fullName: String, preferredShort: String? = null): String {
        val preferred = preferredShort?.trim().orEmpty()
        if (preferred.isNotBlank()) return preferred
        val parts = fullName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return fullName
        if (parts.size == 1) return parts[0]
        val initial = parts.first().firstOrNull()?.uppercaseChar() ?: return fullName
        return "$initial. ${parts.drop(1).joinToString(" ")}"
    }

    fun namesMatch(a: String?, b: String?): Boolean {
        val na = normalizePlayerToken(a.orEmpty())
        val nb = normalizePlayerToken(b.orEmpty())
        if (na.isBlank() || nb.isBlank()) return false
        if (na == nb) return true
        val aLast = na.split(" ").lastOrNull().orEmpty()
        val bLast = nb.split(" ").lastOrNull().orEmpty()
        if (aLast.length >= 4 && aLast == bLast) {
            val aFirst = na.split(" ").firstOrNull().orEmpty()
            val bFirst = nb.split(" ").firstOrNull().orEmpty()
            if (aFirst.isBlank() || bFirst.isBlank()) return true
            if (aFirst.firstOrNull() == bFirst.firstOrNull()) return true
        }
        return false
    }

    private fun cleanSubPlayerName(raw: String): String {
        return raw.trim()
            .trimEnd('.')
            .replace(Regex("""\s+because of an injury\.?$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+due to an injury\.?$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+\(injured\)\.?$""", RegexOption.IGNORE_CASE), "")
            .trim()
    }

    fun normalizePlayerToken(raw: String): String {
        val decomposed = Normalizer.normalize(raw.trim().lowercase(Locale.US), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun formatGoalMinute(goal: FootballGoalScorer): String {
        val minute = formatMinute(goal.minute).ifBlank { goal.minute }
        val markers = buildList {
            if (goal.penalty) add("P")
            if (goal.ownGoal) add("OG")
        }
        return if (markers.isEmpty()) minute else "$minute (${markers.joinToString(", ")})"
    }

    private fun parseSubstitutionsFromEvents(events: List<FootballKeyEvent>): List<FootballSubstitution> {
        val out = mutableListOf<FootballSubstitution>()
        events.forEach { ev ->
            val isSub = ev.type.contains("sub", ignoreCase = true) ||
                ev.text.contains("substitution", ignoreCase = true)
            if (!isSub) return@forEach
            val match = SUB_TEXT_RE.find(ev.text.trim()) ?: return@forEach
            val playerIn = cleanSubPlayerName(match.groupValues[1])
            val playerOut = cleanSubPlayerName(match.groupValues[2])
            if (playerIn.isBlank()) return@forEach
            out.add(
                FootballSubstitution(
                    team = ev.team,
                    minute = formatMinute(ev.clock),
                    playerInName = playerIn,
                    playerOutName = playerOut
                )
            )
        }
        return out
    }

    private fun parseGoalsFromEvents(
        events: List<FootballKeyEvent>,
        lineups: FootballLineups,
        home: FootballTeamInfo,
        away: FootballTeamInfo
    ): List<FootballGoalScorer> {
        val out = mutableListOf<FootballGoalScorer>()
        events.forEach { ev ->
            if (!isGoalEvent(ev)) return@forEach
            val ownGoal = isOwnGoalEvent(ev)
            val penalty = isPenaltyEvent(ev)
            val scorerName = extractScorerName(ev, ownGoal) ?: return@forEach
            val teamCode = resolveCreditedTeam(ev, ownGoal, scorerName, lineups, home, away)
            val player = findPlayer(lineups, scorerName, null)
            out.add(
                FootballGoalScorer(
                    team = teamCode,
                    playerName = player?.name ?: scorerName,
                    shortName = player?.shortName?.ifBlank { toShortName(scorerName) } ?: toShortName(scorerName),
                    minute = formatMinute(ev.clock),
                    ownGoal = ownGoal,
                    penalty = penalty,
                    athleteId = player?.athleteId
                )
            )
        }
        return out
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
        return type.contains("penalty") || ev.text.contains("converts the penalty", ignoreCase = true) ||
            ev.text.contains("penalty", ignoreCase = true) && ev.scoringPlay
    }

    private fun extractScorerName(ev: FootballKeyEvent, ownGoal: Boolean): String? {
        val text = ev.text.trim()
        if (ownGoal) {
            OWN_GOAL_RE.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        GOAL_SCORER_RE.find(text)?.groupValues?.getOrNull(1)?.trim()?.let { candidate ->
            val cleaned = candidate.substringAfterLast(". ").trim()
            if (cleaned.isNotBlank() && !cleaned.contains("Goal", ignoreCase = true)) return cleaned
        }
        CARD_NAME_RE.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    private fun resolveCreditedTeam(
        ev: FootballKeyEvent,
        ownGoal: Boolean,
        scorerName: String,
        lineups: FootballLineups,
        home: FootballTeamInfo,
        away: FootballTeamInfo
    ): String {
        if (ev.team.isNotBlank()) return ev.team
        val player = findPlayer(lineups, scorerName, null)
        val playerSide = playerSide(lineups, player)
        if (playerSide != null) {
            return if (ownGoal) {
                if (playerSide == "home") away.code else home.code
            } else {
                if (playerSide == "home") home.code else away.code
            }
        }
        return ev.team
    }

    private fun playerSide(lineups: FootballLineups, player: FootballLineupPlayer?): String? {
        if (player == null) return null
        val homePlayers = (lineups.home?.starters.orEmpty() + lineups.home?.substitutes.orEmpty())
        val awayPlayers = (lineups.away?.starters.orEmpty() + lineups.away?.substitutes.orEmpty())
        if (homePlayers.any { samePlayer(it, player) }) return "home"
        if (awayPlayers.any { samePlayer(it, player) }) return "away"
        return null
    }

    private fun mergeSubstitutions(
        raw: List<FootballSubstitution>,
        lineups: FootballLineups
    ): List<FootballSubstitution> {
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<FootballSubstitution>()
        raw.forEach { sub ->
            val inPlayer = findPlayer(lineups, sub.playerInName, sub.playerInId)
            val outPlayer = findPlayer(lineups, sub.playerOutName, sub.playerOutId)
            val resolved = sub.copy(
                minute = formatMinute(sub.minute).ifBlank { sub.minute },
                playerInName = inPlayer?.name ?: sub.playerInName,
                playerInShortName = inPlayer?.shortName?.ifBlank { sub.playerInShortName }
                    ?: sub.playerInShortName.ifBlank { toShortName(sub.playerInName) },
                playerInId = inPlayer?.athleteId ?: sub.playerInId,
                playerOutName = outPlayer?.name ?: sub.playerOutName,
                playerOutShortName = outPlayer?.shortName?.ifBlank { sub.playerOutShortName }
                    ?: sub.playerOutShortName.ifBlank { toShortName(sub.playerOutName) },
                playerOutId = outPlayer?.athleteId ?: sub.playerOutId,
                team = sub.team.ifBlank { inferTeamCode(lineups, inPlayer ?: outPlayer) }
            )
            val key = listOf(
                resolved.team,
                resolved.minute,
                normalizePlayerToken(resolved.playerInId ?: resolved.playerInName),
                normalizePlayerToken(resolved.playerOutId ?: resolved.playerOutName)
            ).joinToString("|")
            if (seen.add(key)) out.add(resolved)
        }
        return out.sortedBy { minuteSortKey(it.minute) }
    }

    private fun mergeGoals(
        raw: List<FootballGoalScorer>,
        lineups: FootballLineups
    ): List<FootballGoalScorer> {
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<FootballGoalScorer>()
        raw.forEach { goal ->
            val player = findPlayer(lineups, goal.playerName, goal.athleteId)
            val resolved = goal.copy(
                playerName = player?.name ?: goal.playerName,
                shortName = player?.shortName?.ifBlank { goal.shortName }
                    ?: goal.shortName.ifBlank { toShortName(goal.playerName) },
                minute = formatMinute(goal.minute).ifBlank { goal.minute },
                athleteId = player?.athleteId ?: goal.athleteId
            )
            val key = listOf(
                resolved.team,
                resolved.minute,
                normalizePlayerToken(resolved.athleteId ?: resolved.playerName),
                resolved.ownGoal.toString(),
                resolved.penalty.toString()
            ).joinToString("|")
            if (seen.add(key)) out.add(resolved)
        }
        return out.sortedBy { minuteSortKey(it.minute) }
    }

    private fun applySubstitutionsToLineups(
        lineups: FootballLineups,
        substitutions: List<FootballSubstitution>,
        events: List<FootballKeyEvent>
    ): FootballLineups {
        if (!lineups.available && lineups.home == null && lineups.away == null) return lineups
        return lineups.copy(
            home = applySubstitutionsToTeam(lineups.home, substitutions, events),
            away = applySubstitutionsToTeam(lineups.away, substitutions, events)
        )
    }

    private fun applySubstitutionsToTeam(
        team: FootballTeamLineup?,
        substitutions: List<FootballSubstitution>,
        events: List<FootballKeyEvent>
    ): FootballTeamLineup? {
        if (team == null) return null
        val teamSubs = substitutions.filter { sub ->
            sub.team.isBlank() || codesMatch(sub.team, team.teamCode) ||
                team.substitutes.any { playerMatchesSubIn(it, sub) } ||
                team.starters.any { playerMatchesSubOut(it, sub) }
        }
        val updatedSubs = team.substitutes.map { player ->
            val match = teamSubs.firstOrNull { playerMatchesSubIn(player, it) }
            val entered = player.subbedIn || match != null
            val minute = player.subMinute?.takeIf { it.isNotBlank() } ?: match?.minute
            val withCards = applyEventStats(player, events, enteredMinute = minute)
            withCards.copy(
                subbedIn = entered,
                subMinute = if (entered) minute else player.subMinute,
                subOutName = match?.playerOutName ?: player.subOutName,
                subOutShortName = match?.playerOutShortName ?: player.subOutShortName
            )
        }
        val updatedStarters = team.starters.map { player ->
            val match = teamSubs.firstOrNull { playerMatchesSubOut(player, it) }
            applyEventStats(
                player.copy(
                    subbedOut = player.subbedOut || match != null,
                    subMinute = player.subMinute?.takeIf { it.isNotBlank() } ?: match?.minute
                ),
                events,
                enteredMinute = null
            )
        }
        return team.copy(starters = updatedStarters, substitutes = updatedSubs)
    }

    private fun applyEventStats(
        player: FootballLineupPlayer,
        events: List<FootballKeyEvent>,
        enteredMinute: String?
    ): FootballLineupPlayer {
        var goals = player.stats.goals
        var yellow = player.stats.yellowCards
        var red = player.stats.redCards
        val enteredKey = minuteSortKey(enteredMinute)
        events.forEach { ev ->
            val eventKey = minuteSortKey(ev.clock)
            if (enteredMinute != null && enteredKey != Int.MAX_VALUE && eventKey < enteredKey) return@forEach
            val type = ev.type.lowercase(Locale.US)
            if (isGoalEvent(ev) && !isOwnGoalEvent(ev)) {
                val scorer = extractScorerName(ev, ownGoal = false)
                if (scorer != null && (namesMatch(player.name, scorer) || namesMatch(player.shortName, scorer))) {
                    goals = maxOf(goals, 1)
                }
            }
            if ((type.contains("yellow") || type.contains("red")) && playerMentioned(player, ev.text)) {
                if (type.contains("yellow")) yellow = maxOf(yellow, 1)
                if (type.contains("red")) red = maxOf(red, 1)
            }
        }
        if (goals == player.stats.goals && yellow == player.stats.yellowCards && red == player.stats.redCards) {
            return player
        }
        return player.copy(stats = player.stats.copy(goals = goals, yellowCards = yellow, redCards = red))
    }

    private fun playerMentioned(player: FootballLineupPlayer, text: String): Boolean {
        val hay = normalizePlayerToken(text)
        val full = normalizePlayerToken(player.name)
        val short = normalizePlayerToken(player.shortName)
        if (full.isNotBlank() && hay.contains(full)) return true
        if (short.length >= 4 && hay.contains(short)) return true
        val last = full.split(" ").lastOrNull().orEmpty()
        return last.length >= 4 && hay.contains(last)
    }

    private fun playerMatchesSubIn(player: FootballLineupPlayer, sub: FootballSubstitution): Boolean {
        if (!sub.playerInId.isNullOrBlank() && sub.playerInId == player.athleteId) return true
        return namesMatch(player.name, sub.playerInName) || namesMatch(player.shortName, sub.playerInName) ||
            namesMatch(player.shortName, sub.playerInShortName)
    }

    private fun playerMatchesSubOut(player: FootballLineupPlayer, sub: FootballSubstitution): Boolean {
        if (!sub.playerOutId.isNullOrBlank() && sub.playerOutId == player.athleteId) return true
        return namesMatch(player.name, sub.playerOutName) || namesMatch(player.shortName, sub.playerOutName) ||
            namesMatch(player.shortName, sub.playerOutShortName)
    }

    private fun findPlayer(
        lineups: FootballLineups,
        name: String?,
        athleteId: String?
    ): FootballLineupPlayer? {
        val all = listOfNotNull(lineups.home, lineups.away).flatMap { it.starters + it.substitutes }
        if (!athleteId.isNullOrBlank()) {
            all.firstOrNull { it.athleteId == athleteId }?.let { return it }
        }
        if (name.isNullOrBlank()) return null
        all.firstOrNull { namesMatch(it.name, name) || namesMatch(it.shortName, name) }?.let { return it }
        return null
    }

    private fun samePlayer(a: FootballLineupPlayer, b: FootballLineupPlayer): Boolean {
        if (!a.athleteId.isNullOrBlank() && a.athleteId == b.athleteId) return true
        return namesMatch(a.name, b.name)
    }

    private fun inferTeamCode(lineups: FootballLineups, player: FootballLineupPlayer?): String {
        if (player == null) return ""
        val home = lineups.home
        val away = lineups.away
        if (home != null && (home.starters + home.substitutes).any { samePlayer(it, player) }) return home.teamCode
        if (away != null && (away.starters + away.substitutes).any { samePlayer(it, player) }) return away.teamCode
        return ""
    }

    private fun codesMatch(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        return a.trim().equals(b.trim(), ignoreCase = true)
    }

    private fun canonicalTeamCode(raw: String): String {
        val code = raw.trim().uppercase(Locale.US)
        return TEAM_CODE_ALIASES[code] ?: code
    }

    private val TEAM_CODE_ALIASES = mapOf(
        "MNC" to "MCI",
        "MAN" to "MUN",
        "THS" to "TOT",
        "NOT" to "NFO",
        "BRF" to "BRE",
        "BRI" to "BHA",
        "WES" to "WHU",
        "WLV" to "WOL",
        "LDS" to "LEE",
        "SND" to "SUN"
    )

    private fun parseSubstitutionArray(arr: JSONArray?): List<FootballSubstitution> {
        if (arr == null) return emptyList()
        val out = mutableListOf<FootballSubstitution>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val playerIn = firstClean(obj, "playerIn", "player_in", "in", "inName", "athleteIn")
            val playerOut = firstClean(obj, "playerOut", "player_out", "out", "outName", "athleteOut")
            if (playerIn.isBlank() && playerOut.isBlank()) continue
            out.add(
                FootballSubstitution(
                    team = firstClean(obj, "team", "teamCode", "team_code"),
                    minute = formatMinute(firstClean(obj, "minute", "clock", "subMinute", "time")),
                    playerInName = playerIn,
                    playerInShortName = firstClean(obj, "playerInShortName", "inShortName"),
                    playerInId = firstClean(obj, "playerInId", "inId", "athleteInId").ifBlank { null },
                    playerOutName = playerOut,
                    playerOutShortName = firstClean(obj, "playerOutShortName", "outShortName"),
                    playerOutId = firstClean(obj, "playerOutId", "outId", "athleteOutId").ifBlank { null }
                )
            )
        }
        return out
    }

    private fun parseGoalArray(arr: JSONArray?): List<FootballGoalScorer> {
        if (arr == null) return emptyList()
        val out = mutableListOf<FootballGoalScorer>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = firstClean(obj, "playerName", "name", "scorer", "athlete")
            if (name.isBlank()) continue
            val type = firstClean(obj, "type").lowercase(Locale.US)
            out.add(
                FootballGoalScorer(
                    team = firstClean(obj, "team", "teamCode", "team_code"),
                    playerName = name,
                    shortName = firstClean(obj, "shortName", "short_name").ifBlank { toShortName(name) },
                    minute = formatMinute(firstClean(obj, "minute", "clock", "time")),
                    ownGoal = obj.optBoolean("ownGoal", false) || obj.optBoolean("own_goal", false) || type.contains("own"),
                    penalty = obj.optBoolean("penalty", false) || type.contains("penalty"),
                    athleteId = firstClean(obj, "athleteId", "athlete_id", "id").ifBlank { null }
                )
            )
        }
        return out
    }

    private fun parseFeedEvents(arr: JSONArray?): List<FootballKeyEvent> {
        if (arr == null) return emptyList()
        val list = mutableListOf<FootballKeyEvent>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val typeObj = e.optJSONObject("type")
            val clockObj = e.optJSONObject("clock")
            val teamObj = e.optJSONObject("team")
            val type = when {
                typeObj != null -> firstClean(typeObj, "type", "text")
                else -> firstClean(e, "type")
            }
            val clock = when {
                clockObj != null -> firstClean(clockObj, "displayValue", "value")
                else -> firstClean(e, "clock")
            }
            val team = when {
                teamObj != null -> firstClean(teamObj, "abbreviation", "code")
                else -> firstClean(e, "team")
            }
            list.add(
                FootballKeyEvent(
                    sequence = e.optInt("sequence", i + 1),
                    period = e.optJSONObject("period")?.optInt("number", 0) ?: e.optInt("period", 0),
                    clock = clock,
                    type = type.lowercase(Locale.US),
                    text = firstClean(e, "text", "shortText"),
                    scoringPlay = e.optBoolean("scoringPlay", false),
                    team = team.uppercase(Locale.US)
                )
            )
        }
        return list
    }

    private fun firstClean(obj: JSONObject, vararg keys: String): String {
        keys.forEach { key ->
            if (!obj.has(key) || obj.isNull(key)) return@forEach
            val raw = obj.opt(key) ?: return@forEach
            val str = when (raw) {
                is JSONObject -> firstClean(raw, "displayName", "shortName", "name", "fullName", "abbreviation")
                is Double -> if (raw % 1.0 == 0.0) raw.toLong().toString() else raw.toString()
                else -> raw.toString()
            }.trim()
            if (str.isNotBlank() && !str.equals("null", ignoreCase = true)) return str
        }
        return ""
    }
}
