package com.pambayun.nbawidget.ui

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.pambayun.nbawidget.data.DeterministicMatchNarrativeBuilder
import com.pambayun.nbawidget.data.FootballCompetitionLabels
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.MatchMomentSummary
import com.pambayun.nbawidget.data.MatchNarrative
import com.pambayun.nbawidget.data.MatchNarrativeRequest
import com.pambayun.nbawidget.data.MatchNarrativeResolver
import com.pambayun.nbawidget.data.NbaJsonParser
import com.pambayun.nbawidget.data.PlayerBoxScore
import com.pambayun.nbawidget.data.PreparedFootballMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.io.File
import java.io.FileOutputStream

object MatchCardShare {

    private const val FALLBACK_MOMENTS = "Ringkasan momen kunci menyusul dari jalannya laga"
    private const val CARD_WIDTH = 720
    private const val CARD_PADDING = 36
    private val footballShareInFlight = AtomicBoolean(false)

    fun shareNba(context: Context, detail: GameDetail?, fallback: NbaShareFallback) {
        val text = buildNbaCard(detail, fallback)
        shareCard(context, text, "nba")
    }

    fun shareFootball(
        context: Context,
        prepared: PreparedFootballMatch?,
        detail: FootballGameDetail?,
        fallback: FootballShareFallback,
        eventId: String = detail?.eventId ?: prepared?.detail?.eventId.orEmpty(),
        leagueKey: String = detail?.leagueKey ?: prepared?.detail?.leagueKey.orEmpty()
    ) {
        val owner = context as? LifecycleOwner
        if (owner == null) {
            val request = narrativeRequest(context, prepared, detail, fallback, eventId, leagueKey)
            val narrative = DeterministicMatchNarrativeBuilder().build(request)
            val visuals = MatchCardBitmapRenderer.loadVisuals(
                context,
                request.leagueKey,
                fallback.leagueName,
                request.homeCode,
                request.awayCode
            )
            val uri = MatchCardBitmapRenderer.renderFootball(
                context.applicationContext, prepared, detail, fallback, narrative,
                request.leagueKey, request.eventId, visuals
            )
            if (uri != null) shareImageOnly(context, uri)
            return
        }
        if (!footballShareInFlight.compareAndSet(false, true)) return
        owner.lifecycleScope.launch {
            try {
                val request = narrativeRequest(context, prepared, detail, fallback, eventId, leagueKey)
                val narrative = withContext(Dispatchers.IO) {
                    runCatching { MatchNarrativeResolver.resolve(request) }.getOrElse {
                        DeterministicMatchNarrativeBuilder().build(request)
                    }
                }
                val visuals = withContext(Dispatchers.IO) {
                    MatchCardBitmapRenderer.loadVisuals(
                        context.applicationContext,
                        request.leagueKey,
                        fallback.leagueName.ifBlank { request.resolvedDetail?.leagueName.orEmpty() },
                        request.homeCode,
                        request.awayCode
                    )
                }
                val uri = withContext(Dispatchers.Default) {
                    runCatching {
                        MatchCardBitmapRenderer.renderFootball(
                            context.applicationContext,
                            prepared,
                            detail,
                            fallback,
                            narrative,
                            request.leagueKey,
                            request.eventId,
                            visuals
                        )
                    }.getOrNull()
                }
                val activity = context as? Activity
                if (activity != null && (activity.isFinishing || activity.isDestroyed)) return@launch
                if (uri != null) shareImageOnly(context, uri)
            } finally {
                footballShareInFlight.set(false)
            }
        }
    }

    private fun shareImageOnly(context: Context, imageUri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, imageUri)
            clipData = ClipData.newRawUri("Kartu Pertandingan", imageUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Bagikan Kartu Pertandingan")
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(chooser)
    }

    private fun narrativeRequest(
        context: Context,
        prepared: PreparedFootballMatch?,
        detail: FootballGameDetail?,
        fallback: FootballShareFallback,
        eventId: String,
        leagueKey: String
    ): MatchNarrativeRequest {
        val resolved = detail ?: prepared?.detail
        return MatchNarrativeRequest(
            context = context.applicationContext,
            eventId = eventId.ifBlank { resolved?.eventId.orEmpty() },
            leagueKey = leagueKey.ifBlank { resolved?.leagueKey.orEmpty() },
            detail = resolved,
            prepared = prepared,
            homeName = resolved?.home?.name?.ifBlank { fallback.homeName } ?: fallback.homeName,
            awayName = resolved?.away?.name?.ifBlank { fallback.awayName } ?: fallback.awayName,
            homeCode = resolved?.home?.code?.ifBlank { fallback.homeCode } ?: fallback.homeCode,
            awayCode = resolved?.away?.code?.ifBlank { fallback.awayCode } ?: fallback.awayCode,
            homeScore = resolved?.home?.score?.ifBlank { fallback.homeScore } ?: fallback.homeScore,
            awayScore = resolved?.away?.score?.ifBlank { fallback.awayScore } ?: fallback.awayScore,
            status = resolved?.status ?: fallback.status,
            statusText = resolved?.statusText?.ifBlank { fallback.statusText } ?: fallback.statusText,
            venue = resolved?.venue?.ifBlank { fallback.venue } ?: fallback.venue
        )
    }

    private fun shareCard(context: Context, text: String, kind: String) {
        val owner = context as? LifecycleOwner
        if (owner == null) {
            shareText(context, text, null)
            return
        }
        owner.lifecycleScope.launch {
            val uri = withContext(Dispatchers.Default) {
                runCatching { renderShareBitmap(context.applicationContext, text, kind) }.getOrNull()
            }
            val activity = context as? Activity
            if (activity != null && (activity.isFinishing || activity.isDestroyed)) return@launch
            shareText(context, text, uri)
        }
    }

    private fun shareText(context: Context, text: String, imageUri: Uri?) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (imageUri != null) "image/png" else "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Kartu Pertandingan")
            putExtra(Intent.EXTRA_TEXT, text)
            if (imageUri != null) {
                putExtra(Intent.EXTRA_STREAM, imageUri)
                clipData = ClipData.newRawUri("Kartu Pertandingan", imageUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        context.startActivity(Intent.createChooser(intent, "Bagikan Kartu Pertandingan"))
    }

    private fun renderShareBitmap(context: Context, text: String, kind: String): Uri? {
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F8F7FC")
            textSize = 28f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val contentWidth = CARD_WIDTH - (CARD_PADDING * 2)
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, bodyPaint, contentWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(6f, 1f)
            .setIncludePad(false)
            .build()
        val height = (CARD_PADDING * 2 + layout.height + 24).coerceAtLeast(420)
        val bitmap = Bitmap.createBitmap(CARD_WIDTH, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.parseColor("#0D0718"))
            val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#32F072")
            }
            canvas.drawRect(0f, 0f, CARD_WIDTH.toFloat(), 10f, accent)
            canvas.save()
            canvas.translate(CARD_PADDING.toFloat(), CARD_PADDING.toFloat())
            layout.draw(canvas)
            canvas.restore()

            val dir = File(context.cacheDir, "share_cards").apply { mkdirs() }
            val file = File(dir, "match_card_$kind.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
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
        val moments = MatchMomentSummary.nbaShareLines(detail)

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
            appendLine(nbaOddsLines(detail, awayCode, homeCode))
            appendLine()
            append(momentsSection(moments))
        }.trim()
    }

    private fun buildFootballCard(
        prepared: PreparedFootballMatch?,
        detail: FootballGameDetail?,
        fallback: FootballShareFallback,
        narrative: MatchNarrative?
    ): String {
        val resolved = detail ?: prepared?.detail
        val league = FootballCompetitionLabels.shareLabel(
            resolved?.leagueKey.orEmpty(),
            resolved?.leagueName?.ifBlank { fallback.leagueName } ?: fallback.leagueName,
            resolved?.round.orEmpty()
        )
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
        val moments = narrative?.shareLines().orEmpty()

        return buildString {
            appendLine("⚽ Kartu Pertandingan${if (league.isNotBlank()) " • $league" else ""}")
            appendLine("$homeName ($homeCode)  $homeScore - $awayScore  $awayName ($awayCode)")
            appendLine("Status: ${status.ifBlank { "PRE" }}")
            if (venue.isNotBlank()) appendLine("Venue: $venue")
            appendLine()
            val totalScore = (homeScore.toIntOrNull() ?: 0) + (awayScore.toIntOrNull() ?: 0)
            appendLine("Pencetak gol:")
            appendLine("• $homeCode: ${homeScorers.ifEmpty { listOf(emptyFootballScorerLabel(homeScore, totalScore)) }.joinToString(", ")}")
            appendLine("• $awayCode: ${awayScorers.ifEmpty { listOf(emptyFootballScorerLabel(awayScore, totalScore)) }.joinToString(", ")}")
            appendLine()
            if (resolved?.odds?.hasAnyData() == true) {
                appendLine("Odds desimal:")
                appendLine(footballOddsLines(resolved, homeCode, awayCode))
                appendLine()
            }
            append(momentsSection(moments))
        }.trim()
    }

    private fun momentsSection(lines: List<String>): String {
        return buildString {
            appendLine("Jalan Pertandingan & Momen Kunci")
            if (lines.isEmpty()) {
                append("• $FALLBACK_MOMENTS")
            } else {
                lines.take(4).forEachIndexed { index, line ->
                    if (index > 0) appendLine()
                    append("• $line")
                }
            }
        }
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

    private fun emptyFootballScorerLabel(teamScore: String, totalScore: Int): String {
        val scored = teamScore.toIntOrNull() ?: 0
        return when {
            scored > 0 -> "Gol tercatat di papan skor"
            totalScore > 0 -> "Tidak mencetak gol"
            else -> "Belum tercetak gol"
        }
    }

    private fun footballOddsLines(detail: FootballGameDetail?, homeCode: String, awayCode: String): String {
        val odds = detail?.odds
        if (odds == null || !odds.hasAnyData()) return ""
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
