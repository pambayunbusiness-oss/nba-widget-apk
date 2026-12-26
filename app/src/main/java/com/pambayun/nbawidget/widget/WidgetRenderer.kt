package com.pambayun.nbawidget.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.pambayun.nbawidget.R
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.data.NbaRepository
import com.pambayun.nbawidget.data.ScheduleFeed
import com.pambayun.nbawidget.ui.MainActivity
import com.pambayun.nbawidget.ui.MatchDetailActivity

object WidgetRenderer {

    fun updateAllWidgets(
        context: Context,
        feed: ScheduleFeed? = null,
        isSyncing: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, NbaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds.isEmpty()) return

        val resolvedFeed = feed ?: NbaRepository.loadCachedSchedule(context)
        val hasFreshLive = resolvedFeed?.games?.any { game ->
            FeedStatusHelper.evaluateMatchFreshness(
                rawStatus = game.status,
                startEpoch = game.tipoffEpoch,
                feedUpdatedAtEpoch = game.feedUpdatedAtEpoch.takeIf { it > 0L } ?: resolvedFeed.updatedAtEpoch,
                explicitFeedStale = game.feedStale || resolvedFeed.stale,
                fromCache = game.fromCache || resolvedFeed.fromCache,
                isBasketball = true
            ).state == FeedStatusHelper.MatchState.LIVE_FRESH
        } == true
        val hasAnyLive = resolvedFeed?.games?.any {
            FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE
        } == true
        val isFeedStale = resolvedFeed == null || FeedStatusHelper.isFeedStale(
            updatedAtEpoch = resolvedFeed.updatedAtEpoch,
            explicitStale = resolvedFeed.stale,
            hasLiveGames = hasAnyLive
        )
        val fromCache = resolvedFeed?.fromCache ?: true
        val headerLabel = FeedStatusHelper.buildWidgetHeaderLabel(
            rawUpdatedAt = resolvedFeed?.updatedAt.orEmpty(),
            updatedAtEpoch = resolvedFeed?.updatedAtEpoch ?: 0L,
            fromCache = fromCache,
            isStale = isFeedStale,
            isSyncing = isSyncing,
            isLiveOverride = resolvedFeed?.liveOverrideApplied == true && !fromCache && !isFeedStale
        )
        val dotColor = when {
            isSyncing -> ContextCompat.getColor(context, R.color.accent_gold)
            hasFreshLive -> ContextCompat.getColor(context, R.color.status_live_red)
            fromCache || isFeedStale -> ContextCompat.getColor(context, R.color.accent_gold)
            else -> ContextCompat.getColor(context, R.color.accent_favorite_green)
        }

        val refreshNonce = if (forceRefresh) {
            NbaPreferences.bumpWidgetRefreshNonce(context)
        } else {
            NbaPreferences.getWidgetRefreshNonce(context)
        }

        val rowLimit = NbaPreferences.getWidgetRowCount(context)
        val bgColorHex = NbaPreferences.getWidgetBgColorHex(context)
        val opacityPct = NbaPreferences.getWidgetOpacity(context)

        for (appWidgetId in widgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_nba)
            views.setTextViewText(R.id.widget_row_badge, "$rowLimit laga")
            views.setTextViewText(R.id.widget_clock_wib, headerLabel)
            views.setTextColor(R.id.widget_status_dot, dotColor)

            // Render dynamic rounded-rect background honoring color + transparency 0..100%
            val options = manager.getAppWidgetOptions(appWidgetId)
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 320).coerceIn(180, 720)
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 200).coerceIn(100, 720)
            val bgBitmap = createBackgroundBitmap(widthDp, heightDp, bgColorHex, opacityPct)
            views.setImageViewBitmap(R.id.widget_bg_image, bgBitmap)

            // Adjust header badge scrim cleanly for transparent vs solid modes
            val badgeDrawable = if (opacityPct <= 55) {
                R.drawable.widget_badge_transparent
            } else {
                R.drawable.widget_badge_final
            }
            views.setInt(R.id.widget_row_badge, "setBackgroundResource", badgeDrawable)

            // Header click opens MainActivity so user can tweak rows/colors/favorites easily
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
            views.setOnClickPendingIntent(R.id.widget_nba_logo, appPending)
            views.setOnClickPendingIntent(R.id.widget_clock_wib, appPending)
            views.setOnClickPendingIntent(R.id.widget_row_badge, appPending)

            // Refresh button broadcast
            val refreshIntent = Intent(context, NbaWidgetProvider::class.java).apply {
                action = NbaWidgetProvider.ACTION_REFRESH
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                900 + appWidgetId,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPending)

            // Bind RemoteViewsService adapter with monotonic nonce URI so XOS drops stale factories
            val serviceIntent = Intent(context, NbaWidgetListService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                data = Uri.parse("nbawidget://list/$appWidgetId?nonce=$refreshNonce")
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

        // Notify ListView factory to reload latest cached schedule, favorites, opacity, and row count
        @Suppress("DEPRECATION")
        manager.notifyAppWidgetViewDataChanged(widgetIds, R.id.widget_list)
    }

    /**
     * Explicitly dispatches ACTION_APPWIDGET_UPDATE so NbaWidgetProvider.onUpdate executes
     * without re-triggering an infinite network sync loop.
     */
    fun dispatchAppWidgetUpdate(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, NbaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds.isEmpty()) return
        val updateIntent = Intent(context, NbaWidgetProvider::class.java).apply {
            action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds)
            putExtra(NbaWidgetProvider.EXTRA_SKIP_SYNC, true)
        }
        context.sendBroadcast(updateIntent)
    }

    /**
     * Generates a lightweight rounded-rectangle Bitmap with exact ARGB color, opacity (0..100%),
     * and a crisp thin subtle border. Shared between the homescreen RemoteViews and in-app preview.
     */
    fun createBackgroundBitmap(
        widthDp: Int,
        heightDp: Int,
        colorHex: String,
        opacityPct: Int
    ): Bitmap {
        val scale = 2.0f
        val maxSide = 680f
        val rawW = (widthDp.coerceAtLeast(160) * scale)
        val rawH = (heightDp.coerceAtLeast(90) * scale)
        val fit = minOf(1f, maxSide / maxOf(rawW, rawH))
        val w = (rawW * fit).toInt().coerceAtLeast(120)
        val h = (rawH * fit).toInt().coerceAtLeast(80)

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val baseColor = runCatching { Color.parseColor(colorHex) }.getOrDefault(Color.BLACK)
        val clampedOpacity = opacityPct.coerceIn(0, 100)
        val alpha = ((clampedOpacity * 255f) / 100f).toInt().coerceIn(0, 255)
        val fillColor = Color.argb(alpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))

        val strokePx = (1.1f * scale * fit).coerceAtLeast(1.2f)
        val inset = strokePx / 2f + 0.5f
        val cornerRadius = (18f * scale * fit).coerceAtMost(minOf(w, h) * 0.25f)
        val rect = RectF(inset, inset, w - inset, h - inset)

        if (alpha > 0) {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = fillColor
            }
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, fillPaint)
        }

        // Subtle crisp border so widget edges stay elegant even in 0% fully transparent mode
        val borderAlpha = if (clampedOpacity <= 15) 95 else 70
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            color = Color.argb(borderAlpha, 255, 255, 255)
        }
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, borderPaint)

        return bitmap
    }
}
