package com.pambayun.nbawidget.data

/**
 * Match detail plus the UI groupings that used to be recomputed on the main thread
 * every time a match screen opened.
 */
data class PreparedFootballMatch(
    val detail: FootballGameDetail,
    val homeScorerLines: List<FootballGoalScorerLine>,
    val awayScorerLines: List<FootballGoalScorerLine>,
    val homeBench: List<FootballLineupPlayer>,
    val awayBench: List<FootballLineupPlayer>,
    val homePitchCoords: List<Pair<Float, Float>>,
    val awayPitchCoords: List<Pair<Float, Float>>
) {
    companion object {
        fun from(detail: FootballGameDetail): PreparedFootballMatch {
            val homeStarters = detail.lineups.home?.starters.orEmpty().take(11)
            val awayStarters = detail.lineups.away?.starters.orEmpty().take(11)
            return PreparedFootballMatch(
                detail = detail,
                homeScorerLines = FootballMatchEvents.groupedScorerLines(detail.goalScorers, detail.home.code),
                awayScorerLines = FootballMatchEvents.groupedScorerLines(detail.goalScorers, detail.away.code),
                homeBench = FootballMatchEvents.sortBench(detail.lineups.home?.substitutes.orEmpty()),
                awayBench = FootballMatchEvents.sortBench(detail.lineups.away?.substitutes.orEmpty()),
                homePitchCoords = FootballPitchLayout.screenCoords(
                    homeStarters,
                    detail.lineups.home?.formation,
                    isHome = true
                ),
                awayPitchCoords = FootballPitchLayout.screenCoords(
                    awayStarters,
                    detail.lineups.away?.formation,
                    isHome = false
                )
            )
        }
    }
}
