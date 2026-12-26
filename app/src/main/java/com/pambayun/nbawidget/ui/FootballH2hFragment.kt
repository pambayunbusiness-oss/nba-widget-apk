package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.databinding.FragmentFootballH2hBinding

class FootballH2hFragment : Fragment(), FootballMatchDetailListener {

    private var _binding: FragmentFootballH2hBinding? = null
    private val binding get() = _binding!!
    private var boundSignature: String = ""

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFootballH2hBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val detail = (activity as? FootballMatchDetailActivity)?.latestDetail
        if (detail != null) render(detail) else showEmpty()
    }

    override fun onFootballDetailUpdated(detail: FootballGameDetail) {
        if (_binding != null) render(detail)
    }

    private fun showEmpty() {
        boundSignature = ""
        binding.h2hContentContainer.visibility = View.GONE
        binding.h2hEmptyContainer.visibility = View.VISIBLE
    }

    private fun render(detail: FootballGameDetail) {
        val h2h = detail.h2h
        if (h2h == null || h2h.meetings.isEmpty()) {
            showEmpty()
            return
        }
        val signature = listOf(
            detail.eventId,
            h2h.homeWins.toString(),
            h2h.draws.toString(),
            h2h.awayWins.toString(),
            h2h.meetings.joinToString(",") { "${it.dateIso}:${it.home.score}:${it.away.score}" }
        ).joinToString("|")
        if (signature == boundSignature && binding.h2hContentContainer.visibility == View.VISIBLE) return
        boundSignature = signature

        binding.h2hEmptyContainer.visibility = View.GONE
        binding.h2hContentContainer.visibility = View.VISIBLE

        val ctx = requireContext()
        val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val blue = ContextCompat.getColor(ctx, R.color.accent_blue)
        val primary = ContextCompat.getColor(ctx, R.color.text_primary)
        val muted = ContextCompat.getColor(ctx, R.color.text_muted)

        binding.tvH2hTitle.text = h2h.title.ifBlank { "${detail.home.name} vs ${detail.away.name}" }
        binding.tvH2hHomeWins.text = h2h.homeWins.toString()
        binding.tvH2hDraws.text = h2h.draws.toString()
        binding.tvH2hAwayWins.text = h2h.awayWins.toString()
        binding.tvH2hHomeCode.text = "${detail.home.code} Menang"
        binding.tvH2hAwayCode.text = "${detail.away.code} Menang"
        binding.tvH2hTotalLabel.text = "${h2h.totalMeetings} pertemuan terakhir"

        // Update stacked proportion bar weights
        val hw = h2h.homeWins.coerceAtLeast(0).toFloat()
        val dw = h2h.draws.coerceAtLeast(0).toFloat()
        val aw = h2h.awayWins.coerceAtLeast(0).toFloat()
        val sum = (hw + dw + aw).coerceAtLeast(1f)
        (binding.barH2hHome.layoutParams as LinearLayout.LayoutParams).weight = if (hw > 0f) hw else 0.05f * sum
        (binding.barH2hDraw.layoutParams as LinearLayout.LayoutParams).weight = if (dw > 0f) dw else 0.05f * sum
        (binding.barH2hAway.layoutParams as LinearLayout.LayoutParams).weight = if (aw > 0f) aw else 0.05f * sum
        binding.barH2hHome.visibility = if (hw > 0f) View.VISIBLE else View.GONE
        binding.barH2hDraw.visibility = if (dw > 0f) View.VISIBLE else View.GONE
        binding.barH2hAway.visibility = if (aw > 0f) View.VISIBLE else View.GONE
        (binding.barH2hHome.parent as? View)?.requestLayout()

        binding.listH2hMeetings.removeAllViews()
        h2h.meetings.forEach { m ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.widget_row_dark)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(7) }
            }

            val dateCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val tvDate = TextView(ctx).apply {
                text = m.dateWib.ifBlank { m.dateIso }
                setTextColor(muted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                paint.isFakeBoldText = true
            }
            dateCol.addView(tvDate)
            if (m.competition.isNotBlank()) {
                dateCol.addView(
                    TextView(ctx).apply {
                        text = m.competition
                        setTextColor(muted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                        maxLines = 1
                    }
                )
            }

            val hScoreInt = m.home.score.toIntOrNull()
            val aScoreInt = m.away.score.toIntOrNull()
            val hColor = when {
                hScoreInt != null && aScoreInt != null && hScoreInt > aScoreInt -> green
                else -> primary
            }
            val aColor = when {
                hScoreInt != null && aScoreInt != null && aScoreInt > hScoreInt -> blue
                else -> primary
            }

            val tvHome = TextView(ctx).apply {
                text = m.home.code.ifBlank { m.home.name }
                setTextColor(hColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                paint.isFakeBoldText = true
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvScore = TextView(ctx).apply {
                text = "${m.home.score} - ${m.away.score}"
                setTextColor(primary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                paint.isFakeBoldText = true
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.widget_badge_final)
                setPadding(dp(10), dp(3), dp(10), dp(3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                }
            }
            val tvAway = TextView(ctx).apply {
                text = m.away.code.ifBlank { m.away.name }
                setTextColor(aColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                paint.isFakeBoldText = true
                gravity = Gravity.START
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            card.addView(dateCol)
            card.addView(tvHome)
            card.addView(tvScore)
            card.addView(tvAway)
            binding.listH2hMeetings.addView(card)
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
