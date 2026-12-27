package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.databinding.FragmentTeamStatsBinding
import kotlin.math.abs
import kotlin.math.max

class TeamStatsFragment : Fragment(), MatchDetailListener {

    private var _binding: FragmentTeamStatsBinding? = null
    private val binding get() = _binding!!
    private var lastStatsSignature: String = ""

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTeamStatsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? MatchDetailActivity)?.latestDetail?.let { render(it) }
    }

    override fun onResume() {
        super.onResume()
        (activity as? MatchDetailActivity)?.latestDetail?.let { render(it) }
    }

    override fun onGameDetailUpdated(detail: GameDetail) {
        if (_binding != null) render(detail)
    }

    private fun render(detail: GameDetail) {
        val signature = listOf(
            detail.eventId,
            detail.away.code,
            detail.home.code,
            detail.awayStats.rebounds,
            detail.awayStats.assists,
            detail.awayStats.steals,
            detail.awayStats.blocks,
            detail.awayStats.turnovers,
            detail.awayStats.fgMadeAtt,
            detail.awayStats.threeMadeAtt,
            detail.awayStats.ftMadeAtt,
            detail.homeStats.rebounds,
            detail.homeStats.assists,
            detail.homeStats.steals,
            detail.homeStats.blocks,
            detail.homeStats.turnovers,
            detail.homeStats.fgMadeAtt,
            detail.homeStats.threeMadeAtt,
            detail.homeStats.ftMadeAtt
        ).joinToString("|")
        if (signature == lastStatsSignature && binding.containerTeamStats.childCount > 0) {
            return
        }
        lastStatsSignature = signature
        binding.tvStatsAwayHeader.text = detail.away.code
        binding.tvStatsHomeHeader.text = detail.home.code

        val container = binding.containerTeamStats
        container.removeAllViews()

        val away = detail.awayStats
        val home = detail.homeStats

        if (!away.hasAnyData() && !home.hasAnyData()) {
            binding.tvStatsEmpty.visibility = View.VISIBLE
            return
        }
        binding.tvStatsEmpty.visibility = View.GONE

        val rows = listOf(
            StatRow("Rebounds", away.rebounds, home.rebounds, lowerIsBetter = false),
            StatRow("Assists", away.assists, home.assists, lowerIsBetter = false),
            StatRow("Steals", away.steals, home.steals, lowerIsBetter = false),
            StatRow("Blocks", away.blocks, home.blocks, lowerIsBetter = false),
            StatRow("Turnovers", away.turnovers, home.turnovers, lowerIsBetter = true),
            StatRow("FG", rawMadeAtt(away.fgMadeAtt), rawMadeAtt(home.fgMadeAtt), lowerIsBetter = false),
            StatRow("3P", rawMadeAtt(away.threeMadeAtt), rawMadeAtt(home.threeMadeAtt), lowerIsBetter = false),
            StatRow("FT", rawMadeAtt(away.ftMadeAtt), rawMadeAtt(home.ftMadeAtt), lowerIsBetter = false)
        )

        val highlightIndexes = mostProminentDiffIndexes(rows)
        val inflater = LayoutInflater.from(requireContext())
        val primary = ContextCompat.getColor(requireContext(), R.color.text_primary)
        val awayAccent = ContextCompat.getColor(requireContext(), R.color.accent_purple)
        val homeAccent = ContextCompat.getColor(requireContext(), R.color.accent_favorite_green)
        val muted = ContextCompat.getColor(requireContext(), R.color.text_secondary)

        rows.forEachIndexed { index, row ->
            val item = inflater.inflate(R.layout.item_team_stat, container, false)
            val highlighted = highlightIndexes.contains(index)
            item.setBackgroundResource(
                if (highlighted) R.drawable.bg_team_stat_highlight else R.drawable.widget_pill_normal
            )

            val labelView = item.findViewById<TextView>(R.id.tv_stat_label)
            val awayView = item.findViewById<TextView>(R.id.tv_stat_away)
            val homeView = item.findViewById<TextView>(R.id.tv_stat_home)
            labelView.text = row.label
            awayView.text = row.awayVal
            homeView.text = row.homeVal
            labelView.setTextColor(if (highlighted) primary else muted)

            val aNum = parseNumeric(row.awayVal)
            val hNum = parseNumeric(row.homeVal)
            val barAway = item.findViewById<View>(R.id.bar_away)
            val barHome = item.findViewById<View>(R.id.bar_home)

            val total = (aNum + hNum).takeIf { it > 0f } ?: 2f
            val awayWeight = if (aNum + hNum > 0f) aNum / total else 0.5f
            val homeWeight = if (aNum + hNum > 0f) hNum / total else 0.5f

            (barAway.layoutParams as LinearLayout.LayoutParams).weight = awayWeight.coerceAtLeast(0.05f)
            (barHome.layoutParams as LinearLayout.LayoutParams).weight = homeWeight.coerceAtLeast(0.05f)
            barAway.requestLayout()
            barHome.requestLayout()

            if (highlighted && hasComparableNumbers(row.awayVal, row.homeVal) && aNum != hNum) {
                val awayBetter = if (row.lowerIsBetter) aNum < hNum else aNum > hNum
                awayView.setTextColor(if (awayBetter) awayAccent else primary)
                homeView.setTextColor(if (awayBetter) primary else homeAccent)
            } else {
                awayView.setTextColor(primary)
                homeView.setTextColor(primary)
            }

            container.addView(item)
        }
    }

    private fun mostProminentDiffIndexes(rows: List<StatRow>): Set<Int> {
        var best = 0f
        val scores = rows.map { row ->
            val score = prominenceScore(row)
            if (score > best) best = score
            score
        }
        if (best <= 0f) return emptySet()
        return scores.mapIndexedNotNull { index, score ->
            if (score >= best - 0.0001f && score > 0f) index else null
        }.toSet()
    }

    private fun prominenceScore(row: StatRow): Float {
        if (!hasComparableNumbers(row.awayVal, row.homeVal)) return 0f
        val away = parseNumeric(row.awayVal)
        val home = parseNumeric(row.homeVal)
        val diff = abs(away - home)
        if (diff <= 0f) return 0f
        val scale = max(max(away, home), 1f)
        return diff / scale
    }

    private fun hasComparableNumbers(awayVal: String, homeVal: String): Boolean {
        return isNumericStat(awayVal) && isNumericStat(homeVal)
    }

    private fun rawMadeAtt(raw: String): String {
        val cleaned = raw.trim()
        return if (cleaned.isBlank() || cleaned == "-") "-" else cleaned
    }

    private fun isNumericStat(raw: String): Boolean {
        val cleaned = raw.replace("%", "").trim()
        if (cleaned.isBlank() || cleaned == "-") return false
        if (cleaned.contains("-")) {
            val made = cleaned.substringBefore("-").trim()
            return made.toFloatOrNull() != null
        }
        return cleaned.toFloatOrNull() != null
    }

    private fun parseNumeric(raw: String): Float {
        val cleaned = raw.replace("%", "").trim()
        if (cleaned.contains("-")) {
            return cleaned.substringBefore("-").trim().toFloatOrNull() ?: 0f
        }
        return cleaned.toFloatOrNull() ?: 0f
    }

    private data class StatRow(
        val label: String,
        val awayVal: String,
        val homeVal: String,
        val lowerIsBetter: Boolean
    )

    override fun onDestroyView() {
        lastStatsSignature = ""
        super.onDestroyView()
        _binding = null
    }
}
