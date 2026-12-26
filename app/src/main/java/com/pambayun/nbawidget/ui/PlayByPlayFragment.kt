package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.PlayEvent
import com.pambayun.nbawidget.databinding.FragmentPlayByPlayBinding

class PlayByPlayFragment : Fragment(), MatchDetailListener {

    private var _binding: FragmentPlayByPlayBinding? = null
    private val binding get() = _binding!!
    private val adapter = PlayAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPlayByPlayBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvPlayByPlay.layoutManager = LinearLayoutManager(requireContext())
        binding.rvPlayByPlay.adapter = adapter
        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    override fun onGameDetailUpdated(detail: GameDetail) {
        if (_binding == null) return
        val plays = detail.playByPlay
        adapter.submit(plays)
        binding.tvPlaysEmpty.visibility = if (plays.isEmpty()) View.VISIBLE else View.GONE
        binding.rvPlayByPlay.visibility = if (plays.isEmpty()) View.GONE else View.VISIBLE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class PlayAdapter : RecyclerView.Adapter<PlayAdapter.VH>() {
        private var items: List<PlayEvent> = emptyList()

        fun submit(newItems: List<PlayEvent>) {
            val previous = items
            if (previous == newItems) return
            items = newItems
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = previous.size
                override fun getNewListSize(): Int = newItems.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    val oldItem = previous[oldItemPosition]
                    val newItem = newItems[newItemPosition]
                    return oldItem.sequence == newItem.sequence && oldItem.period == newItem.period
                }
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    return previous[oldItemPosition] == newItems[newItemPosition]
                }
            }).dispatchUpdatesTo(this)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_play_by_play, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        class VH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val root: LinearLayout = itemView.findViewById(R.id.play_root)
            private val period: TextView = itemView.findViewById(R.id.tv_play_period)
            private val clock: TextView = itemView.findViewById(R.id.tv_play_clock)
            private val team: TextView = itemView.findViewById(R.id.tv_play_team)
            private val text: TextView = itemView.findViewById(R.id.tv_play_text)
            private val score: TextView = itemView.findViewById(R.id.tv_play_score)

            fun bind(play: PlayEvent) {
                root.setBackgroundResource(
                    if (play.scoringPlay) R.drawable.widget_pill_favorite else R.drawable.widget_pill_normal
                )
                period.text = play.periodLabel.ifBlank { "Q${play.period}" }
                clock.text = play.clock
                if (play.team.isNotBlank()) {
                    team.visibility = View.VISIBLE
                    team.text = play.team
                } else {
                    team.visibility = View.GONE
                }
                text.text = play.text
                score.text = "${play.awayScore}-${play.homeScore}"
            }
        }
    }
}
