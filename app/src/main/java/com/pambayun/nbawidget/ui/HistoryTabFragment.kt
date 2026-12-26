package com.pambayun.nbawidget.ui

import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.SeasonGameSummary
import com.pambayun.nbawidget.data.SeasonResultsFeed
import com.pambayun.nbawidget.databinding.FragmentHistoryTabBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class HistoryTabFragment : Fragment(), MainDataListener {

    private var _binding: FragmentHistoryTabBinding? = null
    private val binding get() = _binding!!

    private var allGames: List<SeasonGameSummary> = emptyList()
    private var favorites: Set<String> = emptySet()
    private var selectedChipFilter: String = FILTER_ALL
    private var searchQuery: String = ""
    private var dateFrom: String? = null // YYYY-MM-DD
    private var dateTo: String? = null   // YYYY-MM-DD
    private var suppressChipListener = false

    private lateinit var adapter: HistoryAdapter
    private var filterJob: Job? = null
    private var filterGeneration: Int = 0

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHistoryTabBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        favorites = NbaPreferences.getFavoriteTeams(requireContext())

        adapter = HistoryAdapter(viewLifecycleOwner.lifecycleScope) { game ->
            val ctx = requireContext()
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
                putExtra(MatchDetailActivity.EXTRA_STATUS, "FINAL")
                putExtra(MatchDetailActivity.EXTRA_STATUS_TEXT, game.statusText)
                putExtra(MatchDetailActivity.EXTRA_VENUE, game.venue)
                // Open directly to Box Score tab for completed games
                putExtra(MatchDetailActivity.EXTRA_DEFAULT_TAB, 1)
            }
            startActivity(intent)
        }

        binding.rvHistory.layoutManager = LinearLayoutManager(requireContext())
        binding.rvHistory.adapter = adapter
        RecyclerTune.apply(binding.rvHistory, cacheSize = 20)

        rebuildFilterChips()

        binding.etSearchTeam.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty().trim()
                applyFilters()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.btnDateFrom.setOnClickListener {
            pickDate(dateFrom) { picked ->
                dateFrom = picked
                // If "Sampai" is unset or earlier than "Dari", keep single-date filtering effortless
                if (dateTo != null && dateTo!! < picked) {
                    dateTo = picked
                }
                updateDateButtons()
                applyFilters()
            }
        }

        binding.btnDateTo.setOnClickListener {
            pickDate(dateTo ?: dateFrom) { picked ->
                dateTo = picked
                if (dateFrom != null && dateFrom!! > picked) {
                    dateFrom = picked
                }
                updateDateButtons()
                applyFilters()
            }
        }

        binding.btnResetFilter.setOnClickListener {
            searchQuery = ""
            binding.etSearchTeam.setText("")
            dateFrom = null
            dateTo = null
            selectedChipFilter = FILTER_ALL
            updateDateButtons()
            rebuildFilterChips()
            applyFilters()
        }

        binding.swipeHistory.setOnRefreshListener {
            HapticTick.light(binding.swipeHistory)
            (activity as? MainActivity)?.refreshAll {
                _binding?.swipeHistory?.isRefreshing = false
            }
        }

        (activity as? MainActivity)?.seasonResultsFeed?.let { onSeasonResultsUpdated(it) }
    }

    private fun rebuildFilterChips() {
        val ctx = context ?: return
        val group = binding.chipGroupFilterTeam
        suppressChipListener = true
        group.removeAllViews()

        val options = buildList {
            add(FILTER_ALL to "Semua")
            add(FILTER_FAV to "★ Favorit")
            favorites.sorted().forEach { code ->
                add(code to code)
            }
        }

        if (options.none { it.first == selectedChipFilter }) {
            selectedChipFilter = FILTER_ALL
        }

        var checkedViewId = View.NO_ID
        options.forEach { (key, label) ->
            val chip = Chip(ctx).apply {
                id = View.generateViewId()
                text = label
                isCheckable = true
                tag = key
                isCheckedIconVisible = false
            }
            group.addView(chip)
            if (key == selectedChipFilter) {
                checkedViewId = chip.id
            }
        }
        if (checkedViewId != View.NO_ID) {
            group.check(checkedViewId)
        }
        group.setOnCheckedStateChangeListener { chipGroup, checkedIds ->
            if (suppressChipListener || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val chip = chipGroup.findViewById<Chip>(checkedIds.first()) ?: return@setOnCheckedStateChangeListener
            selectedChipFilter = chip.tag as? String ?: FILTER_ALL
            applyFilters()
        }
        suppressChipListener = false
    }

    private fun pickDate(currentIso: String?, onPicked: (String) -> Unit) {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Jakarta"))
        if (!currentIso.isNullOrBlank() && currentIso.length == 10) {
            val parts = currentIso.split("-")
            if (parts.size == 3) {
                val y = parts[0].toIntOrNull()
                val m = parts[1].toIntOrNull()
                val d = parts[2].toIntOrNull()
                if (y != null && m != null && d != null) {
                    cal.set(y, m - 1, d)
                }
            }
        }
        DatePickerDialog(
            requireContext(),
            { _, year, month, dayOfMonth ->
                val iso = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, dayOfMonth)
                onPicked(iso)
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    private fun updateDateButtons() {
        binding.btnDateFrom.text = "Dari: ${dateFrom ?: "Semua"}"
        binding.btnDateTo.text = "Sampai: ${dateTo ?: "Semua"}"
    }

    private fun applyFilters() {
        val b = _binding ?: return
        val gamesSnapshot = allGames
        val favSnapshot = favorites
        val chip = selectedChipFilter
        val query = searchQuery
        val from = dateFrom
        val to = dateTo
        val generation = ++filterGeneration
        filterJob?.cancel()
        filterJob = viewLifecycleOwner.lifecycleScope.launch {
            val filtered = withContext(Dispatchers.Default) {
                filterHistoryGames(gamesSnapshot, favSnapshot, chip, query, from, to)
            }
            if (generation != filterGeneration || _binding == null) return@launch
            adapter.submit(filtered, favSnapshot)
            b.tvHistoryCount.text = "Menampilkan ${filtered.size} dari ${gamesSnapshot.size} laga Finished (2026-27)"
            val empty = filtered.isEmpty()
            b.tvHistoryEmpty.visibility = if (empty) View.VISIBLE else View.GONE
            b.rvHistory.visibility = if (empty) View.GONE else View.VISIBLE
        }
    }

    private fun filterHistoryGames(
        games: List<SeasonGameSummary>,
        favs: Set<String>,
        chip: String,
        query: String,
        from: String?,
        to: String?
    ): List<SeasonGameSummary> {
        val q = query.uppercase(Locale.US)
        return games.filter { game ->
            val awayCode = game.away.code.uppercase(Locale.US)
            val homeCode = game.home.code.uppercase(Locale.US)

            val chipOk = when (chip) {
                FILTER_ALL -> true
                FILTER_FAV -> favs.contains(awayCode) || favs.contains(homeCode)
                else -> awayCode == chip || homeCode == chip
            }
            if (!chipOk) return@filter false

            val queryOk = if (q.isEmpty()) {
                true
            } else {
                awayCode.contains(q) ||
                    homeCode.contains(q) ||
                    game.away.name.uppercase(Locale.US).contains(q) ||
                    game.home.name.uppercase(Locale.US).contains(q) ||
                    game.away.shortName.uppercase(Locale.US).contains(q) ||
                    game.home.shortName.uppercase(Locale.US).contains(q)
            }
            if (!queryOk) return@filter false

            val d = game.dateWib
            val fromOk = from == null || (d.isNotEmpty() && d >= from)
            val toOk = to == null || (d.isNotEmpty() && d <= to)
            fromOk && toOk
        }
    }

    override fun onScheduleUpdated(feed: ScheduleFeed) {
        // Not used on history tab
    }

    override fun onSeasonResultsUpdated(feed: SeasonResultsFeed) {
        allGames = feed.games
        if (_binding != null) {
            applyFilters()
        }
    }

    override fun onPreferencesChanged() {
        val ctx = context ?: return
        favorites = NbaPreferences.getFavoriteTeams(ctx)
        if (_binding != null) {
            rebuildFilterChips()
            applyFilters()
        }
    }

    override fun onDestroyView() {
        filterGeneration += 1
        filterJob?.cancel()
        filterJob = null
        super.onDestroyView()
        _binding = null
    }

    private class HistoryAdapter(
        private val scope: CoroutineScope,
        private val onClick: (SeasonGameSummary) -> Unit
    ) : RecyclerView.Adapter<HistoryAdapter.VH>() {

        init {
            setHasStableIds(true)
        }

        private var items: List<SeasonGameSummary> = emptyList()
        private var favorites: Set<String> = emptySet()

        fun submit(newItems: List<SeasonGameSummary>, favs: Set<String>) {
            val previousItems = items
            val previousFavorites = favorites
            if (previousItems == newItems && previousFavorites == favs) return
            items = newItems
            favorites = favs
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = previousItems.size
                override fun getNewListSize(): Int = newItems.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    return previousItems[oldItemPosition].eventId == newItems[newItemPosition].eventId
                }
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    return previousFavorites == favs &&
                        previousItems[oldItemPosition] == newItems[newItemPosition]
                }
            }).dispatchUpdatesTo(this)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_history_game, parent, false)
            return VH(view, scope, onClick)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], favorites)
        }

        override fun getItemCount(): Int = items.size

        override fun getItemId(position: Int): Long {
            if (position < 0 || position >= items.size) return RecyclerView.NO_ID
            return RecyclerTune.stableId(items[position].eventId)
        }

        override fun onViewRecycled(holder: VH) {
            holder.recycle()
            super.onViewRecycled(holder)
        }

        class VH(
            itemView: View,
            private val scope: CoroutineScope,
            private val onClick: (SeasonGameSummary) -> Unit
        ) : RecyclerView.ViewHolder(itemView) {

            private val root: LinearLayout = itemView.findViewById(R.id.history_card_root)
            private val star: ImageView = itemView.findViewById(R.id.iv_hist_star)
            private val dateText: TextView = itemView.findViewById(R.id.tv_hist_date)
            private val boxBadge: TextView = itemView.findViewById(R.id.tv_hist_box_badge)
            private val awayLogo: ImageView = itemView.findViewById(R.id.iv_hist_away_logo)
            private val homeLogo: ImageView = itemView.findViewById(R.id.iv_hist_home_logo)
            private val awayCode: TextView = itemView.findViewById(R.id.tv_hist_away_code)
            private val homeCode: TextView = itemView.findViewById(R.id.tv_hist_home_code)
            private val awayName: TextView = itemView.findViewById(R.id.tv_hist_away_name)
            private val homeName: TextView = itemView.findViewById(R.id.tv_hist_home_name)
            private val awayScore: TextView = itemView.findViewById(R.id.tv_hist_away_score)
            private val homeScore: TextView = itemView.findViewById(R.id.tv_hist_home_score)
            private var logoJob: Job? = null

            fun recycle() {
                logoJob?.cancel()
                logoJob = null
                itemView.tag = null
            }

            fun bind(game: SeasonGameSummary, favs: Set<String>) {
                val ctx: Context = itemView.context
                val isAwayFav = favs.contains(game.away.code.uppercase(Locale.US))
                val isHomeFav = favs.contains(game.home.code.uppercase(Locale.US))
                val isFav = isAwayFav || isHomeFav

                val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
                val primary = ContextCompat.getColor(ctx, R.color.text_primary)
                val secondary = ContextCompat.getColor(ctx, R.color.text_secondary)

                root.setBackgroundResource(
                    if (isFav) R.drawable.widget_pill_favorite else R.drawable.widget_pill_normal
                )
                star.visibility = if (isFav) View.VISIBLE else View.GONE
                dateText.text = game.tipoffWib.ifBlank { "${game.dateWib} ${game.timeWib}".trim() }
                boxBadge.visibility = if (game.hasBoxScore) View.VISIBLE else View.GONE

                awayCode.text = game.away.code
                homeCode.text = game.home.code
                awayCode.setTextColor(if (isAwayFav) green else primary)
                homeCode.setTextColor(if (isHomeFav) green else primary)
                awayName.text = game.away.shortName
                homeName.text = game.home.shortName
                awayScore.text = game.away.score
                homeScore.text = game.home.score

                val aScore = game.away.score.toIntOrNull() ?: 0
                val hScore = game.home.score.toIntOrNull() ?: 0
                awayScore.setTextColor(if (aScore > hScore) green else secondary)
                homeScore.setTextColor(if (hScore > aScore) green else secondary)

                val boundEventId = game.eventId
                itemView.tag = boundEventId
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
                        if (itemView.tag == boundEventId) {
                            aBmp?.let { awayLogo.setImageBitmap(it) }
                            hBmp?.let { homeLogo.setImageBitmap(it) }
                        }
                    }
                }

                root.setOnClickListener { onClick(game) }
            }
        }
    }

    companion object {
        private const val FILTER_ALL = "__ALL__"
        private const val FILTER_FAV = "__FAV__"
    }
}
