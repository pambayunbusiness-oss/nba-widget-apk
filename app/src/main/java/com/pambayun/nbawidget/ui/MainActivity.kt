package com.pambayun.nbawidget.ui

import android.content.Intent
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
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.DataSaverMode
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.SeasonResultsFeed
import com.pambayun.nbawidget.databinding.ActivityMainBinding
import com.pambayun.nbawidget.widget.FootballWidgetRenderer
import com.pambayun.nbawidget.widget.WidgetRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface MainDataListener {
    fun onScheduleUpdated(feed: ScheduleFeed)
    fun onSeasonResultsUpdated(feed: SeasonResultsFeed)
    fun onPreferencesChanged()
}

class MainActivity : AppCompatActivity() {

    private enum class SportSection { FOOTBALL, NBA, AMERICAN_FOOTBALL }

    private lateinit var binding: ActivityMainBinding
    private var activeSport: SportSection = SportSection.NBA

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
        attachTabHaptic(binding.mainTabLayout)

        if (savedInstanceState == null) {
            val fragment = FootballSectionFragment().apply {
                arguments = Bundle().apply {
                    putString(FootballSectionFragment.ARG_INITIAL_LEAGUE, intent.getStringExtra(EXTRA_OPEN_LEAGUE))
                }
            }
            supportFragmentManager.beginTransaction()
                .replace(R.id.football_fragment_container, fragment, TAG_FOOTBALL_SECTION)
                .commit()
        }

        setupSportCapsules()
        setupDataSaverToggle()
        handleNavigationIntent(intent)

        binding.btnSync.setOnClickListener {
            HapticTick.light(it)
            refreshAll(forceRefresh = true)
        }

        // Instant offline cache load
        NbaRepository.loadCachedSchedule(this)?.let {
            scheduleFeed = it
            updateHeaderStatusForActiveSport()
        }
        NbaRepository.loadCachedSeasonResults(this)?.let {
            seasonResultsFeed = it
        }

        refreshAll(forceRefresh = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavigationIntent(intent)
    }

    private fun handleNavigationIntent(intent: Intent?) {
        val targetSport = intent?.getStringExtra(EXTRA_OPEN_SPORT)?.lowercase()
        val targetLeague = intent?.getStringExtra(EXTRA_OPEN_LEAGUE)
        if (targetSport == SPORT_FOOTBALL) {
            selectSport(SportSection.FOOTBALL)
            if (!targetLeague.isNullOrBlank()) {
                footballSectionFragment()?.selectLeagueByKey(targetLeague)
            }
        } else if (activeSport != SportSection.FOOTBALL && activeSport != SportSection.AMERICAN_FOOTBALL) {
            selectSport(SportSection.NBA)
        }
    }

    private fun footballSectionFragment(): FootballSectionFragment? {
        return supportFragmentManager.findFragmentByTag(TAG_FOOTBALL_SECTION) as? FootballSectionFragment
    }

    private fun setupSportCapsules() {
        binding.capsuleFootball.setOnClickListener {
            HapticTick.light(it)
            selectSport(SportSection.FOOTBALL)
        }
        binding.capsuleNba.setOnClickListener {
            HapticTick.light(it)
            selectSport(SportSection.NBA)
        }
        binding.capsuleAmericanFootball.setOnClickListener {
            HapticTick.light(it)
            selectSport(SportSection.AMERICAN_FOOTBALL)
        }
    }

    private fun setupDataSaverToggle() {
        binding.switchDataSaver.isChecked = DataSaverMode.isEnabled(this)
        binding.switchDataSaver.setOnCheckedChangeListener { button, isChecked ->
            HapticTick.light(button)
            DataSaverMode.setEnabled(this, isChecked)
            if (isChecked) {
                binding.tvLastUpdated.text = "Mode Hemat Kuota aktif • polling latar dijeda"
            } else {
                refreshAll(forceRefresh = false)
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

        if (sport == SportSection.FOOTBALL) {
            footballSectionFragment()?.syncSharedStyleUi()
        }
        updateHeaderStatusForActiveSport()
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val cached = withContext(Dispatchers.Default) {
                NbaRepository.loadCachedSchedule(this@MainActivity)
            }
            val current = scheduleFeed
            if (cached != null && nbaScheduleSnapshotChanged(current, cached)) {
                scheduleFeed = cached
                notifyListeners { it.onScheduleUpdated(cached) }
            }
            updateHeaderStatusForActiveSport()
        }
    }

    fun refreshHeaderStatus() {
        updateHeaderStatusForActiveSport()
    }

    private fun nbaScheduleSnapshotChanged(current: ScheduleFeed?, merged: ScheduleFeed): Boolean {
        if (current == null) return true
        if (merged.updatedAtEpoch > current.updatedAtEpoch) return true
        if (merged.liveOverrideEpoch > current.liveOverrideEpoch) return true
        fun snapshot(feed: ScheduleFeed): Map<String, String> {
            return (feed.games + feed.playoffs).associate { game ->
                game.eventId to listOf(
                    game.status,
                    game.statusText,
                    game.home.score,
                    game.away.score,
                    game.liveOverrideEpoch.toString(),
                    game.feedUpdatedAtEpoch.toString()
                ).joinToString("|")
            }
        }
        return snapshot(current) != snapshot(merged)
    }

    fun refreshAll(forceRefresh: Boolean = true, onDone: (() -> Unit)? = null) {
        binding.progressMain.visibility = View.VISIBLE
        binding.btnSync.isEnabled = false
        if (forceRefresh) {
            binding.tvLastUpdated.text = "Menyegarkan feed & skor live ESPN..."
            WidgetRenderer.updateAllWidgets(this, scheduleFeed, isSyncing = true, forceRefresh = true)
            FootballWidgetRenderer.updateAllFootballWidgets(this, isSyncing = true, forceRefresh = true)
        }
        lifecycleScope.launch {
            try {
                val schedDeferred = async { NbaRepository.fetchSchedule(this@MainActivity, forceRefresh = forceRefresh) }
                val histDeferred = async { NbaRepository.fetchSeasonResults(this@MainActivity, forceRefresh = forceRefresh) }
                val footballJob = if (forceRefresh || activeSport == SportSection.FOOTBALL) {
                    footballSectionFragment()?.refreshFromParent(
                        forceRefresh = forceRefresh,
                        refreshAllLeagues = forceRefresh
                    )
                } else null

                val fallbackFootballJob = if (forceRefresh && footballJob == null) {
                    async {
                        FootballLeague.values().forEach { league ->
                            runCatching {
                                val fbFeed = FootballRepository.fetchSchedule(
                                    this@MainActivity,
                                    league,
                                    forceRefresh = true
                                )
                                FootballWidgetRenderer.updateLeagueWidgets(
                                    this@MainActivity,
                                    league,
                                    feed = fbFeed,
                                    isSyncing = false,
                                    forceRefresh = true
                                )
                                FootballWidgetRenderer.dispatchLeagueWidgetUpdate(this@MainActivity, league)
                            }
                        }
                    }
                } else null

                val sched = schedDeferred.await()
                val hist = histDeferred.await()

                if (sched != null) {
                    scheduleFeed = sched
                    WidgetRenderer.updateAllWidgets(
                        this@MainActivity,
                        sched,
                        isSyncing = false,
                        forceRefresh = forceRefresh || sched.liveOverrideApplied
                    )
                    if (forceRefresh || sched.liveOverrideApplied) {
                        WidgetRenderer.dispatchAppWidgetUpdate(this@MainActivity)
                    }
                    notifyListeners { it.onScheduleUpdated(sched) }
                } else {
                    WidgetRenderer.updateAllWidgets(this@MainActivity, scheduleFeed, isSyncing = false)
                }

                if (hist != null) {
                    seasonResultsFeed = hist
                    notifyListeners { it.onSeasonResultsUpdated(hist) }
                }

                footballJob?.join()
                fallbackFootballJob?.await()
                if (forceRefresh && footballJob == null && fallbackFootballJob == null) {
                    FootballWidgetRenderer.updateAllFootballWidgets(
                        this@MainActivity,
                        isSyncing = false,
                        forceRefresh = true
                    )
                    FootballWidgetRenderer.dispatchAllLeagueUpdates(this@MainActivity)
                }
                updateHeaderStatusForActiveSport()
            } catch (_: Exception) {
                WidgetRenderer.updateAllWidgets(this@MainActivity, scheduleFeed, isSyncing = false)
                FootballWidgetRenderer.updateAllFootballWidgets(this@MainActivity, isSyncing = false)
                binding.tvLastUpdated.text = "Koneksi lambat • menampilkan cache"
            } finally {
                binding.progressMain.visibility = View.GONE
                binding.btnSync.isEnabled = true
                onDone?.invoke()
            }
        }
    }

    fun notifyPreferencesUpdated() {
        WidgetRenderer.updateAllWidgets(this, scheduleFeed)
        FootballWidgetRenderer.updateAllFootballWidgets(this)
        footballSectionFragment()?.syncSharedStyleUi()
        notifyListeners { it.onPreferencesChanged() }
    }

    fun syncNbaPreferencesSilently() {
        notifyListeners { it.onPreferencesChanged() }
    }

    fun updateHeaderStatusFromFootball(
        leagueName: String,
        updatedAt: String,
        updatedAtEpoch: Long,
        fromCache: Boolean,
        isStale: Boolean,
        isLiveOverride: Boolean = false
    ) {
        if (activeSport != SportSection.FOOTBALL) return
        binding.tvLastUpdated.text = com.pambayun.nbawidget.data.FeedStatusHelper.buildAppHeaderStatus(
            prefix = "$leagueName • ",
            rawUpdatedAt = updatedAt,
            updatedAtEpoch = updatedAtEpoch,
            fromCache = fromCache,
            isStale = isStale,
            isLiveOverride = isLiveOverride
        )
    }

    private fun updateHeaderStatusForActiveSport() {
        if (activeSport == SportSection.FOOTBALL) {
            val fb = footballSectionFragment()?.getActiveHeaderStatus()
            if (fb != null) {
                binding.tvLastUpdated.text = fb
                return
            }
        }
        val sched = scheduleFeed
        if (sched != null) {
            val hasLive = sched.games.any {
                com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(it.status) ==
                    com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_LIVE
            }
            val stale = com.pambayun.nbawidget.data.FeedStatusHelper.isFeedStale(
                sched.updatedAtEpoch,
                sched.stale,
                hasLive
            )
            binding.tvLastUpdated.text = com.pambayun.nbawidget.data.FeedStatusHelper.buildAppHeaderStatus(
                prefix = "Update: ",
                rawUpdatedAt = sched.updatedAt,
                updatedAtEpoch = sched.updatedAtEpoch,
                fromCache = sched.fromCache,
                isStale = stale,
                isLiveOverride = sched.liveOverrideApplied && !sched.fromCache && !stale
            )
        } else {
            val hist = seasonResultsFeed
            if (hist != null) {
                binding.tvLastUpdated.text = com.pambayun.nbawidget.data.FeedStatusHelper.buildAppHeaderStatus(
                    prefix = "Update: ",
                    rawUpdatedAt = hist.updatedAt,
                    updatedAtEpoch = hist.updatedAtEpoch,
                    fromCache = hist.fromCache,
                    isStale = hist.stale
                )
            } else {
                binding.tvLastUpdated.text = "WIB • Menunggu sinkronisasi..."
            }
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

    companion object {
        const val EXTRA_OPEN_SPORT = "extra_open_sport"
        const val EXTRA_OPEN_LEAGUE = "extra_open_league"
        const val SPORT_FOOTBALL = "football"
        private const val TAG_FOOTBALL_SECTION = "football_section_fragment"
    }
}
