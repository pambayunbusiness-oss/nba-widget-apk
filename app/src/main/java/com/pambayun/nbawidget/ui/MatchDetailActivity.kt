package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayoutMediator
import com.pambayun.nbawidget.R
import com.google.android.material.tabs.TabLayout
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.databinding.ActivityMatchDetailBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface MatchDetailListener {
    fun onGameDetailUpdated(detail: GameDetail)
}

class MatchDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMatchDetailBinding
    private var eventId: String = ""
    var latestDetail: GameDetail? = null
        private set

    private var loadJob: Job? = null
    private var livePollJob: Job? = null
    private var logoJob: Job? = null
    private var loadGeneration: Int = 0
    private var ownsLaunchGuard: Boolean = false
    private var launchKey: String = ""
    private var lastAppliedSignature: String = ""
    private var liveSyncCompleted: Boolean = false
    private var momentStrip: MatchMomentStripBinder? = null
    private var lastFetchElapsedMs: Long = 0L
    private val fetchMutex = Mutex()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        eventId = intent.getStringExtra(EXTRA_EVENT_ID).orEmpty()
        launchKey = "nba:$eventId"
        if (!MatchDetailLaunchGuard.acceptLaunch(launchKey)) {
            finish()
            return
        }
        ownsLaunchGuard = true
        MatchDetailExitHelper.applyOpenTransition(this)

        binding = ActivityMatchDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySafeArea(this, binding.detailRoot, binding.detailHeader)

        momentStrip = MatchMomentStripBinder(
            this,
            binding.momentStrip.root,
            binding.momentStrip.tvMomentStrip
        )
        bindHeaderFromIntent()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                cancelMatchJobs()
                finish()
            }
        })
        binding.btnBack.setOnClickListener { finish() }
        binding.btnDetailRefresh.setOnClickListener {
            HapticTick.light(it)
            if (loadJob?.isActive == true && binding.btnDetailRefresh.isEnabled.not()) {
                return@setOnClickListener
            }
            cancelMatchJobs()
            requestFetch(forceRefresh = true, generation = loadGeneration, showProgress = true)
        }
        binding.btnShareMatchCard.setOnClickListener {
            MatchCardShare.shareNba(
                this,
                latestDetail,
                MatchCardShare.NbaShareFallback(
                    awayCode = intent.getStringExtra(EXTRA_AWAY_CODE).orEmpty(),
                    awayName = intent.getStringExtra(EXTRA_AWAY_NAME).orEmpty(),
                    awayScore = intent.getStringExtra(EXTRA_AWAY_SCORE).orEmpty().ifBlank { "0" },
                    homeCode = intent.getStringExtra(EXTRA_HOME_CODE).orEmpty(),
                    homeName = intent.getStringExtra(EXTRA_HOME_NAME).orEmpty(),
                    homeScore = intent.getStringExtra(EXTRA_HOME_SCORE).orEmpty().ifBlank { "0" },
                    status = intent.getStringExtra(EXTRA_STATUS).orEmpty(),
                    statusText = intent.getStringExtra(EXTRA_STATUS_TEXT).orEmpty(),
                    venue = intent.getStringExtra(EXTRA_VENUE).orEmpty()
                )
            )
        }

        val adapter = DetailPagerAdapter(this)
        binding.viewPager.adapter = adapter
        binding.viewPager.offscreenPageLimit = 1
        binding.viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                latestDetail?.let { notifyVisibleFragments(it) }
            }
        })

        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            tab.text = when (position) {
                0 -> getString(R.string.tab_team_stats)
                1 -> getString(R.string.tab_box_score)
                2 -> getString(R.string.tab_play_by_play)
                3 -> getString(R.string.tab_odds)
                else -> getString(R.string.tab_standings)
            }
        }.attach()
        attachTabHaptic(binding.tabLayout)

        val defaultTab = intent.getIntExtra(EXTRA_DEFAULT_TAB, 0).coerceIn(0, 4)
        if (defaultTab != 0) {
            binding.viewPager.setCurrentItem(defaultTab, false)
        }

        if (eventId.isNotEmpty()) {
            openMatch(allowNetwork = true)
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val nextEventId = intent.getStringExtra(EXTRA_EVENT_ID).orEmpty()
        if (nextEventId.isBlank() || nextEventId == eventId) return
        cancelMatchJobs()
        if (ownsLaunchGuard) MatchDetailLaunchGuard.release(launchKey)
        eventId = nextEventId
        launchKey = "nba:$eventId"
        ownsLaunchGuard = MatchDetailLaunchGuard.acceptLaunch(launchKey)
        if (!ownsLaunchGuard) {
            finish()
            return
        }
        latestDetail = null
        lastAppliedSignature = ""
        liveSyncCompleted = false
        lastFetchElapsedMs = 0L
        momentStrip?.reset()
        bindHeaderFromIntent()
        openMatch(allowNetwork = true)
    }

    override fun onResume() {
        super.onResume()
        if (!ownsLaunchGuard || eventId.isEmpty() || loadJob?.isActive == true) return
        val latestStatus = FeedStatusHelper.normalizeStatus(latestDetail?.status.orEmpty())
        val launchLive = FeedStatusHelper.normalizeStatus(intent.getStringExtra(EXTRA_STATUS).orEmpty()) ==
            FeedStatusHelper.STATUS_LIVE
        val emptyBox = latestDetail?.hasBoxScorePlayers() != true
        val tipoff = latestDetail?.tipoffEpoch ?: 0L
        val pastTipoff = tipoff > 0L && FeedStatusHelper.nowEpochSeconds() >= tipoff
        if (latestDetail == null || latestStatus == FeedStatusHelper.STATUS_LIVE ||
            (launchLive && !liveSyncCompleted) || (emptyBox && (pastTipoff || launchLive))
        ) {
            if (livePollJob?.isActive == true && latestDetail != null && liveSyncCompleted) {
                maybeStartLivePolling()
            } else {
                openMatch(allowNetwork = true)
            }
        } else {
            maybeStartLivePolling()
        }
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing) deferMatchCleanup() else cancelMatchJobs()
    }

    override fun onDestroy() {
        if (ownsLaunchGuard) {
            MatchDetailLaunchGuard.release(launchKey)
            ownsLaunchGuard = false
        }
        cancelMatchJobs()
        super.onDestroy()
    }

    private fun deferMatchCleanup() {
        val root = if (::binding.isInitialized) binding.detailRoot else null
        root?.post {
            cancelMatchJobs()
        } ?: cancelMatchJobs()
    }

    private fun cancelMatchJobs() {
        loadGeneration += 1
        loadJob?.cancel()
        loadJob = null
        livePollJob?.cancel()
        livePollJob = null
        logoJob?.cancel()
        logoJob = null
        momentStrip?.cancel()
    }

    private fun openMatch(allowNetwork: Boolean) {
        if (eventId.isEmpty()) return
        val generation = ++loadGeneration
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val cached = NbaRepository.loadCachedGameDetailAsync(this@MatchDetailActivity, eventId)
            if (generation != loadGeneration || isFinishing || isDestroyed) return@launch
            if (cached != null) applyDetail(cached, generation)

            val cachedStatus = FeedStatusHelper.normalizeStatus(cached?.status.orEmpty())
            val launchStatus = FeedStatusHelper.normalizeStatus(intent.getStringExtra(EXTRA_STATUS).orEmpty())
            val needsLiveFallback = cachedStatus == FeedStatusHelper.STATUS_LIVE ||
                launchStatus == FeedStatusHelper.STATUS_LIVE
            val emptyBox = cached?.hasBoxScorePlayers() != true
            val nowEpoch = FeedStatusHelper.nowEpochSeconds()
            val tipoff = cached?.tipoffEpoch ?: 0L
            val inActiveWindow = tipoff > 0L &&
                nowEpoch >= tipoff - 5L * 60L &&
                nowEpoch <= tipoff + 18L * 3600L
            if (allowNetwork && (needsLiveFallback || cached == null || inActiveWindow || (emptyBox && needsLiveFallback))) {
                performFetch(forceRefresh = false, generation = generation, showProgress = cached == null)
            } else {
                liveSyncCompleted = true
            }
            maybeStartLivePolling()
        }
    }

    private fun bindHeaderFromIntent() {
        val awayCode = intent.getStringExtra(EXTRA_AWAY_CODE).orEmpty()
        val homeCode = intent.getStringExtra(EXTRA_HOME_CODE).orEmpty()
        val awayName = intent.getStringExtra(EXTRA_AWAY_NAME).orEmpty()
        val homeName = intent.getStringExtra(EXTRA_HOME_NAME).orEmpty()
        val awayLogo = intent.getStringExtra(EXTRA_AWAY_LOGO).orEmpty()
        val homeLogo = intent.getStringExtra(EXTRA_HOME_LOGO).orEmpty()
        val awayScore = intent.getStringExtra(EXTRA_AWAY_SCORE).orEmpty().ifBlank { "0" }
        val homeScore = intent.getStringExtra(EXTRA_HOME_SCORE).orEmpty().ifBlank { "0" }
        val status = intent.getStringExtra(EXTRA_STATUS).orEmpty().ifBlank { "PRE" }
        val statusText = intent.getStringExtra(EXTRA_STATUS_TEXT).orEmpty()
        val venue = intent.getStringExtra(EXTRA_VENUE).orEmpty()

        binding.tvDetailAwayCode.text = awayCode
        binding.tvDetailHomeCode.text = homeCode
        binding.tvDetailAwayName.text = awayName
        binding.tvDetailHomeName.text = homeName
        binding.tvDetailVenue.text = venue
        updateScoreAndStatus(status, statusText, awayScore, homeScore, isStale = false, fromCache = false)
        momentStrip?.reset()
        loadHeaderLogos(awayCode, awayLogo, homeCode, homeLogo)
    }

    private fun requestFetch(
        forceRefresh: Boolean = false,
        generation: Int = loadGeneration,
        showProgress: Boolean = true
    ) {
        if (eventId.isEmpty() || !::binding.isInitialized) return
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            performFetch(forceRefresh, generation, showProgress)
            maybeStartLivePolling()
        }
    }

    private suspend fun performFetch(
        forceRefresh: Boolean,
        generation: Int,
        showProgress: Boolean
    ) {
        if (eventId.isEmpty() || !::binding.isInitialized) return
        if (!forceRefresh) {
            val elapsed = SystemClock.elapsedRealtime() - lastFetchElapsedMs
            if (lastFetchElapsedMs > 0L && elapsed < LIVE_FETCH_DEBOUNCE_MS && latestDetail != null) {
                return
            }
        }
        fetchMutex.withLock {
            if (generation != loadGeneration || isFinishing || isDestroyed) return
            if (!forceRefresh) {
                val elapsed = SystemClock.elapsedRealtime() - lastFetchElapsedMs
                if (lastFetchElapsedMs > 0L && elapsed < LIVE_FETCH_DEBOUNCE_MS && latestDetail != null) {
                    return
                }
            }
            if (showProgress) {
                binding.progressDetail.visibility = View.VISIBLE
                binding.btnDetailRefresh.isEnabled = false
            }
            try {
                val detail = NbaRepository.fetchGameDetail(
                    this@MatchDetailActivity,
                    eventId,
                    forceRefresh = forceRefresh
                )
                lastFetchElapsedMs = SystemClock.elapsedRealtime()
                if (generation != loadGeneration || isFinishing || isDestroyed) return
                if (detail != null) {
                    applyDetail(detail, generation)
                    liveSyncCompleted = true
                    if (forceRefresh) {
                        supportFragmentManager.fragments
                            .filterIsInstance<NbaMatchStandingsFragment>()
                            .forEach { it.refreshFromHost(preferEspn = true) }
                    }
                    if (forceRefresh && detail.isLiveOverride) {
                        withContext(Dispatchers.IO) {
                            com.pambayun.nbawidget.widget.WidgetRenderer.updateAllWidgets(
                                this@MatchDetailActivity,
                                forceRefresh = true
                            )
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the last rendered snapshot if the refresh fails.
            } finally {
                if (generation == loadGeneration && ::binding.isInitialized && !isDestroyed) {
                    binding.progressDetail.visibility = View.GONE
                    binding.btnDetailRefresh.isEnabled = true
                }
            }
        }
    }

    private fun maybeStartLivePolling() {
        if (eventId.isEmpty() || isFinishing || isDestroyed) return
        val status = FeedStatusHelper.normalizeStatus(
            latestDetail?.status ?: intent.getStringExtra(EXTRA_STATUS).orEmpty()
        )
        val launchLive = FeedStatusHelper.normalizeStatus(intent.getStringExtra(EXTRA_STATUS).orEmpty()) ==
            FeedStatusHelper.STATUS_LIVE
        val tipoff = latestDetail?.tipoffEpoch ?: 0L
        val pastTipoff = tipoff > 0L && FeedStatusHelper.nowEpochSeconds() >= tipoff
        val shouldPoll = status == FeedStatusHelper.STATUS_LIVE || launchLive ||
            (latestDetail?.hasBoxScorePlayers() != true && pastTipoff)
        if (!shouldPoll) {
            livePollJob?.cancel()
            livePollJob = null
            return
        }
        if (livePollJob?.isActive == true) return
        livePollJob = lifecycleScope.launch {
            while (isActive) {
                delay(LIVE_POLL_INTERVAL_MS)
                if (isFinishing || isDestroyed) break
                val currentStatus = FeedStatusHelper.normalizeStatus(latestDetail?.status.orEmpty())
                if (currentStatus == FeedStatusHelper.STATUS_FINAL) break
                performFetch(
                    forceRefresh = false,
                    generation = loadGeneration,
                    showProgress = false
                )
            }
        }
    }

    private fun attachTabHaptic(tabLayout: TabLayout) {
        var skipInitial = true
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (skipInitial) {
                    skipInitial = false
                    return
                }
                HapticTick.light(tabLayout)
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
    }

    override fun finish() {
        cancelMatchJobs()
        MatchDetailExitHelper.prepareExit(
            this,
            if (::binding.isInitialized) binding.detailRoot else null
        )
        super.finish()
        MatchDetailExitHelper.applyCloseTransition(this)
    }

    private suspend fun applyDetail(detail: GameDetail, generation: Int) {
        val signature = withContext(Dispatchers.Default) { detailSignature(detail) }
        if (generation != loadGeneration || isFinishing || isDestroyed || !::binding.isInitialized) {
            return
        }
        applyDetailUi(detail, signature)
    }

    private fun applyDetailUi(detail: GameDetail, signature: String) {
        if (signature == lastAppliedSignature && latestDetail?.eventId == detail.eventId) {
            momentStrip?.bindNba(detail)
            return
        }
        lastAppliedSignature = signature
        latestDetail = detail
        binding.tvDetailAwayCode.text = detail.away.code
        binding.tvDetailHomeCode.text = detail.home.code
        binding.tvDetailAwayName.text = detail.away.name
        binding.tvDetailHomeName.text = detail.home.name
        binding.tvDetailVenue.text = detail.venue

        val freshness = com.pambayun.nbawidget.data.FeedStatusHelper.evaluateMatchFreshness(
            rawStatus = detail.status,
            startEpoch = detail.tipoffEpoch,
            feedUpdatedAtEpoch = detail.updatedAtEpoch,
            explicitFeedStale = detail.stale,
            fromCache = detail.fromCache,
            isBasketball = true
        )
        updateScoreAndStatus(
            freshness.normalizedStatus,
            detail.statusText.ifBlank { detail.tipoffWib },
            detail.away.score,
            detail.home.score,
            isStale = freshness.isStale,
            fromCache = detail.fromCache
        )

        val feedTs = com.pambayun.nbawidget.data.FeedStatusHelper.formatFeedTimestampWib(
            detail.updatedAt,
            detail.updatedAtEpoch,
            compact = false
        )
        when {
            detail.fromCache && freshness.isStale -> {
                binding.tvDetailCacheNotice.visibility = View.VISIBLE
                binding.tvDetailCacheNotice.text = if (feedTs.isNotBlank()) {
                    "Cache lama (update $feedTs) • belum ada pembaruan feed"
                } else {
                    "Menampilkan cache lama • belum ada pembaruan feed"
                }
            }
            freshness.isStale -> {
                binding.tvDetailCacheNotice.visibility = View.VISIBLE
                binding.tvDetailCacheNotice.text = if (feedTs.isNotBlank()) {
                    "Data feed stale (update $feedTs) • ketuk refresh untuk cek ulang"
                } else {
                    "Data feed belum diperbarui sejak tipoff"
                }
            }
            detail.fromCache -> {
                binding.tvDetailCacheNotice.visibility = View.VISIBLE
                binding.tvDetailCacheNotice.text = if (feedTs.isNotBlank()) {
                    "Cache offline • Update $feedTs"
                } else {
                    getString(R.string.offline_cache_notice)
                }
            }
            detail.isLiveOverride -> {
                binding.tvDetailCacheNotice.visibility = View.VISIBLE
                binding.tvDetailCacheNotice.text = if (feedTs.isNotBlank()) {
                    "Skor live diperbarui langsung dari ESPN ($feedTs)"
                } else {
                    "Skor live diperbarui langsung dari ESPN"
                }
            }
            else -> binding.tvDetailCacheNotice.visibility = View.GONE
        }

        loadHeaderLogos(detail.away.code, detail.away.logo, detail.home.code, detail.home.logo)
        notifyVisibleFragments(detail)
        momentStrip?.bindNba(detail)
    }

    private fun notifyVisibleFragments(detail: GameDetail) {
        val current = if (::binding.isInitialized) binding.viewPager.currentItem else 0
        supportFragmentManager.fragments.forEach { fragment ->
            if (fragment is MatchDetailListener && fragment.isAdded && fragment.view != null) {
                val position = fragmentPosition(fragment)
                if (fragment.isResumed || fragment.isVisible || position == current) {
                    fragment.onGameDetailUpdated(detail)
                }
            }
        }
    }

    private fun fragmentPosition(fragment: Fragment): Int {
        return when (fragment) {
            is TeamStatsFragment -> 0
            is BoxScoreFragment -> 1
            is PlayByPlayFragment -> 2
            is OddsFragment -> 3
            is NbaMatchStandingsFragment -> 4
            else -> -1
        }
    }

    private fun loadHeaderLogos(
        awayCode: String,
        awayLogo: String,
        homeCode: String,
        homeLogo: String
    ) {
        logoJob?.cancel()
        logoJob = lifecycleScope.launch {
            NbaRepository.loadOrFetchLogoBitmap(this@MatchDetailActivity, awayCode, awayLogo)
                ?.let { binding.ivDetailAwayLogo.setImageBitmap(it) }
            NbaRepository.loadOrFetchLogoBitmap(this@MatchDetailActivity, homeCode, homeLogo)
                ?.let { binding.ivDetailHomeLogo.setImageBitmap(it) }
        }
    }

    private fun detailSignature(detail: GameDetail): String {
        return listOf(
            detail.eventId,
            detail.status,
            detail.statusText,
            detail.home.score,
            detail.away.score,
            detail.updatedAtEpoch.toString(),
            detail.liveOverrideEpoch.toString(),
            detail.homeBoxScore.size.toString(),
            detail.awayBoxScore.size.toString(),
            detail.boxScoreFingerprint(),
            detail.playByPlay.size.toString(),
            detail.boxScoreParseFailed.toString()
        ).joinToString("|")
    }

    private fun updateScoreAndStatus(
        status: String,
        statusText: String,
        awayScore: String,
        homeScore: String,
        isStale: Boolean,
        fromCache: Boolean
    ) {
        when (com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(status)) {
            com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_LIVE -> {
                binding.tvDetailScore.text = "$awayScore - $homeScore"
                if (isStale) {
                    val prefix = if (fromCache) "CACHE" else "STALE"
                    binding.tvDetailStatus.text = if (statusText.isNotBlank()) "$prefix • $statusText" else prefix
                    binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_stale)
                } else {
                    binding.tvDetailStatus.text = if (statusText.isNotBlank()) "LIVE • $statusText" else "LIVE"
                    binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_live)
                }
            }
            com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_FINAL -> {
                binding.tvDetailScore.text = "$awayScore - $homeScore"
                binding.tvDetailStatus.text = "FINAL"
                binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_final)
            }
            else -> {
                binding.tvDetailScore.text = "VS"
                binding.tvDetailStatus.text = if (isStale) {
                    "CACHE • ${statusText.ifBlank { "PRE" }}"
                } else {
                    statusText.ifBlank { "PRE" }
                }
                binding.tvDetailStatus.setBackgroundResource(
                    if (isStale) R.drawable.widget_badge_stale else R.drawable.widget_badge_pre
                )
            }
        }
    }

    private class DetailPagerAdapter(activity: AppCompatActivity) : FragmentStateAdapter(activity) {
        override fun getItemCount(): Int = 5
        override fun createFragment(position: Int): Fragment {
            return when (position) {
                0 -> TeamStatsFragment()
                1 -> BoxScoreFragment()
                2 -> PlayByPlayFragment()
                3 -> OddsFragment()
                else -> NbaMatchStandingsFragment()
            }
        }
    }

    companion object {
        const val EXTRA_EVENT_ID = "extra_event_id"
        const val EXTRA_AWAY_CODE = "extra_away_code"
        const val EXTRA_AWAY_NAME = "extra_away_name"
        const val EXTRA_AWAY_LOGO = "extra_away_logo"
        const val EXTRA_AWAY_SCORE = "extra_away_score"
        const val EXTRA_HOME_CODE = "extra_home_code"
        const val EXTRA_HOME_NAME = "extra_home_name"
        const val EXTRA_HOME_LOGO = "extra_home_logo"
        const val EXTRA_HOME_SCORE = "extra_home_score"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_STATUS_TEXT = "extra_status_text"
        const val EXTRA_VENUE = "extra_venue"
        const val EXTRA_DEFAULT_TAB = "extra_default_tab"
        private const val LIVE_POLL_INTERVAL_MS = 12_000L
        private const val LIVE_FETCH_DEBOUNCE_MS = 8_000L
    }
}
