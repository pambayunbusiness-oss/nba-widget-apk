package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.SeasonResultsFeed
import com.pambayun.nbawidget.databinding.FragmentScheduleTabBinding

class ScheduleTabFragment : Fragment(), MainDataListener {

    private var _binding: FragmentScheduleTabBinding? = null
    private val binding get() = _binding!!
    private var suppressChipCallback = false
    private lateinit var adapter: ScheduleGroupedAdapter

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

        adapter = ScheduleGroupedAdapter(viewLifecycleOwner.lifecycleScope) {
            (activity as? MainActivity)?.notifyPreferencesUpdated()
        }
        binding.rvSchedule.layoutManager = LinearLayoutManager(ctx)
        binding.rvSchedule.adapter = adapter

        syncFavoritesUi()
        syncRowCountChip(NbaPreferences.getWidgetRowCount(ctx))

        binding.btnToggleSettings.setOnClickListener {
            val showing = binding.panelSettings.visibility == View.VISIBLE
            binding.panelSettings.visibility = if (showing) View.GONE else View.VISIBLE
            binding.btnToggleSettings.text = if (showing) "Atur ▾" else "Tutup ▴"
        }

        binding.btnSaveFavorites.setOnClickListener {
            val saved = NbaPreferences.saveFavoriteTeamsCsv(
                requireContext(),
                binding.etFavorites.text?.toString().orEmpty()
            )
            syncFavoritesUi()
            (activity as? MainActivity)?.notifyPreferencesUpdated()
            val msg = if (saved.isEmpty()) {
                "Tim favorit dikosongkan"
            } else {
                "Tim favorit disimpan: ${saved.sorted().joinToString(", ")}"
            }
            Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
        }

        binding.chipGroupRows.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressChipCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val count = when (checkedIds.first()) {
                R.id.chip_rows_5 -> 5
                R.id.chip_rows_7 -> 7
                R.id.chip_rows_10 -> 10
                R.id.chip_rows_15 -> 15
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

    private fun syncFavoritesUi() {
        val ctx = context ?: return
        val favs = NbaPreferences.getFavoriteTeams(ctx)
        binding.etFavorites.setText(favs.sorted().joinToString(","))
        binding.tvFavSummary.text = if (favs.isEmpty()) {
            "★ Favorit: belum dipilih (ketuk ★ pada laga)"
        } else {
            "★ Favorit: ${favs.sorted().joinToString(", ")}"
        }
    }

    private fun syncRowCountChip(count: Int) {
        suppressChipCallback = true
        val chipId = when (count) {
            5 -> R.id.chip_rows_5
            7 -> R.id.chip_rows_7
            10 -> R.id.chip_rows_10
            15 -> R.id.chip_rows_15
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
        val ctx = context ?: return
        if (_binding != null) {
            syncFavoritesUi()
            syncRowCountChip(NbaPreferences.getWidgetRowCount(ctx))
            renderGames((activity as? MainActivity)?.scheduleFeed)
        }
    }

    private fun renderGames(feed: ScheduleFeed?) {
        val ctx = context ?: return
        val rowLimit = NbaPreferences.getWidgetRowCount(ctx)
        val total = feed?.games?.size ?: 0
        binding.tvScheduleHeader.text = if (total > 0) {
            "$total laga mendatang (WIB) • Widget: $rowLimit terdekat"
        } else {
            "Semua Jadwal Mendatang (WIB)"
        }

        if (feed == null || feed.games.isEmpty()) {
            adapter.submit(emptyList(), emptySet())
            binding.rvSchedule.visibility = View.GONE
            binding.tvScheduleEmpty.visibility = View.VISIBLE
            binding.tvOfflineNotice.visibility = View.GONE
            return
        }

        binding.tvScheduleEmpty.visibility = View.GONE
        binding.rvSchedule.visibility = View.VISIBLE
        binding.tvOfflineNotice.visibility = if (feed.fromCache) View.VISIBLE else View.GONE

        val favorites = NbaPreferences.getFavoriteTeams(ctx)
        adapter.submit(feed.games, favorites)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
