package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.NbaStandingsFeed
import com.pambayun.nbawidget.databinding.FragmentNbaMatchStandingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NbaMatchStandingsFragment : Fragment(), MatchDetailListener {

    private var _binding: FragmentNbaMatchStandingsBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: NbaStandingsAdapter
    private var standingsFeed: NbaStandingsFeed? = null
    private var loadJob: Job? = null
    private var loadGeneration: Int = 0
    private var liveStandingsSynced: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentNbaMatchStandingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        adapter = NbaStandingsAdapter(viewLifecycleOwner.lifecycleScope)
        binding.rvNbaStandings.layoutManager = LinearLayoutManager(ctx)
        binding.rvNbaStandings.adapter = adapter
        RecyclerTune.apply(binding.rvNbaStandings, cacheSize = 16)
        binding.rvNbaStandings.itemAnimator = null

        binding.swipeNbaStandings.setOnRefreshListener {
            HapticTick.light(binding.swipeNbaStandings)
            loadStandings(forceFetch = true, preferEspn = true) {
                _binding?.swipeNbaStandings?.isRefreshing = false
            }
        }

        loadStandings(forceFetch = true, preferEspn = false)
        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    override fun onResume() {
        super.onResume()
        if (standingsFeed == null && _binding != null) {
            loadStandings(forceFetch = true, preferEspn = false)
        }
        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    override fun onPause() {
        loadGeneration += 1
        loadJob?.cancel()
        loadJob = null
        super.onPause()
    }

    fun refreshFromHost(preferEspn: Boolean) {
        if (_binding == null) return
        loadStandings(forceFetch = true, preferEspn = preferEspn)
    }

    override fun onGameDetailUpdated(detail: GameDetail) {
        if (_binding == null) return
        renderState()
        val live = FeedStatusHelper.normalizeStatus(detail.status) == FeedStatusHelper.STATUS_LIVE
        if ((live || detail.isLiveOverride) && !liveStandingsSynced) {
            liveStandingsSynced = true
            loadStandings(forceFetch = true, preferEspn = true)
        }
    }

    private fun loadStandings(
        forceFetch: Boolean,
        preferEspn: Boolean,
        onDone: (() -> Unit)? = null
    ) {
        val ctx = context ?: run {
            onDone?.invoke()
            return
        }
        val generation = ++loadGeneration
        loadJob?.cancel()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            if (standingsFeed == null) {
                standingsFeed = NbaRepository.loadCachedStandingsAsync(ctx)
                if (generation != loadGeneration || _binding == null) return@launch
                renderState()
            } else {
                renderState()
            }

            if (!forceFetch) {
                onDone?.invoke()
                return@launch
            }

            val fetched = NbaRepository.fetchStandings(
                context = ctx,
                forceRefresh = preferEspn,
                preferEspn = preferEspn
            )
            if (generation != loadGeneration || _binding == null) return@launch
            if (fetched != null) {
                standingsFeed = fetched
            }
            renderState()
            onDone?.invoke()
        }
    }

    private fun renderState() {
        val b = _binding ?: return
        val act = activity as? MatchDetailActivity
        val detail = act?.latestDetail
        val homeCode = (detail?.home?.code
            ?: act?.intent?.getStringExtra(MatchDetailActivity.EXTRA_HOME_CODE).orEmpty())
        val awayCode = (detail?.away?.code
            ?: act?.intent?.getStringExtra(MatchDetailActivity.EXTRA_AWAY_CODE).orEmpty())

        b.tvNbaLegendHome.text = if (homeCode.isNotBlank()) "● $homeCode" else "● HOME"
        b.tvNbaLegendAway.text = if (awayCode.isNotBlank()) "● $awayCode" else "● AWAY"
        b.tvNbaStandingsTitle.text = "Klasemen NBA"

        val groups = standingsFeed?.groups.orEmpty().filter { it.entries.isNotEmpty() }
        val hasStreak = groups.any { group ->
            group.entries.any { it.streak.isNotBlank() && it.streak != "-" }
        }
        b.tvNbaStandingsStrHeader.visibility = if (hasStreak) View.VISIBLE else View.GONE

        if (groups.isEmpty()) {
            adapter.submit(emptyList(), homeCode, awayCode)
            b.rvNbaStandings.visibility = View.GONE
            b.layoutNbaStandingsCols.visibility = View.VISIBLE
            b.tvNbaStandingsEmpty.visibility = View.VISIBLE
        } else {
            b.layoutNbaStandingsCols.visibility = View.VISIBLE
            b.tvNbaStandingsEmpty.visibility = View.GONE
            b.rvNbaStandings.visibility = View.VISIBLE
            viewLifecycleOwner.lifecycleScope.launch {
                val snapshot = withContext(Dispatchers.Default) { groups }
                if (_binding == null) return@launch
                adapter.submit(snapshot, homeCode, awayCode, hasStreak)
                val focusCode = homeCode.ifBlank { awayCode }
                val flatPos = adapter.findTeamRowPosition(focusCode)
                if (flatPos > 3) {
                    b.rvNbaStandings.post {
                        if (_binding != null) {
                            (b.rvNbaStandings.layoutManager as? LinearLayoutManager)
                                ?.scrollToPositionWithOffset((flatPos - 2).coerceAtLeast(0), 0)
                        }
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        loadGeneration += 1
        loadJob?.cancel()
        loadJob = null
        super.onDestroyView()
        _binding = null
    }
}
