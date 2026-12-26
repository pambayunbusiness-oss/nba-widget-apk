package com.pambayun.nbawidget.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.data.SeasonResultsFeed
import com.pambayun.nbawidget.databinding.FragmentScheduleTabBinding
import com.pambayun.nbawidget.widget.WidgetRenderer

class ScheduleTabFragment : Fragment(), MainDataListener {

    private var _binding: FragmentScheduleTabBinding? = null
    private val binding get() = _binding!!
    private var suppressChipCallback = false
    private var suppressOpacityCallback = false
    private var showFavoritesOnly = false
    private lateinit var adapter: ScheduleGroupedAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentScheduleTabBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()

        adapter = ScheduleGroupedAdapter(viewLifecycleOwner.lifecycleScope) {
            (activity as? MainActivity)?.notifyPreferencesUpdated()
        }
        binding.rvSchedule.layoutManager = LinearLayoutManager(ctx)
        binding.rvSchedule.adapter = adapter
        binding.rvSchedule.setHasFixedSize(true)
        binding.rvSchedule.itemAnimator = null

        showFavoritesOnly = NbaPreferences.isScheduleFavoritesOnly(ctx)
        syncFavoritesUi()
        syncScheduleFilterChips()
        syncRowCountChip(NbaPreferences.getWidgetRowCount(ctx))
        buildColorPresetSwatches()
        syncWidgetStyleUi()

        binding.chipScheduleAll.setOnClickListener {
            showFavoritesOnly = false
            NbaPreferences.saveScheduleFavoritesOnly(requireContext(), false)
            syncScheduleFilterChips()
            renderGames((activity as? MainActivity)?.scheduleFeed)
        }
        binding.chipScheduleFavorites.setOnClickListener {
            showFavoritesOnly = true
            NbaPreferences.saveScheduleFavoritesOnly(requireContext(), true)
            syncScheduleFilterChips()
            renderGames((activity as? MainActivity)?.scheduleFeed)
        }

        binding.btnToggleSettings.setOnClickListener {
            val showing = binding.panelSettings.visibility == View.VISIBLE
            binding.panelSettings.visibility = if (showing) View.GONE else View.VISIBLE
            binding.btnToggleSettings.text = if (showing) "Atur Widget ▾" else "Tutup ▴"
            if (!showing) {
                syncWidgetStyleUi()
            }
        }

        binding.btnSaveFavorites.setOnClickListener {
            val saved = NbaPreferences.saveFavoriteTeamsCsv(
                requireContext(),
                binding.etFavorites.text?.toString().orEmpty()
            )
            syncFavoritesUi()
            (activity as? MainActivity)?.notifyPreferencesUpdated()
            val msg = if (saved.isEmpty()) {
                "Tim favorit dikosongkan"
            } else {
                "Tim favorit disimpan: ${saved.sorted().joinToString(", ")}"
            }
            Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
        }

        binding.seekWidgetOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppressOpacityCallback || !fromUser) return
                val c = context ?: return
                NbaPreferences.saveWidgetOpacity(c, progress)
                updateWidgetPreview(c)
                syncOpacityChips(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val c = context ?: return
                WidgetRenderer.updateAllWidgets(c, (activity as? MainActivity)?.scheduleFeed)
                com.pambayun.nbawidget.widget.FootballWidgetRenderer.updateAllFootballWidgets(c)
            }
        })

        binding.chipGroupOpacity.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressOpacityCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val c = context ?: return@setOnCheckedStateChangeListener
            val pct = when (checkedIds.first()) {
                R.id.chip_opacity_0 -> 0
                R.id.chip_opacity_25 -> 25
                R.id.chip_opacity_50 -> 50
                R.id.chip_opacity_75 -> 75
                R.id.chip_opacity_100 -> 100
                else -> return@setOnCheckedStateChangeListener
            }
            NbaPreferences.saveWidgetOpacity(c, pct)
            syncWidgetStyleUi()
            WidgetRenderer.updateAllWidgets(c, (activity as? MainActivity)?.scheduleFeed)
            com.pambayun.nbawidget.widget.FootballWidgetRenderer.updateAllFootballWidgets(c)
        }

        binding.chipGroupRows.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressChipCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val count = when (checkedIds.first()) {
                R.id.chip_rows_5 -> 5
                R.id.chip_rows_7 -> 7
                R.id.chip_rows_10 -> 10
                R.id.chip_rows_15 -> 15
                else -> 3
            }
            NbaPreferences.saveWidgetRowCount(requireContext(), count)
            (activity as? MainActivity)?.notifyPreferencesUpdated()
            Toast.makeText(
                requireContext(),
                "Widget disetel ke $count pertandingan",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.swipeSchedule.setOnRefreshListener {
            (activity as? MainActivity)?.refreshAll(forceRefresh = true) {
                _binding?.swipeSchedule?.isRefreshing = false
            }
        }

        (activity as? MainActivity)?.scheduleFeed?.let { renderGames(it) }
    }

    private fun buildColorPresetSwatches() {
        val ctx = context ?: return
        val container = binding.layoutColorPresets
        container.removeAllViews()
        val selectedHex = NbaPreferences.getWidgetBgColorHex(ctx)
        val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val strokeDim = Color.parseColor("#55FFFFFF")
        val padH = dp(10)
        val padV = dp(6)
        val dotSize = dp(14)

        NbaPreferences.WIDGET_COLOR_PRESETS.forEachIndexed { idx, preset ->
            val isSelected = preset.hex.equals(selectedHex, ignoreCase = true)
            val pill = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(padH, padV, padH, padV)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(if (isSelected) Color.parseColor("#2632F072") else Color.parseColor("#1FFFFFFF"))
                    setStroke(dp(if (isSelected) 2 else 1), if (isSelected) green else strokeDim)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) marginStart = dp(6)
                }
            }

            val swatch = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dotSize, dotSize)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(preset.hex))
                    setStroke(dp(1), Color.parseColor("#99FFFFFF"))
                }
            }

            val label = TextView(ctx).apply {
                text = preset.label
                setTextColor(if (isSelected) green else ContextCompat.getColor(ctx, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                paint.isFakeBoldText = isSelected
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(6)
                }
            }

            pill.addView(swatch)
            pill.addView(label)
            pill.setOnClickListener {
                NbaPreferences.saveWidgetBgColorHex(ctx, preset.hex)
                buildColorPresetSwatches()
                updateWidgetPreview(ctx)
                WidgetRenderer.updateAllWidgets(ctx, (activity as? MainActivity)?.scheduleFeed)
                com.pambayun.nbawidget.widget.FootballWidgetRenderer.updateAllFootballWidgets(ctx)
            }
            container.addView(pill)
        }
    }

    private fun syncWidgetStyleUi() {
        val ctx = context ?: return
        val opacity = NbaPreferences.getWidgetOpacity(ctx)
        suppressOpacityCallback = true
        binding.seekWidgetOpacity.progress = opacity
        syncOpacityChipsInternal(opacity)
        suppressOpacityCallback = false
        updateWidgetPreview(ctx)
    }

    private fun syncOpacityChips(opacity: Int) {
        suppressOpacityCallback = true
        syncOpacityChipsInternal(opacity)
        suppressOpacityCallback = false
    }

    private fun syncOpacityChipsInternal(opacity: Int) {
        val targetId = when (opacity) {
            0 -> R.id.chip_opacity_0
            25 -> R.id.chip_opacity_25
            50 -> R.id.chip_opacity_50
            75 -> R.id.chip_opacity_75
            100 -> R.id.chip_opacity_100
            else -> View.NO_ID
        }
        if (targetId == View.NO_ID) {
            binding.chipGroupOpacity.clearCheck()
        } else {
            binding.chipGroupOpacity.check(targetId)
        }
    }

    private fun updateWidgetPreview(ctx: android.content.Context) {
        val b = _binding ?: return
        val colorHex = NbaPreferences.getWidgetBgColorHex(ctx)
        val opacity = NbaPreferences.getWidgetOpacity(ctx)

        val modeLabel = when {
            opacity == 0 -> "0% (Transparan Penuh)"
            opacity <= 20 -> "$opacity% (Ultra Transparan)"
            opacity <= 55 -> "$opacity% (Kaca Halus)"
            opacity < 100 -> "$opacity% (Gelap)"
            else -> "100% (Solid)"
        }
        b.tvOpacityValue.text = modeLabel
        b.tvPreviewModeBadge.text = if (opacity == 0) "Transparan" else "$opacity%"
        b.ivWidgetPreviewBg.setImageBitmap(
            WidgetRenderer.createBackgroundBitmap(320, 96, colorHex, opacity)
        )

        val normalBg = when {
            opacity <= 20 -> R.drawable.widget_row_transparent
            opacity <= 55 -> R.drawable.widget_row_glass
            else -> R.drawable.widget_row_dark
        }
        val favBg = when {
            opacity <= 20 -> R.drawable.widget_row_favorite_transparent
            opacity <= 55 -> R.drawable.widget_row_favorite_glass
            else -> R.drawable.widget_pill_favorite
        }
        b.previewRowNormal.setBackgroundResource(normalBg)
        b.previewRowFav.setBackgroundResource(favBg)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun syncFavoritesUi() {
        val ctx = context ?: return
        val favs = NbaPreferences.getFavoriteTeams(ctx)
        binding.etFavorites.setText(favs.sorted().joinToString(","))
        binding.tvFavSummary.text = if (favs.isEmpty()) {
            "★ Favorit: belum dipilih (ketuk ★ pada laga)"
        } else {
            "★ Favorit: ${favs.sorted().joinToString(", ")}"
        }
    }

    private fun syncRowCountChip(count: Int) {
        suppressChipCallback = true
        val chipId = when (count) {
            5 -> R.id.chip_rows_5
            7 -> R.id.chip_rows_7
            10 -> R.id.chip_rows_10
            15 -> R.id.chip_rows_15
            else -> R.id.chip_rows_3
        }
        binding.chipGroupRows.check(chipId)
        suppressChipCallback = false
    }

    override fun onScheduleUpdated(feed: ScheduleFeed) {
        if (_binding != null) renderGames(feed)
    }

    override fun onSeasonResultsUpdated(feed: SeasonResultsFeed) {
        // Not used on schedule tab
    }

    override fun onPreferencesChanged() {
        val ctx = context ?: return
        if (_binding != null) {
            syncFavoritesUi()
            syncScheduleFilterChips()
            syncRowCountChip(NbaPreferences.getWidgetRowCount(ctx))
            buildColorPresetSwatches()
            syncWidgetStyleUi()
            renderGames((activity as? MainActivity)?.scheduleFeed)
        }
    }

    private fun syncScheduleFilterChips() {
        val ctx = context ?: return
        val activeColor = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(ctx, R.color.text_secondary)
        binding.chipScheduleAll.setBackgroundResource(
            if (!showFavoritesOnly) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
        )
        binding.chipScheduleAll.setTextColor(if (!showFavoritesOnly) activeColor else inactiveColor)
        binding.chipScheduleFavorites.setBackgroundResource(
            if (showFavoritesOnly) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
        )
        binding.chipScheduleFavorites.setTextColor(if (showFavoritesOnly) activeColor else inactiveColor)
    }

    private fun submitSchedule(games: List<com.pambayun.nbawidget.data.ScheduleGame>) {
        val ctx = context ?: return
        adapter.submit(
            games,
            NbaPreferences.getFavoriteTeams(ctx),
            NbaPreferences.getFavoriteGames(ctx),
            NbaPreferences.getPinnedGames(ctx),
            NbaPreferences.getPinnedTeam(ctx)
        )
    }

    private fun renderGames(feed: ScheduleFeed?) {
        val ctx = context ?: return
        val rowLimit = NbaPreferences.getWidgetRowCount(ctx)
        val sourceGames = feed?.games.orEmpty()
        val visibleGames = if (showFavoritesOnly) {
            sourceGames.filter { game ->
                NbaPreferences.isFavoriteOrPinnedGame(ctx, game.eventId, game.away.code, game.home.code)
            }
        } else {
            sourceGames
        }
        val total = visibleGames.size
        binding.tvScheduleHeader.text = when {
            showFavoritesOnly && sourceGames.isNotEmpty() ->
                "$total laga favorit (WIB) • Widget: $rowLimit terdekat"
            sourceGames.isNotEmpty() ->
                "${sourceGames.size} laga mendatang (WIB) • Widget: $rowLimit terdekat"
            else -> "Semua Jadwal Mendatang (WIB)"
        }

        if (feed == null || sourceGames.isEmpty()) {
            submitSchedule(emptyList())
            binding.rvSchedule.visibility = View.GONE
            binding.tvScheduleEmpty.visibility = View.VISIBLE
            binding.tvScheduleEmpty.text = "Belum ada data jadwal. Tarik ke bawah untuk refresh."
            binding.tvOfflineNotice.visibility = View.GONE
            return
        }

        if (visibleGames.isEmpty()) {
            submitSchedule(emptyList())
            binding.rvSchedule.visibility = View.GONE
            binding.tvScheduleEmpty.visibility = View.VISIBLE
            binding.tvScheduleEmpty.text = "Belum ada laga favorit. Ketuk ★ pada laga atau pin ke widget."
            binding.tvOfflineNotice.visibility = View.GONE
            return
        }

        binding.tvScheduleEmpty.visibility = View.GONE
        binding.rvSchedule.visibility = View.VISIBLE
        val hasLive = feed.games.any {
            com.pambayun.nbawidget.data.FeedStatusHelper.normalizeStatus(it.status) ==
                com.pambayun.nbawidget.data.FeedStatusHelper.STATUS_LIVE
        }
        val isStale = com.pambayun.nbawidget.data.FeedStatusHelper.isFeedStale(
            feed.updatedAtEpoch,
            feed.stale,
            hasLive
        )
        when {
            feed.fromCache && isStale -> {
                binding.tvOfflineNotice.visibility = View.VISIBLE
                binding.tvOfflineNotice.text = "Cache • Stale"
            }
            feed.fromCache -> {
                binding.tvOfflineNotice.visibility = View.VISIBLE
                binding.tvOfflineNotice.text = "Cache offline"
            }
            isStale -> {
                binding.tvOfflineNotice.visibility = View.VISIBLE
                binding.tvOfflineNotice.text = "Feed stale"
            }
            else -> binding.tvOfflineNotice.visibility = View.GONE
        }

        submitSchedule(visibleGames)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
