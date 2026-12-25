package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.NbaJsonParser
import com.pambayun.nbawidget.databinding.FragmentFootballOddsBinding

class FootballOddsFragment : Fragment(), FootballMatchDetailListener {

    private var _binding: FragmentFootballOddsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFootballOddsBinding.inflate(inflater, container, false)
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
        binding.fbOddsContentContainer.visibility = View.GONE
        binding.fbOddsEmptyContainer.visibility = View.VISIBLE
    }

    private fun render(detail: FootballGameDetail) {
        val odds = detail.odds
        if (odds == null || !odds.hasAnyData()) {
            showEmpty()
            return
        }

        binding.fbOddsEmptyContainer.visibility = View.GONE
        binding.fbOddsContentContainer.visibility = View.VISIBLE

        val ctx = requireContext()
        val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val blue = ContextCompat.getColor(ctx, R.color.accent_blue)
        val primary = ContextCompat.getColor(ctx, R.color.text_primary)

        binding.tvFbOddsProvider.text = odds.provider?.takeIf { it.isNotBlank() } ?: "ESPN Feed"

        // Never show raw American +/- string (like "ATA +100"); derive clean favorite label
        binding.tvFbOddsFavBadge.text = when {
            odds.homeFavorite -> "Favorit: ${detail.home.code}"
            odds.awayFavorite -> "Favorit: ${detail.away.code}"
            else -> "Seimbang"
        }

        binding.tvFbOddsHomeLabel.text = detail.home.code.ifBlank { "HOME" }
        binding.tvFbOddsAwayLabel.text = detail.away.code.ifBlank { "AWAY" }

        val homeDec = NbaJsonParser.toDecimalOdds(odds.home.orEmpty()).ifBlank { "-" }
        val drawDec = NbaJsonParser.toDecimalOdds(odds.draw.orEmpty()).ifBlank { "-" }
        val awayDec = NbaJsonParser.toDecimalOdds(odds.away.orEmpty()).ifBlank { "-" }

        binding.tvFbOddsHomeVal.text = homeDec
        binding.tvFbOddsDrawVal.text = drawDec
        binding.tvFbOddsAwayVal.text = awayDec

        binding.tvFbOddsHomeVal.setTextColor(if (odds.homeFavorite) green else primary)
        binding.tvFbOddsAwayVal.setTextColor(if (odds.awayFavorite) blue else primary)

        binding.tvFbOddsHomeSub.text = if (odds.homeFavorite) "Unggulan • 1" else "Home • 1"
        binding.tvFbOddsAwaySub.text = if (odds.awayFavorite) "Unggulan • 2" else "Away • 2"

        // Spread / Handicap (Decimal odds only)
        val spLine = odds.spread.line?.takeIf { it.isNotBlank() }
        val spHome = NbaJsonParser.toDecimalOdds(odds.spread.homeOdds.orEmpty()).ifBlank { "" }
        val spAway = NbaJsonParser.toDecimalOdds(odds.spread.awayOdds.orEmpty()).ifBlank { "" }
        if (spLine != null || spHome.isNotEmpty() || spAway.isNotEmpty()) {
            binding.cardFbSpread.visibility = View.VISIBLE
            binding.tvFbSpreadLine.text = if (spLine != null) "Line $spLine" else "Handicap"
            binding.tvFbSpreadHome.text = "${detail.home.code}: ${spHome.ifBlank { "-" }}"
            binding.tvFbSpreadAway.text = "${detail.away.code}: ${spAway.ifBlank { "-" }}"
        } else {
            binding.cardFbSpread.visibility = View.GONE
        }

        // Over / Under Total Goals (Decimal odds only)
        val total = odds.overUnder.total?.takeIf { it.isNotBlank() }
        val overDec = NbaJsonParser.toDecimalOdds(odds.overUnder.overOdds.orEmpty()).ifBlank { "" }
        val underDec = NbaJsonParser.toDecimalOdds(odds.overUnder.underOdds.orEmpty()).ifBlank { "" }
        if (total != null || overDec.isNotEmpty() || underDec.isNotEmpty()) {
            binding.cardFbOu.visibility = View.VISIBLE
            binding.tvFbOuTotal.text = total ?: "-"
            binding.tvFbOuOver.text = buildString {
                append("OVER")
                if (total != null) append(" $total")
                append(" • ${overDec.ifBlank { "-" }}")
            }
            binding.tvFbOuUnder.text = buildString {
                append("UNDER")
                if (total != null) append(" $total")
                append(" • ${underDec.ifBlank { "-" }}")
            }
        } else {
            binding.cardFbOu.visibility = View.GONE
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
