package com.pambayun.nbawidget.data

data class TeamInfo(
    val code: String,
    val name: String,
    val shortName: String,
    val logo: String,
    val score: String,
    val record: String = ""
)

data class ScheduleGame(
    val eventId: String,
    val away: TeamInfo,
    val home: TeamInfo,
    val status: String, // LIVE, PRE, FINAL
    val statusText: String,
    val tipoffWib: String,
    val tipoffTimeWib: String,
    val tipoffTimeShortWib: String = "",
    val tipoffDateWib: String = "",
    val tipoffDateShortWib: String = "",
    val tipoffDayWib: String = "",
    val tipoffIso: String = "",
    val tipoffEpoch: Long = 0L,
    val venue: String,
    val isFavorite: Boolean,
    val detailFile: String,
    val seasonType: Int = 2,
    val seasonTypeLabel: String = "Regular Season",
    val seriesNote: String = "",
    val hasOdds: Boolean = false,
    val feedUpdatedAt: String = "",
    val feedUpdatedAtEpoch: Long = 0L,
    val feedStale: Boolean = false,
    val fromCache: Boolean = false,
    val isLiveOverride: Boolean = false,
    val liveOverrideEpoch: Long = 0L
)

data class ScheduleFeed(
    val updatedAt: String,
    val timezone: String,
    val favorites: List<String>,
    val games: List<ScheduleGame>,
    val playoffs: List<ScheduleGame> = emptyList(),
    val season: String = "2026-27",
    val totalUpcoming: Int = games.size,
    val totalPlayoffs: Int = playoffs.size,
    val fromCache: Boolean = false,
    val stale: Boolean = false,
    val updatedAtEpoch: Long = 0L,
    val fetchedAtEpochMs: Long = 0L,
    val liveOverrideApplied: Boolean = false,
    val liveOverrideEpoch: Long = 0L
)

data class SeasonGameSummary(
    val eventId: String,
    val dateWib: String, // YYYY-MM-DD
    val timeWib: String, // HH:mm WIB
    val tipoffWib: String,
    val tipoffEpoch: Long,
    val away: TeamInfo,
    val home: TeamInfo,
    val status: String,
    val statusText: String,
    val venue: String,
    val hasBoxScore: Boolean,
    val detailFile: String,
    val seasonType: Int = 2
)

data class SeasonResultsFeed(
    val season: String,
    val seasonStart: String,
    val updatedAt: String,
    val totalGames: Int,
    val months: List<String>,
    val games: List<SeasonGameSummary>,
    val fromCache: Boolean = false,
    val stale: Boolean = false,
    val updatedAtEpoch: Long = 0L,
    val fetchedAtEpochMs: Long = 0L
)

data class TeamStats(
    val rebounds: String = "-",
    val assists: String = "-",
    val steals: String = "-",
    val blocks: String = "-",
    val turnovers: String = "-",
    val fgPct: String = "-",
    val threePct: String = "-",
    val ftPct: String = "-",
    val fgMadeAtt: String = "-",
    val threeMadeAtt: String = "-",
    val ftMadeAtt: String = "-"
) {
    fun hasAnyData(): Boolean {
        return listOf(
            rebounds, assists, steals, blocks, turnovers,
            fgMadeAtt, threeMadeAtt, ftMadeAtt, fgPct, threePct, ftPct
        ).any { it.isNotBlank() && it != "-" }
    }
}

data class OddsSpread(
    val line: String = "",
    val away: String = "",
    val home: String = "",
    val awayOdds: String = "",
    val homeOdds: String = ""
) {
    fun hasAnyData(): Boolean = listOf(line, away, home, awayOdds, homeOdds).any { it.isNotBlank() }
}

data class OddsMoneyline(
    val away: String = "",
    val home: String = "",
    val awayFavorite: Boolean = false,
    val homeFavorite: Boolean = false
) {
    fun hasAnyData(): Boolean = away.isNotBlank() || home.isNotBlank()
}

data class OddsOverUnder(
    val total: String = "",
    val overOdds: String = "",
    val underOdds: String = ""
) {
    fun hasAnyData(): Boolean = total.isNotBlank() || overOdds.isNotBlank() || underOdds.isNotBlank()
}

data class GameOdds(
    val provider: String = "",
    val format: String = "decimal",
    val details: String = "",
    val spread: OddsSpread = OddsSpread(),
    val moneyline: OddsMoneyline = OddsMoneyline(),
    val overUnder: OddsOverUnder = OddsOverUnder()
) {
    fun hasAnyData(): Boolean {
        return details.isNotBlank() || spread.hasAnyData() || moneyline.hasAnyData() || overUnder.hasAnyData()
    }
}

data class PlayerBoxScore(
    val name: String,
    val position: String,
    val starter: Boolean,
    val dnp: Boolean,
    val min: String,
    val pts: String,
    val reb: String,
    val ast: String,
    val stl: String,
    val blk: String,
    val fg: String,
    val threePt: String,
    val ft: String,
    val athleteId: String = "",
    val headshotUrl: String = "",
    val jersey: String = "",
    val pf: String = "-",
    val tov: String = "-",
    val oreb: String = "-",
    val dreb: String = "-",
    val plusMinus: String = "-"
) {
    fun hasEspnExtendedStats(): Boolean {
        if (dnp) return false
        return listOf(pf, tov, oreb, dreb, plusMinus).any { it.isNotBlank() && it != "-" }
    }
}

data class NbaStandingTeam(
    val code: String,
    val name: String,
    val shortName: String,
    val logo: String
)

data class NbaStandingEntry(
    val rank: Int,
    val team: NbaStandingTeam,
    val wins: String,
    val losses: String,
    val record: String,
    val pct: String,
    val streak: String
)

data class NbaStandingGroup(
    val name: String,
    val abbreviation: String = "",
    val entries: List<NbaStandingEntry> = emptyList()
)

data class NbaStandingsFeed(
    val updatedAt: String,
    val season: String = "2026-27",
    val groups: List<NbaStandingGroup> = emptyList(),
    val fromCache: Boolean = false,
    val stale: Boolean = false,
    val updatedAtEpoch: Long = 0L,
    val fetchedAtEpochMs: Long = 0L,
    val source: String = ""
) {
    fun conferenceForTeam(code: String): String? {
        val canon = NbaEspnBoxScoreParser.canonicalNbaCode(code)
        if (canon.isBlank()) return null
        groups.forEach { group ->
            if (group.entries.any { NbaEspnBoxScoreParser.canonicalNbaCode(it.team.code) == canon }) {
                return group.abbreviation.ifBlank { group.name }
            }
        }
        return null
    }
}

data class PlayEvent(
    val sequence: Int,
    val period: Int,
    val periodLabel: String,
    val clock: String,
    val text: String,
    val awayScore: Int,
    val homeScore: Int,
    val scoringPlay: Boolean,
    val team: String
)

data class GameDetail(
    val eventId: String,
    val updatedAt: String,
    val status: String,
    val statusText: String,
    val tipoffWib: String,
    val venue: String,
    val away: TeamInfo,
    val home: TeamInfo,
    val awayStats: TeamStats,
    val homeStats: TeamStats,
    val awayBoxScore: List<PlayerBoxScore>,
    val homeBoxScore: List<PlayerBoxScore>,
    val playByPlay: List<PlayEvent>,
    val odds: GameOdds? = null,
    val seasonType: Int = 2,
    val seasonTypeLabel: String = "Regular Season",
    val seriesNote: String = "",
    val tipoffEpoch: Long = 0L,
    val fromCache: Boolean = false,
    val stale: Boolean = false,
    val updatedAtEpoch: Long = 0L,
    val fetchedAtEpochMs: Long = 0L,
    val isLiveOverride: Boolean = false,
    val liveOverrideEpoch: Long = 0L,
    val boxScoreParseFailed: Boolean = false
) {
    fun hasBoxScorePlayers(): Boolean = awayBoxScore.isNotEmpty() || homeBoxScore.isNotEmpty()

    fun hasEspnExtendedBoxScore(): Boolean {
        return (awayBoxScore + homeBoxScore).any { it.hasEspnExtendedStats() }
    }

    fun boxScoreFingerprint(): String {
        fun side(players: List<PlayerBoxScore>): String {
            return players.joinToString(";") { p ->
                "${p.athleteId}:${p.min}:${p.pts}:${p.reb}:${p.ast}:${p.stl}:${p.blk}:${p.pf}:${p.tov}:${p.oreb}:${p.dreb}:${p.fg}:${p.ft}:${p.threePt}:${p.plusMinus}:${p.dnp}"
            }
        }
        return "${side(awayBoxScore)}/${side(homeBoxScore)}"
    }
}
