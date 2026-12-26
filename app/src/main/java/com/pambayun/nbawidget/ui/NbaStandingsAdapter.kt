package com.pambayun.nbawidget.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaEspnBoxScoreParser
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.NbaStandingEntry
import com.pambayun.nbawidget.data.NbaStandingGroup
import com.pambayun.nbawidget.databinding.ItemNbaStandingBinding
import com.pambayun.nbawidget.databinding.ItemNbaStandingZoneBinding
import com.pambayun.nbawidget.databinding.ItemScheduleDayHeaderBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

class NbaStandingsAdapter(
    private val scope: CoroutineScope
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    init {
        setHasStableIds(true)
    }

    sealed class Row {
        data class GroupHeader(val title: String, val count: Int) : Row()
        data class ZoneHeader(val label: String, val playoffs: Boolean) : Row()
        data class EntryRow(val entry: NbaStandingEntry) : Row()
    }

    private var rows: List<Row> = emptyList()
    private var homeHighlight: String = ""
    private var awayHighlight: String = ""
    private var showStreak: Boolean = true

    fun submit(
        groups: List<NbaStandingGroup>,
        homeHighlightCode: String = "",
        awayHighlightCode: String = "",
        streakAvailable: Boolean = true
    ) {
        val previousRows = rows
        val previousHome = homeHighlight
        val previousAway = awayHighlight
        val previousStreak = showStreak
        homeHighlight = NbaEspnBoxScoreParser.canonicalNbaCode(homeHighlightCode)
        awayHighlight = NbaEspnBoxScoreParser.canonicalNbaCode(awayHighlightCode)
        showStreak = streakAvailable
        val built = mutableListOf<Row>()
        groups.forEach { group ->
            built.add(Row.GroupHeader(group.name, group.entries.size))
            var lastZone = ""
            group.entries.sortedBy { it.rank }.forEach { entry ->
                val zone = zoneLabel(entry.rank)
                if (zone.isNotBlank() && zone != lastZone) {
                    built.add(Row.ZoneHeader(zone, playoffs = entry.rank in 1..6))
                    lastZone = zone
                }
                built.add(Row.EntryRow(entry))
            }
        }
        val marksUnchanged = previousHome == homeHighlight &&
            previousAway == awayHighlight &&
            previousStreak == showStreak
        if (previousRows == built && marksUnchanged) return
        rows = built
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = previousRows.size
            override fun getNewListSize(): Int = built.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldRow = previousRows[oldItemPosition]
                val newRow = built[newItemPosition]
                return when {
                    oldRow is Row.GroupHeader && newRow is Row.GroupHeader -> oldRow.title == newRow.title
                    oldRow is Row.ZoneHeader && newRow is Row.ZoneHeader -> oldRow.label == newRow.label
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

    fun findTeamRowPosition(code: String): Int {
        val canon = NbaEspnBoxScoreParser.canonicalNbaCode(code)
        if (canon.isBlank()) return -1
        rows.forEachIndexed { index, row ->
            if (row is Row.EntryRow &&
                NbaEspnBoxScoreParser.canonicalNbaCode(row.entry.team.code) == canon
            ) {
                return index
            }
        }
        return -1
    }

    override fun getItemViewType(position: Int): Int {
        return when (rows[position]) {
            is Row.GroupHeader -> TYPE_GROUP
            is Row.ZoneHeader -> TYPE_ZONE
            is Row.EntryRow -> TYPE_ENTRY
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_GROUP -> GroupVH(ItemScheduleDayHeaderBinding.inflate(inflater, parent, false))
            TYPE_ZONE -> ZoneVH(ItemNbaStandingZoneBinding.inflate(inflater, parent, false))
            else -> EntryVH(ItemNbaStandingBinding.inflate(inflater, parent, false))
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long {
        if (position < 0 || position >= rows.size) return RecyclerView.NO_ID
        return when (val row = rows[position]) {
            is Row.GroupHeader -> RecyclerTune.stableId("g:${row.title}")
            is Row.ZoneHeader -> RecyclerTune.stableId("z:${row.label}")
            is Row.EntryRow -> RecyclerTune.stableId("t:${row.entry.team.code}")
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is EntryVH) holder.recycle()
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.GroupHeader -> (holder as GroupVH).bind(row)
            is Row.ZoneHeader -> (holder as ZoneVH).bind(row)
            is Row.EntryRow -> (holder as EntryVH).bind(row.entry)
        }
    }

    private class GroupVH(private val b: ItemScheduleDayHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(row: Row.GroupHeader) {
            b.tvDayHeader.text = row.title
            b.tvDayCount.text = "${row.count} tim"
        }
    }

    private class ZoneVH(private val b: ItemNbaStandingZoneBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(row: Row.ZoneHeader) {
            val ctx = b.root.context
            val color = if (row.playoffs) {
                ContextCompat.getColor(ctx, R.color.accent_favorite_green)
            } else {
                ContextCompat.getColor(ctx, R.color.text_primary)
            }
            b.tvNbaZoneLabel.text = row.label
            b.tvNbaZoneLabel.setTextColor(color)
            b.viewNbaZoneBar.setBackgroundColor(color)
        }
    }

    private inner class EntryVH(private val b: ItemNbaStandingBinding) : RecyclerView.ViewHolder(b.root) {
        private var logoJob: Job? = null

        fun recycle() {
            logoJob?.cancel()
            logoJob = null
            b.ivNbaTeamLogo.tag = null
        }

        fun bind(entry: NbaStandingEntry) {
            val ctx = b.root.context
            val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
            val blue = ContextCompat.getColor(ctx, R.color.accent_blue)
            val white = ContextCompat.getColor(ctx, R.color.text_primary)
            val lightGray = ContextCompat.getColor(ctx, R.color.text_secondary)
            val code = NbaEspnBoxScoreParser.canonicalNbaCode(entry.team.code)
            val isHomeMatch = homeHighlight.isNotBlank() && code == homeHighlight
            val isAwayMatch = awayHighlight.isNotBlank() && code == awayHighlight

            b.nbaStandingRowRoot.setBackgroundResource(
                when {
                    isHomeMatch -> R.drawable.widget_pill_favorite
                    isAwayMatch -> R.drawable.bg_bracket_card
                    else -> R.drawable.widget_row_dark
                }
            )

            b.viewNbaQualBar.setBackgroundColor(
                when {
                    isHomeMatch -> green
                    isAwayMatch -> blue
                    entry.rank in 1..6 -> green
                    entry.rank in 7..10 -> lightGray
                    else -> Color.TRANSPARENT
                }
            )

            b.tvNbaPos.text = if (entry.rank > 0) entry.rank.toString() else "-"
            val baseName = entry.team.shortName.ifBlank { entry.team.name }
            val prefix = if (isHomeMatch || isAwayMatch) "● " else ""
            b.tvNbaTeamName.text = "$prefix$baseName"
            b.tvNbaTeamName.setTextColor(
                when {
                    isHomeMatch -> green
                    isAwayMatch -> blue
                    else -> white
                }
            )
            b.tvNbaRecord.text = entry.record.ifBlank { "-" }
            b.tvNbaPct.text = entry.pct.ifBlank { "-" }
            b.tvNbaStreak.visibility = if (showStreak) android.view.View.VISIBLE else android.view.View.GONE
            b.tvNbaStreak.text = entry.streak.ifBlank { "-" }

            val logoKey = code.uppercase(Locale.US)
            b.ivNbaTeamLogo.tag = logoKey
            logoJob?.cancel()
            logoJob = null
            val cached = NbaRepository.peekCachedLogoBitmap(logoKey)
            if (cached != null) {
                b.ivNbaTeamLogo.setImageBitmap(cached)
            } else {
                b.ivNbaTeamLogo.setImageResource(R.drawable.ic_nba_logo_fallback)
                if (entry.team.logo.isNotBlank()) {
                    logoJob = scope.launch {
                        val bmp = NbaRepository.loadOrFetchLogoBitmap(ctx, logoKey, entry.team.logo)
                        if (bmp != null && b.ivNbaTeamLogo.tag == logoKey) {
                            b.ivNbaTeamLogo.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TYPE_GROUP = 0
        private const val TYPE_ZONE = 1
        private const val TYPE_ENTRY = 2

        fun zoneLabel(rank: Int): String = when (rank) {
            in 1..6 -> "Playoffs"
            in 7..10 -> "Qualification Playoffs"
            else -> ""
        }
    }
}
