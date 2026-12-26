package com.pambayun.nbawidget.widget

import android.content.Context
import com.pambayun.nbawidget.data.FootballGame
import com.pambayun.nbawidget.data.FootballJsonParser
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballScheduleFeed
import com.pambayun.nbawidget.data.FootballTeamInfo
import com.pambayun.nbawidget.data.NbaJsonParser
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.ScheduleGame
import com.pambayun.nbawidget.data.TeamInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Durable widget schedule snapshots. RemoteViewsFactory processes can wake with an empty
 * in-memory cache, so every widget read path hydrates from these files on disk.
 */
object WidgetDiskSnapshot {

    private fun snapshotDir(context: Context): File =
        File(context.filesDir, "widget_cache").apply { mkdirs() }

    private fun nbaFile(context: Context): File =
        File(snapshotDir(context), "nba_schedule_snapshot.json")

    private fun footballFile(context: Context, league: FootballLeague): File =
        File(snapshotDir(context), "football_${league.key}_schedule_snapshot.json")

    fun saveNbaSchedule(context: Context, feed: ScheduleFeed) {
        if (feed.games.isEmpty() && feed.playoffs.isEmpty()) return
        writeAtomic(nbaFile(context), serializeNba(feed))
    }

    fun loadNbaSchedule(context: Context): ScheduleFeed? {
        val file = nbaFile(context)
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            NbaJsonParser.parseSchedule(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun saveFootballSchedule(context: Context, league: FootballLeague, feed: FootballScheduleFeed) {
        if (feed.games.isEmpty() && feed.recentResults.isEmpty()) return
        writeAtomic(footballFile(context, league), serializeFootball(feed, league))
    }

    fun loadFootballSchedule(context: Context, league: FootballLeague): FootballScheduleFeed? {
        val file = footballFile(context, league)
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            FootballJsonParser.parseSchedule(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun pickNbaFeed(cached: ScheduleFeed?, snapshot: ScheduleFeed?): ScheduleFeed? {
        if (cached == null) return snapshot
        if (snapshot == null) return cached
        val cachedHasRows = cached.games.isNotEmpty() || cached.playoffs.isNotEmpty()
        val snapshotHasRows = snapshot.games.isNotEmpty() || snapshot.playoffs.isNotEmpty()
        if (cachedHasRows && !snapshotHasRows) return cached
        if (snapshotHasRows && !cachedHasRows) return snapshot
        return if (snapshot.updatedAtEpoch > cached.updatedAtEpoch) snapshot else cached
    }

    fun pickFootballFeed(
        cached: FootballScheduleFeed?,
        snapshot: FootballScheduleFeed?
    ): FootballScheduleFeed? {
        if (cached == null) return snapshot
        if (snapshot == null) return cached
        val cachedHasRows = cached.games.isNotEmpty() || cached.recentResults.isNotEmpty()
        val snapshotHasRows = snapshot.games.isNotEmpty() || snapshot.recentResults.isNotEmpty()
        if (cachedHasRows && !snapshotHasRows) return cached
        if (snapshotHasRows && !cachedHasRows) return snapshot
        return if (snapshot.updatedAtEpoch > cached.updatedAtEpoch) snapshot else cached
    }

    private fun serializeNba(feed: ScheduleFeed): String {
        return JSONObject().apply {
            put("updatedAt", feed.updatedAt)
            put("timezone", feed.timezone)
            put("season", feed.season)
            put("stale", feed.stale)
            put("totalUpcoming", feed.totalUpcoming)
            put("totalPlayoffs", feed.totalPlayoffs)
            put("favorites", JSONArray(feed.favorites))
            put("games", JSONArray().also { arr -> feed.games.forEach { arr.put(serializeNbaGame(it)) } })
            put("playoffs", JSONArray().also { arr -> feed.playoffs.forEach { arr.put(serializeNbaGame(it)) } })
        }.toString()
    }

    private fun serializeNbaGame(game: ScheduleGame): JSONObject {
        return JSONObject().apply {
            put("eventId", game.eventId)
            put("seasonType", game.seasonType)
            put("seasonTypeLabel", game.seasonTypeLabel)
            put("seriesNote", game.seriesNote)
            put("away", serializeNbaTeam(game.away))
            put("home", serializeNbaTeam(game.home))
            put("status", game.status)
            put("statusText", game.statusText)
            put("tipoffIso", game.tipoffIso)
            put("tipoffEpoch", game.tipoffEpoch)
            put("tipoffWib", game.tipoffWib)
            put("tipoffTimeWib", game.tipoffTimeWib)
            put("tipoffTimeShortWib", game.tipoffTimeShortWib)
            put("tipoffDateWib", game.tipoffDateWib)
            put("tipoffDateShortWib", game.tipoffDateShortWib)
            put("tipoffDayWib", game.tipoffDayWib)
            put("venue", game.venue)
            put("isFavorite", game.isFavorite)
            put("detailFile", game.detailFile)
            put("hasOdds", game.hasOdds)
            put("updatedAt", game.feedUpdatedAt)
            put("stale", game.feedStale)
        }
    }

    private fun serializeNbaTeam(team: TeamInfo): JSONObject {
        return JSONObject().apply {
            put("code", team.code)
            put("name", team.name)
            put("shortName", team.shortName)
            put("logo", team.logo)
            put("score", team.score)
            put("record", team.record)
        }
    }

    private fun serializeFootball(feed: FootballScheduleFeed, league: FootballLeague): String {
        return JSONObject().apply {
            put("league", feed.league.ifBlank { league.slug })
            put("league_key", feed.leagueKey.ifBlank { league.key })
            put("league_name", feed.leagueName.ifBlank { league.displayName })
            put("league_logo_url", feed.leagueLogoUrl.ifBlank { league.defaultLogoUrl })
            put("league_logo_dark_url", feed.leagueLogoDarkUrl.ifBlank { league.defaultLogoDarkUrl })
            put("updatedAt", feed.updatedAt)
            put("timezone", feed.timezone)
            put("season", feed.season)
            put("stale", feed.stale)
            put("totalUpcoming", feed.totalUpcoming)
            put("totalRecent", feed.totalRecent)
            put("games", JSONArray().also { arr -> feed.games.forEach { arr.put(serializeFootballGame(it)) } })
            put(
                "recentResults",
                JSONArray().also { arr -> feed.recentResults.forEach { arr.put(serializeFootballGame(it)) } }
            )
        }.toString()
    }

    private fun serializeFootballGame(game: FootballGame): JSONObject {
        return JSONObject().apply {
            put("eventId", game.eventId)
            put("league", game.league)
            put("league_key", game.leagueKey)
            put("league_name", game.leagueName)
            put("league_logo_url", game.leagueLogoUrl)
            put("home", serializeFootballTeam(game.home))
            put("away", serializeFootballTeam(game.away))
            put("status", game.status)
            put("statusText", game.statusText)
            put("matchClock", game.matchClock)
            put("kickoffIso", game.kickoffIso)
            put("kickoffEpoch", game.kickoffEpoch)
            put("kickoffWib", game.kickoffWib)
            put("kickoffTimeWib", game.kickoffTimeWib)
            put("kickoffTimeShortWib", game.kickoffTimeShortWib)
            put("kickoffDateWib", game.kickoffDateWib)
            put("kickoffDateShortWib", game.kickoffDateShortWib)
            put("kickoffDayWib", game.kickoffDayWib)
            put("venue", game.venue)
            put("round", game.round)
            put("detailFile", game.detailFile)
            put("hasOdds", game.hasOdds)
            put("hasLineup", game.hasLineup)
            put("updatedAt", game.feedUpdatedAt)
            put("stale", game.feedStale)
        }
    }

    private fun serializeFootballTeam(team: FootballTeamInfo): JSONObject {
        return JSONObject().apply {
            put("code", team.code)
            put("name", team.name)
            put("shortName", team.shortName)
            put("logo", team.logo)
            put("score", team.score)
            put("record", team.record)
            put("form", team.form)
        }
    }

    private fun writeAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        runCatching {
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure {
            runCatching { tmp.delete() }
            runCatching { target.writeText(content, Charsets.UTF_8) }
        }
    }
}
