package com.pambayun.nbawidget.ui

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FavoriteTeamPreferences
import com.pambayun.nbawidget.data.FavoriteTeamScheduleAggregator
import com.pambayun.nbawidget.databinding.ActivityFavoriteTeamWidgetConfigBinding
import com.pambayun.nbawidget.widget.FavoriteTeamSyncWorker
import com.pambayun.nbawidget.widget.FavoriteTeamWidgetRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FavoriteTeamWidgetConfigActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFavoriteTeamWidgetConfigBinding
    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var selectedTeam: String = FavoriteTeamPreferences.DEFAULT_TEAM_CODE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        binding = ActivityFavoriteTeamWidgetConfigBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySafeArea(this, binding.configRoot, binding.configHeader)

        appWidgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }

        selectedTeam = FavoriteTeamPreferences.resolveTeam(this, appWidgetId)
        binding.etFavoriteTeamCode.setText(selectedTeam)
        binding.tvFavoriteTeamCurrent.text = selectedTeam
        binding.btnFavoriteTeamCancel.setOnClickListener { finish() }
        binding.btnFavoriteTeamSave.setOnClickListener { saveAndFinish() }

        lifecycleScope.launch {
            val teams = withContext(Dispatchers.Default) {
                FavoriteTeamScheduleAggregator.collectKnownTeams(this@FavoriteTeamWidgetConfigActivity)
            }
            bindTeamChoices(teams)
        }
    }

    private fun bindTeamChoices(teams: List<Pair<String, String>>) {
        binding.favoriteTeamChoices.removeAllViews()
        val density = resources.displayMetrics.density
        teams.take(40).forEach { (code, name) ->
            val row = TextView(this).apply {
                text = if (name.equals(code, ignoreCase = true)) code else "$code  •  $name"
                setTextColor(ContextCompat.getColor(this@FavoriteTeamWidgetConfigActivity, R.color.text_primary))
                textSize = 14f
                setPadding(
                    (12 * density).toInt(),
                    (10 * density).toInt(),
                    (12 * density).toInt(),
                    (10 * density).toInt()
                )
                setBackgroundResource(
                    if (code == selectedTeam) R.drawable.widget_row_favorite_contrast else R.drawable.widget_row_contrast
                )
                setOnClickListener {
                    selectedTeam = code
                    binding.etFavoriteTeamCode.setText(code)
                    binding.tvFavoriteTeamCurrent.text = code
                    bindTeamChoices(teams)
                }
            }
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6 * density).toInt()
            }
            binding.favoriteTeamChoices.addView(row, params)
        }
        binding.tvFavoriteTeamEmpty.visibility = if (teams.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun saveAndFinish() {
        val typed = binding.etFavoriteTeamCode.text?.toString().orEmpty()
        FavoriteTeamPreferences.saveTeam(
            this,
            appWidgetId,
            typed.ifBlank { selectedTeam }
        )
        FavoriteTeamSyncWorker.enqueueImmediate(this, forceRefresh = true)
        FavoriteTeamWidgetRenderer.updateWidgetsNow(this, forceRefresh = true)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_OK, result)
        finish()
    }

    companion object {
        const val EXTRA_RECONFIGURE = "extra_favorite_team_reconfigure"
    }
}
