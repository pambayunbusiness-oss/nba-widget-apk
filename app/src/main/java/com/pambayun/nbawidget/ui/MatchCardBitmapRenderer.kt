package com.pambayun.nbawidget.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.FileProvider
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.FootballCompetitionLabels
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.MatchNarrative
import com.pambayun.nbawidget.data.MatchNarrativeBlockId
import com.pambayun.nbawidget.data.NbaJsonParser
import com.pambayun.nbawidget.data.PreparedFootballMatch
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

/**
 * Renders a full-bleed 9:16 editorial football share card as a PNG bitmap.
 */
internal object MatchCardBitmapRenderer {

    const val WIDTH = 1080
    const val HEIGHT = 1920
    private const val WATERMARK_ALPHA = 13 // 0.05f * 255

    data class Visuals(
        val mascot: Bitmap?,
        val leagueLogo: Bitmap?,
        val homeLogo: Bitmap?,
        val awayLogo: Bitmap?
    )

    fun loadVisuals(
        context: Context,
        leagueKey: String,
        leagueName: String,
        homeCode: String,
        awayCode: String
    ): Visuals {
        val app = context.applicationContext
        val league = resolveLeague(leagueKey, leagueName)
        val mascotSrc = drawableBitmap(app, R.drawable.ic_app_header_logo, 192)
        val mascot = mascotSrc?.let { circularCrop(it, 192) }
        if (mascotSrc != null && mascotSrc !== mascot && !mascotSrc.isRecycled) mascotSrc.recycle()
        val leagueLogo = FootballRepository.getCachedLogoBitmap(app, "league_${league.key}")
            ?: drawableBitmap(app, league.logoRes, 512)
        val homeLogo = FootballRepository.getCachedLogoBitmap(app, "${league.cachePrefix}_$homeCode")
        val awayLogo = FootballRepository.getCachedLogoBitmap(app, "${league.cachePrefix}_$awayCode")
        return Visuals(mascot, leagueLogo, homeLogo, awayLogo)
    }

    fun renderFootball(
        context: Context,
        prepared: PreparedFootballMatch?,
        detail: FootballGameDetail?,
        fallback: MatchCardShare.FootballShareFallback,
        narrative: MatchNarrative,
        leagueKey: String,
        eventId: String,
        visuals: Visuals
    ): Uri? {
        val resolved = detail ?: prepared?.detail
        val league = resolveLeague(
            leagueKey.ifBlank { resolved?.leagueKey.orEmpty() },
            resolved?.leagueName?.ifBlank { fallback.leagueName } ?: fallback.leagueName
        )
        val homeCode = resolved?.home?.code?.ifBlank { fallback.homeCode } ?: fallback.homeCode
        val awayCode = resolved?.away?.code?.ifBlank { fallback.awayCode } ?: fallback.awayCode
        val homeName = resolved?.home?.name?.ifBlank { fallback.homeName } ?: fallback.homeName
        val awayName = resolved?.away?.name?.ifBlank { fallback.awayName } ?: fallback.awayName
        val homeScore = resolved?.home?.score?.ifBlank { fallback.homeScore } ?: fallback.homeScore
        val awayScore = resolved?.away?.score?.ifBlank { fallback.awayScore } ?: fallback.awayScore
        val status = statusLabel(resolved, fallback)
        val venue = resolved?.venue?.ifBlank { fallback.venue } ?: fallback.venue
        val homeScorers = prepared?.homeScorerLines.orEmpty().map { it.displayText }.filter { it.isNotBlank() }
            .ifEmpty { scorerFallback(resolved, homeCode) }
        val awayScorers = prepared?.awayScorerLines.orEmpty().map { it.displayText }.filter { it.isNotBlank() }
            .ifEmpty { scorerFallback(resolved, awayCode) }
        val competitionLabel = FootballCompetitionLabels.shareLabel(
            league.key,
            resolved?.leagueName?.ifBlank { fallback.leagueName } ?: fallback.leagueName.ifBlank { league.displayName },
            resolved?.round.orEmpty()
        )
        val hasOdds = resolved?.odds?.hasAnyData() == true

        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.parseColor("#0D0D19"))
            drawWatermark(canvas, visuals.leagueLogo)
            drawFrame(canvas)
            var y = 48f
            y = drawHeader(canvas, visuals, competitionLabel, y)
            y = drawScoreCard(
                canvas, visuals, homeCode, awayCode, homeName, awayName,
                homeScore.ifBlank { "0" }, awayScore.ifBlank { "0" }, status, venue, y + 22f
            )
            y = drawScorersCard(
                canvas, homeCode, awayCode, homeScorers, awayScorers,
                homeScore.ifBlank { "0" }, awayScore.ifBlank { "0" }, y + 18f
            )
            val footerReserve = 92f
            val oddsHeight = if (hasOdds) oddsCardHeight(resolved) else 0f
            val narrativeBottom = if (hasOdds) {
                HEIGHT - footerReserve - 18f - oddsHeight
            } else {
                HEIGHT - footerReserve
            }
            y = drawNarrativeCard(canvas, narrative, y + 18f, narrativeBottom)
            if (hasOdds) {
                drawOddsCard(canvas, resolved, homeCode, awayCode, y + 18f, oddsHeight)
            }
            drawFooter(canvas)
            val dir = File(context.cacheDir, "share_cards").apply { mkdirs() }
            val safeId = eventId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "football" }.take(48)
            val file = File(dir, "match_card_$safeId.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 92, out)
            }
            return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
            visuals.mascot?.takeIf { !it.isRecycled }?.recycle()
        }
    }

    private fun drawWatermark(canvas: Canvas, logo: Bitmap?) {
        if (logo == null || logo.isRecycled) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = WATERMARK_ALPHA
        }
        val maxW = WIDTH * 0.72f
        val maxH = HEIGHT * 0.38f
        val scale = min(maxW / logo.width.toFloat(), maxH / logo.height.toFloat())
        val dw = logo.width * scale
        val dh = logo.height * scale
        val left = (WIDTH - dw) / 2f
        val top = HEIGHT * 0.52f - dh / 2f
        canvas.drawBitmap(logo, null, RectF(left, top, left + dw, top + dh), paint)
    }

    private fun drawFrame(canvas: Canvas) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.parseColor("#2C2C48")
        }
        canvas.drawRoundRect(RectF(18f, 18f, WIDTH - 18f, HEIGHT - 18f), 36f, 36f, paint)
    }

    private fun drawHeader(canvas: Canvas, visuals: Visuals, leagueName: String, top: Float): Float {
        val leftPill = RectF(40f, top, 652f, top + 92f)
        val rightPill = RectF(668f, top, WIDTH - 40f, top + 92f)
        fillRound(canvas, leftPill, "#17172A", "#32324C")
        fillRound(canvas, rightPill, "#17172A", "#32324C")
        val mascot = visuals.mascot
        if (mascot != null && !mascot.isRecycled) {
            canvas.drawBitmap(mascot, null, RectF(54f, top + 16f, 114f, top + 76f), Paint(Paint.ANTI_ALIAS_FLAG))
        } else {
            val fallback = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#C81E2A") }
            canvas.drawCircle(84f, top + 46f, 30f, fallback)
        }
        val titlePaint = textPaint(23f, "#F6F4FC", Typeface.BOLD)
        val branding = ellipsize("Kontol Balado • Kartu Pertandingan", titlePaint, leftPill.right - 140f)
        canvas.drawText(branding, 128f, top + 56f, titlePaint)
        val leaguePaint = textPaint(20f, "#E8E6F2", Typeface.BOLD).apply { textAlign = Paint.Align.CENTER }
        val seasonPaint = textPaint(18f, "#B9B7C8", Typeface.NORMAL).apply { textAlign = Paint.Align.CENTER }
        val parts = leagueName.split(" • ", limit = 2)
        val title = ellipsize(parts.firstOrNull().orEmpty().ifBlank { leagueName }, leaguePaint, rightPill.width() - 28f)
        canvas.drawText(title, rightPill.centerX(), top + 40f, leaguePaint)
        val season = parts.getOrNull(1).orEmpty()
        if (season.isNotBlank()) {
            canvas.drawText(ellipsize(season, seasonPaint, rightPill.width() - 28f), rightPill.centerX(), top + 68f, seasonPaint)
        } else {
            canvas.drawText(title, rightPill.centerX(), top + 56f, leaguePaint)
        }
        return top + 92f
    }

    private fun drawScoreCard(
        canvas: Canvas,
        visuals: Visuals,
        homeCode: String,
        awayCode: String,
        homeName: String,
        awayName: String,
        homeScore: String,
        awayScore: String,
        status: String,
        venue: String,
        top: Float
    ): Float {
        val card = RectF(40f, top, WIDTH - 40f, top + 292f)
        fillRound(canvas, card, "#141426", "#2A2A44")
        drawTeamBadge(canvas, visuals.homeLogo, homeCode, 168f, top + 108f)
        drawTeamBadge(canvas, visuals.awayLogo, awayCode, WIDTH - 168f, top + 108f)
        val scorePaint = textPaint(92f, "#FFFFFF", Typeface.BOLD).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText("$homeScore  -  $awayScore", WIDTH / 2f, top + 128f, scorePaint)
        val codePaint = textPaint(28f, "#F0EEF8", Typeface.BOLD).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText(homeCode.ifBlank { "HOME" }, 168f, top + 196f, codePaint)
        canvas.drawText(awayCode.ifBlank { "AWAY" }, WIDTH - 168f, top + 196f, codePaint)
        val namePaint = textPaint(22f, "#A9A7B8", Typeface.NORMAL).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText(ellipsize(homeName, namePaint, 260f), 168f, top + 228f, namePaint)
        canvas.drawText(ellipsize(awayName, namePaint, 260f), WIDTH - 168f, top + 228f, namePaint)
        val metaPaint = textPaint(24f, "#D7D4E4", Typeface.BOLD).apply { textAlign = Paint.Align.CENTER }
        val meta = listOf(status, venue).filter { it.isNotBlank() }.joinToString("  •  ")
        canvas.drawText(ellipsize(meta.ifBlank { "PRE" }, metaPaint, card.width() - 48f), WIDTH / 2f, top + 268f, metaPaint)
        return card.bottom
    }

    private fun drawScorersCard(
        canvas: Canvas,
        homeCode: String,
        awayCode: String,
        homeScorers: List<String>,
        awayScorers: List<String>,
        homeScore: String,
        awayScore: String,
        top: Float
    ): Float {
        val totalScore = (homeScore.toIntOrNull() ?: 0) + (awayScore.toIntOrNull() ?: 0)
        val homeLines = homeScorers.ifEmpty { listOf(emptyScorerLabel(homeScore, totalScore)) }.take(4)
        val awayLines = awayScorers.ifEmpty { listOf(emptyScorerLabel(awayScore, totalScore)) }.take(4)
        val rows = maxOf(homeLines.size, awayLines.size)
        val height = 78f + rows * 34f
        val card = RectF(40f, top, WIDTH - 40f, top + height)
        fillRound(canvas, card, "#141426", "#2A2A44")
        val label = textPaint(22f, "#8E8CA0", Typeface.BOLD)
        canvas.drawText("PENCETAK GOL", 64f, top + 40f, label)
        val teamPaint = textPaint(22f, "#F3F1FA", Typeface.BOLD)
        val linePaint = textPaint(22f, "#D5D3E0", Typeface.NORMAL)
        canvas.drawText(homeCode.ifBlank { "HOME" }, 64f, top + 74f, teamPaint)
        canvas.drawText(awayCode.ifBlank { "AWAY" }, WIDTH / 2f + 12f, top + 74f, teamPaint)
        homeLines.forEachIndexed { index, line ->
            canvas.drawText(ellipsize(line, linePaint, 430f), 64f, top + 108f + index * 34f, linePaint)
        }
        awayLines.forEachIndexed { index, line ->
            canvas.drawText(ellipsize(line, linePaint, 430f), WIDTH / 2f + 12f, top + 108f + index * 34f, linePaint)
        }
        return card.bottom
    }

    private fun drawNarrativeCard(
        canvas: Canvas,
        narrative: MatchNarrative,
        top: Float,
        bottomLimit: Float
    ): Float {
        val card = RectF(40f, top, WIDTH - 40f, bottomLimit)
        fillRound(canvas, card, "#141426", "#2A2A44")
        val label = textPaint(22f, "#8E8CA0", Typeface.BOLD)
        canvas.drawText("JALAN PERTANDINGAN & MOMEN KUNCI", 64f, top + 40f, label)
        val fallbackNarrative = narrative.orderedBlocks().ifEmpty {
            MatchNarrativeBlockId.values().map { id ->
                com.pambayun.nbawidget.data.MatchNarrativeBlock(
                    id,
                    "Ringkasan jalannya laga disusun dari skor, tekanan kedua tim, dan konteks hasil."
                )
            }
        }
        val blocks = MatchNarrativeBlockId.values().map { id ->
            fallbackNarrative.firstOrNull { it.id == id }
                ?: com.pambayun.nbawidget.data.MatchNarrativeBlock(
                    id,
                    "Kedua tim terlibat dalam jalannya laga pada bagian ini."
                )
        }
        var cursor = top + 58f
        val available = bottomLimit - cursor - 20f
        val perBlock = available / 4f
        val maxLines = if (perBlock >= 118f) 4 else 3
        blocks.take(4).forEach { block ->
            val titlePaint = textPaint(22f, "#F4F2FB", Typeface.BOLD)
            canvas.drawText(block.title, 64f, cursor + 24f, titlePaint)
            val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#C9C7D6")
                textSize = 22f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val body = block.text.trim().ifBlank { "Kedua tim terlibat dalam jalannya laga pada bagian ini." }
            val layout = StaticLayout.Builder
                .obtain(body, 0, body.length, bodyPaint, (WIDTH - 128))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(2f, 1f)
                .setIncludePad(false)
                .setMaxLines(maxLines)
                .setEllipsize(android.text.TextUtils.TruncateAt.END)
                .build()
            canvas.save()
            canvas.translate(64f, cursor + 34f)
            layout.draw(canvas)
            canvas.restore()
            cursor += perBlock
        }
        return card.bottom
    }

    private fun oddsCardHeight(detail: FootballGameDetail?): Float {
        val odds = detail?.odds ?: return 0f
        if (!odds.hasAnyData()) return 0f
        var extras = 0
        val line = odds.spread.line?.takeIf { it.isNotBlank() }
        val spreadHome = NbaJsonParser.toDecimalOdds(odds.spread.homeOdds.orEmpty()).ifBlank { "-" }
        val spreadAway = NbaJsonParser.toDecimalOdds(odds.spread.awayOdds.orEmpty()).ifBlank { "-" }
        if (line != null || spreadHome != "-" || spreadAway != "-") extras += 1
        val total = odds.overUnder.total?.takeIf { it.isNotBlank() }
        val over = NbaJsonParser.toDecimalOdds(odds.overUnder.overOdds.orEmpty()).ifBlank { "-" }
        val under = NbaJsonParser.toDecimalOdds(odds.overUnder.underOdds.orEmpty()).ifBlank { "-" }
        if (total != null || over != "-" || under != "-") extras += 1
        return 108f + extras * 30f
    }

    private fun drawOddsCard(
        canvas: Canvas,
        detail: FootballGameDetail?,
        homeCode: String,
        awayCode: String,
        top: Float,
        height: Float
    ): Float {
        val odds = detail?.odds
        if (odds == null || !odds.hasAnyData() || height <= 0f) return top
        val card = RectF(40f, top, WIDTH - 40f, top + height)
        fillRound(canvas, card, "#141426", "#2A2A44")
        val label = textPaint(22f, "#8E8CA0", Typeface.BOLD)
        canvas.drawText("ODDS DESIMAL", 64f, top + 40f, label)
        val body = textPaint(26f, "#F4F2FB", Typeface.BOLD)
        val home = NbaJsonParser.toDecimalOdds(odds.home.orEmpty()).ifBlank { "-" }
        val draw = NbaJsonParser.toDecimalOdds(odds.draw.orEmpty()).ifBlank { "-" }
        val away = NbaJsonParser.toDecimalOdds(odds.away.orEmpty()).ifBlank { "-" }
        canvas.drawText("1X2   $homeCode $home    X $draw    $awayCode $away", 64f, top + 86f, body)
        val extras = mutableListOf<String>()
        val line = odds.spread.line?.takeIf { it.isNotBlank() }
        val spreadHome = NbaJsonParser.toDecimalOdds(odds.spread.homeOdds.orEmpty()).ifBlank { "-" }
        val spreadAway = NbaJsonParser.toDecimalOdds(odds.spread.awayOdds.orEmpty()).ifBlank { "-" }
        if (line != null || spreadHome != "-" || spreadAway != "-") {
            extras.add("Handicap${if (line != null) " $line" else ""}  $homeCode $spreadHome  •  $awayCode $spreadAway")
        }
        val total = odds.overUnder.total?.takeIf { it.isNotBlank() }
        val over = NbaJsonParser.toDecimalOdds(odds.overUnder.overOdds.orEmpty()).ifBlank { "-" }
        val under = NbaJsonParser.toDecimalOdds(odds.overUnder.underOdds.orEmpty()).ifBlank { "-" }
        if (total != null || over != "-" || under != "-") {
            extras.add("O/U ${total ?: "-"}  Over $over  •  Under $under")
        }
        extras.take(2).forEachIndexed { index, lineText ->
            canvas.drawText(ellipsize(lineText, textPaint(22f, "#C9C7D6", Typeface.NORMAL), WIDTH - 128f), 64f, top + 122f + index * 30f, textPaint(22f, "#C9C7D6", Typeface.NORMAL))
        }
        return card.bottom
    }

    private fun drawFooter(canvas: Canvas) {
        val paint = textPaint(22f, "#8E8CA0", Typeface.NORMAL).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText("Dibagikan dari Kontol Balado • Semua Liga Terupdate", WIDTH / 2f, HEIGHT - 48f, paint)
    }

    private fun drawTeamBadge(canvas: Canvas, logo: Bitmap?, code: String, cx: Float, cy: Float) {
        val radius = 52f
        if (logo != null && !logo.isRecycled) {
            canvas.drawBitmap(logo, null, RectF(cx - radius, cy - radius, cx + radius, cy + radius), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#23233A") }
            canvas.drawCircle(cx, cy, radius, fill)
            val text = textPaint(22f, "#F4F2FB", Typeface.BOLD).apply { textAlign = Paint.Align.CENTER }
            canvas.drawText(code.take(3).ifBlank { "FC" }, cx, cy + 8f, text)
        }
    }

    private fun fillRound(canvas: Canvas, rect: RectF, fill: String, stroke: String) {
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(fill) }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.parseColor(stroke)
        }
        canvas.drawRoundRect(rect, 28f, 28f, fillPaint)
        canvas.drawRoundRect(rect, 28f, 28f, strokePaint)
    }

    private fun textPaint(size: Float, color: String, style: Int): Paint {
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = Color.parseColor(color)
            typeface = Typeface.create(Typeface.SANS_SERIF, style)
        }
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 0 && paint.measureText(text.take(end) + "…") > maxWidth) end--
        return text.take(end).trimEnd() + "…"
    }

    private fun statusLabel(detail: FootballGameDetail?, fallback: MatchCardShare.FootballShareFallback): String {
        val clock = detail?.matchClock.orEmpty()
        if (clock.isNotBlank()) return clock
        val status = FeedStatusHelper.normalizeStatus(detail?.status ?: fallback.status)
        val statusText = detail?.statusText?.ifBlank { fallback.statusText } ?: fallback.statusText
        return when (status) {
            FeedStatusHelper.STATUS_FINAL -> statusText.ifBlank { "FT" }.let { if (it.equals("FINAL", true)) "FT" else it }
            FeedStatusHelper.STATUS_LIVE -> statusText.ifBlank { "LIVE" }
            else -> statusText.ifBlank { "PRE" }
        }
    }

    private fun emptyScorerLabel(teamScore: String, totalScore: Int): String {
        val scored = teamScore.toIntOrNull() ?: 0
        return when {
            scored > 0 -> "Gol tercatat di papan skor"
            totalScore > 0 -> "Tidak mencetak gol"
            else -> "Belum tercetak gol"
        }
    }

    private fun scorerFallback(detail: FootballGameDetail?, teamCode: String): List<String> {
        return detail?.goalScorers.orEmpty()
            .filter { it.team.equals(teamCode, true) }
            .map { scorer ->
                val name = scorer.shortName.ifBlank { scorer.playerName }
                val minute = scorer.minute
                listOf(name, minute).filter { it.isNotBlank() }.joinToString(" ")
            }
            .filter { it.isNotBlank() }
    }

    private fun drawableBitmap(context: Context, resId: Int, size: Int): Bitmap? {
        val drawable = AppCompatResources.getDrawable(context, resId) ?: return null
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        return bitmap
    }

    private fun circularCrop(src: Bitmap, size: Int): Bitmap {
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val shader = BitmapShader(
            Bitmap.createScaledBitmap(src, size, size, true),
            Shader.TileMode.CLAMP,
            Shader.TileMode.CLAMP
        )
        paint.shader = shader
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        return out
    }

    internal data class LeagueVisual(
        val key: String,
        val cachePrefix: String,
        val displayName: String,
        val logoRes: Int
    )

    internal fun resolveLeague(leagueKey: String, leagueName: String): LeagueVisual {
        val key = leagueKey.trim().lowercase()
        val name = leagueName.trim().lowercase()
        return when {
            key == "uel" || key.contains("europa") || name.contains("europa") ||
                name.contains("uefa.europa") ->
                LeagueVisual("uel", "uel", "UEFA Europa League", R.drawable.ic_league_uel)
            key == "ucl" || key.contains("champions") || name.contains("champions") ||
                name.contains("uefa.champions") ->
                LeagueVisual("ucl", "ucl", "UEFA Champions League", R.drawable.ic_league_ucl)
            key == "seriea" || key.contains("serie") || name.contains("serie a") ||
                name.contains("ita.1") || name.contains("italian-serie-a") ->
                LeagueVisual("seriea", "seriea", "Serie A", R.drawable.ic_league_seriea)
            else ->
                LeagueVisual("epl", "epl", "Premier League", R.drawable.ic_league_epl)
        }
    }
}
