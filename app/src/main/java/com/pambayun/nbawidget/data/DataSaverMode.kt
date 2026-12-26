package com.pambayun.nbawidget.data

import android.content.Context
import com.pambayun.nbawidget.widget.FootballSyncWorker
import com.pambayun.nbawidget.widget.NbaSyncWorker

/**
 * Mode Hemat Kuota: pause background auto-polling while keeping manual Segarkan available.
 */
object DataSaverMode {

    fun isEnabled(context: Context): Boolean = NbaPreferences.isDataSaverEnabled(context)

    fun shouldSkipBackgroundNetwork(context: Context, forceRefresh: Boolean): Boolean {
        return !forceRefresh && isEnabled(context)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        NbaPreferences.saveDataSaverEnabled(context, enabled)
        applyBackgroundWorkPolicy(context)
    }

    fun applyBackgroundWorkPolicy(context: Context) {
        if (isEnabled(context)) {
            NbaSyncWorker.cancelPeriodic(context)
            FootballSyncWorker.cancelPeriodic(context)
        } else {
            NbaSyncWorker.schedulePeriodic(context)
            FootballSyncWorker.schedulePeriodic(context)
        }
    }
}
