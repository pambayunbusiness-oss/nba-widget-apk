package com.pambayun.nbawidget.ui

import android.content.Context
import android.content.Intent
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.NbaJsonParser
import com.pambayun.nbawidget.data.PlayerBoxScore
import com.pambayun.nbawidget.data.PreparedFootballMatch

object MatchCardShare {

    fun shareNba(context: Context, detail: GameDetail?, fallback: NbaShareFallback) {
        val text = buildNbaCard(detail, fallback)
        shareText(context, text)
    }

    fun shareFootball(
        context: Context,
        prepared: PreparedFootballMatch?,
        detail: FootballGameDetail?,
        fallback: FootballShareFallback
    ) {
        val text = buildFootballCard(prepared, detail, fallback)
        shareText(context, text)
    }

    private fun shareText(context: Context, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Kartu Pertandingan")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, "Bagikan Kartu Pertandingan"))
    }

    private fun buildNbaCard(detail: GameDetail?, fallback: NbaShareFallback): String {
        val awayCode = detail?.away?.code?.ifBlank { fallback.awayCode } ?: fallback.awayCode
        val homeCode = detail?.home?.code?.ifBlank { fallback.homeCode } ?: fallback.homeCode
        val awayName = detail?.away?.name?.ifBlank { fallback.awayName } ?: fallback.awayName
        val homeName = detail?.home?.name?.ifBlank { fallback.homeName } ?: fallback.homeName
        val awayScore = detail?.away?.score?.ifBlank { fallback.awayScore } ?: fallback.awayScore
        val homeScore = detail?.home?.score?.ifBlank { fallback.homeScore } ?: fallback.homeScore
        val status = detail?.statusText?.ifBlank { detail.status } ?: fallback.statusText.ifBlank { fallback.status }
        val venue = detail?.venue?.ifBlank { fallback.venue } ?: fallback.venue

        return buildString {
            appendLine("🏀 Kartu Pertandingan NBA")
            appendLine("$awayName ($awayCode)  $awayScore - $homeScore  $homeName ($homeCode)")
            appendLine("Status: ${status.ifBlank { "PRE" }}")
            if (venue.isNotBlank()) appendLine("Venue: $venue")
            appendLine()
            appendLine("Top performer:")
            appendLine("• $awayCode: ${topPerformerLine(detail?.awayBoxScore.orEmpty())}")
            appendLine("• $homeCode: ${topPerformerLine(detail?.homeBoxScore.orEmpty())}")
            appendLine()
            appendLine("Odds desimal:")
            append(nbaOddsLines(detail, awayCode, homeCode))
        }.trim()
    }

    private fun buildFootballCard(
        prepared: PreparedFootballMatch?,
        detail: FootballGameDetail?,
        fallback: FootballShareFallback
    ): String {
        val resolved = detail ?: prepared?.detail
        val league = resolved?.leagueName?.ifBlank { fallback.leagueName } ?: fallback.leagueName
        val homeCode = resolved?.home?.code?.ifBlank { fallback.homeCode } ?: fallback.homeCode
        val awayCode = resolved?.away?.code?.ifBlank { fallback.awayCode } ?: fallback.awayCode
        val homeName = resolved?.home?.name?.ifBlank { fallback.homeName } ?: fallback.homeName
        val awayName = resolved?.away?.name?.ifBlank { fallback.awayName } ?: fallback.awayName
        val homeScore = resolved?.home?.score?.ifBlank { fallback.homeScore } ?: fallback.homeScore
        val awayScore = resolved?.away?.score?.ifBlank { fallback.awayScore } ?: fallback.awayScore
        val status = resolved?.matchClock?.ifBlank { resolved.statusText }?.ifBlank { resolved.status }
            ?: fallback.statusText.ifBlank { fallback.status }
        val venue = resolved?.venue?.ifBlank { fallback.venue } ?: fallback.venue

        val homeScorers = prepared?.homeScorerLines.orEmpty().map { it.displayText }.filter { it.isNotBlank() }
        val awayScorers = prepared?.awayScorerLines.orEmpty().map { it.displayText }.filter { it.isNotBlank() }

        return buildString {
            appendLine("⚽ Kartu Pertandingan${if (league.isNotBlank()) " • $league" else ""}")
            appendLine("$homeName ($homeCode)  $homeScore - $awayScore  $awayName ($awayCode)")
            appendLine("Status: ${status.ifBlank { "PRE" }}")
            if (venue.isNotBlank()) appendLine("Venue: $venue")
            appendLine()
            appendLine("Pencetak gol:")
            appendLine("• $homeCode: ${if (homeScorers.isEmpty()) "belum ada" else homeScorers.joinToString(", ")}")
            appendLine("• $awayCode: ${if (awayScorers.isEmpty()) "belum ada" else awayScorers.joinToString(", ")}")
            appendLine()
            appendLine("Odds desimal:")
            append(footballOddsLines(resolved, homeCode, awayCode))
        }.trim()
    }

    private fun topPerformerLine(players: List<PlayerBoxScore>): String {
        val top = players
            .filter { !it.dnp }
            .maxByOrNull { it.pts.toIntOrNull() ?: -1 }
        if (top == null || top.name.isBlank()) return "belum tersedia"
        val pts = top.pts.ifBlank { "-" }
        val reb = top.reb.ifBlank { "-" }
        val ast = top.ast.ifBlank { "-" }
        return "${top.name} • $pts PTS, $reb REB, $ast AST"
    }

    private fun nbaOddsLines(detail: GameDetail?, awayCode: String, homeCode: String): String {
        val odds = detail?.odds
        if (odds == null || !odds.hasAnyData()) return "Odds belum tersedia untuk laga ini"
        val mlAway = NbaJsonParser.toDecimalOdds(odds.moneyline.away).ifBlank { "-" }
        val mlHome = NbaJsonParser.toDecimalOdds(odds.moneyline.home).ifBlank { "-" }
        val spreadAway = NbaJsonParser.toDecimalOdds(odds.spread.awayOdds).ifBlank { "-" }
        val spreadHome = NbaJsonParser.toDecimalOdds(odds.spread.homeOdds).ifBlank { "-" }
        val over = NbaJsonParser.toDecimalOdds(odds.overUnder.overOdds).ifBlank { "-" }
        val under = NbaJsonParser.toDecimalOdds(odds.overUnder.underOdds).ifBlank { "-" }
        return buildString {
            appendLine("• Moneyline: $awayCode $mlAway • $homeCode $mlHome")
            if (odds.spread.hasAnyData()) {
                val line = odds.spread.line.ifBlank { odds.spread.away.ifBlank { odds.spread.home } }
                appendLine("• Spread${if (line.isNotBlank()) " $line" else ""}: $awayCode $spreadAway • $homeCode $spreadHome")
            }
            if (odds.overUnder.hasAnyData()) {
                val total = odds.overUnder.total.ifBlank { "-" }
                append("• O/U $total: Over $over • Under $under")
            }
        }.trim()
    }

    private fun footballOddsLines(detail: FootballGameDetail?, homeCode: String, awayCode: String): String {
        val odds = detail?.odds
        if (odds == null || !odds.hasAnyData()) return "Odds belum tersedia untuk laga ini"
        val home = NbaJsonParser.toDecimalOdds(odds.home.orEmpty()).ifBlank { "-" }
        val draw = NbaJsonParser.toDecimalOdds(odds.draw.orEmpty()).ifBlank { "-" }
        val away = NbaJsonParser.toDecimalOdds(odds.away.orEmpty()).ifBlank { "-" }
        val spreadHome = NbaJsonParser.toDecimalOdds(odds.spread.homeOdds.orEmpty()).ifBlank { "-" }
        val spreadAway = NbaJsonParser.toDecimalOdds(odds.spread.awayOdds.orEmpty()).ifBlank { "-" }
        val over = NbaJsonParser.toDecimalOdds(odds.overUnder.overOdds.orEmpty()).ifBlank { "-" }
        val under = NbaJsonParser.toDecimalOdds(odds.overUnder.underOdds.orEmpty()).ifBlank { "-" }
        return buildString {
            appendLine("• 1X2: $homeCode $home • X $draw • $awayCode $away")
            val line = odds.spread.line?.takeIf { it.isNotBlank() }
            if (line != null || spreadHome != "-" || spreadAway != "-") {
                appendLine("• Handicap${if (line != null) " $line" else ""}: $homeCode $spreadHome • $awayCode $spreadAway")
            }
            val total = odds.overUnder.total?.takeIf { it.isNotBlank() }
            if (total != null || over != "-" || under != "-") {
                append("• O/U ${total ?: "-"}: Over $over • Under $under")
            }
        }.trim()
    }

    data class NbaShareFallback(
        val awayCode: String,
        val awayName: String,
        val awayScore: String,
        val homeCode: String,
        val homeName: String,
        val homeScore: String,
        val status: String,
        val statusText: String,
        val venue: String
    )

    data class FootballShareFallback(
        val leagueName: String,
        val homeCode: String,
        val homeName: String,
        val homeScore: String,
        val awayCode: String,
        val awayName: String,
        val awayScore: String,
        val status: String,
        val statusText: String,
        val venue: String
    )
}
