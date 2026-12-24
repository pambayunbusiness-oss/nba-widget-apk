package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.databinding.FragmentTeamStatsBinding

class TeamStatsFragment : Fragment(), MatchDetailListener {

    private var _binding: FragmentTeamStatsBinding? = null
    private val binding get() = _binding!!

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

    override fun onGameDetailUpdated(detail: GameDetail) {
        if (_binding != null) render(detail)
    }

    private fun render(detail: GameDetail) {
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
            Triple("Rebounds", away.rebounds, home.rebounds),
            Triple("Assists", away.assists, home.assists),
            Triple("Steals", away.steals, home.steals),
            Triple("Blocks", away.blocks, home.blocks),
            Triple("Turnovers", away.turnovers, home.turnovers),
            Triple("FG%", away.fgPct, home.fgPct),
            Triple("3P%", away.threePct, home.threePct),
            Triple("FT%", away.ftPct, home.ftPct)
        )

        val inflater = LayoutInflater.from(requireContext())
        rows.forEach { (label, awayVal, homeVal) ->
            val item = inflater.inflate(R.layout.item_team_stat, container, false)
            item.findViewById<TextView>(R.id.tv_stat_label).text = label
            item.findViewById<TextView>(R.id.tv_stat_away).text = awayVal
            item.findViewById<TextView>(R.id.tv_stat_home).text = homeVal

            val aNum = parseNumeric(awayVal)
            val hNum = parseNumeric(homeVal)
            val barAway = item.findViewById<View>(R.id.bar_away)
            val barHome = item.findViewById<View>(R.id.bar_home)

            val total = (aNum + hNum).takeIf { it > 0f } ?: 2f
            val awayWeight = if (aNum + hNum > 0f) aNum / total else 0.5f
            val homeWeight = if (aNum + hNum > 0f) hNum / total else 0.5f

            (barAway.layoutParams as LinearLayout.LayoutParams).weight = awayWeight.coerceAtLeast(0.05f)
            (barHome.layoutParams as LinearLayout.LayoutParams).weight = homeWeight.coerceAtLeast(0.05f)
            barAway.requestLayout()
            barHome.requestLayout()

            container.addView(item)
        }
    }

    private fun parseNumeric(raw: String): Float {
        return raw.replace("%", "").trim().toFloatOrNull() ?: 0f
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
