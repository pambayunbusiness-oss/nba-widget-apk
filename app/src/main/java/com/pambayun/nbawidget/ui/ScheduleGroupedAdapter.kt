package com.pambayun.nbawidget.ui

import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleGame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

class ScheduleGroupedAdapter(
    private val scope: CoroutineScope,
    private val onFavoritesChanged: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    init {
        setHasStableIds(true)
    }

    sealed class Row {
        data class DayHeader(val label: String, val count: Int) : Row()
        data class GameRow(val game: ScheduleGame) : Row()
    }

    private var rows: List<Row> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var favoriteGames: Set<String> = emptySet()
    private var pinnedGames: Set<String> = emptySet()
    private var pinnedTeam: String = ""

    fun submit(
        games: List<ScheduleGame>,
        favs: Set<String>,
        favGames: Set<String> = emptySet(),
        pins: Set<String> = emptySet(),
        pinTeam: String = ""
    ) {
        val previousFavorites = favorites
        val previousFavoriteGames = favoriteGames
        val previousPinnedGames = pinnedGames
        val previousPinnedTeam = pinnedTeam
        favorites = favs
        favoriteGames = favGames
        pinnedGames = pins
        pinnedTeam = pinTeam
        val built = mutableListOf<Row>()

        // Split fresh LIVE at the top, stale/cached LIVE separately, then FINAL, then PRE grouped by WIB date
        val liveFresh = mutableListOf<ScheduleGame>()
        val liveStale = mutableListOf<ScheduleGame>()
        val finalGames = mutableListOf<ScheduleGame>()
        val upcomingGames = mutableListOf<ScheduleGame>()
        val nowEpoch = com.pambayun.nbawidget.data.FeedStatusHelper.nowEpochSeconds()

        games.forEach { g ->
            val freshness = com.pambayun.nbawidget.data.FeedStatusHelper.evaluateMatchFreshness(
                rawStatus = g.status,
                startEpoch = g.tipoffEpoch,
                feedUpdatedAtEpoch = g.feedUpdatedAtEpoch,
                explicitFeedStale = g.feedStale,
                fromCache = g.fromCache,
                isBasketball = true,
                nowEpoch = nowEpoch
            )
            when (freshness.state) {
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_FRESH -> liveFresh.add(g)
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_STALE -> liveStale.add(g)
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.FINAL -> finalGames.add(g)
                else -> upcomingGames.add(g)
            }
        }

        if (liveFresh.isNotEmpty()) {
            built.add(Row.DayHeader("LIVE SEKARANG", liveFresh.size))
            liveFresh.forEach { built.add(Row.GameRow(it)) }
        }
        if (liveStale.isNotEmpty()) {
            built.add(Row.DayHeader("STALE / CACHE • PERLU UPDATE", liveStale.size))
            liveStale.forEach { built.add(Row.GameRow(it)) }
        }
        if (finalGames.isNotEmpty()) {
            built.add(Row.DayHeader("FINAL", finalGames.size))
            finalGames.forEach { built.add(Row.GameRow(it)) }
        }

        val grouped = LinkedHashMap<String, MutableList<ScheduleGame>>()
        upcomingGames.forEach { g ->
            val key = g.tipoffDateWib.ifBlank { g.tipoffDateShortWib.ifBlank { "TBD" } }
            grouped.getOrPut(key) { mutableListOf() }.add(g)
        }

        grouped.values.forEach { dayGames ->
            val first = dayGames.first()
            val headerLabel = when {
                first.tipoffDayWib.isNotBlank() && first.tipoffDateShortWib.isNotBlank() ->
                    "${first.tipoffDayWib} • ${first.tipoffDateShortWib}"
                first.tipoffDateShortWib.isNotBlank() -> first.tipoffDateShortWib
                first.tipoffDateWib.isNotBlank() -> first.tipoffDateWib
                else -> "Jadwal TBD"
            }
            built.add(Row.DayHeader(headerLabel, dayGames.size))
            dayGames.forEach { built.add(Row.GameRow(it)) }
        }

        val previousRows = rows
        val marksUnchanged = previousFavorites == favs &&
            previousFavoriteGames == favGames &&
            previousPinnedGames == pins &&
            previousPinnedTeam == pinTeam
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
                    oldRow is Row.GameRow && newRow is Row.GameRow -> oldRow.game.eventId == newRow.game.eventId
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
            is Row.GameRow -> TYPE_GAME
        }
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long {
        if (position < 0 || position >= rows.size) return RecyclerView.NO_ID
        return when (val row = rows[position]) {
            is Row.DayHeader -> RecyclerTune.stableId("h:${row.label}")
            is Row.GameRow -> RecyclerTune.stableId("g:${row.game.eventId}")
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is GameVH) holder.recycle()
        super.onViewRecycled(holder)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            HeaderVH(inflater.inflate(R.layout.item_schedule_day_header, parent, false))
        } else {
            GameVH(inflater.inflate(R.layout.item_schedule_card, parent, false), scope, onFavoritesChanged)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.DayHeader -> (holder as HeaderVH).bind(row)
            is Row.GameRow -> (holder as GameVH).bind(
                row.game,
                favorites,
                favoriteGames,
                pinnedGames,
                pinnedTeam
            )
        }
    }

    class HeaderVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val label: TextView = itemView.findViewById(R.id.tv_day_header)
        private val count: TextView = itemView.findViewById(R.id.tv_day_count)

        fun bind(row: Row.DayHeader) {
            label.text = row.label
            count.text = "${row.count} laga"
            val colorRes = when {
                row.label.startsWith("LIVE") -> R.color.status_live_red
                row.label.startsWith("STALE") -> R.color.accent_gold
                row.label.startsWith("FINAL") -> R.color.text_secondary
                else -> R.color.accent_favorite_green
            }
            label.setTextColor(ContextCompat.getColor(itemView.context, colorRes))
        }
    }

    class GameVH(
        itemView: View,
        private val scope: CoroutineScope,
        private val onFavoritesChanged: () -> Unit
    ) : RecyclerView.ViewHolder(itemView) {

        private val root: LinearLayout = itemView.findViewById(R.id.card_root)
        private val timeText: TextView = itemView.findViewById(R.id.tv_game_time)
        private val statusSub: TextView = itemView.findViewById(R.id.tv_game_status_sub)
        private val awayLogo: ImageView = itemView.findViewById(R.id.iv_away_logo)
        private val homeLogo: ImageView = itemView.findViewById(R.id.iv_home_logo)
        private val awayCode: TextView = itemView.findViewById(R.id.tv_away_code)
        private val homeCode: TextView = itemView.findViewById(R.id.tv_home_code)
        private val awayName: TextView = itemView.findViewById(R.id.tv_away_name)
        private val homeName: TextView = itemView.findViewById(R.id.tv_home_name)
        private val awayScore: TextView = itemView.findViewById(R.id.tv_away_score)
        private val homeScore: TextView = itemView.findViewById(R.id.tv_home_score)
        private val meta: TextView = itemView.findViewById(R.id.tv_game_meta)
        private val starBtn: ImageButton = itemView.findViewById(R.id.btn_fav_star)
        private val pinBtn: ImageButton = itemView.findViewById(R.id.btn_quick_pin)
        private var logoJob: Job? = null

        fun recycle() {
            logoJob?.cancel()
            logoJob = null
            itemView.tag = null
        }

        fun bind(
            game: ScheduleGame,
            favorites: Set<String>,
            favoriteGames: Set<String>,
            pinnedGames: Set<String>,
            pinnedTeam: String
        ) {
            val ctx = itemView.context
            val awayUpper = game.away.code.uppercase(Locale.US)
            val homeUpper = game.home.code.uppercase(Locale.US)
            val isAwayFav = favorites.contains(awayUpper)
            val isHomeFav = favorites.contains(homeUpper)
            val isGameFav = favoriteGames.contains(game.eventId)
            val isPinnedGame = pinnedGames.contains(game.eventId)
            val isPinnedTeam = pinnedTeam.isNotBlank() && (pinnedTeam == awayUpper || pinnedTeam == homeUpper)
            val isPinned = isPinnedGame || isPinnedTeam
            val isFav = isAwayFav || isHomeFav || isGameFav || isPinned

            val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
            val red = ContextCompat.getColor(ctx, R.color.status_live_red)
            val gold = ContextCompat.getColor(ctx, R.color.accent_gold)
            val primary = ContextCompat.getColor(ctx, R.color.text_primary)
            val muted = ContextCompat.getColor(ctx, R.color.text_muted)

            root.setBackgroundResource(
                if (isFav) R.drawable.widget_pill_favorite else R.drawable.widget_pill_normal
            )
            starBtn.setImageResource(
                if (isAwayFav || isHomeFav || isGameFav) R.drawable.ic_star_favorite else R.drawable.ic_star_outline
            )
            pinBtn.setImageResource(
                if (isPinned) R.drawable.ic_pin else R.drawable.ic_pin_outline
            )

            // Time column on left
            val freshness = com.pambayun.nbawidget.data.FeedStatusHelper.evaluateMatchFreshness(
                rawStatus = game.status,
                startEpoch = game.tipoffEpoch,
                feedUpdatedAtEpoch = game.feedUpdatedAtEpoch,
                explicitFeedStale = game.feedStale,
                fromCache = game.fromCache,
                isBasketball = true
            )
            when (freshness.state) {
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_FRESH -> {
                    timeText.text = "LIVE"
                    timeText.setTextColor(red)
                    statusSub.text = game.statusText.ifBlank { "Q${game.seasonType}" }
                    statusSub.setTextColor(red)
                    awayScore.visibility = View.VISIBLE
                    homeScore.visibility = View.VISIBLE
                    awayScore.text = game.away.score
                    homeScore.text = game.home.score
                }
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.LIVE_STALE -> {
                    timeText.text = if (game.fromCache) "CACHE" else "STALE"
                    timeText.setTextColor(gold)
                    val feedTs = com.pambayun.nbawidget.data.FeedStatusHelper.formatFeedTimestampWib(
                        game.feedUpdatedAt,
                        game.feedUpdatedAtEpoch,
                        compact = true
                    )
                    val rawClock = game.statusText.ifBlank { "LIVE" }
                    statusSub.text = if (feedTs.isNotBlank()) "$rawClock • $feedTs" else "$rawClock • lama"
                    statusSub.setTextColor(gold)
                    awayScore.visibility = View.VISIBLE
                    homeScore.visibility = View.VISIBLE
                    awayScore.text = game.away.score
                    homeScore.text = game.home.score
                }
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.FINAL -> {
                    timeText.text = "FINAL"
                    timeText.setTextColor(muted)
                    statusSub.text = game.tipoffTimeShortWib.ifBlank { "WIB" }
                    statusSub.setTextColor(muted)
                    awayScore.visibility = View.VISIBLE
                    homeScore.visibility = View.VISIBLE
                    awayScore.text = game.away.score
                    homeScore.text = game.home.score
                }
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_PAST_KICKOFF_STALE -> {
                    timeText.text = game.tipoffTimeShortWib.ifBlank { "WIB" }
                    timeText.setTextColor(gold)
                    statusSub.text = "Cache • lewat KO"
                    statusSub.setTextColor(gold)
                    awayScore.visibility = View.GONE
                    homeScore.visibility = View.GONE
                }
                com.pambayun.nbawidget.data.FeedStatusHelper.MatchState.PRE_UPCOMING -> {
                    timeText.text = game.tipoffTimeShortWib.ifBlank {
                        game.tipoffTimeWib.replace("WIB", "").trim().ifBlank { "TBD" }
                    }
                    timeText.setTextColor(primary)
                    statusSub.text = "WIB"
                    statusSub.setTextColor(muted)
                    awayScore.visibility = View.GONE
                    homeScore.visibility = View.GONE
                }
            }

            // AWAY on top, @ HOME below
            awayCode.text = game.away.code
            homeCode.text = "@ ${game.home.code}"
            awayCode.setTextColor(if (isAwayFav) green else primary)
            homeCode.setTextColor(if (isHomeFav) green else primary)

            awayName.text = buildTeamSubtitle(game.away.shortName, game.away.record)
            homeName.text = buildTeamSubtitle(game.home.shortName, game.home.record)

            // Optional playoff series / venue / odds line
            val metaParts = buildList {
                if (game.seriesNote.isNotBlank()) add(game.seriesNote)
                else if (game.seasonType == 3) add("Playoffs")
                else if (game.seasonType == 5) add("Play-In")
                if (game.venue.isNotBlank()) add(game.venue)
                if (game.hasOdds) add("Odds ✓")
            }
            if (metaParts.isNotEmpty()) {
                meta.visibility = View.VISIBLE
                meta.text = metaParts.joinToString(" • ")
            } else {
                meta.visibility = View.GONE
            }

            val boundId = game.eventId
            itemView.tag = boundId
            logoJob?.cancel()
            logoJob = null

            val cachedAway = NbaRepository.peekCachedLogoBitmap(game.away.code)
            val cachedHome = NbaRepository.peekCachedLogoBitmap(game.home.code)
            if (cachedAway != null) awayLogo.setImageBitmap(cachedAway)
            else awayLogo.setImageResource(R.drawable.ic_nba_logo_fallback)
            if (cachedHome != null) homeLogo.setImageBitmap(cachedHome)
            else homeLogo.setImageResource(R.drawable.ic_nba_logo_fallback)

            if (cachedAway == null || cachedHome == null) {
                logoJob = scope.launch {
                    val aBmp = cachedAway ?: NbaRepository.loadOrFetchLogoBitmap(ctx, game.away.code, game.away.logo)
                    val hBmp = cachedHome ?: NbaRepository.loadOrFetchLogoBitmap(ctx, game.home.code, game.home.logo)
                    if (itemView.tag == boundId) {
                        aBmp?.let { awayLogo.setImageBitmap(it) }
                        hBmp?.let { homeLogo.setImageBitmap(it) }
                    }
                }
            }

            // Star button lets user choose which team(s) / this game to favorite into SharedPreferences
            starBtn.setOnClickListener {
                HapticTick.light(starBtn)
                showFavoritePickerDialog(ctx, game, onFavoritesChanged)
            }
            starBtn.setOnLongClickListener {
                HapticTick.light(starBtn)
                val nowFav = NbaPreferences.toggleFavoriteGame(ctx, game.eventId)
                android.widget.Toast.makeText(
                    ctx,
                    if (nowFav) "★ Laga ditandai favorit" else "Favorit laga dihapus",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                onFavoritesChanged()
                true
            }
            pinBtn.setOnClickListener {
                HapticTick.light(pinBtn)
                showQuickPinDialog(ctx, game, onFavoritesChanged)
            }

            root.setOnClickListener {
                val intent = Intent(ctx, MatchDetailActivity::class.java).apply {
                    putExtra(MatchDetailActivity.EXTRA_EVENT_ID, game.eventId)
                    putExtra(MatchDetailActivity.EXTRA_AWAY_CODE, game.away.code)
                    putExtra(MatchDetailActivity.EXTRA_AWAY_NAME, game.away.name)
                    putExtra(MatchDetailActivity.EXTRA_AWAY_LOGO, game.away.logo)
                    putExtra(MatchDetailActivity.EXTRA_AWAY_SCORE, game.away.score)
                    putExtra(MatchDetailActivity.EXTRA_HOME_CODE, game.home.code)
                    putExtra(MatchDetailActivity.EXTRA_HOME_NAME, game.home.name)
                    putExtra(MatchDetailActivity.EXTRA_HOME_LOGO, game.home.logo)
                    putExtra(MatchDetailActivity.EXTRA_HOME_SCORE, game.home.score)
                    putExtra(MatchDetailActivity.EXTRA_STATUS, game.status)
                    putExtra(MatchDetailActivity.EXTRA_STATUS_TEXT, game.statusText)
                    putExtra(MatchDetailActivity.EXTRA_VENUE, game.venue)
                    putExtra(MatchDetailActivity.EXTRA_DEFAULT_TAB, 0)
                }
                ctx.startActivity(intent)
            }
        }

        private fun buildTeamSubtitle(shortName: String, record: String): String {
            return if (record.isNotBlank()) "$shortName • $record" else shortName
        }

        private fun showFavoritePickerDialog(
            context: Context,
            game: ScheduleGame,
            onChanged: () -> Unit
        ) {
            val currentFavs = NbaPreferences.getFavoriteTeams(context)
            val currentFavGames = NbaPreferences.getFavoriteGames(context)
            val awayCode = game.away.code.uppercase(Locale.US)
            val homeCode = game.home.code.uppercase(Locale.US)
            val labels = arrayOf(
                "${game.away.name} ($awayCode)",
                "${game.home.name} ($homeCode)",
                "Laga ini"
            )
            val checked = booleanArrayOf(
                currentFavs.contains(awayCode),
                currentFavs.contains(homeCode),
                currentFavGames.contains(game.eventId)
            )
            AlertDialog.Builder(context)
                .setTitle("Pilih Favorit ★")
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    checked[which] = isChecked
                }
                .setPositiveButton("Simpan") { _, _ ->
                    val updated = currentFavs.toMutableSet()
                    if (checked[0]) updated.add(awayCode) else updated.remove(awayCode)
                    if (checked[1]) updated.add(homeCode) else updated.remove(homeCode)
                    NbaPreferences.saveFavoriteTeams(context, updated)
                    val updatedGames = currentFavGames.toMutableSet()
                    if (checked[2]) updatedGames.add(game.eventId) else updatedGames.remove(game.eventId)
                    NbaPreferences.saveFavoriteGames(context, updatedGames)
                    onChanged()
                }
                .setNegativeButton("Batal", null)
                .show()
        }

        private fun showQuickPinDialog(
            context: Context,
            game: ScheduleGame,
            onChanged: () -> Unit
        ) {
            val awayCode = game.away.code.uppercase(Locale.US)
            val homeCode = game.home.code.uppercase(Locale.US)
            val pinnedGames = NbaPreferences.getPinnedGames(context)
            val pinnedTeam = NbaPreferences.getPinnedTeam(context)
            val gamePinned = pinnedGames.contains(game.eventId)
            val items = arrayOf(
                if (gamePinned) "Lepas pin laga ini" else "Pin laga ini ke widget",
                if (pinnedTeam == awayCode) "Lepas pin tim $awayCode" else "Pin tim $awayCode ke widget",
                if (pinnedTeam == homeCode) "Lepas pin tim $homeCode" else "Pin tim $homeCode ke widget",
                "Lepas semua pin widget"
            )
            AlertDialog.Builder(context)
                .setTitle("Quick Pin Widget")
                .setItems(items) { _, which ->
                    when (which) {
                        0 -> {
                            val nowPinned = NbaPreferences.togglePinnedGame(context, game.eventId)
                            android.widget.Toast.makeText(
                                context,
                                if (nowPinned) "Laga di-pin ke widget" else "Pin laga dilepas",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                        1 -> {
                            if (pinnedTeam == awayCode) {
                                NbaPreferences.savePinnedTeam(context, "")
                            } else {
                                NbaPreferences.savePinnedTeam(context, awayCode)
                            }
                        }
                        2 -> {
                            if (pinnedTeam == homeCode) {
                                NbaPreferences.savePinnedTeam(context, "")
                            } else {
                                NbaPreferences.savePinnedTeam(context, homeCode)
                            }
                        }
                        3 -> NbaPreferences.clearWidgetPin(context)
                    }
                    onChanged()
                }
                .setNegativeButton("Batal", null)
                .show()
        }
    }

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_GAME = 1
    }
}
