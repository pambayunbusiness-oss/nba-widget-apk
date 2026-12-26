package com.pambayun.nbawidget.data

/**
 * Places a starting XI from formation + position labels.
 * ESPN formationPlace is a fixed slot id, not left-to-right row order, so
 * sequential place mapping puts 4-2-3-1 pivots, wingers, and centre-backs on the wrong line.
 *
 * Raw coordinates match the feed convention used by the pitch view:
 * x grows toward the team's left (screen right for the home side),
 * y grows from the opponent goal (0.16) back to the keeper (0.90).
 */
object FootballPitchLayout {

    data class RawPoint(val x: Float, val y: Float)

    fun rawCoords(
        starters: List<FootballLineupPlayer>,
        formation: String?
    ): List<RawPoint> {
        if (starters.isEmpty()) return emptyList()
        val gkIndex = starters.indexOfFirst { isGoalkeeper(it) }.takeIf { it >= 0 } ?: 0
        val outfield = starters.indices.filter { it != gkIndex }
        val lines = resolveLines(starters, formation, outfield.size)

        val rows = assignRows(starters, outfield, lines)
        val placed = MutableList(starters.size) { RawPoint(0.50f, 0.50f) }
        placed[gkIndex] = RawPoint(0.50f, 0.90f)

        val rowCount = rows.size.coerceAtLeast(1)
        rows.forEachIndexed { rowIndex, row ->
            val y = rowY(rowIndex, rowCount)
            val ordered = row.sortedWith(
                compareBy<Int> { lateralRank(starters[it].position) }
                    .thenBy { starters[it].formationPlace ?: 99 }
                    .thenBy { starters[it].shortName }
            )
            val xs = rowXs(ordered.size)
            ordered.forEachIndexed { slot, playerIndex ->
                placed[playerIndex] = RawPoint(xs[slot], y)
            }
        }
        return placed
    }

    fun screenCoords(
        starters: List<FootballLineupPlayer>,
        formation: String?,
        isHome: Boolean
    ): List<Pair<Float, Float>> {
        val shown = starters.take(11)
        val raw = rawCoords(shown, formation)
        return shown.indices.map { idx ->
            val point = raw.getOrNull(idx)
            val rawX = (point?.x ?: 0.5f).coerceIn(0.08f, 0.92f)
            val rawY = (point?.y ?: 0.5f).coerceIn(0.08f, 0.96f)
            val t = ((rawY - 0.12f) / (0.94f - 0.12f)).coerceIn(0f, 1f)
            if (isHome) {
                rawX to (0.57f + t * 0.34f)
            } else {
                (1f - rawX).coerceIn(0.08f, 0.92f) to (0.43f - t * 0.34f)
            }
        }
    }

    fun withComputedCoords(
        starters: List<FootballLineupPlayer>,
        formation: String?
    ): List<FootballLineupPlayer> {
        val coords = rawCoords(starters, formation)
        return starters.mapIndexed { index, player ->
            val point = coords.getOrNull(index)
            player.copy(coordX = point?.x, coordY = point?.y)
        }
    }

    private fun assignRows(
        starters: List<FootballLineupPlayer>,
        outfield: List<Int>,
        lines: List<Int>
    ): List<List<Int>> {
        if (lines.isEmpty()) return listOf(outfield)
        val backCount = lines.first()
        val defenders = outfield.filter { isDefender(starters, it, outfield, backCount) }
        val rows = mutableListOf<List<Int>>()
        val remaining: MutableList<Int>
        if (defenders.size == backCount) {
            rows.add(defenders)
            remaining = outfield.filter { it !in defenders }.toMutableList()
        } else {
            val ordered = outfield.sortedWith(depthThenSide(starters))
            rows.add(ordered.take(backCount))
            remaining = ordered.drop(backCount).toMutableList()
        }

        remaining.sortWith(depthThenSide(starters))
        var cursor = 0
        for (count in lines.drop(1)) {
            val end = (cursor + count).coerceAtMost(remaining.size)
            rows.add(remaining.subList(cursor, end).toList())
            cursor = end
        }
        if (cursor < remaining.size && rows.isNotEmpty()) {
            rows[rows.lastIndex] = rows.last() + remaining.drop(cursor)
        }
        return rows
    }

    fun resolvedFormation(
        starters: List<FootballLineupPlayer>,
        formation: String?
    ): String? {
        val xi = starters.take(11)
        if (xi.isEmpty()) return formation?.takeIf { it.isNotBlank() }
        val rows = outfieldRowCounts(xi, formation)
        if (rows.isEmpty() || rows.sum() != xi.count { !isGoalkeeper(it) }) {
            return formation?.takeIf { it.isNotBlank() }
        }
        val derived = rows.joinToString("-")
        val declared = parseFormationLines(formation)
        return if (declared == rows) declared.joinToString("-") else derived
    }

    private fun outfieldRowCounts(
        starters: List<FootballLineupPlayer>,
        formation: String?
    ): List<Int> {
        val gkIndex = starters.indexOfFirst { isGoalkeeper(it) }.takeIf { it >= 0 } ?: 0
        val outfield = starters.indices.filter { it != gkIndex }
        val lines = resolveLines(starters, formation, outfield.size)
        return assignRows(starters, outfield, lines).map { it.size }.filter { it > 0 }
    }

    private fun resolveLines(
        starters: List<FootballLineupPlayer>,
        formation: String?,
        outfieldCount: Int
    ): List<Int> {
        val declared = parseFormationLines(formation)
        if (declared.isNotEmpty() && declared.sum() == outfieldCount) return declared
        val inferred = inferLines(starters)
        if (inferred.isNotEmpty() && inferred.sum() == outfieldCount) return inferred
        return declared.ifEmpty { inferred }
    }

    private fun depthThenSide(starters: List<FootballLineupPlayer>) =
        compareBy<Int> { depth(starters[it].position) }
            .thenBy { lateralRank(starters[it].position) }
            .thenBy { starters[it].formationPlace ?: 99 }

    private fun isDefender(
        starters: List<FootballLineupPlayer>,
        index: Int,
        outfield: List<Int>,
        backCount: Int
    ): Boolean {
        val pos = starters[index].position.uppercase()
        if (pos in CORE_DEFENDERS) return true
        if (backCount >= 4 && pos in FULLBACKS) return true
        if (pos == "SW") {
            val coreCount = outfield.count { starters[it].position.uppercase() in CORE_DEFENDERS }
            return coreCount < backCount
        }
        return false
    }

    private fun isGoalkeeper(player: FootballLineupPlayer): Boolean {
        val pos = player.position.uppercase()
        return player.formationPlace == 1 || pos == "G" || pos == "GK"
    }

    private fun parseFormationLines(formation: String?): List<Int> {
        if (formation.isNullOrBlank()) return emptyList()
        val nums = Regex("\\d+").findAll(formation).mapNotNull { it.value.toIntOrNull() }.filter { it > 0 }.toList()
        val lines = when {
            nums.isEmpty() -> emptyList()
            nums.sum() == 10 -> nums
            nums.sum() == 11 -> nums.drop(1)
            else -> emptyList()
        }
        return lines.filter { it in 1..6 }
    }

    private fun inferLines(starters: List<FootballLineupPlayer>): List<Int> {
        val outfield = starters.filterNot { isGoalkeeper(it) }
        val defenders = outfield.count { it.position.uppercase() in CORE_DEFENDERS || it.position.uppercase() in FULLBACKS }
        val attackers = outfield.count { depth(it.position) >= 4 }
        val mids = (outfield.size - defenders - attackers).coerceAtLeast(0)
        return listOf(defenders, mids, attackers).filter { it > 0 }.ifEmpty { listOf(4, 4, 2) }
    }

    private fun rowY(rowIndex: Int, rowCount: Int): Float {
        if (rowCount <= 1) return 0.48f
        val t = rowIndex.toFloat() / (rowCount - 1).toFloat()
        return 0.72f - t * 0.56f
    }

    private fun rowXs(count: Int): List<Float> {
        if (count <= 1) return listOf(0.50f)
        val margin = when {
            count >= 5 -> 0.10f
            count == 4 -> 0.14f
            count == 3 -> 0.22f
            else -> 0.34f
        }
        val span = 1f - 2f * margin
        return (0 until count).map { slot ->
            margin + slot * span / (count - 1).toFloat()
        }
    }

    private fun lateralRank(position: String): Int {
        val pos = position.uppercase()
        return when {
            pos in RIGHT_BACKS -> 0
            pos in RIGHT_WIDE -> 1
            pos in RIGHT_CENTER_BACKS -> 2
            pos in RIGHT_CENTER -> 3
            pos in CENTER -> 4
            pos in LEFT_CENTER -> 5
            pos in LEFT_CENTER_BACKS -> 6
            pos in LEFT_WIDE -> 7
            pos in LEFT_BACKS -> 8
            pos.endsWith("-R") -> 3
            pos.endsWith("-L") -> 5
            else -> 4
        }
    }

    private fun depth(position: String): Int {
        val pos = position.uppercase()
        return when {
            pos == "G" || pos == "GK" -> 0
            pos in CORE_DEFENDERS || pos in FULLBACKS || pos == "SW" || pos == "D" || pos == "DF" || pos == "WB" -> 1
            pos in HOLDING -> 2
            pos in MIDFIELD -> 3
            pos in ATTACKING_MID -> 4
            pos in SECOND_STRIKERS -> 5
            pos in STRIKERS -> 6
            else -> 3
        }
    }

    private val CORE_DEFENDERS = setOf(
        "CB", "CD", "CD-L", "CD-R", "LCB", "RCB", "CB-L", "CB-R", "D", "DF"
    )
    private val FULLBACKS = setOf("RB", "LB", "LWB", "RWB", "WB")
    private val HOLDING = setOf("DM", "CDM", "RDM", "LDM", "SW")
    private val MIDFIELD = setOf("CM", "LM", "RM", "M", "MF", "CM-L", "CM-R", "LCM", "RCM")
    private val ATTACKING_MID = setOf("AM", "AM-L", "AM-R", "CAM", "LAM", "RAM")
    private val SECOND_STRIKERS = setOf("CF-L", "CF-R", "LF", "RF", "LW", "RW", "SS", "RCF", "LCF", "LS", "RS")
    private val STRIKERS = setOf("F", "ST", "CF", "FW")

    private val RIGHT_BACKS = setOf("RB", "RWB")
    private val RIGHT_WIDE = setOf("RM", "RW", "RF", "RCF", "RS")
    private val RIGHT_CENTER_BACKS = setOf("CD-R", "CB-R", "RCB")
    private val RIGHT_CENTER = setOf("CM-R", "AM-R", "CF-R", "RCM", "RDM", "RAM")
    private val CENTER = setOf("G", "GK", "CD", "CB", "SW", "CM", "AM", "DM", "CDM", "F", "ST", "CF", "SS", "M", "MF", "CAM")
    private val LEFT_CENTER = setOf("CM-L", "AM-L", "CF-L", "LCF", "LCM", "LDM", "LAM")
    private val LEFT_CENTER_BACKS = setOf("CD-L", "CB-L", "LCB")
    private val LEFT_WIDE = setOf("LM", "LW", "LF", "LS")
    private val LEFT_BACKS = setOf("LB", "LWB")
}
