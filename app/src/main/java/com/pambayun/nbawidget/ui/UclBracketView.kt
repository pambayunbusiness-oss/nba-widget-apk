package com.pambayun.nbawidget.ui

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.UclKnockoutFeed
import com.pambayun.nbawidget.data.UclKnockoutTie
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Symmetric two-sided UEFA Champions League tournament bracket view:
 *   Left:  R16 (4) -> QF (2) -> SF (1)
 *   Center: Trophy + FINAL + Champion badge
 *   Right: SF (1) <- QF (2) <- R16 (4)
 */
class UclBracketView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private data class RectNode(val view: View, val col: Int, val rowCenterY: Float)

    private val nodes = mutableListOf<RectNode>()
    private val leftR16Views = mutableListOf<View>()
    private val leftQfViews = mutableListOf<View>()
    private var leftSfView: View? = null
    private val rightR16Views = mutableListOf<View>()
    private val rightQfViews = mutableListOf<View>()
    private var rightSfView: View? = null
    private var finalView: View? = null
    private var trophyView: ImageView? = null
    private var championText: TextView? = null
    private val colHeaders = mutableListOf<Pair<Int, TextView>>()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#669C6BFF")
        strokeWidth = dpF(1.4f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val finalLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99FFFFFF")
        strokeWidth = dpF(1.6f)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private var cardWidthPx = dp(118)
    private var centerCardWidthPx = dp(136)
    private var colGapPx = dp(20)
    private var rowSlotHeightPx = dp(82)
    private var topHeaderHeightPx = dp(28)
    private var horizontalPadPx = dp(10)
    private var bottomPadPx = dp(16)

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    fun setBracketData(
        feed: UclKnockoutFeed?,
        scope: CoroutineScope,
        favorites: Set<String> = emptySet()
    ) {
        removeAllViews()
        nodes.clear()
        leftR16Views.clear()
        leftQfViews.clear()
        rightR16Views.clear()
        rightQfViews.clear()
        colHeaders.clear()
        leftSfView = null
        rightSfView = null
        finalView = null
        trophyView = null
        championText = null

        val r16 = feed?.rounds?.roundOf16.orEmpty()
        val qf = feed?.rounds?.quarterFinals.orEmpty()
        val sf = feed?.rounds?.semiFinals.orEmpty()
        val finals = feed?.rounds?.finalTie.orEmpty()

        val labels = listOf(
            0 to "16 BESAR",
            1 to "QF",
            2 to "SF",
            3 to "FINAL",
            4 to "SF",
            5 to "QF",
            6 to "16 BESAR"
        )
        labels.forEach { (col, text) ->
            val tv = TextView(context).apply {
                this.text = text
                setTextColor(
                    if (col == 3) Color.WHITE
                    else ContextCompat.getColor(context, R.color.text_muted)
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (col == 3) 10f else 9.5f)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                letterSpacing = 0.06f
            }
            addView(tv)
            colHeaders.add(col to tv)
        }

        // Left side: 4 R16 (indices 0..3), 2 QF (0..1), 1 SF (0)
        for (i in 0 until 4) {
            val tie = r16.getOrNull(i)
            val v = createTieCard(tie, "R16-${i + 1}", false, scope, favorites)
            leftR16Views.add(v)
            addView(v)
            nodes.add(RectNode(v, 0, i.toFloat()))
        }
        for (i in 0 until 2) {
            val tie = qf.getOrNull(i)
            val v = createTieCard(tie, "QF-${i + 1}", false, scope, favorites)
            leftQfViews.add(v)
            addView(v)
            nodes.add(RectNode(v, 1, (i * 2 + 0.5f)))
        }
        val lSf = createTieCard(sf.getOrNull(0), "SF-1", false, scope, favorites)
        leftSfView = lSf
        addView(lSf)
        nodes.add(RectNode(lSf, 2, 1.5f))

        // Center: Trophy + Final card + Champion label
        val trophy = ImageView(context).apply {
            setImageResource(R.drawable.ic_ucl_trophy)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Trofi UCL"
        }
        trophyView = trophy
        addView(trophy)

        val finalTie = finals.getOrNull(0)
        val fCard = createTieCard(finalTie, "FINAL", true, scope, favorites)
        finalView = fCard
        addView(fCard)
        nodes.add(RectNode(fCard, 3, 1.5f))

        val champCode = finalTie?.winnerCode?.takeIf { it.isNotBlank() }
        val tvChamp = TextView(context).apply {
            text = if (champCode != null) "JUARA • $champCode" else "CHAMPIONS LEAGUE"
            setTextColor(
                if (champCode != null) ContextCompat.getColor(context, R.color.accent_gold)
                else ContextCompat.getColor(context, R.color.text_muted)
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            letterSpacing = 0.05f
        }
        championText = tvChamp
        addView(tvChamp)

        // Right side: 1 SF (1), 2 QF (2..3), 4 R16 (4..7)
        val rSf = createTieCard(sf.getOrNull(1), "SF-2", false, scope, favorites)
        rightSfView = rSf
        addView(rSf)
        nodes.add(RectNode(rSf, 4, 1.5f))

        for (i in 0 until 2) {
            val tie = qf.getOrNull(i + 2)
            val v = createTieCard(tie, "QF-${i + 3}", false, scope, favorites)
            rightQfViews.add(v)
            addView(v)
            nodes.add(RectNode(v, 5, (i * 2 + 0.5f)))
        }
        for (i in 0 until 4) {
            val tie = r16.getOrNull(i + 4)
            val v = createTieCard(tie, "R16-${i + 5}", false, scope, favorites)
            rightR16Views.add(v)
            addView(v)
            nodes.add(RectNode(v, 6, i.toFloat()))
        }

        requestLayout()
        invalidate()
    }

    private fun createTieCard(
        tie: UclKnockoutTie?,
        placeholderLabel: String,
        isFinal: Boolean,
        scope: CoroutineScope,
        favorites: Set<String>
    ): View {
        val inflater = LayoutInflater.from(context)
        val card = inflater.inflate(R.layout.item_ucl_bracket_tie, this, false)
        val root = card.findViewById<LinearLayout>(R.id.bracket_tie_root)
        val tvMeta = card.findViewById<TextView>(R.id.tv_tie_meta)
        val tvStatus = card.findViewById<TextView>(R.id.tv_tie_status)
        val ivHome = card.findViewById<ImageView>(R.id.iv_tie_home_logo)
        val ivAway = card.findViewById<ImageView>(R.id.iv_tie_away_logo)
        val tvHomeCode = card.findViewById<TextView>(R.id.tv_tie_home_code)
        val tvAwayCode = card.findViewById<TextView>(R.id.tv_tie_away_code)
        val tvHomeScore = card.findViewById<TextView>(R.id.tv_tie_home_score)
        val tvAwayScore = card.findViewById<TextView>(R.id.tv_tie_away_score)
        val tvDisplayScore = card.findViewById<TextView>(R.id.tv_tie_display_score)

        root.setBackgroundResource(if (isFinal) R.drawable.bg_bracket_card_final else R.drawable.bg_bracket_card)
        val lp = root.layoutParams
        lp.width = if (isFinal) centerCardWidthPx else cardWidthPx
        root.layoutParams = lp

        if (tie == null) {
            tvMeta.text = placeholderLabel
            tvStatus.text = "TBD"
            tvStatus.setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            tvHomeCode.text = "TBD"
            tvAwayCode.text = "TBD"
            tvHomeCode.setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            tvAwayCode.setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            tvHomeScore.text = "-"
            tvAwayScore.text = "-"
            tvDisplayScore.visibility = View.GONE
            root.alpha = 0.65f
            root.isClickable = false
            return card
        }

        root.alpha = 1f
        val green = ContextCompat.getColor(context, R.color.accent_favorite_green)
        val gold = ContextCompat.getColor(context, R.color.accent_gold)
        val red = ContextCompat.getColor(context, R.color.status_live_red)
        val white = ContextCompat.getColor(context, R.color.text_primary)
        val muted = ContextCompat.getColor(context, R.color.text_muted)

        val homeCode = tie.home.code.ifBlank { tie.home.shortName.take(3).uppercase() }
        val awayCode = tie.away.code.ifBlank { tie.away.shortName.take(3).uppercase() }
        val isHomeWinner = !tie.winnerCode.isNullOrBlank() && tie.winnerCode.equals(homeCode, ignoreCase = true)
        val isAwayWinner = !tie.winnerCode.isNullOrBlank() && tie.winnerCode.equals(awayCode, ignoreCase = true)

        tvMeta.text = when {
            tie.penHome != null && tie.penAway != null -> "PEN"
            tie.isTwoLeg && (tie.aggHome != null || tie.aggAway != null) -> "AGG"
            tie.kickoffWib.isNotBlank() -> tie.kickoffWib.take(11)
            else -> placeholderLabel
        }
        when (tie.status.uppercase()) {
            "LIVE" -> {
                tvStatus.text = "LIVE"
                tvStatus.setTextColor(red)
            }
            "FINAL" -> {
                tvStatus.text = if (tie.penHome != null) "FT-P" else "FT"
                tvStatus.setTextColor(green)
            }
            "IN_PROGRESS" -> {
                tvStatus.text = "LEG 1"
                tvStatus.setTextColor(gold)
            }
            else -> {
                tvStatus.text = "PRE"
                tvStatus.setTextColor(ContextCompat.getColor(context, R.color.accent_purple))
            }
        }

        tvHomeCode.text = if (favorites.contains(homeCode.uppercase())) "★$homeCode" else homeCode
        tvAwayCode.text = if (favorites.contains(awayCode.uppercase())) "★$awayCode" else awayCode
        tvHomeCode.setTextColor(if (isHomeWinner) green else if (isAwayWinner) muted else white)
        tvAwayCode.setTextColor(if (isAwayWinner) green else if (isHomeWinner) muted else white)

        val showAgg = tie.isTwoLeg && tie.aggHome != null && tie.aggAway != null
        tvHomeScore.text = when {
            tie.status == "PRE" -> "-"
            showAgg -> tie.aggHome.toString()
            else -> tie.home.score.ifBlank { "0" }
        }
        tvAwayScore.text = when {
            tie.status == "PRE" -> "-"
            showAgg -> tie.aggAway.toString()
            else -> tie.away.score.ifBlank { "0" }
        }
        tvHomeScore.setTextColor(if (isHomeWinner) green else white)
        tvAwayScore.setTextColor(if (isAwayWinner) green else white)

        // Show exact penalty / aggregate format like "1 (4) : 1 (3)" when penalties or aggregate apply
        if ((tie.penHome != null && tie.penAway != null) || (showAgg && tie.displayScore.isNotBlank())) {
            tvDisplayScore.visibility = View.VISIBLE
            tvDisplayScore.text = if (tie.penHome != null && tie.penAway != null) {
                tie.displayScore
            } else {
                "AGG ${tie.displayScore}"
            }
            tvDisplayScore.setTextColor(if (tie.penHome != null) gold else ContextCompat.getColor(context, R.color.text_secondary))
        } else {
            tvDisplayScore.visibility = View.GONE
        }

        loadClubLogo(ivHome, tie.home.code, tie.home.logo, scope)
        loadClubLogo(ivAway, tie.away.code, tie.away.logo, scope)

        root.setOnClickListener {
            if (tie.eventId.isNotBlank()) {
                val intent = Intent(context, FootballMatchDetailActivity::class.java).apply {
                    putExtra(FootballMatchDetailActivity.EXTRA_EVENT_ID, tie.eventId)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_KEY, FootballLeague.UCL.key)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_NAME, FootballLeague.UCL.displayName)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_LOGO, FootballLeague.UCL.defaultLogoUrl)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_CODE, tie.home.code)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_NAME, tie.home.name)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_LOGO, tie.home.logo)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_SCORE, tie.home.score)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_CODE, tie.away.code)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_NAME, tie.away.name)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_LOGO, tie.away.logo)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_SCORE, tie.away.score)
                    putExtra(FootballMatchDetailActivity.EXTRA_STATUS, if (tie.status == "IN_PROGRESS") "PRE" else tie.status)
                    putExtra(FootballMatchDetailActivity.EXTRA_STATUS_TEXT, tie.note ?: tie.statusText.ifBlank { tie.kickoffWib })
                    putExtra(FootballMatchDetailActivity.EXTRA_ROUND, tie.round)
                }
                context.startActivity(intent)
            }
        }
        return card
    }

    private fun loadClubLogo(target: ImageView, code: String, url: String, scope: CoroutineScope) {
        val key = "ucl_$code"
        target.tag = key
        val cached = FootballRepository.getCachedLogoBitmap(context, key)
        if (cached != null) {
            target.setImageBitmap(cached)
            return
        }
        target.setImageResource(R.drawable.ic_football_team_fallback)
        if (url.isNotBlank()) {
            scope.launch {
                val bmp = FootballRepository.loadOrFetchLogoBitmap(context, key, url)
                if (bmp != null && target.tag == key) {
                    target.setImageBitmap(bmp)
                }
            }
        }
    }

    private fun columnLeft(col: Int): Int {
        var x = horizontalPadPx
        for (c in 0 until col) {
            x += if (c == 3) centerCardWidthPx else cardWidthPx
            x += colGapPx
        }
        return x
    }

    private fun totalContentWidth(): Int {
        return horizontalPadPx * 2 + cardWidthPx * 6 + centerCardWidthPx + colGapPx * 6
    }

    private fun totalContentHeight(): Int {
        return topHeaderHeightPx + rowSlotHeightPx * 4 + bottomPadPx
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalW = totalContentWidth()
        val totalH = totalContentHeight()

        nodes.forEach { node ->
            val w = if (node.col == 3) centerCardWidthPx else cardWidthPx
            node.view.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rowSlotHeightPx, MeasureSpec.AT_MOST)
            )
        }
        colHeaders.forEach { (col, tv) ->
            val w = if (col == 3) centerCardWidthPx else cardWidthPx
            tv.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(topHeaderHeightPx, MeasureSpec.AT_MOST)
            )
        }
        trophyView?.measure(
            MeasureSpec.makeMeasureSpec(dp(56), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dp(56), MeasureSpec.EXACTLY)
        )
        championText?.measure(
            MeasureSpec.makeMeasureSpec(centerCardWidthPx + dp(12), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dp(22), MeasureSpec.AT_MOST)
        )

        setMeasuredDimension(
            resolveSize(totalW, widthMeasureSpec),
            resolveSize(totalH, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        colHeaders.forEach { (col, tv) ->
            val x = columnLeft(col)
            tv.layout(x, dp(4), x + tv.measuredWidth, dp(4) + tv.measuredHeight)
        }

        nodes.forEach { node ->
            val x = columnLeft(node.col)
            val cy = topHeaderHeightPx + (node.rowCenterY + 0.5f) * rowSlotHeightPx
            val ch = node.view.measuredHeight
            val y = (cy - ch / 2f).toInt()
            node.view.layout(x, y, x + node.view.measuredWidth, y + ch)
        }

        val f = finalView
        val cx = columnLeft(3) + centerCardWidthPx / 2
        if (f != null) {
            trophyView?.let { tv ->
                val tw = tv.measuredWidth
                val th = tv.measuredHeight
                val ty = (f.top - th - dp(10)).coerceAtLeast(topHeaderHeightPx + dp(4))
                tv.layout(cx - tw / 2, ty, cx + tw / 2, ty + th)
            }
            championText?.let { ct ->
                val cw = ct.measuredWidth
                val ch = ct.measuredHeight
                val cy = f.bottom + dp(8)
                ct.layout(cx - cw / 2, cy, cx + cw / 2, cy + ch)
            }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        // Draw connecting bracket lines behind cards
        drawBracketConnections(canvas)
        super.dispatchDraw(canvas)
    }

    private fun drawBracketConnections(canvas: Canvas) {
        fun connectRightToLeft(parent: View, childA: View, childB: View, paint: Paint) {
            val midX = (parent.right + childA.left) / 2f
            val ya = (childA.top + childA.bottom) / 2f
            val yb = (childB.top + childB.bottom) / 2f
            val yp = (parent.top + parent.bottom) / 2f
            canvas.drawLine(childA.left.toFloat(), ya, midX, ya, paint)
            canvas.drawLine(childB.left.toFloat(), yb, midX, yb, paint)
            canvas.drawLine(midX, ya, midX, yb, paint)
            canvas.drawLine(midX, yp, parent.right.toFloat(), yp, paint)
        }

        fun connectLeftToRight(parent: View, childA: View, childB: View, paint: Paint) {
            val midX = (childA.right + parent.left) / 2f
            val ya = (childA.top + childA.bottom) / 2f
            val yb = (childB.top + childB.bottom) / 2f
            val yp = (parent.top + parent.bottom) / 2f
            canvas.drawLine(childA.right.toFloat(), ya, midX, ya, paint)
            canvas.drawLine(childB.right.toFloat(), yb, midX, yb, paint)
            canvas.drawLine(midX, ya, midX, yb, paint)
            canvas.drawLine(midX, yp, parent.left.toFloat(), yp, paint)
        }

        // Left side: R16 -> QF -> SF
        if (leftR16Views.size == 4 && leftQfViews.size == 2) {
            connectLeftToRight(leftQfViews[0], leftR16Views[0], leftR16Views[1], linePaint)
            connectLeftToRight(leftQfViews[1], leftR16Views[2], leftR16Views[3], linePaint)
        }
        val lSf = leftSfView
        if (lSf != null && leftQfViews.size == 2) {
            connectLeftToRight(lSf, leftQfViews[0], leftQfViews[1], linePaint)
        }

        // Right side: R16 -> QF -> SF
        if (rightR16Views.size == 4 && rightQfViews.size == 2) {
            connectRightToLeft(rightQfViews[0], rightR16Views[0], rightR16Views[1], linePaint)
            connectRightToLeft(rightQfViews[1], rightR16Views[2], rightR16Views[3], linePaint)
        }
        val rSf = rightSfView
        if (rSf != null && rightQfViews.size == 2) {
            connectRightToLeft(rSf, rightQfViews[0], rightQfViews[1], linePaint)
        }

        // Semis -> Final
        val f = finalView
        if (f != null && lSf != null) {
            val yf = (f.top + f.bottom) / 2f
            canvas.drawLine(lSf.right.toFloat(), (lSf.top + lSf.bottom) / 2f, f.left.toFloat(), yf, finalLinePaint)
        }
        if (f != null && rSf != null) {
            val yf = (f.top + f.bottom) / 2f
            canvas.drawLine(f.right.toFloat(), yf, rSf.left.toFloat(), (rSf.top + rSf.bottom) / 2f, finalLinePaint)
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    private fun dpF(value: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics
    )
}
