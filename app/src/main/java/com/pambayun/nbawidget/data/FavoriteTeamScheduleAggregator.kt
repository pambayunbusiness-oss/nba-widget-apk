package com.pambayun.nbawidget.data

import android.content.Context
import java.util.Locale

data class FavoriteTeamMatch(
    val game: FootballGame,
    val competitionBadge: String
)

data class FavoriteTeamScheduleSnapshot(
    val teamCode: String,
    val matches: List<FavoriteTeamMatch>,
    val updatedAt: String,
    val updatedAtEpoch: Long,
    val fromCache: Boolean,
    val stale: Boolean,
    val hasLive: Boolean
)

/**
 * Reads cached schedules across leagues, European cups, and domestic cups,
 * then filters to one favorite club and sorts chronologically by WIB kickoff.
 */
object FavoriteTeamScheduleAggregator {

    fun loadSnapshot(
        context: Context,
        teamCode: String,
        rowLimit: Int
    ): FavoriteTeamScheduleSnapshot {
        val feeds = loadAllCachedFeeds(context)
        val matches = selectMatches(feeds, teamCode, rowLimit)
        val newest = feeds.maxByOrNull { it.updatedAtEpoch }
        val hasLive = matches.any {
            FeedStatusHelper.normalizeStatus(it.game.status) == FeedStatusHelper.STATUS_LIVE
        }
        val fromCache = feeds.isEmpty() || feeds.all { it.fromCache }
        val stale = feeds.isEmpty() || feeds.all { feed ->
            FeedStatusHelper.isFeedStale(
                updatedAtEpoch = feed.updatedAtEpoch,
                explicitStale = feed.stale,
                hasLiveGames = feed.games.any {
                    FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE
                }
            )
        }
        return FavoriteTeamScheduleSnapshot(
            teamCode = teamCode,
            matches = matches,
            updatedAt = newest?.updatedAt.orEmpty(),
            updatedAtEpoch = newest?.updatedAtEpoch ?: 0L,
            fromCache = fromCache,
            stale = stale,
            hasLive = hasLive
        )
    }

    fun loadAllCachedFeeds(context: Context): List<FootballScheduleFeed> {
        val feeds = mutableListOf<FootballScheduleFeed>()
        FavoriteTeamCompetition.ALL.forEach { competition ->
            val feed = if (competition.coreLeague != null) {
                runCatching {
                    FootballRepository.loadScheduleForWidget(context, competition.coreLeague)
                }.getOrNull()
            } else {
                runCatching {
                    FavoriteTeamScheduleStore.loadFeed(context, competition)
                }.getOrNull()
            }
            if (feed != null) feeds.add(feed)
        }
        return feeds
    }

    fun collectKnownTeams(context: Context): List<Pair<String, String>> {
        val teams = linkedMapOf<String, String>()
        teams[FavoriteTeamPreferences.DEFAULT_TEAM_CODE] = FavoriteTeamPreferences.DEFAULT_TEAM_NAME
        loadAllCachedFeeds(context).forEach { feed ->
            (feed.games + feed.recentResults).forEach { game ->
                rememberTeam(teams, game.home)
                rememberTeam(teams, game.away)
            }
        }
        FootballPreferences.getFavoriteClubs(context).forEach { code ->
            teams.putIfAbsent(code, code)
        }
        return teams.entries
            .map { it.key to it.value }
            .sortedWith(compareBy({ it.first != FavoriteTeamPreferences.DEFAULT_TEAM_CODE }, { it.second }, { it.first }))
    }

    fun involvesTeam(game: FootballGame, teamCode: String): Boolean {
        val needle = teamCode.trim().uppercase(Locale.US)
        if (needle.isEmpty()) return false
        return matchesTeam(game.home, needle) || matchesTeam(game.away, needle)
    }

    fun favoriteIsHome(game: FootballGame, teamCode: String): Boolean {
        return matchesTeam(game.home, teamCode.trim().uppercase(Locale.US))
    }

    private fun selectMatches(
        feeds: List<FootballScheduleFeed>,
        teamCode: String,
        rowLimit: Int
    ): List<FavoriteTeamMatch> {
        val limit = rowLimit.coerceIn(1, 15)
        val byId = linkedMapOf<String, FootballGame>()
        feeds.forEach feedLoop@{ feed ->
            (feed.games + feed.recentResults).forEach gameLoop@{ game ->
                if (!involvesTeam(game, teamCode)) return@gameLoop
                val previous = byId[game.eventId]
                byId[game.eventId] = pickBetter(previous, game)
            }
        }
        return byId.values
            .sortedWith(
                compareBy<FootballGame> { if (it.kickoffEpoch > 0L) it.kickoffEpoch else Long.MAX_VALUE }
                    .thenBy { it.eventId }
            )
            .take(limit)
            .map { game ->
                FavoriteTeamMatch(
                    game = game,
                    competitionBadge = FavoriteTeamCompetition.badgeFor(game)
                )
            }
    }

    private fun pickBetter(previous: FootballGame?, incoming: FootballGame): FootballGame {
        if (previous == null) return incoming
        val prevRank = statusRank(previous.status)
        val nextRank = statusRank(incoming.status)
        if (nextRank != prevRank) return if (nextRank > prevRank) incoming else previous
        return if (incoming.feedUpdatedAtEpoch >= previous.feedUpdatedAtEpoch) incoming else previous
    }

    private fun statusRank(status: String): Int {
        return when (FeedStatusHelper.normalizeStatus(status)) {
            FeedStatusHelper.STATUS_LIVE -> 3
            FeedStatusHelper.STATUS_FINAL -> 2
            else -> 1
        }
    }

    private fun matchesTeam(team: FootballTeamInfo, needle: String): Boolean {
        if (team.code.trim().uppercase(Locale.US) == needle) return true
        if (team.name.trim().uppercase(Locale.US) == needle) return true
        if (team.shortName.trim().uppercase(Locale.US) == needle) return true
        return false
    }

    private fun rememberTeam(target: MutableMap<String, String>, team: FootballTeamInfo) {
        val code = team.code.trim().uppercase(Locale.US)
        if (code.isBlank()) return
        val name = team.name.ifBlank { team.shortName }.ifBlank { code }
        target[code] = name
    }
}
