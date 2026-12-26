package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballPreferences
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.FootballStandingsFeed
import com.pambayun.nbawidget.databinding.FragmentFootballMatchStandingsBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class FootballMatchStandingsFragment : Fragment(), FootballMatchDetailListener {

    private var _binding: FragmentFootballMatchStandingsBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: FootballStandingsAdapter
    private var standingsFeed: FootballStandingsFeed? = null
    private var lastLeagueKey: String = ""
    private var loadJob: Job? = null
    private var loadGeneration: Int = 0

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFootballMatchStandingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()

        adapter = FootballStandingsAdapter(viewLifecycleOwner.lifecycleScope) { code ->
            HapticTick.light(binding.rvMatchStandings)
            val nowFav = FootballPreferences.toggleFavoriteClub(ctx, code)
            Toast.makeText(
                ctx,
                if (nowFav) "★ $code ditambahkan ke favorit" else "$code dihapus dari favorit",
                Toast.LENGTH_SHORT
            ).show()
            renderState()
        }
        binding.rvMatchStandings.layoutManager = LinearLayoutManager(ctx)
        binding.rvMatchStandings.adapter = adapter
        RecyclerTune.apply(binding.rvMatchStandings, cacheSize = 16)

        binding.swipeMatchStandings.setOnRefreshListener {
            HapticTick.light(binding.swipeMatchStandings)
            loadStandings(forceFetch = true) {
                _binding?.swipeMatchStandings?.isRefreshing = false
            }
        }

        loadStandings(forceFetch = true)
    }

    fun refreshFromHost() {
        if (_binding == null) return
        loadStandings(forceFetch = true)
    }

    override fun onFootballDetailUpdated(detail: FootballGameDetail) {
        if (_binding == null) return
        if (detail.leagueKey.isNotBlank() && detail.leagueKey != lastLeagueKey) {
            loadStandings(forceFetch = true)
        } else {
            renderState()
        }
    }

    private fun currentMatchActivity(): FootballMatchDetailActivity? =
        activity as? FootballMatchDetailActivity

    private fun activeLeague(): FootballLeague {
        val act = currentMatchActivity()
        val rawKey = act?.latestDetail?.leagueKey
            ?: act?.intent?.getStringExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_KEY)
            ?: FootballLeague.EPL.key
        return FootballLeague.fromKey(rawKey)
    }

    private fun loadStandings(forceFetch: Boolean, onDone: (() -> Unit)? = null) {
        val ctx = context ?: run {
            onDone?.invoke()
            return
        }
        val league = activeLeague()
        lastLeagueKey = league.key
        val generation = ++loadGeneration
        loadJob?.cancel()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                if (standingsFeed == null || standingsFeed?.leagueKey != league.key) {
                    standingsFeed = FootballRepository.loadCachedStandingsAsync(ctx, league)
                    if (generation != loadGeneration || _binding == null) return@launch
                    renderState()
                } else {
                    renderState()
                }

                if (!forceFetch) {
                    return@launch
                }

                val fetched = FootballRepository.fetchStandings(ctx, league, forceRefresh = true)
                if (generation != loadGeneration || _binding == null) return@launch
                if (fetched != null) {
                    standingsFeed = fetched
                }
                renderState()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == loadGeneration && _binding != null) {
                    renderState()
                }
            } finally {
                if (generation == loadGeneration) {
                    onDone?.invoke()
                }
            }
        }
    }

    private fun renderState() {
        val b = _binding ?: return
        val ctx = context ?: return
        val act = currentMatchActivity()
        val detail = act?.latestDetail
        val league = activeLeague()

        val homeCode = (detail?.home?.code
            ?: act?.intent?.getStringExtra(FootballMatchDetailActivity.EXTRA_HOME_CODE).orEmpty()).uppercase()
        val awayCode = (detail?.away?.code
            ?: act?.intent?.getStringExtra(FootballMatchDetailActivity.EXTRA_AWAY_CODE).orEmpty()).uppercase()

        b.tvLegendHome.text = if (homeCode.isNotBlank()) "● $homeCode" else "● HOME"
        b.tvLegendAway.text = if (awayCode.isNotBlank()) "● $awayCode" else "● AWAY"

        val isUclKnockout = league == FootballLeague.UCL && detail?.isKnockoutMatch() == true
        if (isUclKnockout && detail != null) {
            b.cardMatchKnockoutInfo.visibility = View.VISIBLE
            val stageTitle = when (detail.knockoutStage.lowercase()) {
                "final" -> "FINAL • UEFA Champions League"
                "semifinals" -> "SEMI-FINALS • Fase Gugur"
                "quarterfinals" -> "QUARTER-FINALS • Fase Gugur"
                "round-of-16" -> "16 BESAR (R16) • Fase Gugur"
                "knockout-round-playoffs" -> "PLAYOFF KNOCKOUT"
                else -> detail.round.ifBlank { "Fase Gugur (Knockout)" }
            }
            b.tvMatchKoStage.text = stageTitle
            val scoreText = detail.displayScore?.takeIf { it.isNotBlank() }
                ?: if (detail.status != "PRE") "${detail.home.score} : ${detail.away.score}" else "VS"
            val legLabel = detail.leg?.let { " • Leg $it" }.orEmpty()
            b.tvMatchKoScore.text = "Skor / Agregat: $scoreText$legLabel"
            b.tvMatchKoNote.text = detail.note?.takeIf { it.isNotBlank() }
                ?: "Laga fase gugur — tabel klasemen League Phase ditampilkan sebagai referensi bila tersedia."
        } else {
            b.cardMatchKnockoutInfo.visibility = View.GONE
        }

        val groups = standingsFeed?.groups.orEmpty().filter { it.entries.isNotEmpty() }
        val tableTitle = when (league) {
            FootballLeague.UCL -> if (isUclKnockout) "Referensi League Phase UCL" else "Klasemen League Phase UCL"
            else -> "Klasemen ${league.displayName}"
        }
        b.tvMatchStandingsTitle.text = tableTitle

        if (groups.isEmpty()) {
            adapter.submit(emptyList(), league.key, emptySet(), homeCode, awayCode)
            b.rvMatchStandings.visibility = View.GONE
            b.layoutMatchStandingsCols.visibility = if (isUclKnockout) View.GONE else View.VISIBLE
            b.tvMatchStandingsEmpty.visibility = View.VISIBLE
            b.tvMatchStandingsEmpty.text = if (isUclKnockout) {
                "Laga ini sudah memasuki fase gugur (Knockout)."
            } else {
                "Data klasemen ${league.displayName} belum tersedia saat ini."
            }
        } else {
            b.layoutMatchStandingsCols.visibility = View.VISIBLE
            b.tvMatchStandingsEmpty.visibility = View.GONE
            b.rvMatchStandings.visibility = View.VISIBLE
            adapter.submit(
                groups = groups,
                key = league.key,
                favs = FootballPreferences.getFavoriteClubs(ctx),
                homeHighlightCode = homeCode,
                awayHighlightCode = awayCode
            )
            viewLifecycleOwner.lifecycleScope.launch {
                adapter.preloadFormMap(ctx, league.key)
            }
            // Scroll smoothly so the home team is easy to spot in long tables (e.g., 36-team UCL League Phase)
            if (homeCode.isNotBlank()) {
                val flatPos = findTeamRowPosition(groups, homeCode)
                if (flatPos > 3) {
                    b.rvMatchStandings.post {
                        if (_binding != null) {
                            (b.rvMatchStandings.layoutManager as? LinearLayoutManager)
                                ?.scrollToPositionWithOffset((flatPos - 2).coerceAtLeast(0), 0)
                        }
                    }
                }
            }
        }
    }

    private fun findTeamRowPosition(
        groups: List<com.pambayun.nbawidget.data.FootballStandingGroup>,
        code: String
    ): Int {
        var idx = 0
        val showHeaders = groups.size > 1
        groups.forEach { g ->
            if (showHeaders) idx++
            g.entries.forEach { e ->
                if (e.team.code.equals(code, ignoreCase = true)) return idx
                idx++
            }
        }
        return -1
    }

    override fun onDestroyView() {
        loadGeneration += 1
        loadJob?.cancel()
        loadJob = null
        super.onDestroyView()
        _binding = null
    }
}
