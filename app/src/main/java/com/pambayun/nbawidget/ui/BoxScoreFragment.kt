package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.PlayerBoxScore
import com.pambayun.nbawidget.databinding.FragmentBoxScoreBinding

class BoxScoreFragment : Fragment(), MatchDetailListener {

    private var _binding: FragmentBoxScoreBinding? = null
    private val binding get() = _binding!!
    private val adapter = BoxScoreAdapter()
    private var detail: GameDetail? = null
    private var showingAway = true

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBoxScoreBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvBoxScore.layoutManager = LinearLayoutManager(requireContext())
        binding.rvBoxScore.adapter = adapter
        binding.rvBoxScore.addItemDecoration(
            DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL)
        )

        binding.toggleTeam.check(R.id.btn_box_away)
        binding.toggleTeam.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                showingAway = (checkedId == R.id.btn_box_away)
                renderList()
            }
        }

        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    override fun onGameDetailUpdated(detail: GameDetail) {
        this.detail = detail
        if (_binding != null) {
            binding.btnBoxAway.text = detail.away.code
            binding.btnBoxHome.text = detail.home.code
            renderList()
        }
    }

    private fun renderList() {
        val current = detail
        val players = if (current == null) {
            emptyList()
        } else if (showingAway) {
            current.awayBoxScore
        } else {
            current.homeBoxScore
        }

        adapter.submit(players)
        binding.tvBoxEmpty.visibility = if (players.isEmpty()) View.VISIBLE else View.GONE
        binding.rvBoxScore.visibility = if (players.isEmpty()) View.GONE else View.VISIBLE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class BoxScoreAdapter : RecyclerView.Adapter<BoxScoreAdapter.VH>() {
        private var items: List<PlayerBoxScore> = emptyList()

        fun submit(newItems: List<PlayerBoxScore>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_box_score_row, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], position)
        }

        override fun getItemCount(): Int = items.size

        class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val name: TextView = itemView.findViewById(R.id.tv_p_name)
            private val min: TextView = itemView.findViewById(R.id.tv_p_min)
            private val pts: TextView = itemView.findViewById(R.id.tv_p_pts)
            private val reb: TextView = itemView.findViewById(R.id.tv_p_reb)
            private val ast: TextView = itemView.findViewById(R.id.tv_p_ast)
            private val stl: TextView = itemView.findViewById(R.id.tv_p_stl)
            private val blk: TextView = itemView.findViewById(R.id.tv_p_blk)
            private val fg: TextView = itemView.findViewById(R.id.tv_p_fg)

            fun bind(p: PlayerBoxScore, position: Int) {
                val bgRes = if (position % 2 == 0) R.color.bg_card else R.color.bg_dark_purple
                itemView.setBackgroundColor(ContextCompat.getColor(itemView.context, bgRes))

                val posSuffix = if (p.position.isNotBlank()) " • ${p.position}" else ""
                name.text = "${if (p.starter) "★ " else ""}${p.name}$posSuffix"
                min.text = p.min
                pts.text = p.pts
                reb.text = p.reb
                ast.text = p.ast
                stl.text = p.stl
                blk.text = p.blk
                fg.text = p.fg
            }
        }
    }
}
