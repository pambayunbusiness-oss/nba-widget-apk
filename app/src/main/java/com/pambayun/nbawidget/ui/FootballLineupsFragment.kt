package com.pambayun.nbawidget.ui

import android.graphics.Outline
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.FootballLineupPlayer
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.databinding.FragmentFootballLineupsBinding
import kotlinx.coroutines.launch

class FootballLineupsFragment : Fragment(), FootballMatchDetailListener {

    private var _binding: FragmentFootballLineupsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFootballLineupsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val detail = (activity as? FootballMatchDetailActivity)?.latestDetail
        if (detail != null) render(detail) else showEmpty()
    }

    override fun onFootballDetailUpdated(detail: FootballGameDetail) {
        if (_binding != null) render(detail)
    }

    private fun showEmpty() {
        binding.lineupsContentContainer.visibility = View.GONE
        binding.lineupsEmptyContainer.visibility = View.VISIBLE
        binding.tvLineupsEmptyTitle.text = getString(R.string.lineup_unavailable)
    }

    private fun render(detail: FootballGameDetail) {
        val lu = detail.lineups
        val homeStarters = lu.home?.starters.orEmpty()
        val awayStarters = lu.away?.starters.orEmpty()
        if (!lu.available || (homeStarters.isEmpty() && awayStarters.isEmpty())) {
            showEmpty()
            return
        }

        binding.lineupsEmptyContainer.visibility = View.GONE
        binding.lineupsContentContainer.visibility = View.VISIBLE

        val awayFormation = lu.away?.formation?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        val homeFormation = lu.home?.formation?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        binding.tvLineupAwayHeader.text = "${detail.away.code}$awayFormation"
        binding.tvLineupHomeHeader.text = "${detail.home.code}$homeFormation"

        binding.footballPitchView.setLineups(
            away = lu.away,
            home = lu.home,
            scope = viewLifecycleOwner.lifecycleScope
        )

        val homeSubs = lu.home?.substitutes.orEmpty()
        val awaySubs = lu.away?.substitutes.orEmpty()
        if (homeSubs.isEmpty() && awaySubs.isEmpty()) {
            binding.benchContainer.visibility = View.GONE
        } else {
            binding.benchContainer.visibility = View.VISIBLE
            populateSubsList(binding.listSubsHome, detail.home.code, homeSubs, isHome = true)
            populateSubsList(binding.listSubsAway, detail.away.code, awaySubs, isHome = false)
        }
    }

    private fun populateSubsList(
        container: LinearLayout,
        teamCode: String,
        subs: List<FootballLineupPlayer>,
        isHome: Boolean
    ) {
        val ctx = context ?: return
        container.removeAllViews()

        val header = TextView(ctx).apply {
            text = teamCode
            setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (isHome) R.color.accent_favorite_green else R.color.accent_blue
                )
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            paint.isFakeBoldText = true
            setPadding(0, 0, 0, dp(6))
        }
        container.addView(header)

        subs.forEach { player ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val iv = ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.ic_player_placeholder)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                clipToOutline = true
                tag = player.cacheKey
            }
            viewLifecycleOwner.lifecycleScope.launch {
                val bmp = FootballRepository.loadOrFetchMinifaceForPlayer(ctx, player)
                if (bmp != null && _binding != null && iv.tag == player.cacheKey) {
                    iv.setImageBitmap(bmp)
                }
            }

            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            }
            val tvName = TextView(ctx).apply {
                val jerseyPrefix = if (player.jersey.isNotBlank()) "#${player.jersey} " else ""
                text = "$jerseyPrefix${player.shortName.ifBlank { player.name }}"
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                maxLines = 1
            }
            val tvSubMeta = TextView(ctx).apply {
                val parts = mutableListOf<String>()
                if (player.position.isNotBlank()) parts.add(player.position)
                if (player.subbedIn) parts.add("▲ Masuk")
                text = parts.joinToString(" • ").ifBlank { "-" }
                setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (player.subbedIn) R.color.accent_favorite_green else R.color.text_muted
                    )
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            }
            textCol.addView(tvName)
            textCol.addView(tvSubMeta)
            row.addView(iv)
            row.addView(textCol)
            container.addView(row)
        }
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
