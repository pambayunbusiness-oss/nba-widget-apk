package com.pambayun.nbawidget.widget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import java.util.concurrent.TimeUnit

class FootballSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        var anySuccess = false
        for (league in FootballLeague.values()) {
            val feed = FootballRepository.fetchSchedule(applicationContext, league)
            if (feed != null) {
                anySuccess = true
                feed.games.take(5).forEach { game ->
                    FootballRepository.fetchGameDetail(applicationContext, game.eventId)
                }
            }
            FootballRepository.fetchStandings(applicationContext, league)
            if (league == FootballLeague.UCL) {
                FootballRepository.fetchUclKnockout(applicationContext)
            }
            FootballWidgetRenderer.updateLeagueWidgets(applicationContext, league)
        }
        return if (anySuccess) Result.success() else Result.retry()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "football_widget_periodic_sync"
        private const val IMMEDIATE_WORK_NAME = "football_widget_immediate_sync"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<FootballSyncWorker>(30, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediate(context: Context) {
            val request = OneTimeWorkRequestBuilder<FootballSyncWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
