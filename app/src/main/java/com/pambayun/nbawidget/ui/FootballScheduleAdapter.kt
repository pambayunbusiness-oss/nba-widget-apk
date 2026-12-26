package com.pambayun.nbawidget.ui

import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballGame
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballPreferences
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.databinding.ItemFootballCardBinding
import com.pambayun.nbawidget.databinding.ItemScheduleDayHeaderBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

class FootballScheduleAdapter(
    private val scope: CoroutineScope,
    private val onFavoritesChanged: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    init {
        setHasStableIds(true)
    }

    sealed class Row {
        data class DayHeader(val label: String, val count: Int) : Row()
        data class MatchRow(val game: FootballGame) : Row()
    }

    private var rows: List<Row> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var favoriteGames: Set<String> = emptySet()
    private var pinnedGames: Set<String> = emptySet()
    private var pinnedClub: String = ""

    fun submit(
        games: List<FootballGame>,
        favs: Set<String>,
        favGames: Set<String> = emptySet(),
        pins: Set<String> = emptySet(),
        pinClub: String = ""
    ) {
        val previousFavorites = favorites
        val previousFavoriteGames = favoriteGames
        val previousPinnedGames = pinnedGames
        val previousPinnedClub = pinnedClub
        favorites = favs
        favoriteGames = favGames
        pinnedGames = pins
        pinnedClub = pinClub
        val nowEpoch = com.pambayun.nbawidget.data.FeedStatusHelper.nowEpochSeconds()
        val grouped = LinkedHashMap<String, MutableList<FootballGame>>()
        games.forEach { game ->
            val freshness = com.pambayun.nbawidget.data.FeedStatusHelper.evaluateMatchFreshness(
                rawStatus = game.status,
                startEpoch = game.kickoffEpoch,
                feedUpdatedAtEpoch = game.feedUpdatedAtEpoch,
                explicitFeedStale = game.feedStale,
                fromCache = game.fromCache,
                isBasketball = false,
                nowEpoch = nowEpoch
            )
            val key = when (freshness.state) {
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_FRESH -> "LIVE SEKARANG"
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_STALE -> "STALE / CACHE • PERLU UPDATE"
                else -> if (game.kickoffDayWib.isNotBlank() && game.kickoffDateShortWib.isNotBlank()) {
                    "${game.kickoffDayWib} • ${game.kickoffDateShortWib}"
                } else {
                    game.round.ifBlank { "Jadwal WIB" }
                }
            }
            grouped.getOrPut(key) { mutableListOf() }.add(game)
        }
        val built = mutableListOf<Row>()
        grouped.forEach { (header, list) ->
            built.add(Row.DayHeader(header, list.size))
            list.forEach { built.add(Row.MatchRow(it)) }
        }
        val previousRows = rows
        val marksUnchanged = previousFavorites == favs &&
            previousFavoriteGames == favGames &&
            previousPinnedGames == pins &&
            previousPinnedClub == pinClub
        if (previousRows == built && marksUnchanged) return
        rows = built
        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = previousRows.size
            override fun getNewListSize(): Int = built.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldRow = previousRows[oldItemPosition]
                val newRow = built[newItemPosition]
                return when {
                    oldRow is Row.DayHeader && newRow is Row.DayHeader -> oldRow.label == newRow.label
                    oldRow is Row.MatchRow && newRow is Row.MatchRow -> oldRow.game.eventId == newRow.game.eventId
                    else -> false
                }
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                if (!marksUnchanged) return false
                return previousRows[oldItemPosition] == built[newItemPosition]
            }
        }).dispatchUpdatesTo(this)
    }

    override fun getItemViewType(position: Int): Int {
        return when (rows[position]) {
            is Row.DayHeader -> TYPE_HEADER
            is Row.MatchRow -> TYPE_MATCH
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderVH(ItemScheduleDayHeaderBinding.inflate(inflater, parent, false))
        } else {
            MatchVH(ItemFootballCardBinding.inflate(inflater, parent, false))
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long {
        if (position < 0 || position >= rows.size) return RecyclerView.NO_ID
        return when (val row = rows[position]) {
            is Row.DayHeader -> RecyclerTune.stableId("h:${row.label}")
            is Row.MatchRow -> RecyclerTune.stableId("g:${row.game.eventId}")
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is MatchVH) holder.recycle()
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.DayHeader -> (holder as HeaderVH).bind(row)
            is Row.MatchRow -> (holder as MatchVH).bind(row.game)
        }
    }

    private class HeaderVH(private val b: ItemScheduleDayHeaderBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(row: Row.DayHeader) {
            b.tvDayHeader.text = row.label
            b.tvDayCount.text = "${row.count} laga"
            val colorRes = when {
                row.label.startsWith("LIVE") -> R.color.status_live_red
                row.label.startsWith("STALE") -> R.color.accent_gold
                else -> R.color.accent_favorite_green
            }
            b.tvDayHeader.setTextColor(ContextCompat.getColor(b.root.context, colorRes))
        }
    }

    private inner class MatchVH(private val b: ItemFootballCardBinding) : RecyclerView.ViewHolder(b.root) {
        private var logoJob: Job? = null

        fun recycle() {
            logoJob?.cancel()
            logoJob = null
            b.ivHomeLogo.tag = null
            b.ivAwayLogo.tag = null
        }

        fun bind(game: FootballGame) {
            val ctx = b.root.context
            val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
            val white = ContextCompat.getColor(ctx, R.color.text_primary)
            val liveRed = ContextCompat.getColor(ctx, R.color.status_live_red)
            val gold = ContextCompat.getColor(ctx, R.color.accent_gold)
            val muted = ContextCompat.getColor(ctx, R.color.text_muted)

            val homeCode = game.home.code.uppercase(Locale.US)
            val awayCode = game.away.code.uppercase(Locale.US)
            val isHomeFav = favorites.contains(homeCode)
            val isAwayFav = favorites.contains(awayCode)
            val isGameFav = favoriteGames.contains(game.eventId)
            val isPinnedGame = pinnedGames.contains(game.eventId)
            val isPinnedClub = pinnedClub.isNotBlank() && (pinnedClub == homeCode || pinnedClub == awayCode)
            val isPinned = isPinnedGame || isPinnedClub
            val isFav = isHomeFav || isAwayFav || isGameFav || isPinned

            b.cardRoot.setBackgroundResource(
                if (isFav) R.drawable.widget_pill_favorite else R.drawable.widget_pill_normal
            )
            b.btnFavStar.setImageResource(
                if (isHomeFav || isAwayFav || isGameFav) R.drawable.ic_star_favorite else R.drawable.ic_star_outline
            )
            b.btnQuickPin.setImageResource(
                if (isPinned) R.drawable.ic_pin else R.drawable.ic_pin_outline
            )

            b.tvHomeCode.text = game.home.code.ifBlank { game.home.shortName.take(3).uppercase(Locale.US) }
            b.tvAwayCode.text = game.away.code.ifBlank { game.away.shortName.take(3).uppercase(Locale.US) }
            b.tvHomeCode.setTextColor(if (isHomeFav) green else white)
            b.tvAwayCode.setTextColor(if (isAwayFav) green else white)

            b.tvHomeName.text = game.home.shortName.ifBlank { game.home.name }
            b.tvAwayName.text = game.away.shortName.ifBlank { game.away.name }

            val freshness = com.pambayun.nbawidget.data.FeedStatusHelper.evaluateMatchFreshness(
                rawStatus = game.status,
                startEpoch = game.kickoffEpoch,
                feedUpdatedAtEpoch = game.feedUpdatedAtEpoch,
                explicitFeedStale = game.feedStale,
                fromCache = game.fromCache,
                isBasketball = false
            )
            when (freshness.state) {
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_FRESH -> {
                    b.tvMatchTime.text = "LIVE"
                    b.tvMatchTime.setTextColor(liveRed)
                    b.tvMatchStatusSub.text = game.matchClock.ifBlank { game.statusText }
                    b.tvMatchStatusSub.setTextColor(liveRed)
                    b.tvHomeScore.visibility = View.VISIBLE
                    b.tvAwayScore.visibility = View.VISIBLE
                    b.tvHomeScore.text = game.home.score
                    b.tvAwayScore.text = game.away.score
                }
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_STALE -> {
                    b.tvMatchTime.text = if (game.fromCache) "CACHE" else "STALE"
                    b.tvMatchTime.setTextColor(gold)
                    val clock = game.matchClock.ifBlank { game.statusText.ifBlank { "LIVE" } }
                    val feedTs = com.pambayun.nbawidget.data.FeedStatusHelper.formatFeedTimestampWib(
                        game.feedUpdatedAt,
                        game.feedUpdatedAtEpoch,
                        compact = true
                    )
                    b.tvMatchStatusSub.text = if (feedTs.isNotBlank()) "$clock • $feedTs" else "$clock • lama"
                    b.tvMatchStatusSub.setTextColor(gold)
                    b.tvHomeScore.visibility = View.VISIBLE
                    b.tvAwayScore.visibility = View.VISIBLE
                    b.tvHomeScore.text = game.home.score
                    b.tvAwayScore.text = game.away.score
                }
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.FINAL -> {
                    b.tvMatchTime.text = "FT"
                    b.tvMatchTime.setTextColor(white)
                    b.tvMatchStatusSub.text = game.kickoffTimeShortWib.ifBlank { "Selesai" }
                    b.tvMatchStatusSub.setTextColor(muted)
                    b.tvHomeScore.visibility = View.VISIBLE
                    b.tvAwayScore.visibility = View.VISIBLE
                    b.tvHomeScore.text = game.home.score
                    b.tvAwayScore.text = game.away.score
                }
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_PAST_KICKOFF_STALE -> {
                    b.tvMatchTime.text = game.kickoffTimeShortWib.ifBlank { game.kickoffTimeWib.take(5) }
                    b.tvMatchTime.setTextColor(gold)
                    b.tvMatchStatusSub.text = "Cache • lewat KO"
                    b.tvMatchStatusSub.setTextColor(gold)
                    b.tvHomeScore.visibility = View.GONE
                    b.tvAwayScore.visibility = View.GONE
                }
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_UPCOMING -> {
                    b.tvMatchTime.text = game.kickoffTimeShortWib.ifBlank { game.kickoffTimeWib.take(5) }
                    b.tvMatchTime.setTextColor(white)
                    b.tvMatchStatusSub.text = "WIB"
                    b.tvMatchStatusSub.setTextColor(muted)
                    b.tvHomeScore.visibility = View.GONE
                    b.tvAwayScore.visibility = View.GONE
                }
            }

            val metaParts = mutableListOf<String>()
            if (game.venue.isNotBlank()) metaParts.add(game.venue)
            if (game.hasLineup) metaParts.add("Lineup")
            if (game.hasOdds) metaParts.add("Odds")
            if (metaParts.isNotEmpty()) {
                b.tvMatchMeta.visibility = View.VISIBLE
                b.tvMatchMeta.text = metaParts.joinToString(" • ")
            } else {
                b.tvMatchMeta.visibility = View.GONE
            }

            // Club logos with safe crest fallback
            val league = FootballLeague.fromKey(game.leagueKey)
            val homeKey = "${league.key}_${game.home.code}"
            val awayKey = "${league.key}_${game.away.code}"
            b.ivHomeLogo.tag = homeKey
            b.ivAwayLogo.tag = awayKey

            logoJob?.cancel()
            logoJob = null
            val homeCached = FootballRepository.peekCachedLogoBitmap(homeKey)
            if (homeCached != null) b.ivHomeLogo.setImageBitmap(homeCached)
            else b.ivHomeLogo.setImageResource(R.drawable.ic_football_team_fallback)

            val awayCached = FootballRepository.peekCachedLogoBitmap(awayKey)
            if (awayCached != null) b.ivAwayLogo.setImageBitmap(awayCached)
            else b.ivAwayLogo.setImageResource(R.drawable.ic_football_team_fallback)

            if (homeCached == null || awayCached == null) {
                logoJob = scope.launch {
                    if (homeCached == null) {
                        val bmp = FootballRepository.loadOrFetchLogoBitmap(ctx, homeKey, game.home.logo)
                        if (bmp != null && b.ivHomeLogo.tag == homeKey) {
                            b.ivHomeLogo.setImageBitmap(bmp)
                        }
                    }
                    if (awayCached == null) {
                        val bmp = FootballRepository.loadOrFetchLogoBitmap(ctx, awayKey, game.away.logo)
                        if (bmp != null && b.ivAwayLogo.tag == awayKey) {
                            b.ivAwayLogo.setImageBitmap(bmp)
                        }
                    }
                }
            }

            b.btnFavStar.setOnClickListener {
                HapticTick.light(b.btnFavStar)
                showPickFavoriteClubDialog(ctx, game)
            }
            b.btnFavStar.setOnLongClickListener {
                HapticTick.light(b.btnFavStar)
                val nowFav = FootballPreferences.toggleFavoriteGame(ctx, game.eventId)
                android.widget.Toast.makeText(
                    ctx,
                    if (nowFav) "★ Laga ditandai favorit" else "Favorit laga dihapus",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                onFavoritesChanged()
                true
            }
            b.btnQuickPin.setOnClickListener {
                HapticTick.light(b.btnQuickPin)
                showQuickPinDialog(ctx, game)
            }

            b.cardRoot.setOnClickListener {
                val intent = Intent(ctx, FootballMatchDetailActivity::class.java).apply {
                    putExtra(FootballMatchDetailActivity.EXTRA_EVENT_ID, game.eventId)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_KEY, game.leagueKey)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_NAME, game.leagueName)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_LOGO, game.leagueLogoUrl)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_CODE, game.home.code)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_NAME, game.home.name)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_LOGO, game.home.logo)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_SCORE, game.home.score)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_CODE, game.away.code)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_NAME, game.away.name)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_LOGO, game.away.logo)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_SCORE, game.away.score)
                    putExtra(FootballMatchDetailActivity.EXTRA_STATUS, game.status)
                    putExtra(FootballMatchDetailActivity.EXTRA_STATUS_TEXT, game.statusText.ifBlank { game.kickoffWib })
                    putExtra(FootballMatchDetailActivity.EXTRA_VENUE, game.venue)
                    putExtra(FootballMatchDetailActivity.EXTRA_ROUND, game.round)
                }
                ctx.startActivity(intent)
            }
        }

        private fun showPickFavoriteClubDialog(ctx: android.content.Context, game: FootballGame) {
            val current = FootballPreferences.getFavoriteClubs(ctx)
            val currentGames = FootballPreferences.getFavoriteGames(ctx)
            val homeCode = game.home.code.uppercase(Locale.US)
            val awayCode = game.away.code.uppercase(Locale.US)
            val labels = arrayOf(
                "${game.home.name} ($homeCode)",
                "${game.away.name} ($awayCode)",
                "Laga ini"
            )
            val checked = booleanArrayOf(
                current.contains(homeCode),
                current.contains(awayCode),
                currentGames.contains(game.eventId)
            )
            androidx.appcompat.app.AlertDialog.Builder(ctx)
                .setTitle("Pilih Favorit ★")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton("Simpan") { _, _ ->
                    val updated = current.toMutableSet()
                    if (checked[0]) updated.add(homeCode) else updated.remove(homeCode)
                    if (checked[1]) updated.add(awayCode) else updated.remove(awayCode)
                    FootballPreferences.saveFavoriteClubs(ctx, updated)
                    val updatedGames = currentGames.toMutableSet()
                    if (checked[2]) updatedGames.add(game.eventId) else updatedGames.remove(game.eventId)
                    FootballPreferences.saveFavoriteGames(ctx, updatedGames)
                    onFavoritesChanged()
                }
                .setNegativeButton("Batal", null)
                .show()
        }

        private fun showQuickPinDialog(ctx: android.content.Context, game: FootballGame) {
            val leagueKey = game.leagueKey.ifBlank { FootballLeague.fromKey(game.leagueKey).key }
            val homeCode = game.home.code.uppercase(Locale.US)
            val awayCode = game.away.code.uppercase(Locale.US)
            val pinnedGames = FootballPreferences.getPinnedGames(ctx, leagueKey)
            val pinnedClub = FootballPreferences.getPinnedClub(ctx, leagueKey)
            val gamePinned = pinnedGames.contains(game.eventId)
            val items = arrayOf(
                if (gamePinned) "Lepas pin laga ini" else "Pin laga ini ke widget",
                if (pinnedClub == homeCode) "Lepas pin klub $homeCode" else "Pin klub $homeCode ke widget",
                if (pinnedClub == awayCode) "Lepas pin klub $awayCode" else "Pin klub $awayCode ke widget",
                "Lepas semua pin widget"
            )
            androidx.appcompat.app.AlertDialog.Builder(ctx)
                .setTitle("Quick Pin Widget")
                .setItems(items) { _, which ->
                    when (which) {
                        0 -> {
                            val nowPinned = FootballPreferences.togglePinnedGame(ctx, leagueKey, game.eventId)
                            android.widget.Toast.makeText(
                                ctx,
                                if (nowPinned) "Laga di-pin ke widget" else "Pin laga dilepas",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                        1 -> {
                            if (pinnedClub == homeCode) {
                                FootballPreferences.savePinnedClub(ctx, leagueKey, "")
                            } else {
                                FootballPreferences.savePinnedClub(ctx, leagueKey, homeCode)
                            }
                        }
                        2 -> {
                            if (pinnedClub == awayCode) {
                                FootballPreferences.savePinnedClub(ctx, leagueKey, "")
                            } else {
                                FootballPreferences.savePinnedClub(ctx, leagueKey, awayCode)
                            }
                        }
                        3 -> FootballPreferences.clearWidgetPin(ctx, leagueKey)
                    }
                    onFavoritesChanged()
                }
                .setNegativeButton("Batal", null)
                .show()
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_MATCH = 1
    }
}
