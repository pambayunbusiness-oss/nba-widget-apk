package com.pambayun.nbawidget.ui

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.FootballGame
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.FootballStandingEntry
import com.pambayun.nbawidget.data.FootballStandingGroup
import com.pambayun.nbawidget.databinding.ItemFootballStandingBinding
import com.pambayun.nbawidget.databinding.ItemScheduleDayHeaderBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class FootballStandingsAdapter(
    private val scope: CoroutineScope,
    private val onClubTapped: (String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    init {
        setHasStableIds(true)
    }

    sealed class Row {
        data class GroupHeader(val title: String, val count: Int) : Row()
        data class EntryRow(val entry: FootballStandingEntry) : Row()
    }

    private var rows: List<Row> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var leagueKey: String = FootballLeague.EPL.key
    private var homeHighlight: String = ""
    private var awayHighlight: String = ""
    private var formByTeam: Map<String, String> = emptyMap()
    private var formLoadAttempted: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())

    fun submit(
        groups: List<FootballStandingGroup>,
        key: String,
        favs: Set<String>,
        homeHighlightCode: String = "",
        awayHighlightCode: String = ""
    ) {
        if (leagueKey != key) {
            formByTeam = emptyMap()
            formLoadAttempted = false
        }
        val previousRows = rows
        val previousFavorites = favorites
        val previousHome = homeHighlight
        val previousAway = awayHighlight
        val previousLeague = leagueKey
        leagueKey = key
        favorites = favs
        homeHighlight = homeHighlightCode.trim().uppercase(Locale.US)
        awayHighlight = awayHighlightCode.trim().uppercase(Locale.US)
        val built = mutableListOf<Row>()
        val showGroupHeaders = groups.size > 1
        groups.forEach { group ->
            if (showGroupHeaders) {
                built.add(Row.GroupHeader(group.name, group.entries.size))
            }
            group.entries.forEach { built.add(Row.EntryRow(it)) }
        }
        val marksUnchanged = previousFavorites == favs &&
            previousHome == homeHighlight &&
            previousAway == awayHighlight &&
            previousLeague == key
        if (previousRows == built && marksUnchanged) return
        rows = built
        formLoadAttempted = previousLeague == key && formLoadAttempted
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = previousRows.size
            override fun getNewListSize(): Int = built.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldRow = previousRows[oldItemPosition]
                val newRow = built[newItemPosition]
                return when {
                    oldRow is Row.GroupHeader && newRow is Row.GroupHeader -> oldRow.title == newRow.title
                    oldRow is Row.EntryRow && newRow is Row.EntryRow ->
                        oldRow.entry.team.code.equals(newRow.entry.team.code, ignoreCase = true)
                    else -> false
                }
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                if (!marksUnchanged) return false
                return previousRows[oldItemPosition] == built[newItemPosition]
            }
        }).dispatchUpdatesTo(this)
    }

    suspend fun preloadFormMap(ctx: Context, key: String) {
        if (formLoadAttempted && leagueKey == key) return
        val loaded = withContext(Dispatchers.Default) {
            runCatching { loadFormMap(ctx, key) }.getOrDefault(emptyMap())
        }
        formByTeam = loaded
        formLoadAttempted = true
        leagueKey = key
        notifyFormRowsChanged()
    }

    private fun notifyFormRowsChanged() {
        val count = rows.size
        if (count <= 0) return
        mainHandler.post {
            if (rows.size == count) {
                notifyItemRangeChanged(0, rows.size)
            }
        }
    }

    override fun getItemViewType(position: Int): Int {
        return when (rows[position]) {
            is Row.GroupHeader -> TYPE_HEADER
            is Row.EntryRow -> TYPE_ENTRY
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderVH(ItemScheduleDayHeaderBinding.inflate(inflater, parent, false))
        } else {
            EntryVH(ItemFootballStandingBinding.inflate(inflater, parent, false))
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long {
        if (position < 0 || position >= rows.size) return RecyclerView.NO_ID
        return when (val row = rows[position]) {
            is Row.GroupHeader -> RecyclerTune.stableId("h:${row.title}")
            is Row.EntryRow -> RecyclerTune.stableId("t:${row.entry.team.code}")
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is EntryVH) holder.recycle()
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.GroupHeader -> (holder as HeaderVH).bind(row)
            is Row.EntryRow -> (holder as EntryVH).bind(row.entry)
        }
    }

    private class HeaderVH(private val b: ItemScheduleDayHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(row: Row.GroupHeader) {
            b.tvDayHeader.text = row.title
            b.tvDayCount.text = "${row.count} klub"
        }
    }

    private inner class EntryVH(private val b: ItemFootballStandingBinding) : RecyclerView.ViewHolder(b.root) {
        private var logoJob: Job? = null

        fun recycle() {
            logoJob?.cancel()
            logoJob = null
            b.ivClubLogo.tag = null
        }

        fun bind(entry: FootballStandingEntry) {
            val ctx = b.root.context
            val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
            val blue = ContextCompat.getColor(ctx, R.color.accent_blue)
            val white = ContextCompat.getColor(ctx, R.color.text_primary)
            val code = entry.team.code.uppercase(Locale.US)
            val isFav = favorites.contains(code)
            val isHomeMatch = homeHighlight.isNotBlank() && code == homeHighlight
            val isAwayMatch = awayHighlight.isNotBlank() && code == awayHighlight

            b.standingRowRoot.setBackgroundResource(
                when {
                    isHomeMatch || isFav -> R.drawable.widget_pill_favorite
                    isAwayMatch -> R.drawable.bg_bracket_card
                    else -> R.drawable.widget_row_dark
                }
            )

            val noteColor = entry.noteColor?.takeIf { it.isNotBlank() }?.let {
                runCatching { Color.parseColor(it) }.getOrNull()
            }
            b.viewQualBar.setBackgroundColor(
                when {
                    isHomeMatch -> green
                    isAwayMatch -> blue
                    else -> noteColor ?: Color.TRANSPARENT
                }
            )

            b.tvPos.text = entry.rank.toString()
            val baseName = entry.team.shortName.ifBlank { entry.team.name }
            val prefix = when {
                isFav -> "★ "
                isHomeMatch || isAwayMatch -> "● "
                else -> ""
            }
            b.tvClubName.text = "$prefix$baseName"
            b.tvClubName.setTextColor(
                when {
                    isHomeMatch || isFav -> green
                    isAwayMatch -> blue
                    else -> white
                }
            )
            b.tvPlayed.text = entry.played.toString()
            b.tvWon.text = entry.wins.toString()
            b.tvDrawn.text = entry.draws.toString()
            b.tvLost.text = entry.losses.toString()
            b.tvGd.text = entry.goalDiff
            b.tvPts.text = entry.points.toString()

            bindFormStrip(ctx, entry, code)

            val logoKey = "${leagueKey}_${entry.team.code}"
            b.ivClubLogo.tag = logoKey
            logoJob?.cancel()
            logoJob = null
            val cached = FootballRepository.peekCachedLogoBitmap(logoKey)
            if (cached != null) {
                b.ivClubLogo.setImageBitmap(cached)
            } else {
                b.ivClubLogo.setImageResource(R.drawable.ic_football_team_fallback)
                logoJob = scope.launch {
                    val bmp = FootballRepository.loadOrFetchLogoBitmap(ctx, logoKey, entry.team.logo)
                    if (bmp != null && b.ivClubLogo.tag == logoKey) {
                        b.ivClubLogo.setImageBitmap(bmp)
                    }
                }
            }

            b.standingRowRoot.setOnClickListener {
                if (code.isNotBlank()) onClubTapped(code)
            }
        }

        private fun bindFormStrip(ctx: Context, entry: FootballStandingEntry, code: String) {
            ensureFormMap(ctx)
            val drawsEnabled = leagueAllowsDraws(leagueKey)
            val rawForm = entry.team.form.ifBlank { formByTeam[code].orEmpty() }
            val results = lastFiveResults(rawForm, drawsEnabled)
            val chips = listOf(b.tvForm1, b.tvForm2, b.tvForm3, b.tvForm4, b.tvForm5)

            if (results.isEmpty()) {
                b.layoutFormStrip.visibility = View.GONE
                chips.forEach { chip ->
                    chip.visibility = View.GONE
                    chip.text = ""
                    chip.background = null
                }
                b.layoutFormStrip.contentDescription = null
                return
            }

            b.layoutFormStrip.visibility = View.VISIBLE
            val summary = results.joinToString("")
            b.layoutFormStrip.contentDescription = if (drawsEnabled) {
                "Form 5 Laga W-D-L $summary"
            } else {
                "Form 5 Laga W-L $summary"
            }
            chips.forEachIndexed { index, chip ->
                val result = results.getOrNull(index)
                if (result == null) {
                    chip.visibility = View.GONE
                    chip.text = ""
                    chip.background = null
                } else {
                    chip.visibility = View.VISIBLE
                    chip.text = result.toString()
                    chip.setBackgroundResource(formChipBackground(result))
                }
            }
        }
    }

    private fun ensureFormMap(ctx: Context) {
        if (formLoadAttempted) return
        formLoadAttempted = true
        formByTeam = emptyMap()
        val key = leagueKey
        scope.launch {
            val loaded = withContext(Dispatchers.Default) {
                runCatching { loadFormMap(ctx, key) }.getOrDefault(emptyMap())
            }
            if (leagueKey == key) {
                formByTeam = loaded
                notifyFormRowsChanged()
            }
        }
    }

    private fun loadFormMap(ctx: Context, key: String): Map<String, String> {
        val league = FootballLeague.fromKey(key)
        val feed = FootballRepository.loadCachedSchedule(ctx, league) ?: return emptyMap()
        val drawsEnabled = leagueAllowsDraws(key)
        val map = mutableMapOf<String, String>()

        fun remember(code: String, form: String) {
            val normalizedCode = code.trim().uppercase(Locale.US)
            val cleaned = lastFiveResults(form, drawsEnabled).joinToString("")
            if (normalizedCode.isNotBlank() && cleaned.isNotBlank() && !map.containsKey(normalizedCode)) {
                map[normalizedCode] = cleaned
            }
        }

        (feed.games + feed.recentResults).forEach { game ->
            remember(game.home.code, game.home.form)
            remember(game.away.code, game.away.form)
        }

        val codes = (feed.games + feed.recentResults)
            .flatMap { listOf(it.home.code, it.away.code) }
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotBlank() }
            .toSet()
        codes.forEach { code ->
            if (!map.containsKey(code)) {
                val computed = computeFormFromResults(code, feed.recentResults, drawsEnabled)
                if (computed.isNotBlank()) map[code] = computed
            }
        }
        return map
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_ENTRY = 1

        internal fun leagueAllowsDraws(leagueKey: String): Boolean {
            // Football standings in this app (EPL, Serie A, UCL) are draw-enabled.
            // Keep a W-L path for any future no-draw table keyed outside FootballLeague.
            return FootballLeague.values().any { it.key == leagueKey || it.slug == leagueKey }
        }

        internal fun lastFiveResults(raw: String, drawsEnabled: Boolean): List<Char> {
            if (raw.isBlank()) return emptyList()
            val letters = raw.uppercase(Locale.US).mapNotNull { ch ->
                when (ch) {
                    'W' -> 'W'
                    'L' -> 'L'
                    'D', 'T' -> if (drawsEnabled) 'D' else null
                    else -> null
                }
            }
            return letters.takeLast(5)
        }

        internal fun computeFormFromResults(
            code: String,
            games: List<FootballGame>,
            drawsEnabled: Boolean
        ): String {
            val finished = games.filter { game ->
                FeedStatusHelper.normalizeStatus(game.status) == FeedStatusHelper.STATUS_FINAL &&
                    (game.home.code.equals(code, ignoreCase = true) ||
                        game.away.code.equals(code, ignoreCase = true))
            }.sortedBy { it.kickoffEpoch }

            return finished.takeLast(5).mapNotNull { game ->
                val homeScore = game.home.score.toIntOrNull() ?: return@mapNotNull null
                val awayScore = game.away.score.toIntOrNull() ?: return@mapNotNull null
                val isHome = game.home.code.equals(code, ignoreCase = true)
                val goalsFor = if (isHome) homeScore else awayScore
                val goalsAgainst = if (isHome) awayScore else homeScore
                when {
                    goalsFor > goalsAgainst -> 'W'
                    goalsFor < goalsAgainst -> 'L'
                    drawsEnabled -> 'D'
                    else -> null
                }
            }.joinToString("")
        }

        private fun formChipBackground(result: Char): Int {
            return when (result) {
                'W' -> R.drawable.bg_form_w
                'D' -> R.drawable.bg_form_d
                else -> R.drawable.bg_form_l
            }
        }
    }
}
