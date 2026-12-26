package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.PlayerBoxScore
import com.pambayun.nbawidget.databinding.FragmentBoxScoreBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        val column: SortColumn = SortColumn.MIN,
        val descending: Boolean = true
    )

    private data class PreparedBoxScore(
        val players: List<PlayerBoxScore>,
        val sortState: SortState,
        val teamCode: String,
        val teamLogoUrl: String,
        val emptyMessage: String,
        val diff: DiffUtil.DiffResult
    )

    private var _binding: FragmentBoxScoreBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: BoxScoreAdapter
    private var detail: GameDetail? = null
    private var showingAway = true
    private var renderJob: Job? = null
    private var renderGeneration: Int = 0

    // Independent sort states preserved per AWAY / HOME tab
    private var awaySortState = SortState(SortColumn.MIN, descending = true)
    private var homeSortState = SortState(SortColumn.MIN, descending = true)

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
        adapter = BoxScoreAdapter(viewLifecycleOwner.lifecycleScope)
        binding.rvBoxScore.layoutManager = LinearLayoutManager(requireContext())
        binding.rvBoxScore.adapter = adapter
        binding.rvBoxScore.setHasFixedSize(true)
        binding.rvBoxScore.itemAnimator = null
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
        binding.toggleTeam.addOnButtonCheckedListener { group, checkedId, isChecked ->
            if (isChecked) {
                HapticTick.light(group)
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
        val b = _binding ?: return
        updateHeaderIndicators()
        val current = detail
        val rawPlayers = if (current == null) {
            emptyList()
        } else if (showingAway) {
            current.awayBoxScore
        } else {
            current.homeBoxScore
        }
        val teamCode = current?.let { if (showingAway) it.away.code else it.home.code }.orEmpty()
        val teamLogoUrl = current?.let { if (showingAway) it.away.logo else it.home.logo }.orEmpty()
        val sortState = currentSortState()
        val emptyMessage = when {
            current?.boxScoreParseFailed == true -> getString(R.string.boxscore_parse_failed)
            else -> getString(R.string.empty_boxscore)
        }
        val previous = adapter.snapshot()
        val generation = ++renderGeneration
        renderJob?.cancel()
        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val prepared = withContext(Dispatchers.Default) {
                val sorted = sortPlayers(rawPlayers, sortState)
                val diff = DiffUtil.calculateDiff(
                    BoxScoreDiffCallback(previous, sorted, adapter.activeColumn(), sortState.column),
                    false
                )
                PreparedBoxScore(sorted, sortState, teamCode, teamLogoUrl, emptyMessage, diff)
            }
            if (generation != renderGeneration || _binding == null) return@launch
            adapter.applyPrepared(prepared)
            b.tvBoxEmpty.text = prepared.emptyMessage
            b.tvBoxEmpty.visibility = if (prepared.players.isEmpty()) View.VISIBLE else View.GONE
            b.rvBoxScore.visibility = if (prepared.players.isEmpty()) View.GONE else View.VISIBLE
        }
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
        renderGeneration += 1
        renderJob?.cancel()
        renderJob = null
        super.onDestroyView()
        _binding = null
    }

    private class BoxScoreDiffCallback(
        private val oldItems: List<PlayerBoxScore>,
        private val newItems: List<PlayerBoxScore>,
        private val oldCol: SortColumn,
        private val newCol: SortColumn
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldItems.size
        override fun getNewListSize(): Int = newItems.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            val old = oldItems[oldItemPosition]
            val new = newItems[newItemPosition]
            return playerKey(old) == playerKey(new)
        }
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            return oldCol == newCol && oldItems[oldItemPosition] == newItems[newItemPosition]
        }
    }

    private class BoxScoreAdapter(
        private val scope: CoroutineScope
    ) : RecyclerView.Adapter<BoxScoreAdapter.VH>() {
        private var items: List<PlayerBoxScore> = emptyList()
        private var activeCol: SortColumn = SortColumn.MIN
        private var teamCode: String = ""
        private var teamLogoUrl: String = ""

        fun snapshot(): List<PlayerBoxScore> = items
        fun activeColumn(): SortColumn = activeCol

        fun applyPrepared(prepared: PreparedBoxScore) {
            items = prepared.players
            activeCol = prepared.sortState.column
            teamCode = prepared.teamCode
            teamLogoUrl = prepared.teamLogoUrl
            prepared.diff.dispatchUpdatesTo(this)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_box_score_row, parent, false)
            return VH(view, scope)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], position, activeCol, teamCode, teamLogoUrl)
        }

        override fun getItemCount(): Int = items.size

        class VH(
            itemView: View,
            private val scope: CoroutineScope
        ) : RecyclerView.ViewHolder(itemView) {
            private val headshot: ImageView = itemView.findViewById(R.id.iv_p_headshot)
            private val teamBadge: ImageView = itemView.findViewById(R.id.iv_p_team_badge)
            private val name: TextView = itemView.findViewById(R.id.tv_p_name)
            private val meta: TextView = itemView.findViewById(R.id.tv_p_meta)
            private val min: TextView = itemView.findViewById(R.id.tv_p_min)
            private val pts: TextView = itemView.findViewById(R.id.tv_p_pts)
            private val reb: TextView = itemView.findViewById(R.id.tv_p_reb)
            private val ast: TextView = itemView.findViewById(R.id.tv_p_ast)
            private val stl: TextView = itemView.findViewById(R.id.tv_p_stl)
            private val blk: TextView = itemView.findViewById(R.id.tv_p_blk)

            fun bind(
                p: PlayerBoxScore,
                position: Int,
                activeCol: SortColumn,
                teamCode: String,
                teamLogoUrl: String
            ) {
                val ctx = itemView.context
                val bgRes = if (position % 2 == 0) R.color.bg_card else R.color.bg_dark_purple
                itemView.setBackgroundColor(ContextCompat.getColor(ctx, bgRes))

                val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
                val primary = ContextCompat.getColor(ctx, R.color.text_primary)
                val secondary = ContextCompat.getColor(ctx, R.color.text_secondary)

                name.text = if (p.starter) "★ ${p.name}" else p.name
                name.alpha = if (p.dnp) 0.55f else 1f

                val metaParts = buildList {
                    if (p.jersey.isNotBlank()) add("#${p.jersey}")
                    if (p.position.isNotBlank()) add(p.position)
                    if (p.dnp) add("DNP")
                }
                meta.text = if (metaParts.isNotEmpty()) metaParts.joinToString(" • ") else "-"
                meta.alpha = if (p.dnp) 0.55f else 1f

                val cacheKey = p.athleteId.ifBlank { "${teamCode}_${p.name}" }
                val samePlayer = itemView.tag == cacheKey
                itemView.tag = cacheKey
                headshot.alpha = if (p.dnp) 0.65f else 1f

                if (!samePlayer) {
                    headshot.setImageResource(R.drawable.ic_player_placeholder)
                    teamBadge.setImageResource(R.drawable.ic_nba_logo_fallback)
                }

                val cachedHeadshot = NbaRepository.getCachedHeadshotBitmap(ctx, cacheKey)
                if (cachedHeadshot != null) {
                    headshot.setImageBitmap(cachedHeadshot)
                } else if (p.headshotUrl.isNotBlank()) {
                    scope.launch {
                        val bmp = NbaRepository.loadOrFetchHeadshotBitmap(ctx, cacheKey, p.headshotUrl)
                        if (itemView.tag == cacheKey && bmp != null) {
                            headshot.setImageBitmap(bmp)
                        }
                    }
                }

                val cachedLogo = NbaRepository.getCachedLogoBitmap(ctx, teamCode)
                if (cachedLogo != null) {
                    teamBadge.setImageBitmap(cachedLogo)
                } else if (teamCode.isNotBlank() && teamLogoUrl.isNotBlank()) {
                    scope.launch {
                        val bmp = NbaRepository.loadOrFetchLogoBitmap(ctx, teamCode, teamLogoUrl)
                        if (itemView.tag == cacheKey && bmp != null) {
                            teamBadge.setImageBitmap(bmp)
                        }
                    }
                }

                min.text = p.min
                pts.text = p.pts
                reb.text = p.reb
                ast.text = p.ast
                stl.text = p.stl
                blk.text = p.blk

                min.setTextColor(if (activeCol == SortColumn.MIN) green else secondary)
                pts.setTextColor(if (activeCol == SortColumn.PTS) green else primary)
                reb.setTextColor(if (activeCol == SortColumn.REB) green else primary)
                ast.setTextColor(if (activeCol == SortColumn.AST) green else primary)
                stl.setTextColor(if (activeCol == SortColumn.STL) green else secondary)
                blk.setTextColor(if (activeCol == SortColumn.BLK) green else secondary)
            }
        }
    }

    companion object {
        private fun playerKey(player: PlayerBoxScore): String {
            return player.athleteId.ifBlank { player.name }
        }
    }
}
