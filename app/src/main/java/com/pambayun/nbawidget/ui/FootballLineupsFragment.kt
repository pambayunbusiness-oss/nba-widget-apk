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
import com.pambayun.nbawidget.data.FootballMatchEvents
import com.pambayun.nbawidget.databinding.FragmentFootballLineupsBinding

class FootballLineupsFragment : Fragment(), FootballMatchDetailListener {

    private var _binding: FragmentFootballLineupsBinding? = null
    private val binding get() = _binding!!
    private var boundSignature: String = ""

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

    private fun lineupSignature(detail: FootballGameDetail): String {
        fun players(list: List<FootballLineupPlayer>): String = list.joinToString(",") { player ->
            "${player.athleteId.orEmpty()}:${player.jersey}:${player.shortName}:${player.subbedIn}:${player.subMinute}:${player.subOutShortName}"
        }
        val home = detail.lineups.home
        val away = detail.lineups.away
        return listOf(
            detail.eventId,
            detail.status,
            home?.formation.orEmpty(),
            away?.formation.orEmpty(),
            home?.manager.orEmpty(),
            away?.manager.orEmpty(),
            players(home?.starters.orEmpty()),
            players(away?.starters.orEmpty()),
            players(home?.substitutes.orEmpty()),
            players(away?.substitutes.orEmpty())
        ).joinToString("|")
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
            boundSignature = ""
            showEmpty()
            return
        }
        val signature = lineupSignature(detail)
        if (signature == boundSignature && binding.lineupsContentContainer.visibility == View.VISIBLE) return
        boundSignature = signature

        binding.lineupsEmptyContainer.visibility = View.GONE
        binding.lineupsContentContainer.visibility = View.VISIBLE

        val awayFormation = lu.away?.formation?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        val homeFormation = lu.home?.formation?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        binding.tvLineupAwayHeader.text = "${detail.away.code}$awayFormation"
        binding.tvLineupHomeHeader.text = "${detail.home.code}$homeFormation"

        val prepared = (activity as? FootballMatchDetailActivity)?.latestPrepared
            ?.takeIf { it.detail.eventId == detail.eventId }
        binding.footballPitchView.setLineups(
            away = lu.away,
            home = lu.home,
            scope = viewLifecycleOwner.lifecycleScope,
            awayCoords = prepared?.awayPitchCoords,
            homeCoords = prepared?.homePitchCoords
        )

        val homeSubs = prepared?.homeBench ?: FootballMatchEvents.sortBench(lu.home?.substitutes.orEmpty())
        val awaySubs = prepared?.awayBench ?: FootballMatchEvents.sortBench(lu.away?.substitutes.orEmpty())
        binding.benchContainer.visibility = View.VISIBLE
        populateSubsList(
            container = binding.listSubsHome,
            teamCode = detail.home.code,
            teamName = detail.home.name,
            managerName = lu.home?.manager,
            subs = homeSubs,
            isHome = true
        )
        populateSubsList(
            container = binding.listSubsAway,
            teamCode = detail.away.code,
            teamName = detail.away.name,
            managerName = lu.away?.manager,
            subs = awaySubs,
            isHome = false
        )
    }

    private fun populateSubsList(
        container: LinearLayout,
        teamCode: String,
        teamName: String,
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

        // Manager label directly above each team's bench list (payload first, fallback to 2026-27 active manager map)
        val tvManager = TextView(ctx).apply {
            val resolved = resolveManagerName(teamCode, teamName, managerName)
            text = "Manager: $resolved"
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
            val nameRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvName = TextView(ctx).apply {
                text = player.shortName.ifBlank { player.name }
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            nameRow.addView(tvName)
            if (player.subbedIn) {
                if (player.stats.goals > 0) {
                    nameRow.addView(ImageView(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginStart = dp(3) }
                        setImageResource(R.drawable.ic_goal_ball_small)
                        contentDescription = "Gol"
                    })
                }
                if (player.stats.yellowCards > 0) {
                    nameRow.addView(View(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(6), dp(8)).apply { marginStart = dp(3) }
                        setBackgroundResource(R.drawable.bg_badge_yellow_card)
                        contentDescription = "Kartu kuning"
                    })
                }
                if (player.stats.redCards > 0) {
                    nameRow.addView(View(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(6), dp(8)).apply { marginStart = dp(3) }
                        setBackgroundResource(R.drawable.bg_badge_red_card)
                        contentDescription = "Kartu merah"
                    })
                }
            }

            val metaRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (player.subbedIn) {
                metaRow.addView(ImageView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(11), dp(11)).apply { marginEnd = dp(3) }
                    setImageResource(R.drawable.ic_sub_in)
                    contentDescription = "Masuk"
                })
                val minLabel = formatSubMinute(player.subMinute)
                val outName = player.subOutShortName?.takeIf { it.isNotBlank() }
                    ?: player.subOutName?.takeIf { it.isNotBlank() }?.let { FootballMatchEvents.toShortName(it) }
                val metaText = buildString {
                    if (minLabel.isNotBlank()) append(minLabel) else append("Masuk")
                    if (!outName.isNullOrBlank()) append(" Out: ").append(outName)
                }
                metaRow.addView(TextView(ctx).apply {
                    text = metaText
                    setTextColor(ContextCompat.getColor(ctx, R.color.accent_favorite_green))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            } else {
                metaRow.addView(TextView(ctx).apply {
                    text = player.position.ifBlank { "SUB" }
                    setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                })
            }
            textCol.addView(nameRow)
            textCol.addView(metaRow)
            row.addView(jerseyFrame)
            row.addView(textCol)
            container.addView(row)
        }
    }

    private fun formatSubMinute(raw: String?): String {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        return if (clean.all { it.isDigit() }) "${clean}'" else clean
    }

    private fun resolveManagerName(teamCode: String, teamName: String, payloadManager: String?): String {
        val fromPayload = payloadManager?.trim().orEmpty()
        if (fromPayload.isNotEmpty() && !fromPayload.equals("null", ignoreCase = true) && fromPayload != "-") {
            return fromPayload
        }
        val codeKey = teamCode.trim().uppercase()
        DEFAULT_MANAGER_BY_CODE[codeKey]?.let { return it }
        val lowerName = teamName.trim().lowercase()
        DEFAULT_MANAGER_BY_NAME.entries.firstOrNull { (k, _) ->
            lowerName == k || lowerName.contains(k)
        }?.let { return it.value }
        return "-"
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    override fun onDestroyView() {
        super.onDestroyView()
        boundSignature = ""
        _binding = null
    }

    companion object {
        // Active 2026-27 season managers (as of Dec 2026) used as fallback when ESPN payload omits coach/manager
        private val DEFAULT_MANAGER_BY_CODE = mapOf(
            // Premier League (20)
            "ARS" to "Mikel Arteta",
            "AVL" to "Unai Emery",
            "BHA" to "Fabian Hürzeler",
            "BOU" to "Marco Rose",
            "BRE" to "Keith Andrews",
            "CHE" to "Xabi Alonso",
            "COV" to "Frank Lampard",
            "CRY" to "Thomas Frank",
            "EVE" to "David Moyes",
            "FUL" to "Álvaro Arbeloa",
            "HUL" to "Sergej Jakirović",
            "IPS" to "Gary O'Neil",
            "LEE" to "Daniel Farke",
            "LIV" to "Andoni Iraola",
            "MAN" to "Mauricio Pochettino",
            "MNC" to "Enzo Maresca",
            "MCI" to "Enzo Maresca",
            "NEW" to "Matthias Jaissle",
            "NFO" to "Oliver Glasner",
            "SUN" to "Régis Le Bris",
            "TOT" to "Roberto De Zerbi",
            // Serie A (20)
            "ATA" to "Maurizio Sarri",
            "BOL" to "Raffaele Palladino",
            "CAG" to "Fabio Pisacane",
            "COMO" to "Cesc Fàbregas",
            "FIO" to "Paolo Vanoli",
            "FRO" to "Massimiliano Alvini",
            "GEN" to "Daniele De Rossi",
            "INT" to "Cristian Chivu",
            "JUV" to "Luciano Spalletti",
            "LAZ" to "Gennaro Gattuso",
            "LEC" to "Eusebio Di Francesco",
            "MIL" to "Rúben Amorim",
            "MON" to "Ivan Jurić",
            "NAP" to "Massimiliano Allegri",
            "PAR" to "Alberto Gilardino",
            "ROMA" to "Gian Piero Gasperini",
            "SAS" to "Roberto D'Aversa",
            "TOR" to "Ignazio Abate",
            "UDI" to "Paolo Zanetti",
            "VEN" to "Davide Nicola",
            // UEFA Champions League additional clubs (27)
            "AEK" to "Marko Nikolić",
            "ATM" to "Diego Simeone",
            "BAR" to "Hansi Flick",
            "BET" to "Manuel Pellegrini",
            "BODO" to "Kjetil Knutsen",
            "BRU" to "Ivan Leko",
            "DOR" to "Niko Kovač",
            "FCP" to "Francesco Farioli",
            "FEN" to "Emre Belözoğlu",
            "FEY" to "Sipke Hulshoff",
            "GAL" to "Okan Buruk",
            "LAS" to "Dietmar Kühbauer",
            "LILL" to "Davide Ancelotti",
            "MUN" to "Vincent Kompany",
            "PSG" to "Luis Enrique",
            "PSV" to "Peter Bosz",
            "RBL" to "Martín Demichelis",
            "RCL" to "Didier Digard",
            "RMA" to "José Mourinho",
            "SAB" to "Valdas Dambrauskas",
            "SCP" to "Paulo Fonseca",
            "SHK" to "Arda Turan",
            "SLB" to "Yaya Touré",
            "SLP" to "Jindřich Trpišovský",
            "VFB" to "Sebastian Hoeneß",
            "VFK" to "Morten Jensen & Bjarte Lunde Aarsheim",
            "VIL" to "Íñigo Pérez"
        )

        private val DEFAULT_MANAGER_BY_NAME = mapOf(
            "sunderland" to "Régis Le Bris",
            "crystal palace" to "Thomas Frank",
            "manchester united" to "Mauricio Pochettino",
            "manchester city" to "Enzo Maresca",
            "arsenal" to "Mikel Arteta",
            "liverpool" to "Andoni Iraola",
            "chelsea" to "Xabi Alonso",
            "tottenham" to "Roberto De Zerbi",
            "aston villa" to "Unai Emery",
            "newcastle" to "Matthias Jaissle",
            "brighton" to "Fabian Hürzeler",
            "bournemouth" to "Marco Rose",
            "brentford" to "Keith Andrews",
            "coventry" to "Frank Lampard",
            "everton" to "David Moyes",
            "fulham" to "Álvaro Arbeloa",
            "hull city" to "Sergej Jakirović",
            "ipswich" to "Gary O'Neil",
            "leeds" to "Daniel Farke",
            "nottingham forest" to "Oliver Glasner",
            "internazionale" to "Cristian Chivu",
            "inter milan" to "Cristian Chivu",
            "ac milan" to "Rúben Amorim",
            "juventus" to "Luciano Spalletti",
            "napoli" to "Massimiliano Allegri",
            "as roma" to "Gian Piero Gasperini",
            "lazio" to "Gennaro Gattuso",
            "atalanta" to "Maurizio Sarri",
            "bologna" to "Raffaele Palladino",
            "fiorentina" to "Paolo Vanoli",
            "como" to "Cesc Fàbregas",
            "torino" to "Ignazio Abate",
            "monza" to "Ivan Jurić",
            "cagliari" to "Fabio Pisacane",
            "genoa" to "Daniele De Rossi",
            "frosinone" to "Massimiliano Alvini",
            "lecce" to "Eusebio Di Francesco",
            "parma" to "Alberto Gilardino",
            "sassuolo" to "Roberto D'Aversa",
            "udinese" to "Paolo Zanetti",
            "venezia" to "Davide Nicola",
            "real madrid" to "José Mourinho",
            "barcelona" to "Hansi Flick",
            "paris saint-germain" to "Luis Enrique",
            "bayern munich" to "Vincent Kompany",
            "borussia dortmund" to "Niko Kovač",
            "atlético madrid" to "Diego Simeone",
            "atletico madrid" to "Diego Simeone",
            "sporting cp" to "Paulo Fonseca",
            "fc porto" to "Francesco Farioli",
            "real betis" to "Manuel Pellegrini",
            "villarreal" to "Íñigo Pérez",
            "rb leipzig" to "Martín Demichelis",
            "vfb stuttgart" to "Sebastian Hoeneß",
            "galatasaray" to "Okan Buruk",
            "fenerbahce" to "Emre Belözoğlu",
            "feyenoord" to "Sipke Hulshoff",
            "psv eindhoven" to "Peter Bosz",
            "club brugge" to "Ivan Leko",
            "lille" to "Davide Ancelotti",
            "lens" to "Didier Digard",
            "shakhtar" to "Arda Turan",
            "slavia prague" to "Jindřich Trpišovský",
            "slovan bratislava" to "Yaya Touré",
            "bodo/glimt" to "Kjetil Knutsen",
            "lask" to "Dietmar Kühbauer",
            "viking" to "Morten Jensen & Bjarte Lunde Aarsheim",
            "aek athens" to "Marko Nikolić",
            "sabah" to "Valdas Dambrauskas"
        )
    }
}
