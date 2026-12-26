package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.PlayerBoxScore
import com.pambayun.nbawidget.databinding.FragmentBoxScoreBinding
import com.pambayun.nbawidget.databinding.SheetBoxScoreLegendBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BoxScoreFragment : Fragment(), MatchDetailListener {

    enum class SortColumn(
        val label: String,
        val legend: String,
        val widthDp: Int
    ) {
        MIN("MIN", "Minutes played", 42),
        PTS("PTS", "Points", 40),
        REB("REB", "Rebounds", 40),
        AST("AST", "Assists", 40),
        STL("STL", "Steals", 38),
        BLK("BLK", "Blocks", 38),
        PF("PF", "Personal fouls", 36),
        TOV("TOV", "Turnovers", 40),
        OREB("OREB", "Offensive rebounds", 46),
        DREB("DREB", "Defensive rebounds", 46),
        FG("FG", "Field goals made-attempted", 50),
        FT("FT", "Free throws made-attempted", 46),
        THREE_P("3P", "Three-pointers made-attempted", 46),
        PLUS_MINUS("+/-", "Plus/minus while the player is on the court", 42)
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
    private val scrollSync = BoxScoreScrollSync()
    private val headerViews = linkedMapOf<SortColumn, TextView>()
    private var detail: GameDetail? = null
    private var showingAway = true
    private var renderJob: Job? = null
    private var renderGeneration: Int = 0
    private var lastRenderSignature: String = ""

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
        adapter = BoxScoreAdapter(viewLifecycleOwner.lifecycleScope, scrollSync)
        binding.rvBoxScore.layoutManager = LinearLayoutManager(requireContext())
        binding.rvBoxScore.adapter = adapter
        RecyclerTune.apply(binding.rvBoxScore, cacheSize = 12)
        binding.rvBoxScore.itemAnimator = null
        binding.rvBoxScore.addItemDecoration(
            DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL)
        )

        inflateStatHeaders()
        scrollSync.attach(binding.hsvBoxHeader)

        binding.toggleTeam.check(R.id.btn_box_away)
        binding.toggleTeam.addOnButtonCheckedListener { group, checkedId, isChecked ->
            if (isChecked) {
                HapticTick.light(group)
                showingAway = (checkedId == R.id.btn_box_away)
                lastRenderSignature = ""
                renderList()
            }
        }
        binding.btnBoxLegend.setOnClickListener {
            HapticTick.light(it)
            showLegend()
        }

        updateHeaderIndicators()
        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    override fun onResume() {
        super.onResume()
        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    override fun onPause() {
        renderGeneration += 1
        renderJob?.cancel()
        renderJob = null
        super.onPause()
    }

    private fun inflateStatHeaders() {
        val row = binding.boxHeaderStats
        row.removeAllViews()
        headerViews.clear()
        val density = resources.displayMetrics.density
        SortColumn.entries.forEach { column ->
            val tv = TextView(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(
                    (column.widthDp * density).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(0, (6 * density).toInt(), 0, (6 * density).toInt())
                text = column.label
                textSize = 9.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setBackgroundResource(android.R.drawable.list_selector_background)
                isClickable = true
                isFocusable = true
                setOnClickListener { onSortHeaderClicked(column) }
            }
            headerViews[column] = tv
            row.addView(tv)
        }
    }

    private fun onSortHeaderClicked(column: SortColumn) {
        val current = currentSortState()
        val next = if (current.column == column) {
            current.copy(descending = !current.descending)
        } else {
            SortState(column = column, descending = true)
        }
        setCurrentSortState(next)
        lastRenderSignature = ""
        renderList()
    }

    private fun updateHeaderIndicators() {
        val ctx = context ?: return
        val state = currentSortState()
        val activeColor = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(ctx, R.color.text_secondary)
        headerViews.forEach { (col, tv) ->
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
        _binding?.tvSortHint?.text = "Sortir $teamLabel: ${state.column.label} ($dirLabel)"
    }

    private fun showLegend() {
        val ctx = context ?: return
        val dialog = BottomSheetDialog(ctx)
        val sheet = SheetBoxScoreLegendBinding.inflate(layoutInflater)
        sheet.tvBoxLegendBody.text = SortColumn.entries.joinToString("\n") { col ->
            "${col.label}  —  ${col.legend}"
        }
        dialog.setContentView(sheet.root)
        dialog.show()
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
        val signature = listOf(
            current?.eventId.orEmpty(),
            showingAway.toString(),
            sortState.column.name,
            sortState.descending.toString(),
            teamCode,
            current?.boxScoreFingerprint().orEmpty(),
            current?.boxScoreParseFailed.toString()
        ).joinToString("|")
        if (signature == lastRenderSignature && adapter.itemCount == rawPlayers.size) {
            return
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
            applyPreparedSafely(b.rvBoxScore, prepared)
            lastRenderSignature = signature
            b.tvBoxEmpty.text = prepared.emptyMessage
            b.tvBoxEmpty.visibility = if (prepared.players.isEmpty()) View.VISIBLE else View.GONE
            b.rvBoxScore.visibility = if (prepared.players.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun applyPreparedSafely(recyclerView: RecyclerView, prepared: PreparedBoxScore) {
        if (recyclerView.isComputingLayout) {
            recyclerView.post {
                if (_binding != null) applyPreparedSafely(recyclerView, prepared)
            }
            return
        }
        adapter.applyPrepared(prepared)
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
            SortColumn.PF -> parseStatNumber(player.pf)
            SortColumn.TOV -> parseStatNumber(player.tov)
            SortColumn.OREB -> parseStatNumber(player.oreb)
            SortColumn.DREB -> parseStatNumber(player.dreb)
            SortColumn.FG -> parseMadeAttempt(player.fg)
            SortColumn.FT -> parseMadeAttempt(player.ft)
            SortColumn.THREE_P -> parseMadeAttempt(player.threePt)
            SortColumn.PLUS_MINUS -> parseStatNumber(player.plusMinus)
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
        val cleaned = raw.trim().replace("+", "")
        if (cleaned.isEmpty() || cleaned == "-" || cleaned.equals("DNP", ignoreCase = true)) {
            return null
        }
        return cleaned.toDoubleOrNull()
    }

    private fun parseMadeAttempt(raw: String): Double? {
        val cleaned = raw.trim()
        if (cleaned.isEmpty() || cleaned == "-" || cleaned.equals("DNP", ignoreCase = true)) {
            return null
        }
        val made = cleaned.substringBefore("-").trim()
        return made.toDoubleOrNull() ?: cleaned.toDoubleOrNull()
    }

    override fun onDestroyView() {
        renderGeneration += 1
        renderJob?.cancel()
        renderJob = null
        lastRenderSignature = ""
        scrollSync.clear()
        headerViews.clear()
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
        private val scope: CoroutineScope,
        private val scrollSync: BoxScoreScrollSync
    ) : RecyclerView.Adapter<BoxScoreAdapter.VH>() {
        init {
            setHasStableIds(true)
        }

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
            return VH(view, scope, scrollSync)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            if (position < 0 || position >= items.size) return
            holder.bind(items[position], position, activeCol, teamCode, teamLogoUrl)
        }

        override fun onViewRecycled(holder: VH) {
            holder.recycle()
            super.onViewRecycled(holder)
        }

        override fun onViewAttachedToWindow(holder: VH) {
            super.onViewAttachedToWindow(holder)
            holder.reattachScroll()
        }

        override fun getItemCount(): Int = items.size

        override fun getItemId(position: Int): Long {
            if (position < 0 || position >= items.size) return RecyclerView.NO_ID
            return RecyclerTune.stableId(playerKey(items[position]))
        }

        class VH(
            itemView: View,
            private val scope: CoroutineScope,
            private val scrollSync: BoxScoreScrollSync
        ) : RecyclerView.ViewHolder(itemView) {
            private val playerCell: View = itemView.findViewById(R.id.box_player_cell)
            private val statsScroll: SyncedStatsScrollView = itemView.findViewById(R.id.hsv_box_stats)
            private val statsRow: LinearLayout = itemView.findViewById(R.id.box_stats_row)
            private val headshot: ImageView = itemView.findViewById(R.id.iv_p_headshot)
            private val teamBadge: ImageView = itemView.findViewById(R.id.iv_p_team_badge)
            private val name: TextView = itemView.findViewById(R.id.tv_p_name)
            private val meta: TextView = itemView.findViewById(R.id.tv_p_meta)
            private val statViews = linkedMapOf<SortColumn, TextView>()
            private var imageJob: Job? = null

            init {
                val density = itemView.resources.displayMetrics.density
                SortColumn.entries.forEach { column ->
                    val tv = TextView(itemView.context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            (column.widthDp * density).toInt(),
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                        gravity = Gravity.CENTER
                        maxLines = 1
                        textSize = 11f
                    }
                    statViews[column] = tv
                    statsRow.addView(tv)
                }
                scrollSync.attach(statsScroll)
            }

            fun reattachScroll() {
                scrollSync.attach(statsScroll)
            }

            fun recycle() {
                imageJob?.cancel()
                imageJob = null
                itemView.tag = null
                headshot.setImageDrawable(null)
                teamBadge.setImageDrawable(null)
                scrollSync.detach(statsScroll)
            }

            fun bind(
                p: PlayerBoxScore,
                position: Int,
                activeCol: SortColumn,
                teamCode: String,
                teamLogoUrl: String
            ) {
                scrollSync.attach(statsScroll)
                val ctx = itemView.context
                val bgRes = if (position % 2 == 0) R.color.bg_card else R.color.bg_dark_purple
                val bg = ContextCompat.getColor(ctx, bgRes)
                itemView.setBackgroundColor(bg)
                playerCell.setBackgroundColor(bg)
                statsScroll.setBackgroundColor(bg)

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
                    imageJob?.cancel()
                    imageJob = null
                    headshot.setImageResource(R.drawable.ic_player_placeholder)
                    teamBadge.setImageResource(R.drawable.ic_nba_logo_fallback)
                }

                val cachedHeadshot = NbaRepository.peekCachedHeadshotBitmap(cacheKey)
                if (cachedHeadshot != null) {
                    headshot.setImageBitmap(cachedHeadshot)
                }
                val cachedLogo = NbaRepository.peekCachedLogoBitmap(teamCode)
                if (cachedLogo != null) {
                    teamBadge.setImageBitmap(cachedLogo)
                }

                val needsHeadshot = cachedHeadshot == null && p.headshotUrl.isNotBlank()
                val needsLogo = cachedLogo == null && teamCode.isNotBlank() && teamLogoUrl.isNotBlank()
                if ((needsHeadshot || needsLogo) && (imageJob?.isActive != true || !samePlayer)) {
                    imageJob?.cancel()
                    imageJob = scope.launch {
                        if (needsHeadshot) {
                            val bmp = NbaRepository.loadOrFetchHeadshotBitmap(ctx, cacheKey, p.headshotUrl)
                            if (itemView.tag == cacheKey && bmp != null) {
                                headshot.setImageBitmap(bmp)
                            }
                        }
                        if (needsLogo) {
                            val bmp = NbaRepository.loadOrFetchLogoBitmap(ctx, teamCode, teamLogoUrl)
                            if (itemView.tag == cacheKey && bmp != null) {
                                teamBadge.setImageBitmap(bmp)
                            }
                        }
                    }
                }

                fun show(raw: String): String = raw.ifBlank { "-" }
                statViews.forEach { (col, tv) ->
                    tv.text = show(
                        when (col) {
                            SortColumn.MIN -> p.min
                            SortColumn.PTS -> p.pts
                            SortColumn.REB -> p.reb
                            SortColumn.AST -> p.ast
                            SortColumn.STL -> p.stl
                            SortColumn.BLK -> p.blk
                            SortColumn.PF -> p.pf
                            SortColumn.TOV -> p.tov
                            SortColumn.OREB -> p.oreb
                            SortColumn.DREB -> p.dreb
                            SortColumn.FG -> p.fg
                            SortColumn.FT -> p.ft
                            SortColumn.THREE_P -> p.threePt
                            SortColumn.PLUS_MINUS -> p.plusMinus
                        }
                    )
                    val idle = if (col == SortColumn.MIN || col == SortColumn.STL || col == SortColumn.BLK) {
                        secondary
                    } else {
                        primary
                    }
                    tv.setTextColor(if (activeCol == col) green else idle)
                    tv.setTypeface(tv.typeface, if (col == SortColumn.PTS) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                }
            }
        }
    }

    companion object {
        private fun playerKey(player: PlayerBoxScore): String {
            return player.athleteId.ifBlank { player.name }
        }
    }
}

internal class BoxScoreScrollSync {
    private val views = linkedSetOf<SyncedStatsScrollView>()
    private var offsetX: Int = 0
    private var syncing: Boolean = false

    fun attach(view: SyncedStatsScrollView) {
        views.add(view)
        view.setOnOffsetChangeListener { source, scrollX ->
            if (syncing) return@setOnOffsetChangeListener
            syncing = true
            offsetX = scrollX
            views.forEach { other ->
                if (other !== source && other.currentOffsetX() != scrollX) {
                    other.scrollToOffset(scrollX)
                }
            }
            syncing = false
        }
        if (view.currentOffsetX() != offsetX) {
            view.scrollToOffset(offsetX)
        }
    }

    fun detach(view: SyncedStatsScrollView) {
        views.remove(view)
        view.setOnOffsetChangeListener(null)
    }

    fun clear() {
        views.toList().forEach { detach(it) }
        offsetX = 0
    }
}
