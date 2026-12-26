package com.pambayun.nbawidget.ui

import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pambayun.nbawidget.data.FootballGameDetail
import com.pambayun.nbawidget.data.GameDetail
import com.pambayun.nbawidget.data.MatchMomentSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Renders the 1-line moment strip off the main thread and skips work when the
 * source signature has not changed. Cancelled immediately on back/finish.
 */
class MatchMomentStripBinder(
    private val activity: AppCompatActivity,
    private val stripRoot: View,
    private val stripText: TextView
) {
    private var job: Job? = null
    private var lastSignature: String = ""
    private var lastLine: String = ""

    fun reset() {
        cancel()
        lastSignature = ""
        lastLine = ""
        hide()
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun bindNba(detail: GameDetail) {
        bind(MatchMomentSummary.nbaSignature(detail)) {
            MatchMomentSummary.nbaLine(detail)
        }
    }

    fun bindFootball(detail: FootballGameDetail) {
        bind(MatchMomentSummary.footballSignature(detail)) {
            MatchMomentSummary.footballLine(detail)
        }
    }

    private fun bind(signature: String, compute: () -> String) {
        if (signature == lastSignature) return
        lastSignature = signature
        job?.cancel()
        job = activity.lifecycleScope.launch {
            val line = withContext(Dispatchers.Default) { compute() }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (signature != lastSignature) return@launch
            applyLine(line)
        }
    }

    private fun applyLine(line: String) {
        if (line == lastLine && (line.isBlank() == (stripRoot.visibility != View.VISIBLE))) return
        lastLine = line
        if (line.isBlank()) {
            hide()
            return
        }
        if (stripText.text?.toString() != line) {
            stripText.text = line
        }
        if (stripRoot.visibility != View.VISIBLE) {
            stripRoot.visibility = View.VISIBLE
        }
    }

    private fun hide() {
        if (stripRoot.visibility != View.GONE) {
            stripRoot.visibility = View.GONE
        }
        if (!stripText.text.isNullOrEmpty()) {
            stripText.text = ""
        }
    }
}
