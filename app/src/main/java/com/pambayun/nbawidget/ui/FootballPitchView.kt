package com.pambayun.nbawidget.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballLineupPlayer
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.FootballTeamLineup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

class FootballPitchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private data class PlacedNode(
        val view: View,
        val normX: Float,
        val normY: Float
    )

    private val placedNodes = mutableListOf<PlacedNode>()
    private var awayWatermark: String = ""
    private var homeWatermark: String = ""

    private val turfBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#0C2419")
    }
    private val turfStripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#113122")
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.3f)
        color = Color.parseColor("#66E8FFF3")
    }
    private val fillSpotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#99E8FFF3")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.5f)
        color = Color.parseColor("#5532F072")
    }
    private val watermarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#47E8FFF3")
        textSize = spF(10.5f)
        isFakeBoldText = true
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
    }

    fun setLineups(
        away: FootballTeamLineup?,
        home: FootballTeamLineup?,
        scope: CoroutineScope
    ) {
        removeAllViews()
        placedNodes.clear()

        awayWatermark = listOfNotNull(
            away?.teamCode?.takeIf { it.isNotBlank() },
            away?.formation?.takeIf { it.isNotBlank() }
        ).joinToString(" • ")

        homeWatermark = listOfNotNull(
            home?.teamCode?.takeIf { it.isNotBlank() },
            home?.formation?.takeIf { it.isNotBlank() }
        ).joinToString(" • ")

        away?.let { addTeamNodes(it, isHome = false, scope = scope) }
        home?.let { addTeamNodes(it, isHome = true, scope = scope) }

        requestLayout()
        invalidate()
    }

    private fun addTeamNodes(
        team: FootballTeamLineup,
        isHome: Boolean,
        scope: CoroutineScope
    ) {
        val starters = team.starters.take(11)
        if (starters.isEmpty()) return

        val coords = computeNormalizedPositions(starters, team.formation, isHome)
        val inflater = LayoutInflater.from(context)

        starters.forEachIndexed { idx, player ->
            val (nx, ny) = coords[idx]
            val node = inflater.inflate(R.layout.item_pitch_player, this, false)
            val ivFace = node.findViewById<ImageView>(R.id.iv_pitch_miniface)
            val tvRating = node.findViewById<TextView>(R.id.tv_pitch_rating)
            val tvLabel = node.findViewById<TextView>(R.id.tv_pitch_label)

            ivFace.setBackgroundResource(
                if (isHome) R.drawable.bg_miniface_ring_home else R.drawable.bg_miniface_ring_away
            )
            // Circular clip for clean miniface rendering
            ivFace.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            ivFace.clipToOutline = true

            // Safe placeholder until cached/network miniface finishes loading
            ivFace.setImageResource(R.drawable.ic_player_placeholder)
            ivFace.tag = player.cacheKey
            scope.launch {
                val bmp = FootballRepository.loadOrFetchMinifaceForPlayer(context, player)
                if (bmp != null && ivFace.tag == player.cacheKey) {
                    ivFace.setImageBitmap(bmp)
                }
            }

            // Hide rating badge cleanly when rating is absent in feed
            val rating = player.rating
            if (rating != null && rating > 0f) {
                tvRating.visibility = View.VISIBLE
                tvRating.text = String.format(Locale.US, "%.1f", rating)
            } else {
                tvRating.visibility = View.GONE
            }

            // Number + compact short surname
            val shortToken = formatCompactName(player.shortName.ifBlank { player.name })
            val labelText = if (player.jersey.isNotBlank()) "${player.jersey} $shortToken" else shortToken
            tvLabel.text = labelText

            node.setOnClickListener {
                showPlayerDialog(player, team.teamName.ifBlank { team.teamCode })
            }

            addView(node)
            placedNodes.add(PlacedNode(node, nx, ny))
        }
    }

    private fun computeNormalizedPositions(
        starters: List<FootballLineupPlayer>,
        formation: String?,
        isHome: Boolean
    ): List<Pair<Float, Float>> {
        val allHaveCoords = starters.all { it.coordX != null && it.coordY != null }
        if (allHaveCoords) {
            return starters.map { p ->
                val rawX = (p.coordX ?: 0.5f).coerceIn(0.08f, 0.92f)
                val rawY = (p.coordY ?: 0.5f).coerceIn(0.08f, 0.96f)
                val t = ((rawY - 0.12f) / (0.94f - 0.12f)).coerceIn(0f, 1f)
                if (isHome) {
                    rawX to (0.57f + t * 0.34f)
                } else {
                    (1f - rawX).coerceIn(0.08f, 0.92f) to (0.43f - t * 0.34f)
                }
            }
        }

        // Fallback: parse formation string (e.g. "4-2-3-1") or default [4, 4, 2]
        val rows = mutableListOf<Int>()
        rows.add(1) // GK
        val parsed = formation
            ?.split("-")
            ?.mapNotNull { it.trim().toIntOrNull() }
            ?.filter { it > 0 }
            .orEmpty()
        if (parsed.isNotEmpty()) {
            rows.addAll(parsed)
        } else {
            val remaining = (starters.size - 1).coerceAtLeast(1)
            if (remaining >= 10) rows.addAll(listOf(4, 4, 2))
            else rows.add(remaining)
        }

        val ordered = starters.sortedBy { it.formationPlace ?: 99 }
        val result = MutableList(starters.size) { 0.5f to if (isHome) 0.7f else 0.3f }
        var cursor = 0
        val totalRows = rows.size.coerceAtLeast(2)
        rows.forEachIndexed { rIdx, count ->
            val t = 1f - (rIdx.toFloat() / (totalRows - 1).toFloat())
            val ny = if (isHome) 0.57f + t * 0.34f else 0.43f - t * 0.34f
            for (cIdx in 0 until count) {
                if (cursor >= ordered.size) break
                val fracX = (cIdx + 1f) / (count + 1f)
                val nx = if (isHome) fracX.coerceIn(0.10f, 0.90f) else (1f - fracX).coerceIn(0.10f, 0.90f)
                val originalIndex = starters.indexOf(ordered[cursor])
                if (originalIndex in result.indices) {
                    result[originalIndex] = nx to ny
                }
                cursor++
            }
        }
        return result
    }

    private fun formatCompactName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "-"
        val parts = trimmed.split(Regex("\\s+"))
        val candidate = if (parts.size >= 2) parts.last() else parts.first()
        return if (candidate.length > 10) candidate.take(9) + "." else candidate
    }

    private fun showPlayerDialog(player: FootballLineupPlayer, clubName: String) {
        val lines = mutableListOf<String>()
        lines.add("Klub: $clubName")
        if (player.jersey.isNotBlank()) lines.add("Nomor: #${player.jersey}")
        val pos = player.positionName.ifBlank { player.position }
        if (pos.isNotBlank()) lines.add("Posisi: $pos")
        if (player.rating != null && player.rating > 0f) {
            lines.add("Rating: ${String.format(Locale.US, "%.1f", player.rating)}")
        }
        val st = player.stats
        val statItems = mutableListOf<String>()
        if (st.goals > 0) statItems.add("Gol: ${st.goals}")
        if (st.assists > 0) statItems.add("Assist: ${st.assists}")
        if (st.shots > 0) statItems.add("Shot: ${st.shots} (${st.shotsOnTarget} on target)")
        if (st.saves > 0) statItems.add("Save: ${st.saves}")
        if (st.yellowCards > 0) statItems.add("Kartu Kuning: ${st.yellowCards}")
        if (st.redCards > 0) statItems.add("Kartu Merah: ${st.redCards}")
        if (statItems.isNotEmpty()) {
            lines.add("")
            lines.addAll(statItems)
        }

        AlertDialog.Builder(context)
            .setTitle(player.name.ifBlank { player.shortName })
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton("Tutup", null)
            .show()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val childWSpec = MeasureSpec.makeMeasureSpec(dp(68), MeasureSpec.AT_MOST)
        val childHSpec = MeasureSpec.makeMeasureSpec(dp(62), MeasureSpec.AT_MOST)
        for (i in 0 until childCount) {
            getChildAt(i).measure(childWSpec, childHSpec)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        val edgePad = dp(4)
        placedNodes.forEach { node ->
            val cw = node.view.measuredWidth
            val ch = node.view.measuredHeight
            val cx = (node.normX * w).toInt()
            val cy = (node.normY * h).toInt()
            val l = (cx - cw / 2).coerceIn(edgePad, (w - cw - edgePad).coerceAtLeast(edgePad))
            val t = (cy - ch / 2).coerceIn(edgePad, (h - ch - edgePad).coerceAtLeast(edgePad))
            node.view.layout(l, t, l + cw, t + ch)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = dpF(16f)
        val outerRect = RectF(dpF(2f), dpF(2f), w - dpF(2f), h - dpF(2f))
        canvas.drawRoundRect(outerRect, radius, radius, turfBasePaint)

        // Subtle horizontal mowing stripes
        val stripeCount = 10
        val stripeH = outerRect.height() / stripeCount
        for (i in 0 until stripeCount step 2) {
            val top = outerRect.top + i * stripeH
            val rect = RectF(outerRect.left + dpF(2f), top, outerRect.right - dpF(2f), top + stripeH)
            canvas.drawRect(rect, turfStripePaint)
        }

        // Outer neon-tinted border
        canvas.drawRoundRect(outerRect, radius, radius, borderPaint)

        // Inner pitch boundary lines
        val pad = dpF(12f)
        val pLeft = pad
        val pTop = pad
        val pRight = w - pad
        val pBottom = h - pad
        val pw = pRight - pLeft
        val ph = pBottom - pTop
        val midX = (pLeft + pRight) / 2f
        val midY = (pTop + pBottom) / 2f

        canvas.drawRect(pLeft, pTop, pRight, pBottom, linePaint)

        // Halfway line + center circle + center spot
        canvas.drawLine(pLeft, midY, pRight, midY, linePaint)
        val centerR = minOf(pw, ph) * 0.14f
        canvas.drawCircle(midX, midY, centerR, linePaint)
        canvas.drawCircle(midX, midY, dpF(3f), fillSpotPaint)

        // Penalty areas & 6-yard boxes
        val penW = pw * 0.56f
        val penH = ph * 0.16f
        val sixW = pw * 0.28f
        val sixH = ph * 0.06f

        // Top (Away) penalty box + 6-yard box + spot + arc
        canvas.drawRect(midX - penW / 2f, pTop, midX + penW / 2f, pTop + penH, linePaint)
        canvas.drawRect(midX - sixW / 2f, pTop, midX + sixW / 2f, pTop + sixH, linePaint)
        val topSpotY = pTop + penH * 0.68f
        canvas.drawCircle(midX, topSpotY, dpF(2.5f), fillSpotPaint)
        val arcR = pw * 0.12f
        canvas.drawArc(
            RectF(midX - arcR, topSpotY - arcR, midX + arcR, topSpotY + arcR),
            35f, 110f, false, linePaint
        )

        // Bottom (Home) penalty box + 6-yard box + spot + arc
        canvas.drawRect(midX - penW / 2f, pBottom - penH, midX + penW / 2f, pBottom, linePaint)
        canvas.drawRect(midX - sixW / 2f, pBottom - sixH, midX + sixW / 2f, pBottom, linePaint)
        val botSpotY = pBottom - penH * 0.68f
        canvas.drawCircle(midX, botSpotY, dpF(2.5f), fillSpotPaint)
        canvas.drawArc(
            RectF(midX - arcR, botSpotY - arcR, midX + arcR, botSpotY + arcR),
            215f, 110f, false, linePaint
        )

        // Corner arcs
        val cr = dpF(8f)
        canvas.drawArc(RectF(pLeft - cr, pTop - cr, pLeft + cr, pTop + cr), 0f, 90f, false, linePaint)
        canvas.drawArc(RectF(pRight - cr, pTop - cr, pRight + cr, pTop + cr), 90f, 90f, false, linePaint)
        canvas.drawArc(RectF(pLeft - cr, pBottom - cr, pLeft + cr, pBottom + cr), 270f, 90f, false, linePaint)
        canvas.drawArc(RectF(pRight - cr, pBottom - cr, pRight + cr, pBottom + cr), 180f, 90f, false, linePaint)

        // Subtle formation watermarks
        if (awayWatermark.isNotBlank()) {
            canvas.drawText(awayWatermark, pLeft + dpF(6f), midY - dpF(6f), watermarkPaint)
        }
        if (homeWatermark.isNotBlank()) {
            canvas.drawText(homeWatermark, pLeft + dpF(6f), midY + dpF(14f), watermarkPaint)
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    private fun dpF(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics
    )

    private fun spF(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics
    )
}
