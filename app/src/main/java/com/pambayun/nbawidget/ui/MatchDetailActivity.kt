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
        binding.btnDetailRefresh.setOnClickListener { fetchLatestDetail() }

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
            fetchLatestDetail()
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
        updateScoreAndStatus(status, statusText, awayScore, homeScore)

        lifecycleScope.launch {
            NbaRepository.loadOrFetchLogoBitmap(this@MatchDetailActivity, awayCode, awayLogo)
                ?.let { binding.ivDetailAwayLogo.setImageBitmap(it) }
            NbaRepository.loadOrFetchLogoBitmap(this@MatchDetailActivity, homeCode, homeLogo)
                ?.let { binding.ivDetailHomeLogo.setImageBitmap(it) }
        }
    }

    private fun fetchLatestDetail() {
        if (eventId.isEmpty()) return
        binding.progressDetail.visibility = View.VISIBLE
        lifecycleScope.launch {
            val detail = NbaRepository.fetchGameDetail(this@MatchDetailActivity, eventId)
            binding.progressDetail.visibility = View.GONE
            if (detail != null) {
                applyDetail(detail)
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
        updateScoreAndStatus(
            detail.status,
            detail.statusText.ifBlank { detail.tipoffWib },
            detail.away.score,
            detail.home.score
        )
        binding.tvDetailCacheNotice.visibility = if (detail.fromCache) View.VISIBLE else View.GONE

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
        homeScore: String
    ) {
        when (status.uppercase()) {
            "LIVE" -> {
                binding.tvDetailScore.text = "$awayScore - $homeScore"
                binding.tvDetailStatus.text = if (statusText.isNotBlank()) "LIVE • $statusText" else "LIVE"
                binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_live)
            }
            "FINAL" -> {
                binding.tvDetailScore.text = "$awayScore - $homeScore"
                binding.tvDetailStatus.text = "FINAL"
                binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_final)
            }
            else -> {
                binding.tvDetailScore.text = "VS"
                binding.tvDetailStatus.text = statusText.ifBlank { "PRE" }
                binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_pre)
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
