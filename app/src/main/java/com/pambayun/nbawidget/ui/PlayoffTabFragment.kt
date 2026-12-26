package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.SeasonResultsFeed
import com.pambayun.nbawidget.databinding.FragmentPlayoffTabBinding

class PlayoffTabFragment : Fragment(), MainDataListener {

    private var _binding: FragmentPlayoffTabBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: ScheduleGroupedAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPlayoffTabBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = ScheduleGroupedAdapter(viewLifecycleOwner.lifecycleScope) {
            (activity as? MainActivity)?.notifyPreferencesUpdated()
        }
        binding.rvPlayoff.layoutManager = LinearLayoutManager(requireContext())
        binding.rvPlayoff.adapter = adapter
        RecyclerTune.apply(binding.rvPlayoff, cacheSize = 16)

        binding.swipePlayoff.setOnRefreshListener {
            HapticTick.light(binding.swipePlayoff)
            (activity as? MainActivity)?.refreshAll {
                _binding?.swipePlayoff?.isRefreshing = false
            }
        }

        renderPlayoffs((activity as? MainActivity)?.scheduleFeed)
    }

    override fun onScheduleUpdated(feed: ScheduleFeed) {
        if (_binding != null) renderPlayoffs(feed)
    }

    override fun onSeasonResultsUpdated(feed: SeasonResultsFeed) {
        // Not used on playoff tab
    }

    override fun onPreferencesChanged() {
        if (_binding != null) renderPlayoffs((activity as? MainActivity)?.scheduleFeed)
    }

    private fun renderPlayoffs(feed: ScheduleFeed?) {
        val ctx = context ?: return
        val games = feed?.playoffs.orEmpty()
        if (games.isEmpty()) {
            binding.tvPlayoffHeader.text = "NBA Playoff & Play-In 2026-27 (WIB)"
            binding.rvPlayoff.visibility = View.GONE
            binding.playoffEmptyContainer.visibility = View.VISIBLE
            adapter.submit(emptyList(), emptySet())
        } else {
            binding.tvPlayoffHeader.text = "${games.size} laga Playoff / Play-In (WIB)"
            binding.playoffEmptyContainer.visibility = View.GONE
            binding.rvPlayoff.visibility = View.VISIBLE
            adapter.submit(
                games,
                NbaPreferences.getFavoriteTeams(ctx),
                NbaPreferences.getFavoriteGames(ctx),
                NbaPreferences.getPinnedGames(ctx),
                NbaPreferences.getPinnedTeam(ctx)
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
