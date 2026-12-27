package com.pambayun.nbawidget.widget

import android.content.Context
import com.pambayun.nbawidget.data.AtomicFiles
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Durable widget schedule snapshots. RemoteViewsFactory processes can wake with an empty
 * in-memory cache, so every widget read path hydrates from these files on disk.
 *
 * Reads and writes are isolated with per-file locks, an in-memory parsed cache, and
 * atomic replace so UI/repository writers cannot corrupt a factory reload.
 */
object WidgetDiskSnapshot {

    private data class NbaCache(val mtime: Long, val length: Long, val feed: ScheduleFeed)
    private data class FootballCache(val mtime: Long, val length: Long, val feed: FootballScheduleFeed)

    private val nbaLock = ReentrantReadWriteLock()
    private val footballLocks = ConcurrentHashMap<String, ReentrantReadWriteLock>()
    private val nbaMemory = ConcurrentHashMap<String, NbaCache>()
    private val footballMemory = ConcurrentHashMap<String, FootballCache>()
    private val lastNbaPayload = ConcurrentHashMap<String, String>()
    private val lastFootballPayload = ConcurrentHashMap<String, String>()

    private fun snapshotDir(context: Context): File =
        File(context.filesDir, "widget_cache").apply { mkdirs() }

    private fun nbaFile(context: Context): File =
        File(snapshotDir(context), "nba_schedule_snapshot.json")

    private fun footballFile(context: Context, league: FootballLeague): File =
        File(snapshotDir(context), "football_${league.key}_schedule_snapshot.json")

    private fun footballLock(league: FootballLeague): ReentrantReadWriteLock =
        footballLocks.getOrPut(league.key) { ReentrantReadWriteLock() }

    fun saveNbaSchedule(context: Context, feed: ScheduleFeed) {
        if (feed.games.isEmpty() && feed.playoffs.isEmpty()) return
        val payload = serializeNba(feed)
        val path = nbaFile(context).absolutePath
        if (lastNbaPayload[path] == payload) {
            nbaMemory[path] = NbaCache(
                mtime = nbaFile(context).lastModified(),
                length = nbaFile(context).length(),
                feed = feed
            )
            return
        }
        nbaLock.write {
            if (lastNbaPayload[path] == payload) return
            AtomicFiles.writeText(nbaFile(context), payload)
            lastNbaPayload[path] = payload
            val file = nbaFile(context)
            nbaMemory[path] = NbaCache(file.lastModified(), file.length(), feed)
        }
    }

    fun loadNbaSchedule(context: Context): ScheduleFeed? {
        val file = nbaFile(context)
        val path = file.absolutePath
        nbaLock.read {
            nbaMemory[path]?.let { cached ->
                if (file.exists() && cached.mtime == file.lastModified() && cached.length == file.length()) {
                    return cached.feed
                }
            }
        }
        return nbaLock.write {
            val text = AtomicFiles.readText(file) ?: return@write nbaMemory[path]?.feed
            val parsed = runCatching {
                NbaJsonParser.parseSchedule(text, fromCache = true)
            }.getOrNull() ?: return@write nbaMemory[path]?.feed
            nbaMemory[path] = NbaCache(file.lastModified(), file.length(), parsed)
            lastNbaPayload[path] = text
            parsed
        }
    }

    fun saveFootballSchedule(context: Context, league: FootballLeague, feed: FootballScheduleFeed) {
        if (feed.games.isEmpty() && feed.recentResults.isEmpty()) return
        val payload = serializeFootball(feed, league)
        val file = footballFile(context, league)
        val path = file.absolutePath
        if (lastFootballPayload[path] == payload) {
            footballMemory[path] = FootballCache(file.lastModified(), file.length(), feed)
            return
        }
        footballLock(league).write {
            if (lastFootballPayload[path] == payload) return
            AtomicFiles.writeText(file, payload)
            lastFootballPayload[path] = payload
            footballMemory[path] = FootballCache(file.lastModified(), file.length(), feed)
        }
    }

    fun loadFootballSchedule(context: Context, league: FootballLeague): FootballScheduleFeed? {
        val file = footballFile(context, league)
        val path = file.absolutePath
        footballLock(league).read {
            footballMemory[path]?.let { cached ->
                if (file.exists() && cached.mtime == file.lastModified() && cached.length == file.length()) {
                    return cached.feed
                }
            }
        }
        return footballLock(league).write {
            val text = AtomicFiles.readText(file) ?: return@write footballMemory[path]?.feed
            val parsed = runCatching {
                FootballJsonParser.parseSchedule(text, fromCache = true)
            }.getOrNull() ?: return@write footballMemory[path]?.feed
            footballMemory[path] = FootballCache(file.lastModified(), file.length(), parsed)
            lastFootballPayload[path] = text
            parsed
        }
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
}
