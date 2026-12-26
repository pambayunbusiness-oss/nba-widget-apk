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
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import java.util.concurrent.TimeUnit

class FootballSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val forceRefresh = inputData.getBoolean(KEY_FORCE_REFRESH, false)
        if (!forceRefresh && com.pambayun.nbawidget.data.DataSaverMode.isEnabled(applicationContext)) {
            runCatching {
                WidgetCacheHydrator.hydrateFromDisk(applicationContext)
                FootballWidgetRenderer.updateAllFootballWidgets(
                    context = applicationContext,
                    isSyncing = false,
                    forceRefresh = false
                )
            }
            return Result.success()
        }
        val priorityKey = inputData.getString(KEY_PRIORITY_LEAGUE)
        val orderedLeagues = FootballLeague.values().toList().let { all ->
            if (!priorityKey.isNullOrBlank()) {
                val target = FootballLeague.fromKey(priorityKey)
                listOf(target) + all.filterNot { it == target }
            } else {
                all
            }
        }

        var anyFreshSuccess = false
        for (league in orderedLeagues) {
            try {
                val feed = FootballRepository.fetchSchedule(
                    applicationContext,
                    league,
                    forceRefresh = forceRefresh
                )
                if (feed != null && (!feed.fromCache || (feed.liveOverrideApplied && !feed.stale))) {
                    anyFreshSuccess = true
                }
                FootballWidgetRenderer.updateLeagueWidgets(
                    context = applicationContext,
                    league = league,
                    feed = feed,
                    isSyncing = false,
                    forceRefresh = true
                )
                FootballWidgetRenderer.dispatchLeagueWidgetUpdate(applicationContext, league)

                feed?.games?.take(5)?.forEach { game ->
                    runCatching {
                        FootballRepository.fetchGameDetail(
                            applicationContext,
                            game.eventId,
                            forceRefresh = forceRefresh
                        )
                    }
                }
                runCatching {
                    FootballRepository.fetchStandings(
                        applicationContext,
                        league,
                        forceRefresh = forceRefresh
                    )
                }
                if (league == FootballLeague.UCL) {
                    runCatching {
                        FootballRepository.fetchUclKnockout(
                            applicationContext,
                            forceRefresh = forceRefresh
                        )
                    }
                }
            } catch (_: Exception) {
                runCatching {
                    FootballWidgetRenderer.updateLeagueWidgets(
                        context = applicationContext,
                        league = league,
                        isSyncing = false,
                        forceRefresh = false
                    )
                }
            }
        }
        return if (anyFreshSuccess) Result.success() else Result.retry()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "football_widget_periodic_sync"
        private const val IMMEDIATE_WORK_NAME = "football_widget_immediate_sync"
        const val KEY_FORCE_REFRESH = "key_force_refresh"
        const val KEY_PRIORITY_LEAGUE = "key_priority_league"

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

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
        }

        fun enqueueImmediate(
            context: Context,
            priorityLeague: FootballLeague? = null,
            forceRefresh: Boolean = false
        ) {
            val request = OneTimeWorkRequestBuilder<FootballSyncWorker>()
                .setInputData(
                    workDataOf(
                        KEY_FORCE_REFRESH to forceRefresh,
                        KEY_PRIORITY_LEAGUE to priorityLeague?.key
                    )
                )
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
