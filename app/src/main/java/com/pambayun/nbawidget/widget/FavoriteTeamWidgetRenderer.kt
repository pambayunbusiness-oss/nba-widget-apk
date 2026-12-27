package com.pambayun.nbawidget.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FavoriteTeamPreferences
import com.pambayun.nbawidget.data.FavoriteTeamScheduleAggregator
import com.pambayun.nbawidget.data.FootballPreferences
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.ui.FavoriteTeamWidgetConfigActivity
import com.pambayun.nbawidget.ui.FootballMatchDetailActivity

object FavoriteTeamWidgetRenderer {

    private data class PendingRender(
        val context: Context,
        val isSyncing: Boolean,
        val forceRefresh: Boolean
    )

    @Volatile
    private var pending: PendingRender? = null

    fun updateWidgets(
        context: Context,
        isSyncing: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        val appContext = context.applicationContext
        if (!WidgetPresence.hasFavoriteTeamWidgets(appContext)) return
        synchronized(this) {
            val previous = pending
            pending = PendingRender(
                context = appContext,
                isSyncing = isSyncing,
                forceRefresh = forceRefresh || previous?.forceRefresh == true
            )
        }
        WidgetUpdateDebouncer.scheduleRender(SIGNATURE_KEY, immediate = forceRefresh) {
            val request = synchronized(this) {
                val current = pending
                pending = null
                current
            } ?: return@scheduleRender
            renderNow(
                context = request.context,
                isSyncing = request.isSyncing,
                forceRefresh = request.forceRefresh
            )
        }
    }

    fun updateWidgetsNow(
        context: Context,
        isSyncing: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        val appContext = context.applicationContext
        WidgetUpdateDebouncer.cancelRender(SIGNATURE_KEY)
        synchronized(this) { pending = null }
        if (WidgetUpdateDebouncer.isWidgetThread()) {
            renderNow(appContext, isSyncing, forceRefresh)
        } else if (forceRefresh) {
            WidgetUpdateDebouncer.postAtFront {
                renderNow(appContext, isSyncing, forceRefresh)
            }
        } else {
            WidgetUpdateDebouncer.postSerialized {
                renderNow(appContext, isSyncing, forceRefresh)
            }
        }
    }

    private fun renderNow(
        context: Context,
        isSyncing: Boolean,
        forceRefresh: Boolean
    ) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, FavoriteTeamWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds.isEmpty()) return

        val rowLimit = FootballPreferences.getWidgetRowCount(context)
        val bgColorHex = FootballPreferences.getWidgetBgColorHex(context)
        val opacityPct = FootballPreferences.getWidgetOpacity(context)
        val contrastSafe = WidgetPresetHelper.usesContrastSafeChrome(context)
        val refreshNonce = NbaPreferences.getWidgetRefreshNonce(context)
        val snapshots = widgetIds.associateWith { widgetId ->
            val team = FavoriteTeamPreferences.resolveTeam(context, widgetId)
            FavoriteTeamScheduleAggregator.loadSnapshot(context, team, rowLimit)
        }
        val signature = buildSignature(
            widgetIds = widgetIds,
            snapshots = snapshots,
            isSyncing = isSyncing,
            rowLimit = rowLimit,
            bgColorHex = bgColorHex,
            opacityPct = opacityPct,
            contrastSafe = contrastSafe
        )
        if (WidgetUpdateDebouncer.shouldSkip(SIGNATURE_KEY, signature, forceRefresh)) {
            WidgetUpdateDebouncer.notifyViewDataChanged(
                manager,
                widgetIds,
                R.id.widget_list,
                SIGNATURE_KEY,
                immediate = forceRefresh
            )
            return
        }

        for (appWidgetId in widgetIds) {
            val snapshot = snapshots[appWidgetId] ?: continue
            val views = RemoteViews(context.packageName, R.layout.widget_favorite_team)
            views.setTextViewText(R.id.widget_title, snapshot.teamCode)
            views.setTextViewText(R.id.widget_row_badge, "${snapshot.matches.size} laga")
            val freshness = WidgetPresetHelper.resolveFreshness(
                rawUpdatedAt = snapshot.updatedAt,
                updatedAtEpoch = snapshot.updatedAtEpoch,
                fromCache = snapshot.fromCache,
                isStale = snapshot.stale,
                isSyncing = isSyncing,
                isLiveOverride = snapshot.hasLive && !snapshot.fromCache && !snapshot.stale
            )
            WidgetPresetHelper.bindFreshnessHeader(context, views, freshness)
            views.setTextColor(R.id.widget_row_badge, ContextCompat.getColor(context, R.color.widget_text_on_contrast))
            views.setTextViewText(
                R.id.widget_empty,
                "Belum ada jadwal lanjutan untuk ${snapshot.teamCode} di cache"
            )

            val options = manager.getAppWidgetOptions(appWidgetId)
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 320).coerceIn(180, 720)
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 200).coerceIn(100, 720)
            val bgBitmap = WidgetRenderer.createWidgetBackgroundBitmap(
                widthDp,
                heightDp,
                bgColorHex,
                opacityPct,
                contrastSafe
            )
            views.setImageViewBitmap(R.id.widget_bg_image, bgBitmap)
            views.setInt(
                R.id.widget_row_badge,
                "setBackgroundResource",
                WidgetPresetHelper.headerBadgeBackground(opacityPct, contrastSafe)
            )

            val configIntent = Intent(context, FavoriteTeamWidgetConfigActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(FavoriteTeamWidgetConfigActivity.EXTRA_RECONFIGURE, true)
            }
            val requestBase = 8000
            val configPending = PendingIntent.getActivity(
                context,
                requestBase + appWidgetId,
                configIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_title, configPending)
            views.setOnClickPendingIntent(R.id.widget_league_logo, configPending)
            views.setOnClickPendingIntent(R.id.widget_clock_wib, configPending)
            views.setOnClickPendingIntent(R.id.widget_freshness_badge, configPending)
            views.setOnClickPendingIntent(R.id.widget_row_badge, configPending)

            val refreshIntent = Intent(context, FavoriteTeamWidgetProvider::class.java).apply {
                action = FavoriteTeamWidgetProvider.ACTION_REFRESH
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                requestBase + 100 + appWidgetId,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPending)

            val serviceIntent = Intent(context, FavoriteTeamWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                data = Uri.parse("favoriteteamwidget://$appWidgetId?nonce=$refreshNonce")
            }
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.widget_list, serviceIntent)
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)

            val detailTemplate = Intent(context, FootballMatchDetailActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val templateFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val templatePending = PendingIntent.getActivity(
                context,
                requestBase + 150 + appWidgetId,
                detailTemplate,
                templateFlags
            )
            views.setPendingIntentTemplate(R.id.widget_list, templatePending)
            manager.updateAppWidget(appWidgetId, views)
        }

        WidgetUpdateDebouncer.rememberSignature(SIGNATURE_KEY, signature)
        WidgetUpdateDebouncer.notifyViewDataChanged(
            manager,
            widgetIds,
            R.id.widget_list,
            SIGNATURE_KEY,
            immediate = forceRefresh
        )
    }

    private fun buildSignature(
        widgetIds: IntArray,
        snapshots: Map<Int, com.pambayun.nbawidget.data.FavoriteTeamScheduleSnapshot>,
        isSyncing: Boolean,
        rowLimit: Int,
        bgColorHex: String,
        opacityPct: Int,
        contrastSafe: Boolean
    ): String {
        val body = widgetIds.joinToString(";") { id ->
            val snap = snapshots[id]
            val games = snap?.matches.orEmpty().joinToString(",") { match ->
                val game = match.game
                "${game.eventId}:${game.status}:${game.home.score}:${game.away.score}:${game.penHome}:${game.penAway}:${game.statusText}"
            }
            "$id:${snap?.teamCode}:$games"
        }
        return listOf(
            body,
            isSyncing,
            rowLimit,
            bgColorHex,
            opacityPct,
            contrastSafe
        ).joinToString("|")
    }

    private const val SIGNATURE_KEY = "favorite-team"
}
