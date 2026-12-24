package com.pambayun.nbawidget.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.ui.MainActivity
import com.pambayun.nbawidget.ui.MatchDetailActivity

object WidgetRenderer {

    @Suppress("UNUSED_PARAMETER")
    fun updateAllWidgets(context: Context, feed: ScheduleFeed? = null) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, NbaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds.isEmpty()) return

        val rowLimit = NbaPreferences.getWidgetRowCount(context)

        for (appWidgetId in widgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_nba)
            views.setTextViewText(R.id.widget_row_badge, "$rowLimit laga")

            // Header click opens MainActivity so user can tweak rows/favorites/history easily
            val appIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val appPending = PendingIntent.getActivity(
                context,
                800 + appWidgetId,
                appIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_title, appPending)
            views.setOnClickPendingIntent(R.id.widget_row_badge, appPending)

            // Refresh button broadcast
            val refreshIntent = Intent(context, NbaWidgetProvider::class.java).apply {
                action = NbaWidgetProvider.ACTION_REFRESH
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                900 + appWidgetId,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPending)

            // Bind RemoteViewsService adapter for adaptive/scrollable ListView (safe on Infinix XOS)
            val serviceIntent = Intent(context, NbaWidgetListService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                // Unique URI prevents launchers from recycling stale adapter instances
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.widget_list, serviceIntent)
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)

            // PendingIntent template for tapping any row inside ListView -> MatchDetailActivity
            val detailTemplate = Intent(context, MatchDetailActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val templateFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val templatePending = PendingIntent.getActivity(
                context,
                1000 + appWidgetId,
                detailTemplate,
                templateFlags
            )
            views.setPendingIntentTemplate(R.id.widget_list, templatePending)

            manager.updateAppWidget(appWidgetId, views)
        }

        // Notify ListView factory to reload latest cached schedule, favorites, and row count
        @Suppress("DEPRECATION")
        manager.notifyAppWidgetViewDataChanged(widgetIds, R.id.widget_list)
    }
}
