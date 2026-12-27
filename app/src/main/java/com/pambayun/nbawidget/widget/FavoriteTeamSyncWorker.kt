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
import com.pambayun.nbawidget.data.FavoriteTeamCompetition
import com.pambayun.nbawidget.data.FavoriteTeamEspnClient
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballRepository
import java.util.concurrent.TimeUnit

class FavoriteTeamSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!WidgetPresence.hasFavoriteTeamWidgets(applicationContext)) {
            return Result.success()
        }
        val forceRefresh = inputData.getBoolean(KEY_FORCE_REFRESH, false)
        var anySuccess = false

        FootballLeague.values().forEach { league ->
            try {
                val feed = FootballRepository.fetchSchedule(
                    applicationContext,
                    league,
                    forceRefresh = forceRefresh
                )
                if (feed != null) anySuccess = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }

        FavoriteTeamCompetition.EXTRA.forEach { competition ->
            try {
                val feed = FavoriteTeamEspnClient.refreshCompetition(
                    applicationContext,
                    competition,
                    forceRefresh = forceRefresh
                )
                if (feed != null) {
                    anySuccess = true
                    warmCompetitionLogos(feed)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
        }

        runCatching {
            FavoriteTeamWidgetRenderer.updateWidgetsNow(
                context = applicationContext,
                isSyncing = false,
                forceRefresh = true
            )
        }
        return if (anySuccess) Result.success() else Result.retry()
    }

    private suspend fun warmCompetitionLogos(feed: com.pambayun.nbawidget.data.FootballScheduleFeed) {
        val seen = HashSet<String>()
        (feed.games + feed.recentResults).forEach { game ->
            listOf(game.home, game.away).forEach { team ->
                val code = team.code.trim()
                val key = "${game.leagueKey}_$code"
                if (code.isNotBlank() && seen.add(key)) {
                    runCatching {
                        FootballRepository.loadOrFetchLogoBitmap(applicationContext, key, team.logo)
                    }
                }
            }
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "favorite_team_widget_periodic_sync"
        private const val IMMEDIATE_WORK_NAME = "favorite_team_widget_immediate_sync"
        const val KEY_FORCE_REFRESH = "key_force_refresh"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<FavoriteTeamSyncWorker>(30, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediate(context: Context, forceRefresh: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<FavoriteTeamSyncWorker>()
                .setInputData(workDataOf(KEY_FORCE_REFRESH to forceRefresh))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                if (forceRefresh) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
