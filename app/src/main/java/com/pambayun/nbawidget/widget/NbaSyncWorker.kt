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
import com.pambayun.nbawidget.data.NbaRepository
import java.util.concurrent.TimeUnit

class NbaSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val feed = NbaRepository.fetchSchedule(applicationContext)
        WidgetRenderer.updateAllWidgets(applicationContext, feed)
        // Warm detail cache only for nearest upcoming/live widget games and refresh season results index
        feed?.games?.take(15)?.forEach { game ->
            NbaRepository.fetchGameDetail(applicationContext, game.eventId)
        }
        NbaRepository.fetchSeasonResults(applicationContext)
        return if (feed != null) Result.success() else Result.retry()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "nba_widget_periodic_sync"
        private const val IMMEDIATE_WORK_NAME = "nba_widget_immediate_sync"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<NbaSyncWorker>(30, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediate(context: Context) {
            val request = OneTimeWorkRequestBuilder<NbaSyncWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
