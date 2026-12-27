package com.pambayun.nbawidget

import android.app.Application
import com.pambayun.nbawidget.widget.FavoriteTeamSyncWorker
import com.pambayun.nbawidget.widget.FootballSyncWorker
import com.pambayun.nbawidget.widget.NbaSyncWorker

class NbaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NbaSyncWorker.schedulePeriodic(this)
        FootballSyncWorker.schedulePeriodic(this)
        FavoriteTeamSyncWorker.schedulePeriodic(this)
        // Disk JSON parse + widget redraw must not block Application.onCreate / first frame.
        Thread({
            com.pambayun.nbawidget.widget.WidgetCacheHydrator.hydrateAndRefreshWidgets(this)
        }, "widget-cache-hydrate").start()
    }
}
