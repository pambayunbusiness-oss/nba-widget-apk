package com.pambayun.nbawidget.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.FootballStandingEntry
import com.pambayun.nbawidget.data.FootballStandingGroup
import com.pambayun.nbawidget.databinding.ItemFootballStandingBinding
import com.pambayun.nbawidget.databinding.ItemScheduleDayHeaderBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

class FootballStandingsAdapter(
    private val scope: CoroutineScope,
    private val onClubTapped: (String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Row {
        data class GroupHeader(val title: String, val count: Int) : Row()
        data class EntryRow(val entry: FootballStandingEntry) : Row()
    }

    private var rows: List<Row> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var leagueKey: String = FootballLeague.EPL.key
    private var homeHighlight: String = ""
    private var awayHighlight: String = ""

    fun submit(
        groups: List<FootballStandingGroup>,
        key: String,
        favs: Set<String>,
        homeHighlightCode: String = "",
        awayHighlightCode: String = ""
    ) {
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
        rows = built
        notifyDataSetChanged()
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

            val logoKey = "${leagueKey}_${entry.team.code}"
            b.ivClubLogo.tag = logoKey
            val cached = FootballRepository.getCachedLogoBitmap(ctx, logoKey)
            if (cached != null) {
                b.ivClubLogo.setImageBitmap(cached)
            } else {
                b.ivClubLogo.setImageResource(R.drawable.ic_football_team_fallback)
                scope.launch {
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
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_ENTRY = 1
    }
}
