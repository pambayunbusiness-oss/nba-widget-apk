package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.google.android.material.tabs.TabLayoutMediator
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.databinding.ActivityFootballMatchDetailBinding
import com.pambayun.nbawidget.widget.FootballWidgetRenderer
import kotlinx.coroutines.launch
import java.util.Locale

interface FootballMatchDetailListener {
    fun onFootballDetailUpdated(detail: FootballGameDetail)
}

class FootballMatchDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFootballMatchDetailBinding
    private var eventId: String = ""
    private var leagueKey: String = FootballLeague.EPL.key

    var latestDetail: FootballGameDetail? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFootballMatchDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySafeArea(this, binding.detailRoot, binding.detailHeader)

        eventId = intent.getStringExtra(EXTRA_EVENT_ID).orEmpty()
        leagueKey = intent.getStringExtra(EXTRA_LEAGUE_KEY).orEmpty().ifBlank { FootballLeague.EPL.key }

        bindHeaderFromIntent()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnDetailRefresh.setOnClickListener { fetchLatestDetail() }

        binding.viewPager.adapter = FootballDetailPagerAdapter(this)
        binding.viewPager.offscreenPageLimit = 3

        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            tab.text = when (position) {
                0 -> getString(R.string.tab_lineups)
                1 -> getString(R.string.tab_odds)
                2 -> getString(R.string.tab_h2h)
                else -> getString(R.string.tab_standings)
            }
        }.attach()

        if (eventId.isNotEmpty()) {
            FootballRepository.loadCachedGameDetail(this, eventId)?.let { applyDetail(it) }
            fetchLatestDetail()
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
                if (activeLeague == expectedLeague) {
                    binding.ivDetailLeagueLogo.setImageBitmap(bmp)
                    if (expectedLeague == FootballLeague.EPL) {
                        androidx.core.widget.ImageViewCompat.setImageTintList(
                            binding.ivDetailLeagueLogo,
                            android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
                        )
                    } else {
                        androidx.core.widget.ImageViewCompat.setImageTintList(binding.ivDetailLeagueLogo, null)
                    }
                }
            }
        }
    }

    private fun bindHeaderFromIntent() {
        val league = FootballLeague.fromKey(leagueKey)
        val leagueName = intent.getStringExtra(EXTRA_LEAGUE_NAME).orEmpty().ifBlank { league.displayName }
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
        binding.tvDetailVenue.text = listOf(round, venue).filter { it.isNotBlank() }.joinToString(" • ")

        binding.tvDetailHomeCode.text = homeCode
        binding.tvDetailHomeName.text = homeName
        binding.tvDetailAwayCode.text = awayCode
        binding.tvDetailAwayName.text = awayName
        updateScoreAndStatus(status, statusText, homeScore, awayScore)

        lifecycleScope.launch {
            FootballRepository.loadOrFetchLogoBitmap(this@FootballMatchDetailActivity, "${league.key}_$homeCode", homeLogo)
                ?.let { binding.ivDetailHomeLogo.setImageBitmap(it) }
            FootballRepository.loadOrFetchLogoBitmap(this@FootballMatchDetailActivity, "${league.key}_$awayCode", awayLogo)
                ?.let { binding.ivDetailAwayLogo.setImageBitmap(it) }
        }
    }

    private fun fetchLatestDetail() {
        if (eventId.isEmpty()) return
        binding.progressDetail.visibility = View.VISIBLE
        lifecycleScope.launch {
            val detail = FootballRepository.fetchGameDetail(this@FootballMatchDetailActivity, eventId)
            binding.progressDetail.visibility = View.GONE
            if (detail != null) {
                applyDetail(detail)
            }
        }
    }

    private fun applyDetail(detail: FootballGameDetail) {
        latestDetail = detail
        val league = FootballLeague.fromKey(detail.leagueKey)
        binding.tvDetailLeagueName.text = detail.leagueName.ifBlank { league.displayName }
        applyLeagueHeaderLogo(league, detail.leagueLogoUrl, detail.leagueLogoDarkUrl)
        binding.tvDetailVenue.text = listOf(detail.round, detail.venue).filter { it.isNotBlank() }.joinToString(" • ")
        binding.tvDetailHomeCode.text = detail.home.code
        binding.tvDetailHomeName.text = detail.home.name
        binding.tvDetailAwayCode.text = detail.away.code
        binding.tvDetailAwayName.text = detail.away.name
        updateScoreAndStatus(
            detail.status,
            detail.matchClock.ifBlank { detail.statusText.ifBlank { detail.kickoffWib } },
            detail.home.score,
            detail.away.score
        )
        binding.tvDetailCacheNotice.visibility = if (detail.fromCache) View.VISIBLE else View.GONE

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
    }

    private fun updateScoreAndStatus(
        status: String,
        statusText: String,
        homeScore: String,
        awayScore: String
    ) {
        when (status.uppercase(Locale.US)) {
            "LIVE" -> {
                binding.tvDetailScore.text = "$homeScore - $awayScore"
                binding.tvDetailStatus.text = if (statusText.isNotBlank()) "LIVE • $statusText" else "LIVE"
                binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_live)
            }
            "FINAL" -> {
                binding.tvDetailScore.text = "$homeScore - $awayScore"
                binding.tvDetailStatus.text = "FULL TIME"
                binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_final)
            }
            else -> {
                binding.tvDetailScore.text = "VS"
                binding.tvDetailStatus.text = statusText.ifBlank { "PRE" }
                binding.tvDetailStatus.setBackgroundResource(R.drawable.widget_badge_pre)
            }
        }
    }

    private class FootballDetailPagerAdapter(activity: AppCompatActivity) : FragmentStateAdapter(activity) {
        override fun getItemCount(): Int = 4
        override fun createFragment(position: Int): Fragment = when (position) {
            0 -> FootballLineupsFragment()
            1 -> FootballOddsFragment()
            2 -> FootballH2hFragment()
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
