package com.pambayun.nbawidget.widget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pambayun.nbawidget.data.NbaRepository
import java.util.concurrent.TimeUnit

class NbaSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val forceRefresh = inputData.getBoolean(KEY_FORCE_REFRESH, false)
        if (!forceRefresh && com.pambayun.nbawidget.data.DataSaverMode.isEnabled(applicationContext)) {
            runCatching {
                WidgetCacheHydrator.hydrateFromDisk(applicationContext)
                WidgetRenderer.updateAllWidgets(
                    context = applicationContext,
                    isSyncing = false,
                    forceRefresh = false
                )
            }
            return Result.success()
        }
        return try {
            val feed = NbaRepository.fetchSchedule(applicationContext, forceRefresh = forceRefresh)
            WidgetRenderer.updateAllWidgets(
                context = applicationContext,
                feed = feed,
                isSyncing = false,
                forceRefresh = true
            )
            WidgetRenderer.dispatchAppWidgetUpdate(applicationContext)

            // Warm detail cache for nearest active/upcoming widget games and refresh season results index
            feed?.games?.take(10)?.forEach { game ->
                runCatching {
                    NbaRepository.fetchGameDetail(applicationContext, game.eventId, forceRefresh = forceRefresh)
                }
            }
            runCatching {
                NbaRepository.fetchSeasonResults(applicationContext, forceRefresh = forceRefresh)
            }
            if (feed != null && (!feed.fromCache || (feed.liveOverrideApplied && !feed.stale))) Result.success() else Result.retry()
        } catch (_: Exception) {
            runCatching {
                WidgetRenderer.updateAllWidgets(
                    context = applicationContext,
                    isSyncing = false,
                    forceRefresh = false
                )
            }
            Result.retry()
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "nba_widget_periodic_sync"
        private const val IMMEDIATE_WORK_NAME = "nba_widget_immediate_sync"
        const val KEY_FORCE_REFRESH = "key_force_refresh"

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

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
        }

        fun enqueueImmediate(context: Context, forceRefresh: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<NbaSyncWorker>()
                .setInputData(workDataOf(KEY_FORCE_REFRESH to forceRefresh))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
