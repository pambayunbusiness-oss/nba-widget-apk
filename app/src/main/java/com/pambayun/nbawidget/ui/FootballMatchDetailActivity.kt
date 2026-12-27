package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.FootballCompetitionLabels
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.PreparedFootballMatch
import com.pambayun.nbawidget.databinding.ActivityFootballMatchDetailBinding
import com.pambayun.nbawidget.widget.FootballWidgetRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface FootballMatchDetailListener {
    fun onFootballDetailUpdated(detail: FootballGameDetail)
}

class FootballMatchDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFootballMatchDetailBinding
    private var eventId: String = ""
    private var leagueKey: String = FootballLeague.EPL.key

    var latestDetail: FootballGameDetail? = null
        private set

    var latestPrepared: PreparedFootballMatch? = null
        private set

    private var loadJob: Job? = null
    private var loadGeneration: Int = 0
    private var ownsLaunchGuard: Boolean = false
    private var launchKey: String = ""
    private var lastAppliedSignature: String = ""
    private var lastScorerSignature: String = ""
    private var liveSyncCompleted: Boolean = false
    private var momentStrip: MatchMomentStripBinder? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        eventId = intent.getStringExtra(EXTRA_EVENT_ID).orEmpty()
        leagueKey = intent.getStringExtra(EXTRA_LEAGUE_KEY).orEmpty().ifBlank { FootballLeague.EPL.key }
        launchKey = "fb:$eventId"
        if (!MatchDetailLaunchGuard.acceptLaunch(launchKey)) {
            finish()
            return
        }
        ownsLaunchGuard = true
        MatchDetailExitHelper.applyOpenTransition(this)

        binding = ActivityFootballMatchDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySafeArea(this, binding.detailRoot, binding.detailHeader)

        momentStrip = MatchMomentStripBinder(
            this,
            binding.momentStrip.root,
            binding.momentStrip.tvMomentStrip
        )
        bindHeaderFromIntent()

        binding.btnBack.setOnClickListener { finishWithoutAnimation() }
        binding.btnDetailRefresh.setOnClickListener {
            HapticTick.light(it)
            if (loadJob?.isActive == true && binding.btnDetailRefresh.isEnabled.not()) {
                return@setOnClickListener
            }
            cancelMatchJobs()
            fetchLatestDetail(forceRefresh = true, generation = loadGeneration)
        }
        binding.btnShareMatchCard.setOnClickListener {
            HapticTick.light(it)
            val detail = latestDetail
            val prepared = latestPrepared
            MatchCardShare.shareFootball(
                this,
                prepared,
                detail,
                MatchCardShare.FootballShareFallback(
                    leagueName = FootballCompetitionLabels.shareLabel(
                        leagueKey.ifBlank { detail?.leagueKey.orEmpty() },
                        detail?.leagueName?.takeIf { it.isNotBlank() }
                            ?: intent.getStringExtra(EXTRA_LEAGUE_NAME).orEmpty(),
                        detail?.round?.ifBlank { intent.getStringExtra(EXTRA_ROUND).orEmpty() }
                            ?: intent.getStringExtra(EXTRA_ROUND).orEmpty()
                    ),
                    homeCode = detail?.home?.code?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_HOME_CODE).orEmpty(),
                    homeName = detail?.home?.name?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_HOME_NAME).orEmpty(),
                    homeScore = detail?.home?.score?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_HOME_SCORE).orEmpty().ifBlank { "0" },
                    awayCode = detail?.away?.code?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_AWAY_CODE).orEmpty(),
                    awayName = detail?.away?.name?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_AWAY_NAME).orEmpty(),
                    awayScore = detail?.away?.score?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_AWAY_SCORE).orEmpty().ifBlank { "0" },
                    status = detail?.status?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_STATUS).orEmpty(),
                    statusText = detail?.statusText?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_STATUS_TEXT).orEmpty(),
                    venue = detail?.venue?.takeIf { it.isNotBlank() }
                        ?: intent.getStringExtra(EXTRA_VENUE).orEmpty()
                ),
                eventId = eventId.ifBlank { detail?.eventId.orEmpty() },
                leagueKey = leagueKey.ifBlank { detail?.leagueKey.orEmpty() }
            )
        }

        binding.viewPager.adapter = FootballDetailPagerAdapter(this)
        binding.viewPager.offscreenPageLimit = 4

        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            tab.text = when (position) {
                0 -> getString(R.string.tab_lineups)
                1 -> getString(R.string.tab_stats)
                2 -> getString(R.string.tab_odds)
                3 -> getString(R.string.tab_h2h)
                else -> getString(R.string.tab_standings)
            }
        }.attach()
        attachTabHaptic(binding.tabLayout)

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
        leagueKey = intent.getStringExtra(EXTRA_LEAGUE_KEY).orEmpty().ifBlank { FootballLeague.EPL.key }
        launchKey = "fb:$eventId"
        ownsLaunchGuard = MatchDetailLaunchGuard.acceptLaunch(launchKey)
        if (!ownsLaunchGuard) {
            finish()
            return
        }
        latestDetail = null
        latestPrepared = null
        lastAppliedSignature = ""
        lastScorerSignature = ""
        liveSyncCompleted = false
        momentStrip?.reset()
        bindHeaderFromIntent()
        openMatch(allowNetwork = true)
    }

    override fun onResume() {
        super.onResume()
        if (!ownsLaunchGuard || eventId.isEmpty() || loadJob?.isActive == true) return
        val latestStatus = FeedStatusHelper.normalizeStatus(latestPrepared?.detail?.status.orEmpty())
        val launchLive = FeedStatusHelper.normalizeStatus(intent.getStringExtra(EXTRA_STATUS).orEmpty()) ==
            FeedStatusHelper.STATUS_LIVE
        if (latestPrepared == null || latestStatus == FeedStatusHelper.STATUS_LIVE || (launchLive && !liveSyncCompleted)) {
            openMatch(allowNetwork = true)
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
        momentStrip?.cancel()
    }

    private fun openMatch(allowNetwork: Boolean) {
        if (eventId.isEmpty()) return
        val generation = ++loadGeneration
        loadJob?.cancel()
        loadJob = lifecycleScope.launch {
            val cached = FootballRepository.loadPreparedCachedGameDetail(
                this@FootballMatchDetailActivity,
                eventId,
                leagueKeyHint = leagueKey
            )
            if (generation != loadGeneration || isFinishing || isDestroyed) return@launch
            if (cached != null) applyPrepared(cached)

            val cachedStatus = FeedStatusHelper.normalizeStatus(cached?.detail?.status.orEmpty())
            val launchStatus = FeedStatusHelper.normalizeStatus(intent.getStringExtra(EXTRA_STATUS).orEmpty())
            val needsLiveFallback = cachedStatus == FeedStatusHelper.STATUS_LIVE ||
                launchStatus == FeedStatusHelper.STATUS_LIVE
            val missingLocalArchive = cached == null
            if (allowNetwork && (needsLiveFallback || missingLocalArchive)) {
                fetchLatestDetail(forceRefresh = false, generation = generation)
            } else {
                liveSyncCompleted = true
            }
        }
    }

    private fun applyLeagueHeaderLogo(league: FootballLeague, logoUrl: String, logoDarkUrl: String = "") {
        if (league == FootballLeague.UCL) {
            binding.ivDetailLeagueLogo.setImageResource(R.drawable.ic_league_ucl)
            androidx.core.widget.ImageViewCompat.setImageTintList(
                binding.ivDetailLeagueLogo,
                android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
            )
            return
        }
        if (league == FootballLeague.EPL) {
            androidx.core.widget.ImageViewCompat.setImageTintList(binding.ivDetailLeagueLogo, null)
            binding.ivDetailLeagueLogo.setImageResource(R.drawable.ic_league_epl)
            binding.ivDetailLeagueLogo.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            return
        }
        androidx.core.widget.ImageViewCompat.setImageTintList(binding.ivDetailLeagueLogo, null)
        binding.ivDetailLeagueLogo.setImageResource(FootballWidgetRenderer.fallbackLogoResFor(league))

        val darkUrl = logoDarkUrl.ifBlank { league.defaultLogoDarkUrl }
        val useDarkVariant = darkUrl.isNotBlank() && league != FootballLeague.UCL
        val targetUrl = if (useDarkVariant) darkUrl else logoUrl.ifBlank { league.defaultLogoUrl }
        val cacheKey = if (useDarkVariant) "league_dark_${league.key}" else "league_${league.key}"
        val expectedLeague = league

        lifecycleScope.launch {
            val bmp = FootballRepository.loadOrFetchLogoBitmap(
                this@FootballMatchDetailActivity,
                cacheKey,
                targetUrl
            )
            if (bmp != null && !isFinishing && !isDestroyed) {
                val activeLeague = latestDetail?.let { FootballLeague.fromKey(it.leagueKey) }
                    ?: FootballLeague.fromKey(leagueKey)
                if (activeLeague == expectedLeague && expectedLeague != FootballLeague.EPL) {
                    binding.ivDetailLeagueLogo.setImageBitmap(bmp)
                    androidx.core.widget.ImageViewCompat.setImageTintList(binding.ivDetailLeagueLogo, null)
                }
            }
        }
    }

    private fun bindHeaderFromIntent() {
        val league = FootballLeague.fromKey(leagueKey)
        val leagueName = FootballCompetitionLabels.leagueDisplayName(
            leagueKey,
            intent.getStringExtra(EXTRA_LEAGUE_NAME).orEmpty().ifBlank { league.displayName }
        )
        val leagueLogoUrl = intent.getStringExtra(EXTRA_LEAGUE_LOGO).orEmpty().ifBlank { league.defaultLogoUrl }
        val homeCode = intent.getStringExtra(EXTRA_HOME_CODE).orEmpty()
        val homeName = intent.getStringExtra(EXTRA_HOME_NAME).orEmpty()
        val homeLogo = intent.getStringExtra(EXTRA_HOME_LOGO).orEmpty()
        val homeScore = intent.getStringExtra(EXTRA_HOME_SCORE).orEmpty().ifBlank { "0" }
        val awayCode = intent.getStringExtra(EXTRA_AWAY_CODE).orEmpty()
        val awayName = intent.getStringExtra(EXTRA_AWAY_NAME).orEmpty()
        val awayLogo = intent.getStringExtra(EXTRA_AWAY_LOGO).orEmpty()
        val awayScore = intent.getStringExtra(EXTRA_AWAY_SCORE).orEmpty().ifBlank { "0" }
        val status = intent.getStringExtra(EXTRA_STATUS).orEmpty().ifBlank { "PRE" }
        val statusText = intent.getStringExtra(EXTRA_STATUS_TEXT).orEmpty()
        val venue = intent.getStringExtra(EXTRA_VENUE).orEmpty()
        val round = intent.getStringExtra(EXTRA_ROUND).orEmpty()

        binding.tvDetailLeagueName.text = leagueName
        applyLeagueHeaderLogo(league, leagueLogoUrl, league.defaultLogoDarkUrl)
        val roundCaption = FootballCompetitionLabels.roundCaption(round, leagueKey, leagueName)
        binding.tvDetailVenue.text = listOf(roundCaption, venue).filter { it.isNotBlank() }.joinToString(" • ")

        binding.tvDetailHomeCode.text = homeCode
        binding.tvDetailHomeName.text = homeName
        binding.tvDetailAwayCode.text = awayCode
        binding.tvDetailAwayName.text = awayName
        updateScoreAndStatus(status, statusText, homeScore, awayScore, isStale = false, fromCache = false)
        bindGoalScorers(null)
        momentStrip?.reset()

        lifecycleScope.launch {
            FootballRepository.loadOrFetchLogoBitmap(this@FootballMatchDetailActivity, "${league.key}_$homeCode", homeLogo)
                ?.let { binding.ivDetailHomeLogo.setImageBitmap(it) }
            FootballRepository.loadOrFetchLogoBitmap(this@FootballMatchDetailActivity, "${league.key}_$awayCode", awayLogo)
                ?.let { binding.ivDetailAwayLogo.setImageBitmap(it) }
        }
    }

    private fun fetchLatestDetail(forceRefresh: Boolean = false, generation: Int = loadGeneration) {
        if (eventId.isEmpty() || !::binding.isInitialized) return
        binding.progressDetail.visibility = View.VISIBLE
        binding.btnDetailRefresh.isEnabled = false
        loadJob = lifecycleScope.launch {
            try {
                val prepared = FootballRepository.fetchPreparedGameDetail(
                    this@FootballMatchDetailActivity,
                    eventId,
                    forceRefresh = forceRefresh,
                    leagueKeyHint = leagueKey
                )
                if (generation != loadGeneration || isFinishing || isDestroyed) return@launch
                if (prepared != null) {
                    applyPrepared(prepared)
                    liveSyncCompleted = true
                    if (forceRefresh) {
                        supportFragmentManager.fragments
                            .filterIsInstance<FootballMatchStandingsFragment>()
                            .forEach { it.refreshFromHost() }
                    }
                    if (forceRefresh && prepared.detail.isLiveOverride) {
                        val league = FootballLeague.fromKey(prepared.detail.leagueKey)
                        withContext(Dispatchers.IO) {
                            FootballWidgetRenderer.updateLeagueWidgets(
                                this@FootballMatchDetailActivity,
                                league,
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

    private fun applyPrepared(prepared: PreparedFootballMatch) {
        latestPrepared = prepared
        applyDetail(prepared.detail)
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
        momentStrip?.cancel()
        MatchDetailExitHelper.prepareExit(
            this,
            if (::binding.isInitialized) binding.detailRoot else null
        )
        super.finish()
        MatchDetailExitHelper.applyCloseTransition(this)
    }

    private fun finishWithoutAnimation() {
        finish()
    }

    private fun applyDetail(detail: FootballGameDetail) {
        val signature = detailSignature(detail)
        if (signature == lastAppliedSignature && latestDetail?.eventId == detail.eventId) {
            momentStrip?.bindFootball(detail)
            return
        }
        lastAppliedSignature = signature
        latestDetail = detail
        val league = FootballLeague.fromKey(detail.leagueKey)
        binding.tvDetailLeagueName.text = FootballCompetitionLabels.leagueDisplayName(
            detail.leagueKey.ifBlank { leagueKey },
            detail.leagueName.ifBlank { league.displayName },
            detail.round
        )
        applyLeagueHeaderLogo(league, detail.leagueLogoUrl, detail.leagueLogoDarkUrl)
        val roundCaption = FootballCompetitionLabels.roundCaption(
            detail.round,
            detail.leagueKey.ifBlank { leagueKey },
            detail.leagueName
        )
        binding.tvDetailVenue.text = listOf(roundCaption, detail.venue).filter { it.isNotBlank() }.joinToString(" • ")
        binding.tvDetailHomeCode.text = detail.home.code
        binding.tvDetailHomeName.text = detail.home.name
        binding.tvDetailAwayCode.text = detail.away.code
        binding.tvDetailAwayName.text = detail.away.name

        val freshness = com.pambayun.nbawidget.data.FeedStatusHelper.evaluateMatchFreshness(
            rawStatus = detail.status,
            startEpoch = detail.kickoffEpoch,
            feedUpdatedAtEpoch = detail.updatedAtEpoch,
            explicitFeedStale = detail.stale,
            fromCache = detail.fromCache,
            isBasketball = false
        )
        updateScoreAndStatus(
            freshness.normalizedStatus,
            detail.matchClock.ifBlank { detail.statusText.ifBlank { detail.kickoffWib } },
            detail.home.score,
            detail.away.score,
            isStale = freshness.isStale,
            fromCache = detail.fromCache
        )
        bindGoalScorers(detail)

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
                    "Data feed belum diperbarui sejak kickoff"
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

        lifecycleScope.launch {
            FootballRepository.loadOrFetchLogoBitmap(this@FootballMatchDetailActivity, "${league.key}_${detail.home.code}", detail.home.logo)
                ?.let { binding.ivDetailHomeLogo.setImageBitmap(it) }
            FootballRepository.loadOrFetchLogoBitmap(this@FootballMatchDetailActivity, "${league.key}_${detail.away.code}", detail.away.logo)
                ?.let { binding.ivDetailAwayLogo.setImageBitmap(it) }
        }

        supportFragmentManager.fragments.forEach { fragment ->
            if (fragment is FootballMatchDetailListener && fragment.isAdded) {
                fragment.onFootballDetailUpdated(detail)
            }
        }

        momentStrip?.bindFootball(detail)
    }

    private fun bindGoalScorers(detail: FootballGameDetail?) {
        val prepared = latestPrepared?.takeIf { detail != null && it.detail.eventId == detail.eventId }
        val homeLines = prepared?.homeScorerLines.orEmpty()
        val awayLines = prepared?.awayScorerLines.orEmpty()
        val signature = (homeLines + awayLines).joinToString("|") { it.displayText }
        if (signature == lastScorerSignature && detail != null) return
        lastScorerSignature = signature
        renderScorerColumn(binding.llDetailHomeScorers, homeLines)
        renderScorerColumn(binding.llDetailAwayScorers, awayLines)
    }

    private fun detailSignature(detail: FootballGameDetail): String {
        return listOf(
            detail.eventId,
            detail.status,
            detail.statusText,
            detail.matchClock,
            detail.home.score,
            detail.away.score,
            detail.updatedAtEpoch.toString(),
            detail.liveOverrideEpoch.toString(),
            detail.lineups.home?.formation.orEmpty(),
            detail.lineups.away?.formation.orEmpty(),
            detail.goalScorers.joinToString(",") { "${it.team}:${it.playerName}:${it.minute}:${it.ownGoal}:${it.penalty}" },
            detail.lineups.home?.starters.orEmpty().joinToString(",") { it.athleteId.orEmpty() + it.jersey },
            detail.lineups.away?.starters.orEmpty().joinToString(",") { it.athleteId.orEmpty() + it.jersey },
            detail.lineups.home?.substitutes.orEmpty().joinToString(",") { it.athleteId.orEmpty() + it.subbedIn },
            detail.lineups.away?.substitutes.orEmpty().joinToString(",") { it.athleteId.orEmpty() + it.subbedIn },
            detail.homeStats.possession,
            detail.homeStats.shots,
            detail.homeStats.shotsOnTarget,
            detail.homeStats.corners,
            detail.homeStats.fouls,
            detail.homeStats.yellowCards,
            detail.homeStats.redCards,
            detail.homeStats.saves,
            detail.awayStats.possession,
            detail.awayStats.shots,
            detail.awayStats.shotsOnTarget,
            detail.awayStats.corners,
            detail.awayStats.fouls,
            detail.awayStats.yellowCards,
            detail.awayStats.redCards,
            detail.awayStats.saves
        ).joinToString("|")
    }

    private fun renderScorerColumn(
        container: LinearLayout,
        lines: List<com.pambayun.nbawidget.data.FootballGoalScorerLine>
    ) {
        container.removeAllViews()
        if (lines.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        lines.forEach { line ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setPadding(dp(2), dp(1), dp(2), dp(1))
            }
            row.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                    marginEnd = dp(3)
                    gravity = Gravity.CENTER_VERTICAL
                }
                setImageResource(R.drawable.ic_goal_ball_small)
                contentDescription = "Gol"
            })
            row.addView(TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                text = line.displayText
                setTextColor(ContextCompat.getColor(this@FootballMatchDetailActivity, R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
            })
            container.addView(row)
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    private fun updateScoreAndStatus(
        status: String,
        statusText: String,
        homeScore: String,
        awayScore: String,
        isStale: Boolean,
        fromCache: Boolean
    ) {
        when (com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(status)) {
            com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_LIVE -> {
                binding.tvDetailScore.text = "$homeScore - $awayScore"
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
                binding.tvDetailScore.text = "$homeScore - $awayScore"
                binding.tvDetailStatus.text = "FULL TIME"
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

    private class FootballDetailPagerAdapter(activity: AppCompatActivity) : FragmentStateAdapter(activity) {
        override fun getItemCount(): Int = 5
        override fun createFragment(position: Int): Fragment = when (position) {
            0 -> FootballLineupsFragment()
            1 -> FootballStatsFragment()
            2 -> FootballOddsFragment()
            3 -> FootballH2hFragment()
            else -> FootballMatchStandingsFragment()
        }
    }

    companion object {
        const val EXTRA_EVENT_ID = "fb_extra_event_id"
        const val EXTRA_LEAGUE_KEY = "fb_extra_league_key"
        const val EXTRA_LEAGUE_NAME = "fb_extra_league_name"
        const val EXTRA_LEAGUE_LOGO = "fb_extra_league_logo"
        const val EXTRA_HOME_CODE = "fb_extra_home_code"
        const val EXTRA_HOME_NAME = "fb_extra_home_name"
        const val EXTRA_HOME_LOGO = "fb_extra_home_logo"
        const val EXTRA_HOME_SCORE = "fb_extra_home_score"
        const val EXTRA_AWAY_CODE = "fb_extra_away_code"
        const val EXTRA_AWAY_NAME = "fb_extra_away_name"
        const val EXTRA_AWAY_LOGO = "fb_extra_away_logo"
        const val EXTRA_AWAY_SCORE = "fb_extra_away_score"
        const val EXTRA_STATUS = "fb_extra_status"
        const val EXTRA_STATUS_TEXT = "fb_extra_status_text"
        const val EXTRA_VENUE = "fb_extra_venue"
        const val EXTRA_ROUND = "fb_extra_round"
    }
}
