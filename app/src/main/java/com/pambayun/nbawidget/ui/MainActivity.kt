package com.pambayun.nbawidget.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.ScheduleGame
import com.pambayun.nbawidget.databinding.ActivityMainBinding
import com.pambayun.nbawidget.widget.WidgetRenderer
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var currentFeed: ScheduleFeed? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.etFavorites.setText(NbaPreferences.getFavoriteTeamsCsv(this))

        binding.btnSaveFavorites.setOnClickListener {
            val saved = NbaPreferences.saveFavoriteTeamsCsv(this, binding.etFavorites.text?.toString().orEmpty())
            binding.etFavorites.setText(saved.sorted().joinToString(","))
            WidgetRenderer.updateAllWidgets(this, currentFeed)
            renderGames(currentFeed)
            Toast.makeText(this, "Tim favorit disimpan: ${saved.sorted().joinToString(", ")}", Toast.LENGTH_SHORT).show()
        }

        binding.btnSync.setOnClickListener { refreshFeed() }
        binding.swipeRefresh.setOnRefreshListener { refreshFeed() }

        // Show cached data instantly first
        val cached = NbaRepository.loadCachedSchedule(this)
        if (cached != null) {
            currentFeed = cached
            renderGames(cached)
        }
        refreshFeed()
    }

    private fun refreshFeed() {
        binding.swipeRefresh.isRefreshing = true
        lifecycleScope.launch {
            val feed = NbaRepository.fetchSchedule(this@MainActivity)
            binding.swipeRefresh.isRefreshing = false
            if (feed != null) {
                currentFeed = feed
                renderGames(feed)
                WidgetRenderer.updateAllWidgets(this@MainActivity, feed)
            } else {
                binding.tvLastUpdated.text = "Gagal memuat feed. Periksa koneksi internet."
            }
        }
    }

    private fun renderGames(feed: ScheduleFeed?) {
        val container = binding.containerGames
        container.removeAllViews()

        if (feed == null || feed.games.isEmpty()) {
            binding.tvOfflineNotice.visibility = View.VISIBLE
            binding.tvOfflineNotice.text = "Belum ada data pertandingan. Tarik ke bawah untuk refresh."
            return
        }

        binding.tvLastUpdated.text = if (feed.updatedAt.isNotBlank()) {
            "Update: ${feed.updatedAt.replace("T", " ").take(16)} WIB"
        } else {
            "WIB • Feed siap"
        }
        binding.tvOfflineNotice.visibility = if (feed.fromCache) View.VISIBLE else View.GONE

        val favorites = NbaPreferences.getFavoriteTeams(this)
        val green = ContextCompat.getColor(this, R.color.accent_favorite_green)
        val primary = ContextCompat.getColor(this, R.color.text_primary)
        val inflater = LayoutInflater.from(this)

        feed.games.forEach { game ->
            val view = inflater.inflate(R.layout.item_schedule_card, container, false)
            bindGameCard(view, game, favorites, green, primary)
            container.addView(view)
        }
    }

    private fun bindGameCard(
        view: View,
        game: ScheduleGame,
        favorites: Set<String>,
        green: Int,
        primary: Int
    ) {
        val root = view.findViewById<LinearLayout>(R.id.card_root)
        val favStar = view.findViewById<ImageView>(R.id.iv_fav_star)
        val awayLogo = view.findViewById<ImageView>(R.id.iv_away_logo)
        val homeLogo = view.findViewById<ImageView>(R.id.iv_home_logo)
        val awayCode = view.findViewById<TextView>(R.id.tv_away_code)
        val homeCode = view.findViewById<TextView>(R.id.tv_home_code)
        val awayRecord = view.findViewById<TextView>(R.id.tv_away_record)
        val homeRecord = view.findViewById<TextView>(R.id.tv_home_record)
        val awayScore = view.findViewById<TextView>(R.id.tv_away_score)
        val homeScore = view.findViewById<TextView>(R.id.tv_home_score)
        val statusBadge = view.findViewById<TextView>(R.id.tv_status_badge)
        val venue = view.findViewById<TextView>(R.id.tv_venue)

        val isAwayFav = favorites.contains(game.away.code.uppercase())
        val isHomeFav = favorites.contains(game.home.code.uppercase())
        val isFav = isAwayFav || isHomeFav

        root.setBackgroundResource(
            if (isFav) R.drawable.widget_pill_favorite else R.drawable.widget_pill_normal
        )
        favStar.visibility = if (isFav) View.VISIBLE else View.GONE

        awayCode.text = game.away.code
        homeCode.text = game.home.code
        awayCode.setTextColor(if (isAwayFav) green else primary)
        homeCode.setTextColor(if (isHomeFav) green else primary)
        awayRecord.text = game.away.record
        homeRecord.text = game.home.record
        venue.text = game.venue

        when (game.status.uppercase()) {
            "LIVE" -> {
                awayScore.visibility = View.VISIBLE
                homeScore.visibility = View.VISIBLE
                awayScore.text = game.away.score
                homeScore.text = game.home.score
                statusBadge.text = if (game.statusText.isNotBlank()) "LIVE • ${game.statusText}" else "LIVE"
                statusBadge.setBackgroundResource(R.drawable.widget_badge_live)
            }
            "FINAL" -> {
                awayScore.visibility = View.VISIBLE
                homeScore.visibility = View.VISIBLE
                awayScore.text = game.away.score
                homeScore.text = game.home.score
                statusBadge.text = "FINAL"
                statusBadge.setBackgroundResource(R.drawable.widget_badge_final)
            }
            else -> {
                awayScore.visibility = View.GONE
                homeScore.visibility = View.GONE
                statusBadge.text = game.tipoffWib.ifBlank { game.statusText }
                statusBadge.setBackgroundResource(R.drawable.widget_badge_pre)
            }
        }

        lifecycleScope.launch {
            NbaRepository.loadOrFetchLogoBitmap(this@MainActivity, game.away.code, game.away.logo)
                ?.let { awayLogo.setImageBitmap(it) }
            NbaRepository.loadOrFetchLogoBitmap(this@MainActivity, game.home.code, game.home.logo)
                ?.let { homeLogo.setImageBitmap(it) }
        }

        root.setOnClickListener {
            val intent = Intent(this, MatchDetailActivity::class.java).apply {
                putExtra(MatchDetailActivity.EXTRA_EVENT_ID, game.eventId)
                putExtra(MatchDetailActivity.EXTRA_AWAY_CODE, game.away.code)
                putExtra(MatchDetailActivity.EXTRA_AWAY_NAME, game.away.name)
                putExtra(MatchDetailActivity.EXTRA_AWAY_LOGO, game.away.logo)
                putExtra(MatchDetailActivity.EXTRA_AWAY_SCORE, game.away.score)
                putExtra(MatchDetailActivity.EXTRA_HOME_CODE, game.home.code)
                putExtra(MatchDetailActivity.EXTRA_HOME_NAME, game.home.name)
                putExtra(MatchDetailActivity.EXTRA_HOME_LOGO, game.home.logo)
                putExtra(MatchDetailActivity.EXTRA_HOME_SCORE, game.home.score)
                putExtra(MatchDetailActivity.EXTRA_STATUS, game.status)
                putExtra(MatchDetailActivity.EXTRA_STATUS_TEXT, game.statusText)
                putExtra(MatchDetailActivity.EXTRA_VENUE, game.venue)
            }
            startActivity(intent)
        }
    }
}
