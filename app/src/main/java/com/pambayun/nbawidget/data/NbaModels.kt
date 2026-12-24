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
    val venue: String,
    val isFavorite: Boolean,
    val detailFile: String
)

data class ScheduleFeed(
    val updatedAt: String,
    val timezone: String,
    val favorites: List<String>,
    val games: List<ScheduleGame>,
    val fromCache: Boolean = false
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
    val detailFile: String
)

data class SeasonResultsFeed(
    val season: String,
    val seasonStart: String,
    val updatedAt: String,
    val totalGames: Int,
    val months: List<String>,
    val games: List<SeasonGameSummary>,
    val fromCache: Boolean = false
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
        return listOf(rebounds, assists, steals, blocks, turnovers, fgPct, threePct, ftPct)
            .any { it.isNotBlank() && it != "-" }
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
    val ft: String
)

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
    val fromCache: Boolean = false
)
