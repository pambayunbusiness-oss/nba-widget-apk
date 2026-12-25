package com.pambayun.nbawidget.data

enum class FootballLeague(
    val key: String,
    val slug: String,
    val displayName: String,
    val scheduleFileName: String,
    val standingsFileName: String,
    val defaultLogoUrl: String,
    val defaultLogoDarkUrl: String
) {
    EPL(
        key = "epl",
        slug = "eng.1",
        displayName = "Premier League",
        scheduleFileName = "football_epl_schedule.json",
        standingsFileName = "football_epl_standings.json",
        defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/23.png",
        defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/23.png"
    ),
    SERIE_A(
        key = "seriea",
        slug = "ita.1",
        displayName = "Serie A",
        scheduleFileName = "football_seriea_schedule.json",
        standingsFileName = "football_seriea_standings.json",
        defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/12.png",
        defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/12.png"
    ),
    UCL(
        key = "ucl",
        slug = "uefa.champions",
        displayName = "UEFA Champions League",
        scheduleFileName = "football_ucl_schedule.json",
        standingsFileName = "football_ucl_standings.json",
        defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/2.png",
        defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/2.png"
    );

    companion object {
        fun fromKey(raw: String): FootballLeague {
            val normalized = raw.trim().lowercase()
            return values().firstOrNull { it.key == normalized || it.slug == normalized } ?: EPL
        }
    }
}

data class FootballTeamInfo(
    val code: String,
    val name: String,
    val shortName: String,
    val logo: String,
    val score: String = "0",
    val record: String = "",
    val form: String = ""
)

data class FootballGame(
    val eventId: String,
    val league: String,
    val leagueKey: String,
    val leagueName: String,
    val leagueLogoUrl: String,
    val home: FootballTeamInfo,
    val away: FootballTeamInfo,
    val status: String, // LIVE, PRE, FINAL
    val statusText: String,
    val matchClock: String = "",
    val kickoffWib: String,
    val kickoffTimeWib: String,
    val kickoffTimeShortWib: String = "",
    val kickoffDateWib: String = "",
    val kickoffDateShortWib: String = "",
    val kickoffDayWib: String = "",
    val kickoffIso: String = "",
    val kickoffEpoch: Long = 0L,
    val venue: String = "",
    val round: String = "",
    val detailFile: String = "",
    val hasOdds: Boolean = false,
    val hasLineup: Boolean = false
)

data class FootballScheduleFeed(
    val league: String,
    val leagueKey: String,
    val leagueName: String,
    val leagueLogoUrl: String,
    val leagueLogoDarkUrl: String,
    val updatedAt: String,
    val timezone: String = "Asia/Jakarta",
    val season: String = "2026-27",
    val totalUpcoming: Int = 0,
    val totalRecent: Int = 0,
    val games: List<FootballGame> = emptyList(),
    val recentResults: List<FootballGame> = emptyList(),
    val fromCache: Boolean = false
)

data class FootballStandingEntry(
    val rank: Int,
    val rankChange: Int = 0,
    val team: FootballTeamInfo,
    val played: Int = 0,
    val wins: Int = 0,
    val draws: Int = 0,
    val losses: Int = 0,
    val goalsFor: Int = 0,
    val goalsAgainst: Int = 0,
    val goalDiff: String = "0",
    val points: Int = 0,
    val note: String? = null,
    val noteColor: String? = null
)

data class FootballStandingGroup(
    val name: String,
    val entries: List<FootballStandingEntry> = emptyList()
)

data class FootballStandingsFeed(
    val league: String,
    val leagueKey: String,
    val leagueName: String,
    val leagueLogoUrl: String,
    val leagueLogoDarkUrl: String,
    val updatedAt: String,
    val season: String = "2026-27",
    val groups: List<FootballStandingGroup> = emptyList(),
    val fromCache: Boolean = false
)

data class FootballTeamStats(
    val possession: String = "-",
    val shots: String = "-",
    val shotsOnTarget: String = "-",
    val corners: String = "-",
    val fouls: String = "-",
    val yellowCards: String = "-",
    val redCards: String = "-",
    val offsides: String = "-",
    val saves: String = "-",
    val passes: String = "-",
    val passAccuracy: String = "-",
    val accuratePasses: String = "-"
) {
    fun hasAnyData(): Boolean {
        return listOf(possession, shots, shotsOnTarget, corners, fouls, yellowCards, redCards, offsides, saves)
            .any { it.isNotBlank() && it != "-" }
    }
}

data class FootballPlayerStats(
    val goals: Int = 0,
    val assists: Int = 0,
    val yellowCards: Int = 0,
    val redCards: Int = 0,
    val shots: Int = 0,
    val shotsOnTarget: Int = 0,
    val saves: Int = 0,
    val foulsCommitted: Int = 0,
    val foulsSuffered: Int = 0
)

data class FootballLineupPlayer(
    val athleteId: String?,
    val name: String,
    val shortName: String,
    val jersey: String,
    val position: String,
    val positionName: String,
    val starter: Boolean,
    val active: Boolean,
    val subbedIn: Boolean,
    val subbedOut: Boolean,
    val formationPlace: Int?,
    val coordX: Float?,
    val coordY: Float?,
    val rating: Float?,
    val headshotUrl: String?,
    val jerseyImageUrl: String?,
    val stats: FootballPlayerStats = FootballPlayerStats()
) {
    /** Best available miniface/portrait URL (prefers real headshot, falls back to jersey cutout). */
    val preferredImageUrl: String
        get() = headshotUrl?.takeIf { it.isNotBlank() }
            ?: jerseyImageUrl?.takeIf { it.isNotBlank() }
            ?: ""

    val cacheKey: String
        get() = athleteId?.takeIf { it.isNotBlank() }
            ?: "${position}_${jersey}_${shortName}".lowercase()
}

data class FootballTeamLineup(
    val teamCode: String,
    val teamName: String,
    val formation: String?,
    val starters: List<FootballLineupPlayer> = emptyList(),
    val substitutes: List<FootballLineupPlayer> = emptyList()
)

data class FootballLineups(
    val available: Boolean = false,
    val home: FootballTeamLineup? = null,
    val away: FootballTeamLineup? = null
)

data class FootballSpreadOdds(
    val line: String? = null,
    val homeOdds: String? = null,
    val awayOdds: String? = null
)

data class FootballOverUnderOdds(
    val total: String? = null,
    val overOdds: String? = null,
    val underOdds: String? = null
)

data class FootballOdds(
    val provider: String? = null,
    val format: String = "decimal",
    val details: String? = null,
    val home: String? = null,
    val draw: String? = null,
    val away: String? = null,
    val homeFavorite: Boolean = false,
    val awayFavorite: Boolean = false,
    val spread: FootballSpreadOdds = FootballSpreadOdds(),
    val overUnder: FootballOverUnderOdds = FootballOverUnderOdds()
) {
    fun hasAnyData(): Boolean {
        return !home.isNullOrBlank() ||
            !draw.isNullOrBlank() ||
            !away.isNullOrBlank() ||
            !details.isNullOrBlank() ||
            !spread.line.isNullOrBlank() ||
            !overUnder.total.isNullOrBlank()
    }
}

data class FootballH2hTeamScore(
    val code: String,
    val name: String,
    val score: String
)

data class FootballH2hMeeting(
    val eventId: String,
    val dateIso: String,
    val dateWib: String,
    val competition: String,
    val home: FootballH2hTeamScore,
    val away: FootballH2hTeamScore
)

data class FootballH2h(
    val title: String,
    val summary: String?,
    val seriesScore: String?,
    val totalMeetings: Int,
    val homeWins: Int,
    val draws: Int,
    val awayWins: Int,
    val meetings: List<FootballH2hMeeting> = emptyList()
)

data class FootballKeyEvent(
    val sequence: Int,
    val period: Int,
    val clock: String,
    val type: String,
    val text: String,
    val scoringPlay: Boolean,
    val team: String
)

data class FootballGameDetail(
    val eventId: String,
    val league: String,
    val leagueKey: String,
    val leagueName: String,
    val leagueLogoUrl: String,
    val leagueLogoDarkUrl: String,
    val updatedAt: String,
    val timezone: String = "Asia/Jakarta",
    val status: String,
    val statusText: String,
    val matchClock: String = "",
    val kickoffWib: String,
    val kickoffIso: String = "",
    val kickoffEpoch: Long = 0L,
    val venue: String = "",
    val attendance: Int? = null,
    val round: String = "",
    val home: FootballTeamInfo,
    val away: FootballTeamInfo,
    val homeStats: FootballTeamStats = FootballTeamStats(),
    val awayStats: FootballTeamStats = FootballTeamStats(),
    val lineups: FootballLineups = FootballLineups(),
    val odds: FootballOdds? = null,
    val h2h: FootballH2h? = null,
    val keyEvents: List<FootballKeyEvent> = emptyList(),
    val fromCache: Boolean = false
)
