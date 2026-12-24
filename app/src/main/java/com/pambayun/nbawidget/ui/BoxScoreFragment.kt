package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.PlayerBoxScore
import com.pambayun.nbawidget.databinding.FragmentBoxScoreBinding

class BoxScoreFragment : Fragment(), MatchDetailListener {

    private enum class SortColumn(val label: String) {
        MIN("MIN"),
        PTS("PTS"),
        REB("REB"),
        AST("AST"),
        STL("STL"),
        BLK("BLK")
    }

    private data class SortState(
        val column: SortColumn = SortColumn.PTS,
        val descending: Boolean = true
    )

    private var _binding: FragmentBoxScoreBinding? = null
    private val binding get() = _binding!!
    private val adapter = BoxScoreAdapter()
    private var detail: GameDetail? = null
    private var showingAway = true

    // Independent sort states preserved per AWAY / HOME tab
    private var awaySortState = SortState(SortColumn.PTS, descending = true)
    private var homeSortState = SortState(SortColumn.PTS, descending = true)

    private fun currentSortState(): SortState = if (showingAway) awaySortState else homeSortState

    private fun setCurrentSortState(state: SortState) {
        if (showingAway) {
            awaySortState = state
        } else {
            homeSortState = state
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBoxScoreBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvBoxScore.layoutManager = LinearLayoutManager(requireContext())
        binding.rvBoxScore.adapter = adapter
        binding.rvBoxScore.addItemDecoration(
            DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL)
        )

        binding.thMin.setOnClickListener { onSortHeaderClicked(SortColumn.MIN) }
        binding.thPts.setOnClickListener { onSortHeaderClicked(SortColumn.PTS) }
        binding.thReb.setOnClickListener { onSortHeaderClicked(SortColumn.REB) }
        binding.thAst.setOnClickListener { onSortHeaderClicked(SortColumn.AST) }
        binding.thStl.setOnClickListener { onSortHeaderClicked(SortColumn.STL) }
        binding.thBlk.setOnClickListener { onSortHeaderClicked(SortColumn.BLK) }

        binding.toggleTeam.check(R.id.btn_box_away)
        binding.toggleTeam.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                showingAway = (checkedId == R.id.btn_box_away)
                renderList()
            }
        }

        updateHeaderIndicators()
        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    private fun onSortHeaderClicked(column: SortColumn) {
        val current = currentSortState()
        val next = if (current.column == column) {
            current.copy(descending = !current.descending)
        } else {
            SortState(column = column, descending = true)
        }
        setCurrentSortState(next)
        renderList()
    }

    private fun updateHeaderIndicators() {
        val b = _binding ?: return
        val ctx = context ?: return
        val state = currentSortState()
        val activeColor = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(ctx, R.color.text_secondary)

        val headers = listOf(
            SortColumn.MIN to b.thMin,
            SortColumn.PTS to b.thPts,
            SortColumn.REB to b.thReb,
            SortColumn.AST to b.thAst,
            SortColumn.STL to b.thStl,
            SortColumn.BLK to b.thBlk
        )

        headers.forEach { (col, tv) ->
            if (col == state.column) {
                val arrow = if (state.descending) "▼" else "▲"
                tv.text = "${col.label}$arrow"
                tv.setTextColor(activeColor)
            } else {
                tv.text = col.label
                tv.setTextColor(inactiveColor)
            }
        }

        val dirLabel = if (state.descending) "tertinggi → terendah" else "terendah → tertinggi"
        val teamLabel = detail?.let { if (showingAway) it.away.code else it.home.code }
            ?: if (showingAway) "AWAY" else "HOME"
        b.tvSortHint.text = "Sortir $teamLabel: ${state.column.label} ($dirLabel)"
    }

    override fun onGameDetailUpdated(detail: GameDetail) {
        this.detail = detail
        if (_binding != null) {
            binding.btnBoxAway.text = detail.away.code
            binding.btnBoxHome.text = detail.home.code
            renderList()
        }
    }

    private fun renderList() {
        updateHeaderIndicators()
        val current = detail
        val rawPlayers = if (current == null) {
            emptyList()
        } else if (showingAway) {
            current.awayBoxScore
        } else {
            current.homeBoxScore
        }

        val sortState = currentSortState()
        val sorted = sortPlayers(rawPlayers, sortState)
        adapter.submit(sorted, sortState.column)
        binding.tvBoxEmpty.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
        binding.rvBoxScore.visibility = if (sorted.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun sortPlayers(players: List<PlayerBoxScore>, state: SortState): List<PlayerBoxScore> {
        if (players.isEmpty()) return emptyList()
        val (active, dnpOrEmpty) = players.partition { !it.dnp && extractMetric(it, state.column) != null }

        val comparator = Comparator<PlayerBoxScore> { a, b ->
            val va = extractMetric(a, state.column) ?: 0.0
            val vb = extractMetric(b, state.column) ?: 0.0
            val cmp = if (state.descending) vb.compareTo(va) else va.compareTo(vb)
            if (cmp != 0) cmp else a.name.compareTo(b.name, ignoreCase = true)
        }

        return active.sortedWith(comparator) + dnpOrEmpty.sortedBy { it.name.lowercase() }
    }

    private fun extractMetric(player: PlayerBoxScore, col: SortColumn): Double? {
        return when (col) {
            SortColumn.MIN -> parseMinutesToSeconds(player.min)
            SortColumn.PTS -> parseStatNumber(player.pts)
            SortColumn.REB -> parseStatNumber(player.reb)
            SortColumn.AST -> parseStatNumber(player.ast)
            SortColumn.STL -> parseStatNumber(player.stl)
            SortColumn.BLK -> parseStatNumber(player.blk)
        }
    }

    private fun parseMinutesToSeconds(raw: String): Double? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty() || cleaned == "-" || cleaned.equals("DNP", ignoreCase = true)) {
            return null
        }
        if (cleaned.contains(":")) {
            val parts = cleaned.split(":")
            if (parts.size == 2) {
                val mins = parts[0].trim().toDoubleOrNull() ?: return null
                val secs = parts[1].trim().toDoubleOrNull() ?: 0.0
                return mins * 60.0 + secs
            }
        }
        return cleaned.toDoubleOrNull()?.let { it * 60.0 }
    }

    private fun parseStatNumber(raw: String): Double? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty() || cleaned == "-" || cleaned.equals("DNP", ignoreCase = true)) {
            return null
        }
        return cleaned.toDoubleOrNull()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class BoxScoreAdapter : RecyclerView.Adapter<BoxScoreAdapter.VH>() {
        private var items: List<PlayerBoxScore> = emptyList()
        private var activeCol: SortColumn = SortColumn.PTS

        fun submit(newItems: List<PlayerBoxScore>, activeColumn: SortColumn) {
            items = newItems
            activeCol = activeColumn
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_box_score_row, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], position, activeCol)
        }

        override fun getItemCount(): Int = items.size

        class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val name: TextView = itemView.findViewById(R.id.tv_p_name)
            private val min: TextView = itemView.findViewById(R.id.tv_p_min)
            private val pts: TextView = itemView.findViewById(R.id.tv_p_pts)
            private val reb: TextView = itemView.findViewById(R.id.tv_p_reb)
            private val ast: TextView = itemView.findViewById(R.id.tv_p_ast)
            private val stl: TextView = itemView.findViewById(R.id.tv_p_stl)
            private val blk: TextView = itemView.findViewById(R.id.tv_p_blk)
            private val fg: TextView = itemView.findViewById(R.id.tv_p_fg)

            fun bind(p: PlayerBoxScore, position: Int, activeCol: SortColumn) {
                val ctx = itemView.context
                val bgRes = if (position % 2 == 0) R.color.bg_card else R.color.bg_dark_purple
                itemView.setBackgroundColor(ContextCompat.getColor(ctx, bgRes))

                val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
                val primary = ContextCompat.getColor(ctx, R.color.text_primary)
                val secondary = ContextCompat.getColor(ctx, R.color.text_secondary)

                val posSuffix = if (p.position.isNotBlank()) " • ${p.position}" else ""
                name.text = "${if (p.starter) "★ " else ""}${p.name}$posSuffix"
                name.alpha = if (p.dnp) 0.55f else 1f

                min.text = p.min
                pts.text = p.pts
                reb.text = p.reb
                ast.text = p.ast
                stl.text = p.stl
                blk.text = p.blk
                fg.text = p.fg

                min.setTextColor(if (activeCol == SortColumn.MIN) green else secondary)
                pts.setTextColor(if (activeCol == SortColumn.PTS) green else primary)
                reb.setTextColor(if (activeCol == SortColumn.REB) green else primary)
                ast.setTextColor(if (activeCol == SortColumn.AST) green else primary)
                stl.setTextColor(if (activeCol == SortColumn.STL) green else secondary)
                blk.setTextColor(if (activeCol == SortColumn.BLK) green else secondary)
            }
        }
    }
}
