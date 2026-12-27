package com.pambayun.nbawidget.data

/**
 * Competitions aggregated by the favorite-team widget.
 * Core leagues reuse the existing EPL / Serie A / UCL caches.
 * Extra leagues, European cups, and domestic cups are cached separately so
 * [FootballLeague] and the existing football widgets stay unchanged.
 */
data class FavoriteTeamCompetition(
    val key: String,
    val slug: String,
    val displayName: String,
    val badge: String,
    val scheduleFileName: String,
    val defaultLogoUrl: String,
    val defaultLogoDarkUrl: String,
    val coreLeague: FootballLeague? = null
) {
    val isCoreLeague: Boolean get() = coreLeague != null

    companion object {
        val ALL: List<FavoriteTeamCompetition> = listOf(
            FavoriteTeamCompetition(
                key = "epl",
                slug = "eng.1",
                displayName = "Premier League",
                badge = "EPL",
                scheduleFileName = FootballLeague.EPL.scheduleFileName,
                defaultLogoUrl = FootballLeague.EPL.defaultLogoUrl,
                defaultLogoDarkUrl = FootballLeague.EPL.defaultLogoDarkUrl,
                coreLeague = FootballLeague.EPL
            ),
            FavoriteTeamCompetition(
                key = "seriea",
                slug = "ita.1",
                displayName = "Serie A",
                badge = "SA",
                scheduleFileName = FootballLeague.SERIE_A.scheduleFileName,
                defaultLogoUrl = FootballLeague.SERIE_A.defaultLogoUrl,
                defaultLogoDarkUrl = FootballLeague.SERIE_A.defaultLogoDarkUrl,
                coreLeague = FootballLeague.SERIE_A
            ),
            FavoriteTeamCompetition(
                key = "laliga",
                slug = "esp.1",
                displayName = "La Liga",
                badge = "LL",
                scheduleFileName = "football_laliga_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/15.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/15.png"
            ),
            FavoriteTeamCompetition(
                key = "bundesliga",
                slug = "ger.1",
                displayName = "Bundesliga",
                badge = "BL",
                scheduleFileName = "football_bundesliga_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/10.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/10.png"
            ),
            FavoriteTeamCompetition(
                key = "ligue1",
                slug = "fra.1",
                displayName = "Ligue 1",
                badge = "L1",
                scheduleFileName = "football_ligue1_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/9.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/9.png"
            ),
            FavoriteTeamCompetition(
                key = "ucl",
                slug = "uefa.champions",
                displayName = "UEFA Champions League",
                badge = "UCL",
                scheduleFileName = FootballLeague.UCL.scheduleFileName,
                defaultLogoUrl = FootballLeague.UCL.defaultLogoUrl,
                defaultLogoDarkUrl = FootballLeague.UCL.defaultLogoDarkUrl,
                coreLeague = FootballLeague.UCL
            ),
            FavoriteTeamCompetition(
                key = "uel",
                slug = "uefa.europa",
                displayName = "UEFA Europa League",
                badge = "UEL",
                scheduleFileName = "football_uel_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/2310.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/2310.png"
            ),
            FavoriteTeamCompetition(
                key = "uecl",
                slug = "uefa.europa.conf",
                displayName = "UEFA Conference League",
                badge = "UECL",
                scheduleFileName = "football_uecl_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/20296.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/20296.png"
            ),
            FavoriteTeamCompetition(
                key = "facup",
                slug = "eng.fa",
                displayName = "FA Cup",
                badge = "FAC",
                scheduleFileName = "football_facup_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/40.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/40.png"
            ),
            FavoriteTeamCompetition(
                key = "eflcup",
                slug = "eng.league_cup",
                displayName = "EFL Cup",
                badge = "EFL",
                scheduleFileName = "football_eflcup_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/41.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/41.png"
            ),
            FavoriteTeamCompetition(
                key = "copadelrey",
                slug = "esp.copa_del_rey",
                displayName = "Copa del Rey",
                badge = "CDR",
                scheduleFileName = "football_copadelrey_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/80.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/80.png"
            ),
            FavoriteTeamCompetition(
                key = "coppaitalia",
                slug = "ita.coppa_italia",
                displayName = "Coppa Italia",
                badge = "CI",
                scheduleFileName = "football_coppaitalia_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/2192.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/2192.png"
            ),
            FavoriteTeamCompetition(
                key = "dfbpokal",
                slug = "ger.dfb_pokal",
                displayName = "DFB-Pokal",
                badge = "DFB",
                scheduleFileName = "football_dfbpokal_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/2061.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/2061.png"
            ),
            FavoriteTeamCompetition(
                key = "coupedefrance",
                slug = "fra.coupe_de_france",
                displayName = "Coupe de France",
                badge = "CDF",
                scheduleFileName = "football_coupedefrance_schedule.json",
                defaultLogoUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500/182.png",
                defaultLogoDarkUrl = "https://a.espncdn.com/i/leaguelogos/soccer/500-dark/182.png"
            )
        )

        val EXTRA: List<FavoriteTeamCompetition> = ALL.filterNot { it.isCoreLeague }

        fun fromKey(raw: String?): FavoriteTeamCompetition? {
            val key = raw.orEmpty().trim().lowercase()
            if (key.isEmpty()) return null
            return ALL.firstOrNull { it.key == key || it.slug == key }
        }

        fun badgeFor(game: FootballGame): String {
            fromKey(game.leagueKey)?.badge?.let { return it }
            val name = game.leagueName.ifBlank { game.league }.trim()
            if (name.isBlank()) return "FB"
            val compact = name.split(" ", "-", "/")
                .mapNotNull { token -> token.firstOrNull()?.uppercaseChar()?.toString() }
                .joinToString("")
            return compact.take(4).ifBlank { name.take(3).uppercase() }
        }
    }
}
