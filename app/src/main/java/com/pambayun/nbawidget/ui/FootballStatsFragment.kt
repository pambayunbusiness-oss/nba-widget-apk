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
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.FootballTeamStats
import com.pambayun.nbawidget.databinding.FragmentFootballStatsBinding
import kotlin.math.abs
import kotlin.math.max

class FootballStatsFragment : Fragment(), FootballMatchDetailListener {

    private var _binding: FragmentFootballStatsBinding? = null
    private val binding get() = _binding!!
    private var lastStatsSignature: String = ""

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFootballStatsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val detail = (activity as? FootballMatchDetailActivity)?.latestDetail
        if (detail != null) render(detail) else showEmpty()
    }

    override fun onResume() {
        super.onResume()
        (activity as? FootballMatchDetailActivity)?.latestDetail?.let { render(it) }
    }

    override fun onFootballDetailUpdated(detail: FootballGameDetail) {
        if (_binding != null) render(detail)
    }

    private fun showEmpty() {
        lastStatsSignature = ""
        binding.fbStatsContentContainer.visibility = View.GONE
        binding.fbStatsEmptyContainer.visibility = View.VISIBLE
        binding.containerFbTeamStats.removeAllViews()
    }

    private fun render(detail: FootballGameDetail) {
        val home = detail.homeStats
        val away = detail.awayStats
        if (!home.hasAnyData() && !away.hasAnyData()) {
            showEmpty()
            return
        }

        val signature = statsSignature(detail)
        if (signature == lastStatsSignature && binding.containerFbTeamStats.childCount > 0) {
            return
        }
        lastStatsSignature = signature

        binding.fbStatsEmptyContainer.visibility = View.GONE
        binding.fbStatsContentContainer.visibility = View.VISIBLE
        binding.tvFbStatsHomeHeader.text = detail.home.code.ifBlank { "HOME" }
        binding.tvFbStatsAwayHeader.text = detail.away.code.ifBlank { "AWAY" }

        val rows = listOf(
            StatRow("Penguasaan", formatPossession(home.possession), formatPossession(away.possession), lowerIsBetter = false),
            StatRow("Tembakan", display(home.shots), display(away.shots), lowerIsBetter = false),
            StatRow("Tepat sasaran", display(home.shotsOnTarget), display(away.shotsOnTarget), lowerIsBetter = false),
            StatRow("Sepak pojok", display(home.corners), display(away.corners), lowerIsBetter = false),
            StatRow("Pelanggaran", display(home.fouls), display(away.fouls), lowerIsBetter = true),
            StatRow("Kartu", formatCards(home), formatCards(away), lowerIsBetter = true),
            StatRow("Penyelamatan", display(home.saves), display(away.saves), lowerIsBetter = false)
        )

        val container = binding.containerFbTeamStats
        container.removeAllViews()
        val highlightIndexes = mostProminentDiffIndexes(rows)
        val inflater = LayoutInflater.from(requireContext())
        val primary = ContextCompat.getColor(requireContext(), R.color.text_primary)
        val homeAccent = ContextCompat.getColor(requireContext(), R.color.accent_favorite_green)
        val awayAccent = ContextCompat.getColor(requireContext(), R.color.accent_blue)
        val muted = ContextCompat.getColor(requireContext(), R.color.text_secondary)

        rows.forEachIndexed { index, row ->
            val item = inflater.inflate(R.layout.item_team_stat, container, false)
            val highlighted = highlightIndexes.contains(index)
            item.setBackgroundResource(
                if (highlighted) R.drawable.bg_team_stat_highlight else R.drawable.widget_pill_normal
            )

            val labelView = item.findViewById<TextView>(R.id.tv_stat_label)
            val homeView = item.findViewById<TextView>(R.id.tv_stat_away)
            val awayView = item.findViewById<TextView>(R.id.tv_stat_home)
            labelView.text = row.label
            homeView.text = row.homeVal
            awayView.text = row.awayVal
            labelView.setTextColor(if (highlighted) primary else muted)

            val hNum = parseNumeric(row.homeVal)
            val aNum = parseNumeric(row.awayVal)
            val barHome = item.findViewById<View>(R.id.bar_away)
            val barAway = item.findViewById<View>(R.id.bar_home)
            barHome.setBackgroundColor(homeAccent)
            barAway.setBackgroundColor(awayAccent)

            val total = (hNum + aNum).takeIf { it > 0f } ?: 2f
            val homeWeight = if (hNum + aNum > 0f) hNum / total else 0.5f
            val awayWeight = if (hNum + aNum > 0f) aNum / total else 0.5f
            (barHome.layoutParams as LinearLayout.LayoutParams).weight = homeWeight.coerceAtLeast(0.05f)
            (barAway.layoutParams as LinearLayout.LayoutParams).weight = awayWeight.coerceAtLeast(0.05f)
            barHome.requestLayout()
            barAway.requestLayout()

            if (highlighted && hasComparableNumbers(row.homeVal, row.awayVal) && hNum != aNum) {
                val homeBetter = if (row.lowerIsBetter) hNum < aNum else hNum > aNum
                homeView.setTextColor(if (homeBetter) homeAccent else primary)
                awayView.setTextColor(if (homeBetter) primary else awayAccent)
            } else {
                homeView.setTextColor(primary)
                awayView.setTextColor(primary)
            }

            container.addView(item)
        }
    }

    private fun statsSignature(detail: FootballGameDetail): String {
        val home = detail.homeStats
        val away = detail.awayStats
        return listOf(
            detail.eventId,
            detail.home.code,
            detail.away.code,
            home.possession, home.shots, home.shotsOnTarget, home.corners, home.fouls,
            home.yellowCards, home.redCards, home.saves,
            away.possession, away.shots, away.shotsOnTarget, away.corners, away.fouls,
            away.yellowCards, away.redCards, away.saves
        ).joinToString("|")
    }

    private fun display(raw: String): String = raw.trim().ifBlank { "-" }

    private fun formatPossession(raw: String): String {
        val clean = raw.trim()
        if (clean.isBlank() || clean == "-") return "-"
        return if (clean.endsWith("%")) clean else "$clean%"
    }

    private fun formatCards(stats: FootballTeamStats): String {
        val yellow = display(stats.yellowCards)
        val red = display(stats.redCards)
        if (yellow == "-" && red == "-") return "-"
        return "K ${yellow} • M ${red}"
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
        if (!hasComparableNumbers(row.homeVal, row.awayVal)) return 0f
        val home = parseNumeric(row.homeVal)
        val away = parseNumeric(row.awayVal)
        val diff = abs(home - away)
        if (diff <= 0f) return 0f
        val scale = max(max(home, away), 1f)
        return diff / scale
    }

    private fun hasComparableNumbers(homeVal: String, awayVal: String): Boolean {
        return isNumericStat(homeVal) && isNumericStat(awayVal)
    }

    private fun isNumericStat(raw: String): Boolean {
        val cleaned = numericToken(raw)
        return cleaned.isNotBlank() && cleaned != "-" && cleaned.toFloatOrNull() != null
    }

    private fun parseNumeric(raw: String): Float {
        return numericToken(raw).toFloatOrNull() ?: 0f
    }

    private fun numericToken(raw: String): String {
        val cleaned = raw.replace("%", "").trim()
        if (cleaned.startsWith("K ")) {
            val yellow = cleaned.substringAfter("K ").substringBefore("•").trim()
            val red = cleaned.substringAfter("M ").trim()
            val y = yellow.toFloatOrNull() ?: 0f
            val r = red.toFloatOrNull() ?: 0f
            return (y + r).toString()
        }
        return cleaned.substringBefore(" ").trim()
    }

    private data class StatRow(
        val label: String,
        val homeVal: String,
        val awayVal: String,
        val lowerIsBetter: Boolean
    )

    override fun onDestroyView() {
        lastStatsSignature = ""
        super.onDestroyView()
        _binding = null
    }
}
