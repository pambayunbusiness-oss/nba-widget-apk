package com.pambayun.nbawidget.ui

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.google.android.material.tabs.TabLayoutMediator
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.SeasonResultsFeed
import com.pambayun.nbawidget.databinding.ActivityMainBinding
import com.pambayun.nbawidget.widget.WidgetRenderer
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

interface MainDataListener {
    fun onScheduleUpdated(feed: ScheduleFeed)
    fun onSeasonResultsUpdated(feed: SeasonResultsFeed)
    fun onPreferencesChanged()
}

class MainActivity : AppCompatActivity() {

    private enum class SportSection { FOOTBALL, NBA, AMERICAN_FOOTBALL }
    private enum class FootballLeague(val label: String) {
        PREMIER_LEAGUE("Premier League"),
        SERIE_A("Serie A"),
        UCL("UCL"),
        UEL("UEL")
    }

    private lateinit var binding: ActivityMainBinding
    private var activeSport: SportSection = SportSection.NBA
    private var activeFootballLeague: FootballLeague = FootballLeague.PREMIER_LEAGUE

    var scheduleFeed: ScheduleFeed? = null
        private set
    var seasonResultsFeed: SeasonResultsFeed? = null
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySafeArea(this, binding.mainRoot, binding.mainHeader)

        binding.mainViewPager.adapter = MainPagerAdapter(this)
        binding.mainViewPager.offscreenPageLimit = 2

        TabLayoutMediator(binding.mainTabLayout, binding.mainViewPager) { tab, position ->
            tab.text = when (position) {
                0 -> getString(R.string.tab_schedule)
                1 -> getString(R.string.tab_playoff)
                else -> getString(R.string.tab_history)
            }
        }.attach()

        setupSportCapsules()
        setupFootballLeagueCapsules()
        selectSport(SportSection.NBA)

        binding.btnSync.setOnClickListener { refreshAll() }

        // Instant offline cache load
        NbaRepository.loadCachedSchedule(this)?.let {
            scheduleFeed = it
            updateLastUpdatedText(it.updatedAt)
        }
        NbaRepository.loadCachedSeasonResults(this)?.let {
            seasonResultsFeed = it
        }

        refreshAll()
    }

    private fun setupSportCapsules() {
        binding.capsuleFootball.setOnClickListener { selectSport(SportSection.FOOTBALL) }
        binding.capsuleNba.setOnClickListener { selectSport(SportSection.NBA) }
        binding.capsuleAmericanFootball.setOnClickListener { selectSport(SportSection.AMERICAN_FOOTBALL) }
    }

    private fun selectSport(sport: SportSection) {
        activeSport = sport
        val activeColor = ContextCompat.getColor(this, R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)

        fun styleCapsule(root: LinearLayout, icon: ImageView, label: TextView, isActive: Boolean) {
            root.setBackgroundResource(
                if (isActive) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
            )
            val tint = if (isActive) activeColor else inactiveColor
            label.setTextColor(tint)
            ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(tint))
        }

        styleCapsule(
            binding.capsuleFootball,
            binding.ivSportFootball,
            binding.tvSportFootball,
            sport == SportSection.FOOTBALL
        )
        styleCapsule(
            binding.capsuleNba,
            binding.ivSportNba,
            binding.tvSportNba,
            sport == SportSection.NBA
        )
        styleCapsule(
            binding.capsuleAmericanFootball,
            binding.ivSportAmericanFootball,
            binding.tvSportAmericanFootball,
            sport == SportSection.AMERICAN_FOOTBALL
        )

        binding.sectionFootball.visibility = if (sport == SportSection.FOOTBALL) View.VISIBLE else View.GONE
        binding.sectionNba.visibility = if (sport == SportSection.NBA) View.VISIBLE else View.GONE
        binding.sectionAmericanFootball.visibility =
            if (sport == SportSection.AMERICAN_FOOTBALL) View.VISIBLE else View.GONE
    }

    private fun setupFootballLeagueCapsules() {
        binding.leagueEpl.setOnClickListener { selectFootballLeague(FootballLeague.PREMIER_LEAGUE) }
        binding.leagueSerieA.setOnClickListener { selectFootballLeague(FootballLeague.SERIE_A) }
        binding.leagueUcl.setOnClickListener { selectFootballLeague(FootballLeague.UCL) }
        binding.leagueUel.setOnClickListener { selectFootballLeague(FootballLeague.UEL) }
        selectFootballLeague(FootballLeague.PREMIER_LEAGUE)
    }

    private fun selectFootballLeague(league: FootballLeague) {
        activeFootballLeague = league
        val activeColor = ContextCompat.getColor(this, R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)

        val mapping = listOf(
            FootballLeague.PREMIER_LEAGUE to binding.leagueEpl,
            FootballLeague.SERIE_A to binding.leagueSerieA,
            FootballLeague.UCL to binding.leagueUcl,
            FootballLeague.UEL to binding.leagueUel
        )
        mapping.forEach { (item, tv) ->
            val isActive = item == league
            tv.setBackgroundResource(
                if (isActive) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
            )
            tv.setTextColor(if (isActive) activeColor else inactiveColor)
        }
        binding.tvFootballLeagueTitle.text = league.label
    }

    fun refreshAll(onDone: (() -> Unit)? = null) {
        binding.progressMain.visibility = View.VISIBLE
        lifecycleScope.launch {
            val schedDeferred = async { NbaRepository.fetchSchedule(this@MainActivity) }
            val histDeferred = async { NbaRepository.fetchSeasonResults(this@MainActivity) }

            val sched = schedDeferred.await()
            val hist = histDeferred.await()
            binding.progressMain.visibility = View.GONE

            if (sched != null) {
                scheduleFeed = sched
                updateLastUpdatedText(sched.updatedAt)
                WidgetRenderer.updateAllWidgets(this@MainActivity, sched)
                notifyListeners { it.onScheduleUpdated(sched) }
            }
            if (hist != null) {
                seasonResultsFeed = hist
                if (sched == null) updateLastUpdatedText(hist.updatedAt)
                notifyListeners { it.onSeasonResultsUpdated(hist) }
            }
            onDone?.invoke()
        }
    }

    fun notifyPreferencesUpdated() {
        WidgetRenderer.updateAllWidgets(this, scheduleFeed)
        notifyListeners { it.onPreferencesChanged() }
    }

    private fun updateLastUpdatedText(updatedAt: String) {
        binding.tvLastUpdated.text = if (updatedAt.isNotBlank()) {
            "Update: ${updatedAt.replace("T", " ").take(16)} WIB"
        } else {
            "WIB • Feed siap"
        }
    }

    private fun notifyListeners(action: (MainDataListener) -> Unit) {
        supportFragmentManager.fragments.forEach { fragment ->
            if (fragment is MainDataListener && fragment.isAdded) {
                action(fragment)
            }
        }
    }

    private class MainPagerAdapter(activity: AppCompatActivity) : FragmentStateAdapter(activity) {
        override fun getItemCount(): Int = 3
        override fun createFragment(position: Int): Fragment {
            return when (position) {
                0 -> ScheduleTabFragment()
                1 -> PlayoffTabFragment()
                else -> HistoryTabFragment()
            }
        }
    }
}
