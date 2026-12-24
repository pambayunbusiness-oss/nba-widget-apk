package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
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

    private lateinit var binding: ActivityMainBinding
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
