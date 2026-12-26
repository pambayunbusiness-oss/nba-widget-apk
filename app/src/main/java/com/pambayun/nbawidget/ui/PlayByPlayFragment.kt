package com.pambayun.nbawidget.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.PlayEvent
import com.pambayun.nbawidget.databinding.FragmentPlayByPlayBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlayByPlayFragment : Fragment(), MatchDetailListener {

    private var _binding: FragmentPlayByPlayBinding? = null
    private val binding get() = _binding!!
    private val adapter = PlayAdapter()
    private var renderJob: Job? = null
    private var renderGeneration: Int = 0
    private var lastSignature: String = ""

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
        RecyclerTune.apply(binding.rvPlayByPlay, cacheSize = 16)
        binding.rvPlayByPlay.itemAnimator = null
        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    override fun onResume() {
        super.onResume()
        (activity as? MatchDetailActivity)?.latestDetail?.let { onGameDetailUpdated(it) }
    }

    override fun onPause() {
        renderGeneration += 1
        renderJob?.cancel()
        renderJob = null
        super.onPause()
    }

    override fun onGameDetailUpdated(detail: GameDetail) {
        if (_binding == null) return
        val plays = detail.playByPlay
        val signature = "${detail.eventId}|${plays.size}|${plays.firstOrNull()?.sequence}|${plays.lastOrNull()?.sequence}|${plays.lastOrNull()?.clock}"
        if (signature == lastSignature && adapter.itemCount == plays.size) {
            binding.tvPlaysEmpty.visibility = if (plays.isEmpty()) View.VISIBLE else View.GONE
            binding.rvPlayByPlay.visibility = if (plays.isEmpty()) View.GONE else View.VISIBLE
            return
        }
        val previous = adapter.snapshot()
        val generation = ++renderGeneration
        renderJob?.cancel()
        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val diff = withContext(Dispatchers.Default) {
                DiffUtil.calculateDiff(PlayDiffCallback(previous, plays), false)
            }
            if (generation != renderGeneration || _binding == null) return@launch
            val recycler = binding.rvPlayByPlay
            if (recycler.isComputingLayout) {
                recycler.post {
                    if (_binding != null && generation == renderGeneration) {
                        adapter.applyPrepared(plays, diff)
                    }
                }
            } else {
                adapter.applyPrepared(plays, diff)
            }
            lastSignature = signature
            binding.tvPlaysEmpty.visibility = if (plays.isEmpty()) View.VISIBLE else View.GONE
            binding.rvPlayByPlay.visibility = if (plays.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    override fun onDestroyView() {
        renderGeneration += 1
        renderJob?.cancel()
        renderJob = null
        lastSignature = ""
        super.onDestroyView()
        _binding = null
    }

    private class PlayDiffCallback(
        private val oldItems: List<PlayEvent>,
        private val newItems: List<PlayEvent>
    ) : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldItems.size
        override fun getNewListSize(): Int = newItems.size
        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            val old = oldItems[oldItemPosition]
            val new = newItems[newItemPosition]
            return old.sequence == new.sequence && old.clock == new.clock && old.text == new.text
        }
        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            return oldItems[oldItemPosition] == newItems[newItemPosition]
        }
    }

    private class PlayAdapter : RecyclerView.Adapter<PlayAdapter.VH>() {
        init {
            setHasStableIds(true)
        }

        private var items: List<PlayEvent> = emptyList()

        fun snapshot(): List<PlayEvent> = items

        fun applyPrepared(newItems: List<PlayEvent>, diff: DiffUtil.DiffResult) {
            items = newItems
            diff.dispatchUpdatesTo(this)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_play_by_play, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            if (position < 0 || position >= items.size) return
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        override fun getItemId(position: Int): Long {
            if (position < 0 || position >= items.size) return RecyclerView.NO_ID
            val play = items[position]
            return RecyclerTune.stableId("${play.sequence}|${play.clock}|${play.text}")
        }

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
