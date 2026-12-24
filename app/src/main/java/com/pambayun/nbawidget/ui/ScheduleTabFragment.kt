package com.pambayun.nbawidget.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.ScheduleGame
import com.pambayun.nbawidget.data.SeasonResultsFeed
import com.pambayun.nbawidget.databinding.FragmentScheduleTabBinding
import kotlinx.coroutines.launch

class ScheduleTabFragment : Fragment(), MainDataListener {

    private var _binding: FragmentScheduleTabBinding? = null
    private val binding get() = _binding!!
    private var suppressChipCallback = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentScheduleTabBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()

        binding.etFavorites.setText(NbaPreferences.getFavoriteTeamsCsv(ctx))
        syncRowCountChip(NbaPreferences.getWidgetRowCount(ctx))

        binding.btnSaveFavorites.setOnClickListener {
            val saved = NbaPreferences.saveFavoriteTeamsCsv(
                requireContext(),
                binding.etFavorites.text?.toString().orEmpty()
            )
            binding.etFavorites.setText(saved.sorted().joinToString(","))
            (activity as? MainActivity)?.notifyPreferencesUpdated()
            Toast.makeText(
                requireContext(),
                "Tim favorit disimpan: ${saved.sorted().joinToString(", ")}",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.chipGroupRows.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressChipCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val count = when (checkedIds.first()) {
                R.id.chip_rows_5 -> 5
                R.id.chip_rows_7 -> 7
                R.id.chip_rows_10 -> 10
                else -> 3
            }
            NbaPreferences.saveWidgetRowCount(requireContext(), count)
            (activity as? MainActivity)?.notifyPreferencesUpdated()
            Toast.makeText(
                requireContext(),
                "Widget disetel ke $count pertandingan",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.swipeSchedule.setOnRefreshListener {
            (activity as? MainActivity)?.refreshAll {
                _binding?.swipeSchedule?.isRefreshing = false
            }
        }

        (activity as? MainActivity)?.scheduleFeed?.let { renderGames(it) }
    }

    private fun syncRowCountChip(count: Int) {
        suppressChipCallback = true
        val chipId = when (count) {
            5 -> R.id.chip_rows_5
            7 -> R.id.chip_rows_7
            10 -> R.id.chip_rows_10
            else -> R.id.chip_rows_3
        }
        binding.chipGroupRows.check(chipId)
        suppressChipCallback = false
    }

    override fun onScheduleUpdated(feed: ScheduleFeed) {
        if (_binding != null) renderGames(feed)
    }

    override fun onSeasonResultsUpdated(feed: SeasonResultsFeed) {
        // Not used on schedule tab
    }

    override fun onPreferencesChanged() {
        if (_binding != null) {
            syncRowCountChip(NbaPreferences.getWidgetRowCount(requireContext()))
            renderGames((activity as? MainActivity)?.scheduleFeed)
        }
    }

    private fun renderGames(feed: ScheduleFeed?) {
        val ctx = context ?: return
        val container = binding.containerGames
        container.removeAllViews()

        val rowLimit = NbaPreferences.getWidgetRowCount(ctx)
        binding.tvScheduleHeader.text = "Jadwal Berikutnya (Widget menampilkan $rowLimit teratas)"

        if (feed == null || feed.games.isEmpty()) {
            binding.tvOfflineNotice.visibility = View.VISIBLE
            binding.tvOfflineNotice.text = "Belum ada data jadwal. Tarik ke bawah untuk refresh."
            return
        }
        binding.tvOfflineNotice.visibility = if (feed.fromCache) View.VISIBLE else View.GONE

        val favorites = NbaPreferences.getFavoriteTeams(ctx)
        val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val primary = ContextCompat.getColor(ctx, R.color.text_primary)
        val inflater = LayoutInflater.from(ctx)

        feed.games.forEach { game ->
            val card = inflater.inflate(R.layout.item_schedule_card, container, false)
            bindGameCard(card, game, favorites, green, primary)
            container.addView(card)
        }
    }

    private fun bindGameCard(
        view: View,
        game: ScheduleGame,
        favorites: Set<String>,
        green: Int,
        primary: Int
    ) {
        val root = view.findViewById<LinearLayout>(R.id.card_root)
        val favStar = view.findViewById<ImageView>(R.id.iv_fav_star)
        val awayLogo = view.findViewById<ImageView>(R.id.iv_away_logo)
        val homeLogo = view.findViewById<ImageView>(R.id.iv_home_logo)
        val awayCode = view.findViewById<TextView>(R.id.tv_away_code)
        val homeCode = view.findViewById<TextView>(R.id.tv_home_code)
        val awayRecord = view.findViewById<TextView>(R.id.tv_away_record)
        val homeRecord = view.findViewById<TextView>(R.id.tv_home_record)
        val awayScore = view.findViewById<TextView>(R.id.tv_away_score)
        val homeScore = view.findViewById<TextView>(R.id.tv_home_score)
        val statusBadge = view.findViewById<TextView>(R.id.tv_status_badge)
        val venue = view.findViewById<TextView>(R.id.tv_venue)

        val isAwayFav = favorites.contains(game.away.code.uppercase())
        val isHomeFav = favorites.contains(game.home.code.uppercase())
        val isFav = isAwayFav || isHomeFav

        root.setBackgroundResource(
            if (isFav) R.drawable.widget_pill_favorite else R.drawable.widget_pill_normal
        )
        favStar.visibility = if (isFav) View.VISIBLE else View.GONE

        awayCode.text = game.away.code
        homeCode.text = game.home.code
        awayCode.setTextColor(if (isAwayFav) green else primary)
        homeCode.setTextColor(if (isHomeFav) green else primary)
        awayRecord.text = game.away.record
        homeRecord.text = game.home.record
        venue.text = game.venue

        when (game.status.uppercase()) {
            "LIVE" -> {
                awayScore.visibility = View.VISIBLE
                homeScore.visibility = View.VISIBLE
                awayScore.text = game.away.score
                homeScore.text = game.home.score
                statusBadge.text = if (game.statusText.isNotBlank()) "LIVE • ${game.statusText}" else "LIVE"
                statusBadge.setBackgroundResource(R.drawable.widget_badge_live)
            }
            "FINAL" -> {
                awayScore.visibility = View.VISIBLE
                homeScore.visibility = View.VISIBLE
                awayScore.text = game.away.score
                homeScore.text = game.home.score
                statusBadge.text = "FINAL"
                statusBadge.setBackgroundResource(R.drawable.widget_badge_final)
            }
            else -> {
                awayScore.visibility = View.GONE
                homeScore.visibility = View.GONE
                statusBadge.text = game.tipoffWib.ifBlank { game.statusText }
                statusBadge.setBackgroundResource(R.drawable.widget_badge_pre)
            }
        }

        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            NbaRepository.loadOrFetchLogoBitmap(ctx, game.away.code, game.away.logo)
                ?.let { awayLogo.setImageBitmap(it) }
            NbaRepository.loadOrFetchLogoBitmap(ctx, game.home.code, game.home.logo)
                ?.let { homeLogo.setImageBitmap(it) }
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
            startActivity(intent)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
