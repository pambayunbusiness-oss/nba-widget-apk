package com.pambayun.nbawidget.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Parses NBA standings from either the normalized local cache JSON or the public ESPN v2 payload.
 * Rank comes from ESPN `playoffSeed` when present. Last-5 form is omitted unless ESPN actually sends it.
 */
object NbaStandingsParser {

    fun parse(jsonText: String, fromCache: Boolean): NbaStandingsFeed {
        val root = JSONObject(jsonText)
        return if (root.has("groups")) {
            parseNormalized(root, fromCache)
        } else {
            parseEspn(root, fromCache)
        }
    }

    fun toNormalizedJson(feed: NbaStandingsFeed): String {
        val groups = JSONArray()
        feed.groups.forEach { group ->
            val entries = JSONArray()
            group.entries.forEach { entry ->
                entries.put(
                    JSONObject().apply {
                        put("rank", entry.rank)
                        put(
                            "team",
                            JSONObject().apply {
                                put("code", entry.team.code)
                                put("name", entry.team.name)
                                put("shortName", entry.team.shortName)
                                put("logo", entry.team.logo)
                            }
                        )
                        put("wins", entry.wins)
                        put("losses", entry.losses)
                        put("record", entry.record)
                        put("pct", entry.pct)
                        put("streak", entry.streak)
                    }
                )
            }
            groups.put(
                JSONObject().apply {
                    put("name", group.name)
                    put("abbreviation", group.abbreviation)
                    put("entries", entries)
                }
            )
        }
        return JSONObject().apply {
            put("updatedAt", feed.updatedAt)
            put("season", feed.season)
            put("source", feed.source.ifBlank { "espn" })
            put("groups", groups)
        }.toString()
    }

    private fun parseNormalized(root: JSONObject, fromCache: Boolean): NbaStandingsFeed {
        val updatedAt = root.optString("updatedAt", "")
        val updatedAtEpoch = FeedStatusHelper.parseUpdatedAtEpochSeconds(updatedAt)
        val groupsArr = root.optJSONArray("groups") ?: JSONArray()
        val groups = mutableListOf<NbaStandingGroup>()
        for (i in 0 until groupsArr.length()) {
            val g = groupsArr.optJSONObject(i) ?: continue
            val entriesArr = g.optJSONArray("entries") ?: JSONArray()
            val entries = mutableListOf<NbaStandingEntry>()
            for (j in 0 until entriesArr.length()) {
                val e = entriesArr.optJSONObject(j) ?: continue
                val teamObj = e.optJSONObject("team") ?: JSONObject()
                val code = NbaEspnBoxScoreParser.canonicalNbaCode(teamObj.optString("code", ""))
                if (code.isBlank()) continue
                entries.add(
                    NbaStandingEntry(
                        rank = e.optInt("rank", j + 1),
                        team = NbaStandingTeam(
                            code = code,
                            name = teamObj.optString("name", code),
                            shortName = teamObj.optString("shortName", code),
                            logo = teamObj.optString("logo", "")
                        ),
                        wins = clean(e, "wins").ifBlank { "-" },
                        losses = clean(e, "losses").ifBlank { "-" },
                        record = clean(e, "record").ifBlank { "-" },
                        pct = clean(e, "pct").ifBlank { "-" },
                        streak = clean(e, "streak").ifBlank { "-" }
                    )
                )
            }
            groups.add(
                NbaStandingGroup(
                    name = g.optString("name", "").ifBlank { "Conference" },
                    abbreviation = g.optString("abbreviation", ""),
                    entries = entries.sortedBy { it.rank }
                )
            )
        }
        return NbaStandingsFeed(
            updatedAt = updatedAt,
            season = root.optString("season", "2026-27"),
            groups = groups,
            fromCache = fromCache,
            stale = FeedStatusHelper.isFeedStale(updatedAtEpoch, root.optBoolean("stale", false), hasLiveGames = false),
            updatedAtEpoch = updatedAtEpoch,
            fetchedAtEpochMs = System.currentTimeMillis(),
            source = root.optString("source", "")
        )
    }

    private fun parseEspn(root: JSONObject, fromCache: Boolean): NbaStandingsFeed {
        val seasonObj = root.optJSONObject("season")
        val season = seasonObj?.optString("displayName", "")?.ifBlank { null }
            ?: root.optString("season", "2026-27")
        val children = root.optJSONArray("children") ?: JSONArray()
        val groups = mutableListOf<NbaStandingGroup>()
        for (i in 0 until children.length()) {
            val child = children.optJSONObject(i) ?: continue
            val standings = child.optJSONObject("standings") ?: continue
            val entriesArr = standings.optJSONArray("entries") ?: continue
            val parsed = mutableListOf<NbaStandingEntry>()
            for (j in 0 until entriesArr.length()) {
                val entry = entriesArr.optJSONObject(j) ?: continue
                parseEspnEntry(entry)?.let { parsed.add(it) }
            }
            if (parsed.isEmpty()) continue
            val ranked = rankEspnEntries(parsed)
            groups.add(
                NbaStandingGroup(
                    name = child.optString("name", "").ifBlank { "Conference" },
                    abbreviation = child.optString("abbreviation", ""),
                    entries = ranked
                )
            )
        }
        val nowEpoch = FeedStatusHelper.nowEpochSeconds()
        return NbaStandingsFeed(
            updatedAt = FeedStatusHelper.formatIsoUtc(nowEpoch),
            season = season.ifBlank { "2026-27" },
            groups = groups,
            fromCache = fromCache,
            stale = false,
            updatedAtEpoch = nowEpoch,
            fetchedAtEpochMs = System.currentTimeMillis(),
            source = "espn"
        )
    }

    private fun parseEspnEntry(entry: JSONObject): NbaStandingEntry? {
        val team = entry.optJSONObject("team") ?: return null
        val code = NbaEspnBoxScoreParser.canonicalNbaCode(team.optString("abbreviation", ""))
        if (code.isBlank()) return null
        val stats = HashMap<String, String>()
        val arr = entry.optJSONArray("stats") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val stat = arr.optJSONObject(i) ?: continue
            val name = stat.optString("name", "").trim()
            val type = stat.optString("type", "").trim()
            val value = stat.optString("displayValue", "").trim()
            if (name.isNotEmpty()) stats[name.lowercase(Locale.US)] = value
            if (type.isNotEmpty()) stats[type.lowercase(Locale.US)] = value
        }
        val wins = stats["wins"].orEmpty()
        val losses = stats["losses"].orEmpty()
        val overall = stats["overall"].orEmpty().ifBlank { stats["total"].orEmpty() }
        val record = when {
            overall.isNotBlank() && overall != "-" -> overall
            wins.isNotBlank() && losses.isNotBlank() -> "$wins-$losses"
            else -> "-"
        }
        val seed = stats["playoffseed"].orEmpty().toIntOrNull() ?: 0
        val logo = team.optJSONArray("logos")?.optJSONObject(0)?.optString("href", "").orEmpty()
            .ifBlank { team.optString("logo", "") }
        return NbaStandingEntry(
            rank = seed,
            team = NbaStandingTeam(
                code = code,
                name = team.optString("displayName", code),
                shortName = team.optString("shortDisplayName", team.optString("name", code)),
                logo = logo
            ),
            wins = wins.ifBlank { "-" },
            losses = losses.ifBlank { "-" },
            record = record,
            pct = stats["winpercent"].orEmpty().ifBlank { "-" },
            streak = stats["streak"].orEmpty().ifBlank { "-" }
        )
    }

    private fun rankEspnEntries(entries: List<NbaStandingEntry>): List<NbaStandingEntry> {
        val withSeed = entries.filter { it.rank > 0 }
        if (withSeed.size == entries.size) {
            return entries.sortedBy { it.rank }
        }
        // ESPN conference lists are published worst-to-best when playoffSeed is missing.
        return entries.asReversed().mapIndexed { index, entry ->
            entry.copy(rank = if (entry.rank > 0) entry.rank else index + 1)
        }.sortedBy { it.rank }
    }

    private fun clean(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        return obj.optString(key, "").trim().let {
            if (it.equals("null", ignoreCase = true)) "" else it
        }
    }
}
