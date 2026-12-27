package com.pambayun.nbawidget.data

import android.content.Context
import java.io.File

/**
 * Atomic disk cache for extra competitions used only by the favorite-team widget.
 */
object FavoriteTeamScheduleStore {

    private fun cacheDir(context: Context): File =
        File(context.filesDir, "football_cache").apply { mkdirs() }

    fun scheduleFile(context: Context, competition: FavoriteTeamCompetition): File =
        File(cacheDir(context), competition.scheduleFileName)

    fun loadFeed(context: Context, competition: FavoriteTeamCompetition): FootballScheduleFeed? {
        val text = AtomicFiles.readText(scheduleFile(context, competition)) ?: return null
        return parseFeed(text, competition, fromCache = true)
    }

    fun saveRaw(context: Context, competition: FavoriteTeamCompetition, json: String): Boolean {
        if (json.isBlank()) return false
        return AtomicFiles.writeText(scheduleFile(context, competition), json)
    }

    fun parseFeed(
        json: String,
        competition: FavoriteTeamCompetition,
        fromCache: Boolean
    ): FootballScheduleFeed? {
        val parsed = runCatching {
            FootballJsonParser.parseSchedule(json, fromCache = fromCache)
        }.getOrNull() ?: return null
        return parsed.copy(
            league = parsed.league.ifBlank { competition.slug },
            leagueKey = competition.key,
            leagueName = parsed.leagueName.ifBlank { competition.displayName }.let { name ->
                if (name == FootballLeague.EPL.displayName && competition.key != "epl") {
                    competition.displayName
                } else {
                    name
                }
            },
            leagueLogoUrl = parsed.leagueLogoUrl.ifBlank { competition.defaultLogoUrl },
            leagueLogoDarkUrl = parsed.leagueLogoDarkUrl.ifBlank { competition.defaultLogoDarkUrl },
            games = parsed.games.map { stampCompetition(it, competition) },
            recentResults = parsed.recentResults.map { stampCompetition(it, competition) }
        )
    }

    private fun stampCompetition(
        game: FootballGame,
        competition: FavoriteTeamCompetition
    ): FootballGame {
        val key = game.leagueKey.ifBlank { competition.key }.let { raw ->
            if (raw == FootballLeague.EPL.key && competition.key != "epl") competition.key else raw
        }
        return game.copy(
            league = game.league.ifBlank { competition.slug },
            leagueKey = key,
            leagueName = game.leagueName.ifBlank { competition.displayName }.let { name ->
                if (name == FootballLeague.EPL.displayName && competition.key != "epl") {
                    competition.displayName
                } else {
                    name
                }
            },
            leagueLogoUrl = game.leagueLogoUrl.ifBlank { competition.defaultLogoUrl }
        )
    }
}
