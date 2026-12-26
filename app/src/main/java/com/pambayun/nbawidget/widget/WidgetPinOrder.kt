package com.pambayun.nbawidget.widget

/**
 * Puts Quick Pin targets at the top of a widget list, then fills remaining rows
 * from the original chronological order.
 */
object WidgetPinOrder {
    fun <T> prioritize(
        games: List<T>,
        rowLimit: Int,
        eventId: (T) -> String,
        involvesTeam: (T, String) -> Boolean,
        pinnedGames: Set<String>,
        pinnedTeam: String
    ): List<T> {
        val limit = rowLimit.coerceAtLeast(0)
        if (limit == 0 || games.isEmpty()) return emptyList()
        if (pinnedGames.isEmpty() && pinnedTeam.isBlank()) {
            return games.take(limit)
        }

        val pinned = ArrayList<T>()
        val rest = ArrayList<T>()
        games.forEach { game ->
            val pinnedGame = pinnedGames.contains(eventId(game))
            val pinnedByTeam = pinnedTeam.isNotBlank() && involvesTeam(game, pinnedTeam)
            if (pinnedGame || pinnedByTeam) {
                pinned.add(game)
            } else {
                rest.add(game)
            }
        }
        val ordered = (pinned + rest).take(limit)
        // If pin metadata is stale, keep the chronological cache instead of emptying the widget.
        return ordered.ifEmpty { games.take(limit) }
    }
}
