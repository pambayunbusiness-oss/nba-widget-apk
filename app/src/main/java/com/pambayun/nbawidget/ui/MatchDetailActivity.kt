package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.google.android.material.tabs.TabLayoutMediator
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.databinding.ActivityMatchDetailBinding
import kotlinx.coroutines.launch

interface MatchDetailListener {
    fun onGameDetailUpdated(detail: GameDetail)
}

class MatchDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMatchDetailBinding
    private var eventId: String = ""
    var latestDetail: GameDetail? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMatchDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySafeArea(this, binding.detailRoot, binding.detailHeader)

        eventId = intent.getStringExtra(EXTRA_EVENT_ID).orEmpty()
        bindHeaderFromIntent()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnDetailRefresh.setOnClickListener { fetchLatestDetail(forceRefresh = true) }

        val adapter = DetailPagerAdapter(this)
        binding.viewPager.adapter = adapter
        binding.viewPager.offscreenPageLimit = 3

        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            tab.text = when (position) {
                0 -> getString(R.string.tab_team_stats)
                1 -> getString(R.string.tab_box_score)
                2 -> getString(R.string.tab_play_by_play)
                else -> getString(R.string.tab_odds)
            }
        }.attach()

        val defaultTab = intent.getIntExtra(EXTRA_DEFAULT_TAB, 0).coerceIn(0, 3)
        if (defaultTab != 0) {
            binding.viewPager.setCurrentItem(defaultTab, false)
        }

        // Load cached JSON immediately for instant offline viewing
        if (eventId.isNotEmpty()) {
            val cached = NbaRepository.loadCachedGameDetail(this, eventId)
            if (cached != null) {
                applyDetail(cached)
            }
            fetchLatestDetail(forceRefresh = false)
        }
    }

    override fun onResume() {
        super.onResume()
        if (eventId.isNotEmpty()) {
            val cached = NbaRepository.loadCachedGameDetail(this, eventId)
            val current = latestDetail
            if (cached != null && (current == null || cached.updatedAtEpoch > current.updatedAtEpoch || (cached.isLiveOverride && cached.liveOverrideEpoch > current.liveOverrideEpoch))) {
                applyDetail(cached)
            }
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

        lifecycleScope.launch {
            NbaRepository.loadOrFetchLogoBitmap(this@MatchDetailActivity, awayCode, awayLogo)
                ?.let { binding.ivDetailAwayLogo.setImageBitmap(it) }
            NbaRepository.loadOrFetchLogoBitmap(this@MatchDetailActivity, homeCode, homeLogo)
                ?.let { binding.ivDetailHomeLogo.setImageBitmap(it) }
        }
    }

    private fun fetchLatestDetail(forceRefresh: Boolean = false) {
        if (eventId.isEmpty()) return
        binding.progressDetail.visibility = View.VISIBLE
        binding.btnDetailRefresh.isEnabled = false
        lifecycleScope.launch {
            try {
                val detail = NbaRepository.fetchGameDetail(
                    this@MatchDetailActivity,
                    eventId,
                    forceRefresh = forceRefresh
                )
                if (detail != null) {
                    applyDetail(detail)
                    if (forceRefresh && detail.isLiveOverride) {
                        com.pambayun.nbawidget.widget.WidgetRenderer.updateAllWidgets(
                            this@MatchDetailActivity,
                            forceRefresh = true
                        )
                        com.pambayun.nbawidget.widget.WidgetRenderer.dispatchAppWidgetUpdate(
                            this@MatchDetailActivity
                        )
                    }
                }
            } finally {
                binding.progressDetail.visibility = View.GONE
                binding.btnDetailRefresh.isEnabled = true
            }
        }
    }

    private fun applyDetail(detail: GameDetail) {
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

        lifecycleScope.launch {
            NbaRepository.loadOrFetchLogoBitmap(this@MatchDetailActivity, detail.away.code, detail.away.logo)
                ?.let { binding.ivDetailAwayLogo.setImageBitmap(it) }
            NbaRepository.loadOrFetchLogoBitmap(this@MatchDetailActivity, detail.home.code, detail.home.logo)
                ?.let { binding.ivDetailHomeLogo.setImageBitmap(it) }
        }

        supportFragmentManager.fragments.forEach { fragment ->
            if (fragment is MatchDetailListener && fragment.isAdded) {
                fragment.onGameDetailUpdated(detail)
            }
        }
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
        override fun getItemCount(): Int = 4
        override fun createFragment(position: Int): Fragment {
            return when (position) {
                0 -> TeamStatsFragment()
                1 -> BoxScoreFragment()
                2 -> PlayByPlayFragment()
                else -> OddsFragment()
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
    }
}
