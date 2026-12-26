package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.databinding.FragmentOddsBinding
import kotlinx.coroutines.launch

class OddsFragment : Fragment(), MatchDetailListener {

    private var _binding: FragmentOddsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentOddsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val detail = (activity as? MatchDetailActivity)?.latestDetail
        if (detail != null) {
            render(detail)
        } else {
            showEmpty()
        }
    }

    override fun onResume() {
        super.onResume()
        (activity as? MatchDetailActivity)?.latestDetail?.let { render(it) } ?: showEmpty()
    }

    override fun onGameDetailUpdated(detail: GameDetail) {
        if (_binding != null) render(detail)
    }

    private fun showEmpty() {
        binding.oddsContentContainer.visibility = View.GONE
        binding.oddsEmptyContainer.visibility = View.VISIBLE
        binding.tvOddsEmpty.text = getString(R.string.odds_unavailable)
    }

    private fun render(detail: GameDetail) {
        val odds = detail.odds
        if (odds == null || !odds.hasAnyData()) {
            showEmpty()
            return
        }

        binding.oddsEmptyContainer.visibility = View.GONE
        binding.oddsContentContainer.visibility = View.VISIBLE

        val ctx = requireContext()
        val green = ContextCompat.getColor(ctx, R.color.accent_favorite_green)
        val purple = ContextCompat.getColor(ctx, R.color.accent_purple)
        val primary = ContextCompat.getColor(ctx, R.color.text_primary)
        val muted = ContextCompat.getColor(ctx, R.color.text_muted)

        binding.tvOddsProvider.text = odds.provider.ifBlank { "ESPN Feed" }
        binding.tvOddsFormatBadge.text = "Decimal"
        binding.tvOddsDetailsBadge.text = odds.details.ifBlank {
            when {
                odds.spread.home.isNotBlank() -> "${detail.home.code} ${odds.spread.home}"
                odds.spread.away.isNotBlank() -> "${detail.away.code} ${odds.spread.away}"
                else -> "Tersedia"
            }
        }

        binding.tvOddsAwayCode.text = detail.away.code
        binding.tvOddsHomeCode.text = detail.home.code

        val awayFav = odds.moneyline.awayFavorite
        val homeFav = odds.moneyline.homeFavorite
        binding.tvOddsAwayTag.text = when {
            awayFav -> "Unggulan (Away)"
            homeFav -> "Underdog (Away)"
            else -> "Tamu"
        }
        binding.tvOddsAwayTag.setTextColor(if (awayFav) green else muted)
        binding.tvOddsHomeTag.text = when {
            homeFav -> "Unggulan (Home)"
            awayFav -> "Underdog (Home)"
            else -> "Tuan Rumah"
        }
        binding.tvOddsHomeTag.setTextColor(if (homeFav) green else muted)

        // Spread / Handicap (handicap points +/-; harga odds dalam format Decimal)
        binding.tvOddsSpreadAway.text = odds.spread.away.ifBlank { "-" }
        binding.tvOddsSpreadHome.text = odds.spread.home.ifBlank { "-" }
        binding.tvOddsSpreadAway.setTextColor(if (odds.spread.away.startsWith("-")) green else primary)
        binding.tvOddsSpreadHome.setTextColor(if (odds.spread.home.startsWith("-")) green else primary)
        val spreadAwayDec = com.pambayun.nbawidget.data.NbaJsonParser.toDecimalOdds(odds.spread.awayOdds)
        val spreadHomeDec = com.pambayun.nbawidget.data.NbaJsonParser.toDecimalOdds(odds.spread.homeOdds)
        binding.tvOddsSpreadAwayJuice.text = spreadAwayDec.ifBlank { "-" }
        binding.tvOddsSpreadHomeJuice.text = spreadHomeDec.ifBlank { "-" }

        // Moneyline (Decimal)
        val mlAwayDec = com.pambayun.nbawidget.data.NbaJsonParser.toDecimalOdds(odds.moneyline.away)
        val mlHomeDec = com.pambayun.nbawidget.data.NbaJsonParser.toDecimalOdds(odds.moneyline.home)
        binding.tvOddsMlAway.text = mlAwayDec.ifBlank { "-" }
        binding.tvOddsMlHome.text = mlHomeDec.ifBlank { "-" }
        binding.tvOddsMlAway.setTextColor(if (awayFav) green else purple)
        binding.tvOddsMlHome.setTextColor(if (homeFav) green else purple)
        binding.tvOddsMlAwaySub.text = "${detail.away.code} ML (Decimal)"
        binding.tvOddsMlHomeSub.text = "${detail.home.code} ML (Decimal)"

        // Over / Under Total (Decimal)
        val totalStr = odds.overUnder.total
        val overDec = com.pambayun.nbawidget.data.NbaJsonParser.toDecimalOdds(odds.overUnder.overOdds)
        val underDec = com.pambayun.nbawidget.data.NbaJsonParser.toDecimalOdds(odds.overUnder.underOdds)
        binding.tvOddsOuTotal.text = totalStr.ifBlank { "-" }
        val overLabel = buildString {
            append("OVER")
            if (totalStr.isNotBlank()) append(" $totalStr")
            if (overDec.isNotBlank()) append(" ($overDec)")
            else if (totalStr.isBlank()) append(": -")
        }
        val underLabel = buildString {
            append("UNDER")
            if (totalStr.isNotBlank()) append(" $totalStr")
            if (underDec.isNotBlank()) append(" ($underDec)")
            else if (totalStr.isBlank()) append(": -")
        }
        binding.tvOddsOver.text = overLabel
        binding.tvOddsUnder.text = underLabel

        // Logos
        binding.ivOddsAwayLogo.setImageResource(R.drawable.ic_nba_logo_fallback)
        binding.ivOddsHomeLogo.setImageResource(R.drawable.ic_nba_logo_fallback)
        viewLifecycleOwner.lifecycleScope.launch {
            NbaRepository.loadOrFetchLogoBitmap(ctx, detail.away.code, detail.away.logo)
                ?.let { _binding?.ivOddsAwayLogo?.setImageBitmap(it) }
            NbaRepository.loadOrFetchLogoBitmap(ctx, detail.home.code, detail.home.logo)
                ?.let { _binding?.ivOddsHomeLogo?.setImageBitmap(it) }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
