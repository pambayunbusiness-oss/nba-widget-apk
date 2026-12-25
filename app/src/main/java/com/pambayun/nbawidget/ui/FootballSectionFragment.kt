package com.pambayun.nbawidget.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballPreferences
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.FootballScheduleFeed
import com.pambayun.nbawidget.data.FootballStandingsFeed
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.databinding.FragmentFootballSectionBinding
import com.pambayun.nbawidget.widget.FootballWidgetRenderer
import com.pambayun.nbawidget.widget.WidgetRenderer
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

class FootballSectionFragment : Fragment() {

    private enum class CapsuleLeague { EPL, SERIE_A, UCL, UEL }
    private enum class SubTab { SCHEDULE, STANDINGS }

    private var _binding: FragmentFootballSectionBinding? = null
    private val binding get() = _binding!!

    private var activeCapsule: CapsuleLeague = CapsuleLeague.EPL
    private var activeSubTab: SubTab = SubTab.SCHEDULE
    private var showRecentResults: Boolean = false
    private var suppressRowCallback = false
    private var suppressOpacityCallback = false

    private val scheduleCache = mutableMapOf<FootballLeague, FootballScheduleFeed>()
    private val standingsCache = mutableMapOf<FootballLeague, FootballStandingsFeed>()

    private lateinit var scheduleAdapter: FootballScheduleAdapter
    private lateinit var standingsAdapter: FootballStandingsAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFootballSectionBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()

        scheduleAdapter = FootballScheduleAdapter(viewLifecycleOwner.lifecycleScope) {
            onFootballPreferencesChanged()
        }
        binding.rvFootballSchedule.layoutManager = LinearLayoutManager(ctx)
        binding.rvFootballSchedule.adapter = scheduleAdapter

        standingsAdapter = FootballStandingsAdapter(viewLifecycleOwner.lifecycleScope) { code ->
            val nowFav = FootballPreferences.toggleFavoriteClub(requireContext(), code)
            Toast.makeText(
                requireContext(),
                if (nowFav) "★ $code ditambahkan ke favorit" else "$code dihapus dari favorit",
                Toast.LENGTH_SHORT
            ).show()
            onFootballPreferencesChanged()
        }
        binding.rvFootballStandings.layoutManager = LinearLayoutManager(ctx)
        binding.rvFootballStandings.adapter = standingsAdapter

        setupLeagueCapsules()
        setupSubTabs()
        setupScheduleToggle()
        setupWidgetSettings()

        binding.swipeFootballSchedule.setOnRefreshListener {
            refreshActiveLeague { _binding?.swipeFootballSchedule?.isRefreshing = false }
        }
        binding.swipeFootballStandings.setOnRefreshListener {
            refreshActiveLeague { _binding?.swipeFootballStandings?.isRefreshing = false }
        }

        // Load cached league logos for all capsules immediately
        loadAllCapsuleLogos()

        // Honor optional league deep-link from widget tap
        val openKey = arguments?.getString(ARG_INITIAL_LEAGUE)
        val initialCapsule = when (openKey?.lowercase()) {
            FootballLeague.SERIE_A.key -> CapsuleLeague.SERIE_A
            FootballLeague.UCL.key -> CapsuleLeague.UCL
            else -> CapsuleLeague.EPL
        }
        selectCapsule(initialCapsule)
    }

    fun selectLeagueByKey(key: String?) {
        if (_binding == null) return
        val target = when (key?.lowercase()) {
            FootballLeague.SERIE_A.key -> CapsuleLeague.SERIE_A
            FootballLeague.UCL.key -> CapsuleLeague.UCL
            "uel" -> CapsuleLeague.UEL
            else -> CapsuleLeague.EPL
        }
        selectCapsule(target)
    }

    fun refreshFromParent() {
        if (_binding == null) return
        refreshActiveLeague()
    }

    fun syncSharedStyleUi() {
        val ctx = context ?: return
        if (_binding == null) return
        syncFavoritesUi()
        syncRowChip(FootballPreferences.getWidgetRowCount(ctx))
        buildColorSwatches()
        syncOpacityUi()
        renderActiveLeague()
    }

    private fun setupLeagueCapsules() {
        binding.leagueEpl.setOnClickListener { selectCapsule(CapsuleLeague.EPL) }
        binding.leagueSerieA.setOnClickListener { selectCapsule(CapsuleLeague.SERIE_A) }
        binding.leagueUcl.setOnClickListener { selectCapsule(CapsuleLeague.UCL) }
        binding.leagueUel.setOnClickListener { selectCapsule(CapsuleLeague.UEL) }
    }

    private fun setupSubTabs() {
        binding.btnFootballTabSchedule.setOnClickListener {
            activeSubTab = SubTab.SCHEDULE
            styleSubTabs()
        }
        binding.btnFootballTabStandings.setOnClickListener {
            activeSubTab = SubTab.STANDINGS
            styleSubTabs()
        }
    }

    private fun setupScheduleToggle() {
        binding.chipFbUpcoming.setOnClickListener {
            showRecentResults = false
            styleScheduleToggle()
            renderSchedule()
        }
        binding.chipFbRecent.setOnClickListener {
            showRecentResults = true
            styleScheduleToggle()
            renderSchedule()
        }
    }

    private fun setupWidgetSettings() {
        val ctx = requireContext()
        syncFavoritesUi()
        syncRowChip(FootballPreferences.getWidgetRowCount(ctx))
        buildColorSwatches()
        syncOpacityUi()

        binding.btnFootballWidgetSettings.setOnClickListener {
            val showing = binding.panelFootballSettings.visibility == View.VISIBLE
            binding.panelFootballSettings.visibility = if (showing) View.GONE else View.VISIBLE
            binding.btnFootballWidgetSettings.text = if (showing) "Atur Widget ▾" else "Tutup ▴"
            if (!showing) {
                syncSharedStyleUi()
            }
        }

        binding.btnSaveFootballFavorites.setOnClickListener {
            val saved = FootballPreferences.saveFavoriteClubsCsv(
                requireContext(),
                binding.etFootballFavorites.text?.toString().orEmpty()
            )
            onFootballPreferencesChanged()
            val msg = if (saved.isEmpty()) {
                "Klub favorit dikosongkan"
            } else {
                "Klub favorit disimpan: ${saved.sorted().joinToString(", ")}"
            }
            Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
        }

        binding.chipGroupFbRows.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressRowCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val count = when (checkedIds.first()) {
                R.id.chip_fb_rows_5 -> 5
                R.id.chip_fb_rows_7 -> 7
                R.id.chip_fb_rows_10 -> 10
                R.id.chip_fb_rows_15 -> 15
                else -> 3
            }
            FootballPreferences.saveWidgetRowCount(requireContext(), count)
            notifyAllWidgetsAndParent()
            Toast.makeText(requireContext(), "Widget disetel ke $count laga", Toast.LENGTH_SHORT).show()
        }

        binding.seekFbOpacity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (suppressOpacityCallback || !fromUser) return
                val c = context ?: return
                FootballPreferences.saveWidgetOpacity(c, progress)
                updatePreview(c)
                syncOpacityChips(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                notifyAllWidgetsAndParent()
            }
        })

        binding.chipGroupFbOpacity.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressOpacityCallback || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val c = context ?: return@setOnCheckedStateChangeListener
            val pct = when (checkedIds.first()) {
                R.id.chip_fb_opacity_0 -> 0
                R.id.chip_fb_opacity_25 -> 25
                R.id.chip_fb_opacity_50 -> 50
                R.id.chip_fb_opacity_75 -> 75
                R.id.chip_fb_opacity_100 -> 100
                else -> return@setOnCheckedStateChangeListener
            }
            FootballPreferences.saveWidgetOpacity(c, pct)
            syncOpacityUi()
            notifyAllWidgetsAndParent()
        }
    }

    private fun onFootballPreferencesChanged() {
        syncFavoritesUi()
        FootballWidgetRenderer.updateAllFootballWidgets(requireContext())
        renderActiveLeague()
    }

    private fun notifyAllWidgetsAndParent() {
        val ctx = context ?: return
        FootballWidgetRenderer.updateAllFootballWidgets(ctx)
        WidgetRenderer.updateAllWidgets(ctx, (activity as? MainActivity)?.scheduleFeed)
        (activity as? MainActivity)?.syncNbaPreferencesSilently()
    }

    private fun selectCapsule(capsule: CapsuleLeague) {
        activeCapsule = capsule
        val activeColor = ContextCompat.getColor(requireContext(), R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(requireContext(), R.color.text_secondary)

        val items = listOf(
            Triple(CapsuleLeague.EPL, binding.leagueEpl, binding.tvCapsuleEpl),
            Triple(CapsuleLeague.SERIE_A, binding.leagueSerieA, binding.tvCapsuleSeriea),
            Triple(CapsuleLeague.UCL, binding.leagueUcl, binding.tvCapsuleUcl),
            Triple(CapsuleLeague.UEL, binding.leagueUel, binding.tvCapsuleUel)
        )
        items.forEach { (item, container, tv) ->
            val isActive = item == capsule
            container.setBackgroundResource(
                if (isActive) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
            )
            tv.setTextColor(if (isActive) activeColor else inactiveColor)
        }

        if (capsule == CapsuleLeague.UEL) {
            binding.footballUelPlaceholder.visibility = View.VISIBLE
            binding.footballLeagueContent.visibility = View.GONE
            return
        }

        binding.footballUelPlaceholder.visibility = View.GONE
        binding.footballLeagueContent.visibility = View.VISIBLE
        styleSubTabs()
        styleScheduleToggle()

        val league = activeFootballLeague() ?: return
        val ctx = requireContext()

        // Immediate offline cache display
        if (!scheduleCache.containsKey(league)) {
            FootballRepository.loadCachedSchedule(ctx, league)?.let { scheduleCache[league] = it }
        }
        if (!standingsCache.containsKey(league)) {
            FootballRepository.loadCachedStandings(ctx, league)?.let { standingsCache[league] = it }
        }
        renderActiveLeague()
        refreshActiveLeague()
    }

    private fun activeFootballLeague(): FootballLeague? = when (activeCapsule) {
        CapsuleLeague.EPL -> FootballLeague.EPL
        CapsuleLeague.SERIE_A -> FootballLeague.SERIE_A
        CapsuleLeague.UCL -> FootballLeague.UCL
        CapsuleLeague.UEL -> null
    }

    private fun styleSubTabs() {
        val activeColor = ContextCompat.getColor(requireContext(), R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(requireContext(), R.color.text_secondary)
        val isSched = activeSubTab == SubTab.SCHEDULE

        binding.btnFootballTabSchedule.setBackgroundResource(
            if (isSched) R.drawable.sport_capsule_active else android.R.color.transparent
        )
        binding.btnFootballTabSchedule.setTextColor(if (isSched) activeColor else inactiveColor)

        binding.btnFootballTabStandings.setBackgroundResource(
            if (!isSched) R.drawable.sport_capsule_active else android.R.color.transparent
        )
        binding.btnFootballTabStandings.setTextColor(if (!isSched) activeColor else inactiveColor)

        binding.containerFootballSchedule.visibility = if (isSched) View.VISIBLE else View.GONE
        binding.containerFootballStandings.visibility = if (!isSched) View.VISIBLE else View.GONE
    }

    private fun styleScheduleToggle() {
        val activeColor = ContextCompat.getColor(requireContext(), R.color.accent_favorite_green)
        val inactiveColor = ContextCompat.getColor(requireContext(), R.color.text_secondary)

        binding.chipFbUpcoming.setBackgroundResource(
            if (!showRecentResults) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
        )
        binding.chipFbUpcoming.setTextColor(if (!showRecentResults) activeColor else inactiveColor)

        binding.chipFbRecent.setBackgroundResource(
            if (showRecentResults) R.drawable.sport_capsule_active else R.drawable.sport_capsule_inactive
        )
        binding.chipFbRecent.setTextColor(if (showRecentResults) activeColor else inactiveColor)
    }

    private fun refreshActiveLeague(onDone: (() -> Unit)? = null) {
        val league = activeFootballLeague() ?: run {
            onDone?.invoke()
            return
        }
        val ctx = context ?: run {
            onDone?.invoke()
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val schedDeferred = async { FootballRepository.fetchSchedule(ctx, league) }
            val standDeferred = async { FootballRepository.fetchStandings(ctx, league) }
            val sched = schedDeferred.await()
            val stand = standDeferred.await()

            if (sched != null) {
                scheduleCache[league] = sched
                FootballWidgetRenderer.updateLeagueWidgets(ctx, league)
            }
            if (stand != null) {
                standingsCache[league] = stand
            }
            if (_binding != null && activeFootballLeague() == league) {
                renderActiveLeague()
                loadLeagueLogoInto(binding.ivFootballHeaderLogo, league)
                loadLeagueLogoInto(binding.ivFbPreviewLogo, league)
                loadAllCapsuleLogos()
            }
            onDone?.invoke()
        }
    }

    private fun renderActiveLeague() {
        val league = activeFootballLeague() ?: return
        val ctx = context ?: return

        binding.tvFootballLeagueTitle.text = league.displayName
        loadLeagueLogoInto(binding.ivFootballHeaderLogo, league)
        updatePreview(ctx)

        val sched = scheduleCache[league]
        val stand = standingsCache[league]
        val updated = sched?.updatedAt?.ifBlank { stand?.updatedAt.orEmpty() } ?: stand?.updatedAt.orEmpty()
        val season = sched?.season?.ifBlank { stand?.season.orEmpty() } ?: "2026-27"
        binding.tvFootballLeagueMeta.text = if (updated.isNotBlank()) {
            "Musim $season • Update ${updated.replace("T", " ").take(16)} WIB"
        } else {
            "Musim $season • WIB"
        }

        val isOffline = (activeSubTab == SubTab.SCHEDULE && sched?.fromCache == true) ||
            (activeSubTab == SubTab.STANDINGS && stand?.fromCache == true)
        binding.tvFootballOfflineNotice.visibility = if (isOffline) View.VISIBLE else View.GONE

        renderSchedule()
        renderStandings()
    }

    private fun renderSchedule() {
        val league = activeFootballLeague() ?: return
        val ctx = context ?: return
        val feed = scheduleCache[league]
        val list = if (showRecentResults) feed?.recentResults.orEmpty() else feed?.games.orEmpty()
        binding.tvFootballScheduleCount.text = "${list.size} laga"

        if (list.isEmpty()) {
            scheduleAdapter.submit(emptyList(), emptySet())
            binding.rvFootballSchedule.visibility = View.GONE
            binding.tvFootballScheduleEmpty.visibility = View.VISIBLE
            binding.tvFootballScheduleEmpty.text = if (showRecentResults) {
                "Belum ada hasil pertandingan terbaru untuk ${league.displayName}."
            } else {
                "Belum ada jadwal mendatang untuk ${league.displayName}."
            }
            return
        }

        binding.tvFootballScheduleEmpty.visibility = View.GONE
        binding.rvFootballSchedule.visibility = View.VISIBLE
        scheduleAdapter.submit(list, FootballPreferences.getFavoriteClubs(ctx))
    }

    private fun renderStandings() {
        val league = activeFootballLeague() ?: return
        val ctx = context ?: return
        val feed = standingsCache[league]
        val groups = feed?.groups.orEmpty().filter { it.entries.isNotEmpty() }

        if (groups.isEmpty()) {
            standingsAdapter.submit(emptyList(), league.key, emptySet())
            binding.rvFootballStandings.visibility = View.GONE
            binding.tvFootballStandingsEmpty.visibility = View.VISIBLE
            return
        }

        binding.tvFootballStandingsEmpty.visibility = View.GONE
        binding.rvFootballStandings.visibility = View.VISIBLE
        standingsAdapter.submit(groups, league.key, FootballPreferences.getFavoriteClubs(ctx))
    }

    private fun loadAllCapsuleLogos() {
        loadLeagueLogoInto(binding.ivCapsuleEpl, FootballLeague.EPL)
        loadLeagueLogoInto(binding.ivCapsuleSeriea, FootballLeague.SERIE_A)
        loadLeagueLogoInto(binding.ivCapsuleUcl, FootballLeague.UCL)
        binding.ivCapsuleUel.setImageResource(R.drawable.ic_league_uel)
    }

    private fun loadLeagueLogoInto(target: ImageView, league: FootballLeague) {
        val ctx = context ?: return
        val fallbackRes = FootballWidgetRenderer.fallbackLogoResFor(league)
        val cached = FootballRepository.getCachedLogoBitmap(ctx, "league_${league.key}")
        if (cached != null) {
            target.setImageBitmap(cached)
            return
        }
        target.setImageResource(fallbackRes)
        viewLifecycleOwner.lifecycleScope.launch {
            val bmp = FootballRepository.loadOrFetchLogoBitmap(ctx, "league_${league.key}", league.defaultLogoUrl)
            if (bmp != null && _binding != null) {
                target.setImageBitmap(bmp)
            }
        }
    }

    private fun syncFavoritesUi() {
        val ctx = context ?: return
        val favs = FootballPreferences.getFavoriteClubs(ctx)
        binding.etFootballFavorites.setText(favs.sorted().joinToString(","))
        binding.tvFootballFavSummary.text = if (favs.isEmpty()) {
            "★ Klub Favorit: belum dipilih (ketuk ★ pada laga/klasemen)"
        } else {
            "★ Klub Favorit: ${favs.sorted().joinToString(", ")}"
        }
    }

    private fun syncRowChip(count: Int) {
        suppressRowCallback = true
        val id = when (count) {
            5 -> R.id.chip_fb_rows_5
            7 -> R.id.chip_fb_rows_7
            10 -> R.id.chip_fb_rows_10
            15 -> R.id.chip_fb_rows_15
            else -> R.id.chip_fb_rows_3
        }
        binding.chipGroupFbRows.check(id)
        suppressRowCallback = false
    }

    private fun buildColorSwatches() {
        val ctx = context ?: return
        val container = binding.layoutFbColorPresets
        container.removeAllViews()
        val selectedHex = FootballPreferences.getWidgetBgColorHex(ctx)
        val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val strokeDim = Color.parseColor("#55FFFFFF")

        NbaPreferences.WIDGET_COLOR_PRESETS.forEachIndexed { idx, preset ->
            val isSelected = preset.hex.equals(selectedHex, ignoreCase = true)
            val pill = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(if (isSelected) Color.parseColor("#2632F072") else Color.parseColor("#1FFFFFFF"))
                    setStroke(dp(if (isSelected) 2 else 1), if (isSelected) green else strokeDim)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (idx > 0) marginStart = dp(6) }
            }

            val dot = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(preset.hex))
                    setStroke(dp(1), Color.parseColor("#99FFFFFF"))
                }
            }

            val tv = TextView(ctx).apply {
                text = preset.label
                setTextColor(if (isSelected) green else ContextCompat.getColor(ctx, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                paint.isFakeBoldText = isSelected
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
            }

            pill.addView(dot)
            pill.addView(tv)
            pill.setOnClickListener {
                FootballPreferences.saveWidgetBgColorHex(ctx, preset.hex)
                buildColorSwatches()
                updatePreview(ctx)
                notifyAllWidgetsAndParent()
            }
            container.addView(pill)
        }
    }

    private fun syncOpacityUi() {
        val ctx = context ?: return
        val opacity = FootballPreferences.getWidgetOpacity(ctx)
        suppressOpacityCallback = true
        binding.seekFbOpacity.progress = opacity
        syncOpacityChipsInternal(opacity)
        suppressOpacityCallback = false
        updatePreview(ctx)
    }

    private fun syncOpacityChips(opacity: Int) {
        suppressOpacityCallback = true
        syncOpacityChipsInternal(opacity)
        suppressOpacityCallback = false
    }

    private fun syncOpacityChipsInternal(opacity: Int) {
        val id = when (opacity) {
            0 -> R.id.chip_fb_opacity_0
            25 -> R.id.chip_fb_opacity_25
            50 -> R.id.chip_fb_opacity_50
            75 -> R.id.chip_fb_opacity_75
            100 -> R.id.chip_fb_opacity_100
            else -> View.NO_ID
        }
        if (id == View.NO_ID) binding.chipGroupFbOpacity.clearCheck()
        else binding.chipGroupFbOpacity.check(id)
    }

    private fun updatePreview(ctx: android.content.Context) {
        val b = _binding ?: return
        val colorHex = FootballPreferences.getWidgetBgColorHex(ctx)
        val opacity = FootballPreferences.getWidgetOpacity(ctx)
        val league = activeFootballLeague() ?: FootballLeague.EPL

        b.tvFbOpacityValue.text = when {
            opacity == 0 -> "0% (Transparan Penuh)"
            opacity <= 20 -> "$opacity% (Ultra Transparan)"
            opacity <= 55 -> "$opacity% (Kaca Halus)"
            opacity < 100 -> "$opacity% (Gelap)"
            else -> "100% (Solid)"
        }
        b.tvFbPreviewTitle.text = "${FootballWidgetRenderer.shortTitleFor(league)} Widget"
        b.tvFbPreviewBadge.text = if (opacity == 0) "Transparan" else "$opacity%"
        b.ivFbPreviewBg.setImageBitmap(WidgetRenderer.createBackgroundBitmap(320, 72, colorHex, opacity))
        loadLeagueLogoInto(b.ivFbPreviewLogo, league)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val ARG_INITIAL_LEAGUE = "arg_initial_league"
    }
}
