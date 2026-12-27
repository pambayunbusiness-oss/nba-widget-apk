package com.pambayun.nbawidget.ui

import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballPreferences
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.FootballScheduleFeed
import com.pambayun.nbawidget.data.FootballStandingsFeed
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.UclKnockoutFeed
import com.pambayun.nbawidget.data.UclKnockoutTie
import com.pambayun.nbawidget.databinding.FragmentFootballSectionBinding
import com.pambayun.nbawidget.widget.FootballWidgetRenderer
import com.pambayun.nbawidget.widget.WidgetPresetHelper
import com.pambayun.nbawidget.widget.WidgetRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class FootballSectionFragment : Fragment() {

    private enum class CapsuleLeague { EPL, SERIE_A, UCL, UEL }
    private enum class SubTab { SCHEDULE, STANDINGS, KNOCKOUT }

    private var _binding: FragmentFootballSectionBinding? = null
    private val binding get() = _binding!!

    private var activeCapsule: CapsuleLeague = CapsuleLeague.EPL
    private var activeSubTab: SubTab = SubTab.SCHEDULE
    private var showRecentResults: Boolean = false
    private var showFavoritesOnly: Boolean = false
    private var suppressRowCallback = false
    private var suppressOpacityCallback = false
    private var suppressPresetCallback = false
    private var previewLightWallpaper = false

    private val scheduleCache = mutableMapOf<FootballLeague, FootballScheduleFeed>()
    private val standingsCache = mutableMapOf<FootballLeague, FootballStandingsFeed>()
    private var uclKnockoutCache: UclKnockoutFeed? = null

    private lateinit var scheduleAdapter: FootballScheduleAdapter
    private lateinit var standingsAdapter: FootballStandingsAdapter
    private var refreshJob: Job? = null
    private var refreshGeneration: Int = 0
    private val refreshDoneCallbacks = mutableListOf<() -> Unit>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFootballSectionBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()

        scheduleAdapter = FootballScheduleAdapter(viewLifecycleOwner.lifecycleScope) {
            onFootballPreferencesChanged()
        }
        binding.rvFootballSchedule.layoutManager = LinearLayoutManager(ctx)
        binding.rvFootballSchedule.adapter = scheduleAdapter
        RecyclerTune.apply(binding.rvFootballSchedule, cacheSize = 20)
        binding.rvFootballSchedule.itemAnimator = null

        standingsAdapter = FootballStandingsAdapter(viewLifecycleOwner.lifecycleScope) { code ->
            HapticTick.light(binding.rvFootballStandings)
            val nowFav = FootballPreferences.toggleFavoriteClub(requireContext(), code)
            Toast.makeText(
                requireContext(),
                if (nowFav) "★ $code ditambahkan ke favorit" else "$code dihapus dari favorit",
                Toast.LENGTH_SHORT
            ).show()
            onFootballPreferencesChanged()
        }
        binding.rvFootballStandings.layoutManager = LinearLayoutManager(ctx)
        binding.rvFootballStandings.adapter = standingsAdapter
        RecyclerTune.apply(binding.rvFootballStandings, cacheSize = 18)

        showFavoritesOnly = FootballPreferences.isScheduleFavoritesOnly(ctx)
        setupLeagueCapsules()
        setupSubTabs()
        setupScheduleToggle()
        setupWidgetSettings()
        applyBottomNavClearance()

        binding.swipeFootballSchedule.setOnRefreshListener {
            HapticTick.light(binding.swipeFootballSchedule)
            refreshActiveLeague(forceRefresh = true) { _binding?.swipeFootballSchedule?.isRefreshing = false }
        }
        binding.swipeFootballStandings.setOnRefreshListener {
            HapticTick.light(binding.swipeFootballStandings)
            refreshActiveLeague(forceRefresh = true) { _binding?.swipeFootballStandings?.isRefreshing = false }
        }

        // Load cached league logos for all capsules immediately
        loadAllCapsuleLogos()

        // Honor optional league deep-link from widget tap
        val openKey = arguments?.getString(ARG_INITIAL_LEAGUE)
        val initialCapsule = when (openKey?.lowercase()) {
            FootballLeague.SERIE_A.key -> CapsuleLeague.SERIE_A
            FootballLeague.UCL.key -> CapsuleLeague.UCL
            else -> CapsuleLeague.EPL
        }
        selectCapsule(initialCapsule)
    }

    fun selectLeagueByKey(key: String?) {
        if (_binding == null) return
        val target = when (key?.lowercase()) {
            FootballLeague.SERIE_A.key -> CapsuleLeague.SERIE_A
            FootballLeague.UCL.key -> CapsuleLeague.UCL
            "uel" -> CapsuleLeague.UEL
            else -> CapsuleLeague.EPL
        }
        selectCapsule(target)
    }

    fun refreshFromParent(forceRefresh: Boolean = true, refreshAllLeagues: Boolean = false): Job? {
        if (_binding == null) return null
        return if (refreshAllLeagues) {
            startLeagueRefresh(forceRefresh = forceRefresh, refreshAllLeagues = true, onDone = null)
        } else {
            refreshActiveLeague(forceRefresh = forceRefresh)
        }
    }

    fun getActiveHeaderStatus(): String? {
        val league = activeFootballLeague() ?: return null
        val sched = scheduleCache[league]
        val stand = standingsCache[league]
        val updated = sched?.updatedAt?.ifBlank { stand?.updatedAt.orEmpty() } ?: stand?.updatedAt.orEmpty()
        val updatedEpoch = sched?.updatedAtEpoch?.takeIf { it > 0L } ?: stand?.updatedAtEpoch ?: 0L
        val fromCache = (activeSubTab == SubTab.SCHEDULE && sched?.fromCache == true) ||
            (activeSubTab == SubTab.STANDINGS && stand?.fromCache == true) ||
            (activeSubTab == SubTab.KNOCKOUT && uclKnockoutCache?.fromCache == true)
        val hasLive = sched?.games?.any {
            com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(it.status) ==
                com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_LIVE
        } == true
        val stale = com.pambayun.nbawidget.data.FeedStatusHelper.isFeedStale(
            updatedEpoch,
            sched?.stale == true,
            hasLive
        )
        return com.pambayun.nbawidget.data.FeedStatusHelper.buildAppHeaderStatus(
            prefix = "${league.displayName} • ",
            rawUpdatedAt = updated,
            updatedAtEpoch = updatedEpoch,
            fromCache = fromCache,
            isStale = stale,
            isLiveOverride = sched?.liveOverrideApplied == true && !fromCache && !stale
        )
    }

    fun syncSharedStyleUi() {
        val ctx = context ?: return
        if (_binding == null) return
        showFavoritesOnly = FootballPreferences.isScheduleFavoritesOnly(ctx)
        syncFavoritesUi()
        syncRowChip(FootballPreferences.getWidgetRowCount(ctx))
        syncLayoutPresetChips(FootballPreferences.getWidgetLayoutPreset(ctx))
        buildColorSwatches()
        syncOpacityUi()
        styleScheduleToggle()
        renderActiveLeague()
    }

    private fun setupLeagueCapsules() {
        binding.leagueEpl.setOnClickListener {
            HapticTick.light(it)
            selectCapsule(CapsuleLeague.EPL)
        }
        binding.leagueSerieA.setOnClickListener {
            HapticTick.light(it)
            selectCapsule(CapsuleLeague.SERIE_A)
        }
        binding.leagueUcl.setOnClickListener {
            HapticTick.light(it)
            selectCapsule(CapsuleLeague.UCL)
        }
        binding.leagueUel.setOnClickListener {
            HapticTick.light(it)
            selectCapsule(CapsuleLeague.UEL)
        }
    }

    private fun setupSubTabs() {
        binding.btnFootballTabSchedule.setOnClickListener {
            HapticTick.light(it)
            activeSubTab = SubTab.SCHEDULE
            styleSubTabs()
        }
        binding.btnFootballTabStandings.setOnClickListener {
            HapticTick.light(it)
            activeSubTab = SubTab.STANDINGS
            styleSubTabs()
        }
        binding.btnFootballTabKnockout.setOnClickListener {
            HapticTick.light(it)
            activeSubTab = SubTab.KNOCKOUT
            styleSubTabs()
            renderKnockout()
        }
        binding.btnKnockoutCenter.setOnClickListener {
            centerHorizontalScrollOnFinal(binding.hsvUclBracket, binding.uclBracketView)
        }
        binding.btnKnockoutExpand.setOnClickListener {
            openFullscreenBracketDialog()
        }
    }

    private fun setupScheduleToggle() {
        binding.chipFbUpcoming.setOnClickListener {
            HapticTick.light(it)
            showRecentResults = false
            styleScheduleToggle()
            renderSchedule()
        }
        binding.chipFbRecent.setOnClickListener {
            HapticTick.light(it)
            showRecentResults = true
            styleScheduleToggle()
            renderSchedule()
        }
        binding.chipFbFavorites.setOnClickListener {
            HapticTick.light(it)
            showFavoritesOnly = !showFavoritesOnly
            FootballPreferences.saveScheduleFavoritesOnly(requireContext(), showFavoritesOnly)
            styleScheduleToggle()
            renderSchedule()
        }
    }

    private fun setupWidgetSettings() {
        val ctx = requireContext()
        syncFavoritesUi()
        syncRowChip(FootballPreferences.getWidgetRowCount(ctx))
        syncLayoutPresetChips(FootballPreferences.getWidgetLayoutPreset(ctx))
        buildColorSwatches()
        syncOpacityUi()

        binding.btnFootballWidgetSettings.setOnClickListener {
            val showing = binding.panelFootballSettings.visibility == View.VISIBLE
            binding.panelFootballSettings.visibility = if (showing) View.GONE else View.VISIBLE
            binding.btnFootballWidgetSettings.text = if (showing) "Atur Widget ▾" else "Tutup ▴"
            if (!showing) {
                syncSharedStyleUi()
            }
        }

        binding.btnSaveFootballFavorites.setOnClickListener {
            val saved = FootballPreferences.saveFavoriteClubsCsv(
                requireContext(),
                binding.etFootballFavorites.text?.toString().orEmpty()
            )
            onFootballPreferencesChanged()
            val msg = if (saved.isEmpty()) {
                "Klub favorit dikosongkan"
            } else {
                "Klub favorit disimpan: ${saved.sorted().joinToString(", ")}"
            }
            Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
        }

        binding.chipGroupFbLayoutPresets.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressPresetCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val key = when (checkedIds.first()) {
                R.id.chip_fb_preset_compact_score -> WidgetPresetHelper.PRESET_COMPACT_SCORE
                R.id.chip_fb_preset_live_ticker -> WidgetPresetHelper.PRESET_LIVE_TICKER
                R.id.chip_fb_preset_standings_peek -> WidgetPresetHelper.PRESET_STANDINGS_PEEK
                else -> return@setOnCheckedStateChangeListener
            }
            val preset = FootballPreferences.applyWidgetLayoutPreset(requireContext(), key)
                ?: return@setOnCheckedStateChangeListener
            syncRowChip(preset.rowCount)
            buildColorSwatches()
            syncOpacityUi()
            notifyAllWidgetsAndParent()
            Toast.makeText(requireContext(), "Preset ${preset.label} diterapkan", Toast.LENGTH_SHORT).show()
        }

        binding.chipGroupFbPreviewWallpaper.setOnCheckedStateChangeListener { _, checkedIds ->
            previewLightWallpaper = checkedIds.firstOrNull() == R.id.chip_fb_preview_wallpaper_light
            updatePreview(requireContext())
        }

        binding.chipGroupFbRows.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressRowCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val count = when (checkedIds.first()) {
                R.id.chip_fb_rows_5 -> 5
                R.id.chip_fb_rows_7 -> 7
                R.id.chip_fb_rows_10 -> 10
                R.id.chip_fb_rows_15 -> 15
                else -> 3
            }
            FootballPreferences.saveWidgetRowCount(requireContext(), count)
            FootballPreferences.markWidgetLayoutCustom(requireContext())
            syncLayoutPresetChips(NbaPreferences.DEFAULT_WIDGET_LAYOUT_PRESET)
            notifyAllWidgetsAndParent()
            Toast.makeText(requireContext(), "Widget disetel ke $count laga", Toast.LENGTH_SHORT).show()
        }

        binding.seekFbOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppressOpacityCallback || !fromUser) return
                val c = context ?: return
                FootballPreferences.saveWidgetOpacity(c, progress)
                FootballPreferences.markWidgetLayoutCustom(c)
                syncLayoutPresetChips(NbaPreferences.DEFAULT_WIDGET_LAYOUT_PRESET)
                updatePreview(c)
                syncOpacityChips(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                notifyAllWidgetsAndParent()
            }
        })

        binding.chipGroupFbOpacity.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressOpacityCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val c = context ?: return@setOnCheckedStateChangeListener
            val pct = when (checkedIds.first()) {
                R.id.chip_fb_opacity_0 -> 0
                R.id.chip_fb_opacity_25 -> 25
                R.id.chip_fb_opacity_50 -> 50
                R.id.chip_fb_opacity_75 -> 75
                R.id.chip_fb_opacity_100 -> 100
                else -> return@setOnCheckedStateChangeListener
            }
            FootballPreferences.saveWidgetOpacity(c, pct)
            FootballPreferences.markWidgetLayoutCustom(c)
            syncLayoutPresetChips(NbaPreferences.DEFAULT_WIDGET_LAYOUT_PRESET)
            syncOpacityUi()
            notifyAllWidgetsAndParent()
        }
    }

    private fun onFootballPreferencesChanged() {
        syncFavoritesUi()
        FootballWidgetRenderer.updateAllFootballWidgets(requireContext())
        renderActiveLeague()
    }

    private fun notifyAllWidgetsAndParent() {
        val ctx = context ?: return
        FootballWidgetRenderer.updateAllFootballWidgets(ctx)
        WidgetRenderer.updateAllWidgets(ctx, (activity as? MainActivity)?.scheduleFeed)
        (activity as? MainActivity)?.syncNbaPreferencesSilently()
    }

    private fun selectCapsule(capsule: CapsuleLeague) {
        activeCapsule = capsule
        val activeColor = ContextCompat.getColor(requireContext(), R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(requireContext(), R.color.text_secondary)

        val items = listOf(
            Triple(CapsuleLeague.EPL, binding.leagueEpl, binding.tvCapsuleEpl),
            Triple(CapsuleLeague.SERIE_A, binding.leagueSerieA, binding.tvCapsuleSeriea),
            Triple(CapsuleLeague.UCL, binding.leagueUcl, binding.tvCapsuleUcl),
            Triple(CapsuleLeague.UEL, binding.leagueUel, binding.tvCapsuleUel)
        )
        items.forEach { (item, container, tv) ->
            val isActive = item == capsule
            container.setBackgroundResource(
                if (isActive) R.drawable.sport_capsule_active else android.R.color.transparent
            )
            tv.setTextColor(if (isActive) activeColor else inactiveColor)
        }
        applyBottomNavClearance()

        if (capsule == CapsuleLeague.UEL) {
            binding.footballUelPlaceholder.visibility = View.VISIBLE
            binding.footballLeagueContent.visibility = View.GONE
            return
        }

        binding.footballUelPlaceholder.visibility = View.GONE
        binding.footballLeagueContent.visibility = View.VISIBLE
        val league = activeFootballLeague() ?: return
        val ctx = requireContext()
        val isUcl = league == FootballLeague.UCL
        binding.btnFootballTabKnockout.visibility = if (isUcl) View.VISIBLE else View.GONE
        if (!isUcl && activeSubTab == SubTab.KNOCKOUT) {
            activeSubTab = SubTab.SCHEDULE
        }

        styleSubTabs()
        styleScheduleToggle()

        renderActiveLeague()
        viewLifecycleOwner.lifecycleScope.launch {
            if (!scheduleCache.containsKey(league)) {
                (FootballRepository.loadScheduleForWidgetAsync(ctx, league)
                    ?: FootballRepository.loadCachedScheduleAsync(ctx, league))?.let { feed ->
                    scheduleCache[league] = feed
                    FootballRepository.warmScheduleLogos(ctx, league, feed)
                }
            }
            if (!standingsCache.containsKey(league)) {
                FootballRepository.loadCachedStandingsAsync(ctx, league)?.let { standingsCache[league] = it }
            }
            if (isUcl && uclKnockoutCache == null) {
                uclKnockoutCache = FootballRepository.loadCachedUclKnockoutAsync(ctx)
            }
            if (_binding != null && activeFootballLeague() == league) {
                renderActiveLeague()
                refreshActiveLeague()
            }
        }
    }

    private fun activeFootballLeague(): FootballLeague? = when (activeCapsule) {
        CapsuleLeague.EPL -> FootballLeague.EPL
        CapsuleLeague.SERIE_A -> FootballLeague.SERIE_A
        CapsuleLeague.UCL -> FootballLeague.UCL
        CapsuleLeague.UEL -> null
    }

    private fun styleSubTabs() {
        val activeColor = ContextCompat.getColor(requireContext(), R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(requireContext(), R.color.text_secondary)
        val isSched = activeSubTab == SubTab.SCHEDULE
        val isStand = activeSubTab == SubTab.STANDINGS
        val isKo = activeSubTab == SubTab.KNOCKOUT && activeCapsule == CapsuleLeague.UCL

        binding.btnFootballTabSchedule.setBackgroundResource(
            if (isSched) R.drawable.sport_capsule_active else android.R.color.transparent
        )
        binding.btnFootballTabSchedule.setTextColor(if (isSched) activeColor else inactiveColor)

        binding.btnFootballTabStandings.setBackgroundResource(
            if (isStand) R.drawable.sport_capsule_active else android.R.color.transparent
        )
        binding.btnFootballTabStandings.setTextColor(if (isStand) activeColor else inactiveColor)

        binding.btnFootballTabKnockout.setBackgroundResource(
            if (isKo) R.drawable.sport_capsule_active else android.R.color.transparent
        )
        binding.btnFootballTabKnockout.setTextColor(if (isKo) activeColor else inactiveColor)

        binding.containerFootballSchedule.visibility = if (isSched) View.VISIBLE else View.GONE
        binding.containerFootballStandings.visibility = if (isStand) View.VISIBLE else View.GONE
        binding.containerUclKnockout.visibility = if (isKo) View.VISIBLE else View.GONE
    }

    private fun styleScheduleToggle() {
        val activeColor = ContextCompat.getColor(requireContext(), R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(requireContext(), R.color.text_secondary)

        binding.chipFbUpcoming.setBackgroundResource(
            if (!showRecentResults) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
        )
        binding.chipFbUpcoming.setTextColor(if (!showRecentResults) activeColor else inactiveColor)

        binding.chipFbRecent.setBackgroundResource(
            if (showRecentResults) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
        )
        binding.chipFbRecent.setTextColor(if (showRecentResults) activeColor else inactiveColor)

        binding.chipFbFavorites.setBackgroundResource(
            if (showFavoritesOnly) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
        )
        binding.chipFbFavorites.setTextColor(if (showFavoritesOnly) activeColor else inactiveColor)
    }

    private fun refreshActiveLeague(forceRefresh: Boolean = false, onDone: (() -> Unit)? = null): Job? {
        return startLeagueRefresh(forceRefresh = forceRefresh, refreshAllLeagues = false, onDone = onDone)
    }

    private fun startLeagueRefresh(
        forceRefresh: Boolean,
        refreshAllLeagues: Boolean,
        onDone: (() -> Unit)?
    ): Job? {
        if (onDone != null) {
            refreshDoneCallbacks.add(onDone)
        }
        val ctx = context ?: run {
            flushRefreshCallbacks()
            return null
        }
        if (!refreshAllLeagues && activeFootballLeague() == null) {
            flushRefreshCallbacks()
            return null
        }

        val generation = ++refreshGeneration
        refreshJob?.cancel()
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val leaguesToPrime = if (refreshAllLeagues) {
                    FootballLeague.values().toList()
                } else {
                    listOfNotNull(activeFootballLeague())
                }
                leaguesToPrime.forEach { league ->
                    if (!scheduleCache.containsKey(league)) {
                        FootballRepository.loadScheduleForWidgetAsync(ctx, league)?.let { feed ->
                            scheduleCache[league] = feed
                        }
                    }
                }
                if (generation == refreshGeneration && _binding != null) {
                    renderActiveLeague()
                }

                withTimeout(28_000L) {
                    if (refreshAllLeagues) {
                        coroutineScope {
                            FootballLeague.values().map { league ->
                                async { refreshOneLeague(ctx, league, forceRefresh, generation) }
                            }.awaitAll()
                        }
                    } else {
                        val league = activeFootballLeague() ?: return@withTimeout
                        refreshOneLeague(ctx, league, forceRefresh, generation)
                    }
                }
                if (generation == refreshGeneration && _binding != null) {
                    renderActiveLeague()
                    loadAllCapsuleLogos()
                }
            } catch (_: TimeoutCancellationException) {
                if (generation == refreshGeneration && _binding != null) {
                    renderActiveLeague()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val league = activeFootballLeague()
                if (league != null) {
                    withContext(Dispatchers.IO) {
                        FootballWidgetRenderer.updateLeagueWidgets(ctx, league, isSyncing = false)
                    }
                }
            } finally {
                if (generation == refreshGeneration) {
                    flushRefreshCallbacks()
                }
            }
        }
        return refreshJob
    }

    private suspend fun refreshOneLeague(
        ctx: android.content.Context,
        league: FootballLeague,
        forceRefresh: Boolean,
        generation: Int
    ) {
        coroutineScope {
            val schedDeferred = async {
                FootballRepository.fetchSchedule(
                    ctx,
                    league,
                    forceRefresh = forceRefresh,
                    applyLiveFallback = false
                )
            }
            val standDeferred = async {
                FootballRepository.fetchStandings(ctx, league, forceRefresh = forceRefresh)
            }
            val koDeferred = if (league == FootballLeague.UCL) {
                async { FootballRepository.fetchUclKnockout(ctx, forceRefresh = forceRefresh) }
            } else {
                null
            }

            val sched = schedDeferred.await()
            if (generation != refreshGeneration) return@coroutineScope
            if (sched != null) {
                scheduleCache[league] = sched
                FootballRepository.warmScheduleLogos(ctx, league, sched)
                if (_binding != null && activeFootballLeague() == league) {
                    renderSchedule()
                    renderScheduleMeta(league)
                }
                val live = FootballRepository.applyFootballLiveFallback(
                    ctx,
                    league,
                    sched,
                    forceRefresh = forceRefresh
                )
                if (generation != refreshGeneration) return@coroutineScope
                scheduleCache[league] = live
                withContext(Dispatchers.IO) {
                    FootballWidgetRenderer.updateLeagueWidgets(
                        ctx,
                        league,
                        feed = live,
                        isSyncing = false,
                        forceRefresh = forceRefresh || live.liveOverrideApplied
                    )
                }
                if (_binding != null && activeFootballLeague() == league) {
                    renderSchedule()
                    renderScheduleMeta(league)
                }
            } else {
                withContext(Dispatchers.IO) {
                    FootballWidgetRenderer.updateLeagueWidgets(ctx, league, isSyncing = false)
                }
            }

            val stand = standDeferred.await()
            if (generation != refreshGeneration) return@coroutineScope
            if (stand != null) {
                standingsCache[league] = stand
                if (_binding != null && activeFootballLeague() == league) {
                    renderStandings()
                }
            }
            val ko = koDeferred?.await()
            if (generation != refreshGeneration) return@coroutineScope
            if (ko != null) {
                uclKnockoutCache = ko
                if (_binding != null && activeFootballLeague() == league && league == FootballLeague.UCL) {
                    renderKnockout()
                }
            }
        }
    }

    private fun flushRefreshCallbacks() {
        val callbacks = refreshDoneCallbacks.toList()
        refreshDoneCallbacks.clear()
        callbacks.forEach { it.invoke() }
    }

    private fun renderActiveLeague() {
        val league = activeFootballLeague() ?: return
        val ctx = context ?: return

        binding.tvFootballLeagueTitle.text = league.displayName
        loadLeagueLogoInto(binding.ivFootballHeaderLogo, league)
        updatePreview(ctx)

        val sched = scheduleCache[league]
        val stand = standingsCache[league]
        val updated = sched?.updatedAt?.ifBlank { stand?.updatedAt.orEmpty() } ?: stand?.updatedAt.orEmpty()
        val updatedEpoch = sched?.updatedAtEpoch?.takeIf { it > 0L } ?: stand?.updatedAtEpoch ?: 0L
        val season = sched?.season?.ifBlank { stand?.season.orEmpty() } ?: "2026-27"
        val hasLive = sched?.games?.any {
            com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(it.status) ==
                com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_LIVE
        } == true
        val isStale = com.pambayun.nbawidget.data.FeedStatusHelper.isFeedStale(
            updatedEpoch,
            sched?.stale == true,
            hasLive
        )
        val isOffline = (activeSubTab == SubTab.SCHEDULE && sched?.fromCache == true) ||
            (activeSubTab == SubTab.STANDINGS && stand?.fromCache == true) ||
            (activeSubTab == SubTab.KNOCKOUT && uclKnockoutCache?.fromCache == true)

        val formattedTs = com.pambayun.nbawidget.data.FeedStatusHelper.formatFeedTimestampWib(
            rawUpdatedAt = updated,
            updatedAtEpoch = updatedEpoch,
            compact = false
        )
        val liveOverrideFresh = sched?.liveOverrideApplied == true && !isOffline && !isStale
        val stateSuffix = when {
            isOffline && isStale -> " • Cache (Stale)"
            isOffline -> " • Cache"
            isStale -> " • Stale"
            liveOverrideFresh -> " • Live ESPN"
            else -> ""
        }
        binding.tvFootballLeagueMeta.text = if (formattedTs.isNotBlank()) {
            "Musim $season • Update $formattedTs$stateSuffix"
        } else {
            "Musim $season • Menunggu sinkronisasi$stateSuffix"
        }

        (activity as? MainActivity)?.updateHeaderStatusFromFootball(
            leagueName = league.displayName,
            updatedAt = updated,
            updatedAtEpoch = updatedEpoch,
            fromCache = isOffline,
            isStale = isStale,
            isLiveOverride = liveOverrideFresh
        )

        when {
            isOffline && isStale -> {
                binding.tvFootballOfflineNotice.visibility = View.VISIBLE
                binding.tvFootballOfflineNotice.text = "Menampilkan data cache lama (belum ada update baru)"
            }
            isOffline -> {
                binding.tvFootballOfflineNotice.visibility = View.VISIBLE
                binding.tvFootballOfflineNotice.text = getString(R.string.offline_cache_notice)
            }
            isStale -> {
                binding.tvFootballOfflineNotice.visibility = View.VISIBLE
                binding.tvFootballOfflineNotice.text = "Data feed belum diperbarui (stale) • ketuk Segarkan"
            }
            else -> binding.tvFootballOfflineNotice.visibility = View.GONE
        }

        renderSchedule()
        renderStandings()
        if (league == FootballLeague.UCL) {
            renderKnockout()
        }
    }

    override fun onResume() {
        super.onResume()
        val ctx = context ?: return
        val league = activeFootballLeague() ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val mergedDisk = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                FootballRepository.loadScheduleForWidget(ctx, league)
                    ?: FootballRepository.loadCachedSchedule(ctx, league)
            } ?: return@launch
            if (_binding == null || activeFootballLeague() != league) return@launch
            val current = scheduleCache[league]
            if (!scheduleSnapshotChanged(current, mergedDisk)) return@launch
            scheduleCache[league] = mergedDisk
            if (activeSubTab == SubTab.SCHEDULE) {
                renderSchedule()
                renderScheduleMeta(league)
            } else {
                renderActiveLeague()
            }
            (activity as? MainActivity)?.refreshHeaderStatus()
        }
    }

    private fun renderScheduleMeta(league: FootballLeague) {
        val sched = scheduleCache[league] ?: return
        val updated = sched.updatedAt
        val updatedEpoch = sched.updatedAtEpoch
        val hasLive = sched.games.any {
            com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(it.status) ==
                com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_LIVE
        }
        val isStale = com.pambayun.nbawidget.data.FeedStatusHelper.isFeedStale(
            updatedEpoch,
            sched.stale,
            hasLive
        )
        val formattedTs = com.pambayun.nbawidget.data.FeedStatusHelper.formatFeedTimestampWib(
            rawUpdatedAt = updated,
            updatedAtEpoch = updatedEpoch,
            compact = false
        )
        val liveOverrideFresh = sched.liveOverrideApplied && !sched.fromCache && !isStale
        val stateSuffix = when {
            sched.fromCache && isStale -> " • Cache (Stale)"
            sched.fromCache -> " • Cache"
            isStale -> " • Stale"
            liveOverrideFresh -> " • Live ESPN"
            else -> ""
        }
        binding.tvFootballLeagueMeta.text = if (formattedTs.isNotBlank()) {
            "Musim ${sched.season.ifBlank { "2026-27" }} • Update $formattedTs$stateSuffix"
        } else {
            "Musim ${sched.season.ifBlank { "2026-27" }} • Menunggu sinkronisasi$stateSuffix"
        }
        (activity as? MainActivity)?.updateHeaderStatusFromFootball(
            leagueName = league.displayName,
            updatedAt = updated,
            updatedAtEpoch = updatedEpoch,
            fromCache = sched.fromCache,
            isStale = isStale,
            isLiveOverride = liveOverrideFresh
        )
    }

    private fun scheduleSnapshotChanged(
        current: FootballScheduleFeed?,
        merged: FootballScheduleFeed
    ): Boolean {
        if (current == null) return true
        if (merged.updatedAtEpoch > current.updatedAtEpoch) return true
        if (merged.liveOverrideEpoch > current.liveOverrideEpoch) return true
        fun snapshot(feed: FootballScheduleFeed): Map<String, String> {
            return (feed.games + feed.recentResults).associate { game ->
                game.eventId to listOf(
                    game.status,
                    game.statusText,
                    game.matchClock,
                    game.home.score,
                    game.away.score,
                    game.liveOverrideEpoch.toString(),
                    game.feedUpdatedAtEpoch.toString()
                ).joinToString("|")
            }
        }
        return snapshot(current) != snapshot(merged)
    }

    private fun renderKnockout() {
        val b = _binding ?: return
        val ctx = context ?: return
        val feed = uclKnockoutCache
        val favs = FootballPreferences.getFavoriteClubs(ctx)

        val isActive = feed?.active == true
        val stageLabel = when (feed?.stage?.lowercase()) {
            "final" -> "FINAL"
            "semifinals" -> "SEMI-FINALS"
            "quarterfinals" -> "QUARTER-FINALS"
            "round-of-16" -> "16 BESAR (R16)"
            "knockout-round-playoffs" -> "PLAYOFF KNOCKOUT"
            else -> "LEAGUE PHASE"
        }
        b.tvKnockoutStageTitle.text = if (isActive) {
            "Fase Gugur UCL • $stageLabel"
        } else {
            "Bracket UCL • $stageLabel"
        }

        if (isActive) {
            b.cardKnockoutInfo.visibility = View.GONE
            b.tvKnockoutStageSub.text = "Ketuk kartu laga untuk detail • Geser atau perbesar"
        } else {
            b.cardKnockoutInfo.visibility = View.VISIBLE
            b.tvKnockoutInfoTitle.text = if (feed?.hasPlayoffs == true) {
                "Playoff Fase Gugur Berlangsung"
            } else {
                "Masih League Phase"
            }
            b.tvKnockoutInfoBody.text = feed?.message
                ?: "Bracket fase gugur aktif mulai babak 16 Besar (Round of 16). Bagan di bawah adalah pratinjau jalur turnamen."
            b.tvKnockoutStageSub.text = "Aktif otomatis mulai babak 16 Besar"
        }

        b.uclBracketView.setBracketData(feed, viewLifecycleOwner.lifecycleScope, favs)
        if (isActive) {
            b.hsvUclBracket.post {
                if (_binding != null) {
                    centerHorizontalScrollOnFinal(b.hsvUclBracket, b.uclBracketView)
                }
            }
        }

        val playoffs = feed?.rounds?.playoffs.orEmpty()
        if (playoffs.isEmpty()) {
            b.containerUclPlayoffs.visibility = View.GONE
        } else {
            b.containerUclPlayoffs.visibility = View.VISIBLE
            b.listUclPlayoffs.removeAllViews()
            playoffs.forEach { tie ->
                b.listUclPlayoffs.addView(buildPlayoffTieRow(ctx, tie, favs))
            }
        }
    }

    private fun buildPlayoffTieRow(
        ctx: android.content.Context,
        tie: UclKnockoutTie,
        favs: Set<String>
    ): View {
        val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val white = ContextCompat.getColor(ctx, R.color.text_primary)
        val gold = ContextCompat.getColor(ctx, R.color.accent_gold)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.widget_pill_normal)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val tvHome = TextView(ctx).apply {
            val hc = tie.home.code
            text = if (favs.contains(hc.uppercase())) "★ $hc" else hc
            setTextColor(if (tie.winnerCode.equals(hc, true)) green else white)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvScore = TextView(ctx).apply {
            text = tie.displayScore.ifBlank { "VS" }
            setTextColor(if (tie.penHome != null) gold else white)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            paint.isFakeBoldText = true
            setBackgroundResource(R.drawable.widget_badge_final)
            setPadding(dp(10), dp(3), dp(10), dp(3))
        }
        val tvAway = TextView(ctx).apply {
            val ac = tie.away.code
            text = if (favs.contains(ac.uppercase())) "$ac ★" else ac
            setTextColor(if (tie.winnerCode.equals(ac, true)) green else white)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(tvHome)
        row.addView(tvScore)
        row.addView(tvAway)
        row.setOnClickListener {
            if (tie.eventId.isNotBlank()) {
                val intent = Intent(ctx, FootballMatchDetailActivity::class.java).apply {
                    putExtra(FootballMatchDetailActivity.EXTRA_EVENT_ID, tie.eventId)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_KEY, FootballLeague.UCL.key)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_NAME, FootballLeague.UCL.displayName)
                    putExtra(FootballMatchDetailActivity.EXTRA_LEAGUE_LOGO, FootballLeague.UCL.defaultLogoUrl)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_CODE, tie.home.code)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_NAME, tie.home.name)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_LOGO, tie.home.logo)
                    putExtra(FootballMatchDetailActivity.EXTRA_HOME_SCORE, tie.home.score)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_CODE, tie.away.code)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_NAME, tie.away.name)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_LOGO, tie.away.logo)
                    putExtra(FootballMatchDetailActivity.EXTRA_AWAY_SCORE, tie.away.score)
                    putExtra(FootballMatchDetailActivity.EXTRA_STATUS, if (tie.status == "IN_PROGRESS") "PRE" else tie.status)
                    putExtra(FootballMatchDetailActivity.EXTRA_STATUS_TEXT, tie.note ?: tie.statusText.ifBlank { tie.kickoffWib })
                    putExtra(FootballMatchDetailActivity.EXTRA_ROUND, tie.round)
                }
                startActivity(intent)
            }
        }
        return row
    }

    private fun centerHorizontalScrollOnFinal(hsv: HorizontalScrollView, bracketView: View) {
        val targetX = ((bracketView.width - hsv.width) / 2).coerceAtLeast(0)
        hsv.smoothScrollTo(targetX, 0)
    }

    private fun openFullscreenBracketDialog() {
        val ctx = context ?: return
        val dialog = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val view = layoutInflater.inflate(R.layout.dialog_ucl_bracket_fullscreen, null)
        dialog.setContentView(view)

        val btnClose = view.findViewById<View>(R.id.btn_fs_bracket_close)
        val hsv = view.findViewById<HorizontalScrollView>(R.id.hsv_fs_bracket)
        val bracketView = view.findViewById<UclBracketView>(R.id.fs_ucl_bracket_view)

        bracketView.setBracketData(
            uclKnockoutCache,
            viewLifecycleOwner.lifecycleScope,
            FootballPreferences.getFavoriteClubs(ctx)
        )
        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
        hsv.post { centerHorizontalScrollOnFinal(hsv, bracketView) }
    }

    private fun renderSchedule() {
        val league = activeFootballLeague() ?: return
        val ctx = context ?: return
        val feed = scheduleCache[league]
        val source = if (showRecentResults) feed?.recentResults.orEmpty() else feed?.games.orEmpty()
        val list = if (showFavoritesOnly) {
            source.filter { game ->
                FootballPreferences.isFavoriteOrPinnedGame(
                    ctx,
                    league.key,
                    game.eventId,
                    game.home.code,
                    game.away.code
                )
            }
        } else {
            source
        }
        binding.tvFootballScheduleCount.text = if (showFavoritesOnly) {
            "${list.size} favorit"
        } else {
            "${list.size} laga"
        }

        if (source.isEmpty()) {
            submitFootballSchedule(emptyList())
            binding.rvFootballSchedule.visibility = View.GONE
            binding.tvFootballScheduleEmpty.visibility = View.VISIBLE
            binding.tvFootballScheduleEmpty.text = if (showRecentResults) {
                "Belum ada hasil pertandingan terbaru untuk ${league.displayName}."
            } else {
                "Belum ada jadwal mendatang untuk ${league.displayName}."
            }
            return
        }

        if (list.isEmpty()) {
            submitFootballSchedule(emptyList())
            binding.rvFootballSchedule.visibility = View.GONE
            binding.tvFootballScheduleEmpty.visibility = View.VISIBLE
            binding.tvFootballScheduleEmpty.text =
                "Belum ada laga favorit. Ketuk ★ pada laga atau pin ke widget."
            return
        }

        binding.tvFootballScheduleEmpty.visibility = View.GONE
        binding.rvFootballSchedule.visibility = View.VISIBLE
        submitFootballSchedule(list)
    }

    private fun submitFootballSchedule(list: List<com.pambayun.nbawidget.data.FootballGame>) {
        val ctx = context ?: return
        val league = activeFootballLeague()
        scheduleAdapter.submit(
            list,
            FootballPreferences.getFavoriteClubs(ctx),
            FootballPreferences.getFavoriteGames(ctx),
            if (league != null) FootballPreferences.getPinnedGames(ctx, league.key) else emptySet(),
            if (league != null) FootballPreferences.getPinnedClub(ctx, league.key) else ""
        )
    }

    private fun renderStandings() {
        val league = activeFootballLeague() ?: return
        val ctx = context ?: return
        val feed = standingsCache[league]
        val groups = feed?.groups.orEmpty().filter { it.entries.isNotEmpty() }

        if (groups.isEmpty()) {
            standingsAdapter.submit(emptyList(), league.key, emptySet())
            binding.rvFootballStandings.visibility = View.GONE
            binding.tvFootballStandingsEmpty.visibility = View.VISIBLE
            return
        }

        binding.tvFootballStandingsEmpty.visibility = View.GONE
        binding.rvFootballStandings.visibility = View.VISIBLE
        standingsAdapter.submit(groups, league.key, FootballPreferences.getFavoriteClubs(ctx))
        viewLifecycleOwner.lifecycleScope.launch {
            standingsAdapter.preloadFormMap(ctx, league.key)
        }
    }

    private fun loadAllCapsuleLogos() {
        loadLeagueLogoInto(binding.ivCapsuleEpl, FootballLeague.EPL)
        loadLeagueLogoInto(binding.ivCapsuleSeriea, FootballLeague.SERIE_A)
        loadLeagueLogoInto(binding.ivCapsuleUcl, FootballLeague.UCL)
        binding.ivCapsuleUel.setImageResource(R.drawable.ic_league_uel)
    }

    private fun loadLeagueLogoInto(target: ImageView, league: FootballLeague) {
        val ctx = context ?: return
        val fallbackRes = FootballWidgetRenderer.fallbackLogoResFor(league)
        // Always use solid white UCL vector icon on dark surfaces (capsules, headers, widgets)
        if (league == FootballLeague.UCL) {
            target.setImageResource(R.drawable.ic_league_ucl)
            ImageViewCompat.setImageTintList(target, ColorStateList.valueOf(Color.WHITE))
            return
        }
        if (league == FootballLeague.EPL) {
            ImageViewCompat.setImageTintList(target, null)
            target.setImageResource(R.drawable.ic_league_epl)
            target.scaleType = ImageView.ScaleType.FIT_CENTER
            return
        }
        ImageViewCompat.setImageTintList(target, null)
        val cached = FootballRepository.peekCachedLogoBitmap("league_${league.key}")
        if (cached != null) {
            target.setImageBitmap(cached)
            return
        }
        target.setImageResource(fallbackRes)
        viewLifecycleOwner.lifecycleScope.launch {
            val bmp = FootballRepository.loadOrFetchLogoBitmap(ctx, "league_${league.key}", league.defaultLogoUrl)
            if (bmp != null && _binding != null) {
                target.setImageBitmap(bmp)
            }
        }
    }

    private fun syncFavoritesUi() {
        val ctx = context ?: return
        val favs = FootballPreferences.getFavoriteClubs(ctx)
        binding.etFootballFavorites.setText(favs.sorted().joinToString(","))
        binding.tvFootballFavSummary.text = if (favs.isEmpty()) {
            "★ Klub Favorit: belum dipilih (ketuk ★ pada laga/klasemen)"
        } else {
            "★ Klub Favorit: ${favs.sorted().joinToString(", ")}"
        }
    }

    private fun syncRowChip(count: Int) {
        suppressRowCallback = true
        val id = when (count) {
            5 -> R.id.chip_fb_rows_5
            7 -> R.id.chip_fb_rows_7
            10 -> R.id.chip_fb_rows_10
            15 -> R.id.chip_fb_rows_15
            else -> R.id.chip_fb_rows_3
        }
        binding.chipGroupFbRows.check(id)
        suppressRowCallback = false
    }

    private fun buildColorSwatches() {
        val ctx = context ?: return
        val container = binding.layoutFbColorPresets
        container.removeAllViews()
        val selectedHex = FootballPreferences.getWidgetBgColorHex(ctx)
        val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val strokeDim = Color.parseColor("#55FFFFFF")

        NbaPreferences.WIDGET_COLOR_PRESETS.forEachIndexed { idx, preset ->
            val isSelected = preset.hex.equals(selectedHex, ignoreCase = true)
            val pill = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(if (isSelected) Color.parseColor("#2632F072") else Color.parseColor("#1FFFFFFF"))
                    setStroke(dp(if (isSelected) 2 else 1), if (isSelected) green else strokeDim)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (idx > 0) marginStart = dp(6) }
            }

            val dot = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(preset.hex))
                    setStroke(dp(1), Color.parseColor("#99FFFFFF"))
                }
            }

            val tv = TextView(ctx).apply {
                text = preset.label
                setTextColor(if (isSelected) green else ContextCompat.getColor(ctx, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                paint.isFakeBoldText = isSelected
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
            }

            pill.addView(dot)
            pill.addView(tv)
            pill.setOnClickListener {
                FootballPreferences.saveWidgetBgColorHex(ctx, preset.hex)
                FootballPreferences.markWidgetLayoutCustom(ctx)
                syncLayoutPresetChips(NbaPreferences.DEFAULT_WIDGET_LAYOUT_PRESET)
                buildColorSwatches()
                updatePreview(ctx)
                notifyAllWidgetsAndParent()
            }
            container.addView(pill)
        }
    }

    private fun syncOpacityUi() {
        val ctx = context ?: return
        val opacity = FootballPreferences.getWidgetOpacity(ctx)
        suppressOpacityCallback = true
        binding.seekFbOpacity.progress = opacity
        syncOpacityChipsInternal(opacity)
        suppressOpacityCallback = false
        updatePreview(ctx)
    }

    private fun syncOpacityChips(opacity: Int) {
        suppressOpacityCallback = true
        syncOpacityChipsInternal(opacity)
        suppressOpacityCallback = false
    }

    private fun syncOpacityChipsInternal(opacity: Int) {
        val id = when (opacity) {
            0 -> R.id.chip_fb_opacity_0
            25 -> R.id.chip_fb_opacity_25
            50 -> R.id.chip_fb_opacity_50
            75 -> R.id.chip_fb_opacity_75
            100 -> R.id.chip_fb_opacity_100
            else -> View.NO_ID
        }
        if (id == View.NO_ID) binding.chipGroupFbOpacity.clearCheck()
        else binding.chipGroupFbOpacity.check(id)
    }

    private fun updatePreview(ctx: android.content.Context) {
        val b = _binding ?: return
        val colorHex = FootballPreferences.getWidgetBgColorHex(ctx)
        val opacity = FootballPreferences.getWidgetOpacity(ctx)
        val contrastSafe = WidgetPresetHelper.usesContrastSafeChrome(ctx)
        val league = activeFootballLeague() ?: FootballLeague.EPL
        val preset = FootballPreferences.getWidgetLayoutPreset(ctx)

        b.tvFbOpacityValue.text = when {
            opacity == 0 -> "0% (Transparan Penuh)"
            opacity <= 20 -> "$opacity% (Ultra Transparan)"
            opacity <= 55 -> "$opacity% (Kaca Halus)"
            opacity < 100 -> "$opacity% (Gelap)"
            else -> "100% (Solid)"
        }
        b.tvFbPreviewTitle.text = when (preset) {
            WidgetPresetHelper.PRESET_COMPACT_SCORE -> "${FootballWidgetRenderer.shortTitleFor(league)} • Compact"
            WidgetPresetHelper.PRESET_LIVE_TICKER -> "${FootballWidgetRenderer.shortTitleFor(league)} • Ticker"
            WidgetPresetHelper.PRESET_STANDINGS_PEEK -> "${FootballWidgetRenderer.shortTitleFor(league)} • Standings"
            else -> "${FootballWidgetRenderer.shortTitleFor(league)} Widget"
        }
        b.tvFbPreviewTitle.setTextColor(ContextCompat.getColor(ctx, R.color.widget_text_on_contrast))
        b.tvFbPreviewBadge.text = if (opacity == 0 && !contrastSafe) "Transparan" else "$opacity%"
        b.fbPreviewWallpaperFrame.setBackgroundResource(
            if (previewLightWallpaper) R.drawable.widget_bg_preview_wallpaper_light
            else R.drawable.widget_bg_preview_wallpaper
        )
        b.ivFbPreviewBg.setImageBitmap(
            WidgetRenderer.createBackgroundBitmap(320, 72, colorHex, opacity, contrastSafe)
        )
        val feed = scheduleCache[league]
        val hasLive = feed?.games?.any {
            com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(it.status) ==
                com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_LIVE
        } == true
        val isStale = feed == null || com.pambayun.nbawidget.data.FeedStatusHelper.isFeedStale(
            feed.updatedAtEpoch,
            feed.stale,
            hasLive
        )
        val freshness = WidgetPresetHelper.resolveFreshness(
            rawUpdatedAt = feed?.updatedAt.orEmpty(),
            updatedAtEpoch = feed?.updatedAtEpoch ?: 0L,
            fromCache = feed?.fromCache ?: true,
            isStale = isStale,
            isSyncing = false,
            isLiveOverride = feed?.liveOverrideApplied == true && feed.fromCache.not() && !isStale
        )
        b.tvFbPreviewFreshnessBadge.text = "${freshness.sourceLabel} • ${freshness.updateTimeLabel}"
        b.tvFbPreviewFreshnessBadge.setBackgroundResource(
            if (freshness.isLive) R.drawable.widget_badge_live_feed else R.drawable.widget_badge_cache
        )
        loadLeagueLogoInto(b.ivFbPreviewLogo, league)
    }

    private fun syncLayoutPresetChips(preset: String) {
        suppressPresetCallback = true
        val chipId = when (preset) {
            WidgetPresetHelper.PRESET_COMPACT_SCORE -> R.id.chip_fb_preset_compact_score
            WidgetPresetHelper.PRESET_LIVE_TICKER -> R.id.chip_fb_preset_live_ticker
            WidgetPresetHelper.PRESET_STANDINGS_PEEK -> R.id.chip_fb_preset_standings_peek
            else -> View.NO_ID
        }
        if (chipId == View.NO_ID) binding.chipGroupFbLayoutPresets.clearCheck()
        else binding.chipGroupFbLayoutPresets.check(chipId)
        suppressPresetCallback = false
    }

    private fun applyBottomNavClearance() {
        val nav = _binding?.footballLeagueBottomNav ?: return
        nav.post {
            val bound = _binding ?: return@post
            val clearance = bound.footballLeagueBottomNav.height + dp(18)
            bound.rvFootballSchedule.setPadding(
                bound.rvFootballSchedule.paddingLeft,
                bound.rvFootballSchedule.paddingTop,
                bound.rvFootballSchedule.paddingRight,
                clearance
            )
            bound.rvFootballStandings.setPadding(
                bound.rvFootballStandings.paddingLeft,
                bound.rvFootballStandings.paddingTop,
                bound.rvFootballStandings.paddingRight,
                clearance
            )
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    override fun onDestroyView() {
        refreshGeneration += 1
        refreshJob?.cancel()
        refreshJob = null
        flushRefreshCallbacks()
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val ARG_INITIAL_LEAGUE = "arg_initial_league"
    }
}
