package com.pambayun.nbawidget.ui

import android.graphics.Color
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.FootballLineupPlayer
import com.pambayun.nbawidget.databinding.FragmentFootballLineupsBinding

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
        binding.benchContainer.visibility = View.VISIBLE
        populateSubsList(
            container = binding.listSubsHome,
            teamCode = detail.home.code,
            managerName = lu.home?.manager,
            subs = homeSubs,
            isHome = true
        )
        populateSubsList(
            container = binding.listSubsAway,
            teamCode = detail.away.code,
            managerName = lu.away?.manager,
            subs = awaySubs,
            isHome = false
        )
    }

    private fun populateSubsList(
        container: LinearLayout,
        teamCode: String,
        managerName: String?,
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
            setPadding(0, 0, 0, dp(2))
        }
        container.addView(header)

        // Manager label directly above each team's bench list (fallback "Manager: -")
        val tvManager = TextView(ctx).apply {
            val cleanManager = managerName?.trim().orEmpty().ifBlank { "-" }
            text = "Manager: $cleanManager"
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            setPadding(0, 0, 0, dp(6))
        }
        container.addView(tvManager)

        if (subs.isEmpty()) {
            container.addView(
                TextView(ctx).apply {
                    text = "-"
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                }
            )
            return
        }

        subs.forEach { player ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }

            // Jersey shirt icon + centered jersey number (no miniface headshots)
            val jerseyFrame = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(26))
            }
            val isGk = player.position.equals("G", ignoreCase = true) ||
                player.position.equals("GK", ignoreCase = true)
            val ivJersey = ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(
                    when {
                        isGk -> R.drawable.ic_jersey_gk
                        isHome -> R.drawable.ic_jersey_home
                        else -> R.drawable.ic_jersey_away
                    }
                )
            }
            val tvNum = TextView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                ).apply { topMargin = dp(1) }
                text = player.jersey.ifBlank { "-" }
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                paint.isFakeBoldText = true
                includeFontPadding = false
                setShadowLayer(2f, 0f, 1f, Color.parseColor("#B3000000"))
            }
            jerseyFrame.addView(ivJersey)
            jerseyFrame.addView(tvNum)

            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(6)
                }
            }
            val tvName = TextView(ctx).apply {
                text = player.shortName.ifBlank { player.name }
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
            row.addView(jerseyFrame)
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
