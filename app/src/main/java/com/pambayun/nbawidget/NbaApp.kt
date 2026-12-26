package com.pambayun.nbawidget

import android.app.Application
import com.pambayun.nbawidget.widget.FootballSyncWorker
import com.pambayun.nbawidget.widget.NbaSyncWorker

class NbaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NbaSyncWorker.schedulePeriodic(this)
        FootballSyncWorker.schedulePeriodic(this)
        com.pambayun.nbawidget.widget.WidgetCacheHydrator.hydrateAndRefreshWidgets(this)
    }
}
