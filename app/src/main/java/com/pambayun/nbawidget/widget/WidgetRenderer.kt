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

    private data class PendingNbaRender(
        val context: Context,
        val feed: ScheduleFeed?,
        val isSyncing: Boolean,
        val forceRefresh: Boolean
    )

    @Volatile
    private var pendingNba: PendingNbaRender? = null

    fun updateAllWidgets(
        context: Context,
        feed: ScheduleFeed? = null,
        isSyncing: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        val appContext = context.applicationContext
        if (!WidgetPresence.hasNbaWidgets(appContext)) return
        synchronized(this) {
            val previous = pendingNba
            pendingNba = PendingNbaRender(
                context = appContext,
                feed = feed ?: previous?.feed,
                isSyncing = isSyncing,
                forceRefresh = forceRefresh || previous?.forceRefresh == true
            )
        }
        WidgetUpdateDebouncer.scheduleRender("nba", immediate = forceRefresh) {
            val request = synchronized(this) {
                val current = pendingNba
                pendingNba = null
                current
            } ?: return@scheduleRender
            renderAllWidgetsNow(
                context = request.context,
                feed = request.feed,
                isSyncing = request.isSyncing,
                forceRefresh = request.forceRefresh
            )
        }
    }

    fun updateAllWidgetsNow(
        context: Context,
        feed: ScheduleFeed? = null,
        isSyncing: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        val appContext = context.applicationContext
        WidgetUpdateDebouncer.cancelRender("nba")
        synchronized(this) { pendingNba = null }
        if (WidgetUpdateDebouncer.isWidgetThread()) {
            renderAllWidgetsNow(appContext, feed, isSyncing, forceRefresh)
        } else if (forceRefresh) {
            WidgetUpdateDebouncer.postAtFront {
                renderAllWidgetsNow(appContext, feed, isSyncing, forceRefresh)
            }
        } else {
            WidgetUpdateDebouncer.postSerialized {
                renderAllWidgetsNow(appContext, feed, isSyncing, forceRefresh)
            }
        }
    }

    private fun renderAllWidgetsNow(
        context: Context,
        feed: ScheduleFeed?,
        isSyncing: Boolean,
        forceRefresh: Boolean
    ) {
        val manager = AppWidgetManager.getInstance(context)
        val component = ComponentName(context, NbaWidgetProvider::class.java)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds.isEmpty()) return

        if (feed != null) {
            NbaRepository.persistScheduleForWidget(context, feed)
        }
        val resolvedFeed = feed ?: NbaRepository.loadScheduleForWidget(context)
        val hasAnyLive = resolvedFeed?.games?.any {
            FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE
        } == true
        val isFeedStale = resolvedFeed == null || FeedStatusHelper.isFeedStale(
            updatedAtEpoch = resolvedFeed.updatedAtEpoch,
            explicitStale = resolvedFeed.stale,
            hasLiveGames = hasAnyLive
        )
        val fromCache = resolvedFeed?.fromCache ?: true
        val freshness = WidgetPresetHelper.resolveFreshness(
            rawUpdatedAt = resolvedFeed?.updatedAt.orEmpty(),
            updatedAtEpoch = resolvedFeed?.updatedAtEpoch ?: 0L,
            fromCache = fromCache,
            isStale = isFeedStale,
            isSyncing = isSyncing,
            isLiveOverride = resolvedFeed?.liveOverrideApplied == true && !fromCache && !isFeedStale
        )
        val contrastSafe = WidgetPresetHelper.usesContrastSafeChrome(context)
        val layoutPreset = WidgetPresetHelper.currentPreset(context)

        // Keep the RemoteViewsService URI stable. Recreating the factory on every
        // forceRefresh caused XOS ping-pong and empty "Tap refresh" flashes.
        val refreshNonce = NbaPreferences.getWidgetRefreshNonce(context)

        val rowLimit = NbaPreferences.getWidgetRowCount(context)
        val bgColorHex = NbaPreferences.getWidgetBgColorHex(context)
        val opacityPct = NbaPreferences.getWidgetOpacity(context)
        val signature = nbaSignature(
            widgetIds = widgetIds,
            feed = resolvedFeed,
            isSyncing = isSyncing,
            rowLimit = rowLimit,
            bgColorHex = bgColorHex,
            opacityPct = opacityPct,
            layoutPreset = layoutPreset,
            contrastSafe = contrastSafe,
            context = context
        )
        if (WidgetUpdateDebouncer.shouldSkip("nba", signature, forceRefresh)) {
            WidgetUpdateDebouncer.notifyViewDataChanged(
                manager,
                widgetIds,
                R.id.widget_list,
                "nba",
                immediate = forceRefresh
            )
            return
        }

        for (appWidgetId in widgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_nba)
            val rowBadgeLabel = if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                "$rowLimit tim"
            } else {
                "$rowLimit laga"
            }
            views.setTextViewText(R.id.widget_row_badge, rowBadgeLabel)
            WidgetPresetHelper.bindFreshnessHeader(context, views, freshness)
            views.setTextColor(R.id.widget_row_badge, ContextCompat.getColor(context, R.color.widget_text_on_contrast))
            val emptyLabel = if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                "Tap refresh untuk memuat klasemen NBA"
            } else {
                "Tap refresh untuk memuat jadwal NBA"
            }
            views.setTextViewText(R.id.widget_empty, emptyLabel)

            // Render dynamic rounded-rect background honoring color + transparency 0..100%
            val options = manager.getAppWidgetOptions(appWidgetId)
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 320).coerceIn(180, 720)
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 200).coerceIn(100, 720)
            val bgBitmap = createWidgetBackgroundBitmap(widthDp, heightDp, bgColorHex, opacityPct, contrastSafe)
            views.setImageViewBitmap(R.id.widget_bg_image, bgBitmap)

            views.setInt(
                R.id.widget_row_badge,
                "setBackgroundResource",
                WidgetPresetHelper.headerBadgeBackground(opacityPct, contrastSafe)
            )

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
            views.setOnClickPendingIntent(R.id.widget_freshness_badge, appPending)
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

            // Standings peek opens the app; score/ticker rows still open match detail.
            val detailTemplate = if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
            } else {
                Intent(context, MatchDetailActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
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

        WidgetUpdateDebouncer.rememberSignature("nba", signature)
        // Notify ListView factory to reload latest cached schedule, favorites, opacity, and row count
        WidgetUpdateDebouncer.notifyViewDataChanged(
            manager,
            widgetIds,
            R.id.widget_list,
            "nba",
            immediate = forceRefresh
        )
    }

    /**
     * Redraws installed NBA widgets from disk without broadcasting APPWIDGET_UPDATE,
     * which previously ping-ponged through onUpdate() and re-enqueued sync work.
     */
    fun dispatchAppWidgetUpdate(context: Context) {
        if (!WidgetPresence.hasNbaWidgets(context)) return
        updateAllWidgets(context, isSyncing = false, forceRefresh = false)
    }

    /**
     * Generates a lightweight rounded-rectangle Bitmap with exact ARGB color, opacity (0..100%),
     * and a crisp thin subtle border. Shared between the homescreen RemoteViews and in-app preview.
     */
    fun createWidgetBackgroundBitmap(
        widthDp: Int,
        heightDp: Int,
        colorHex: String,
        opacityPct: Int,
        contrastSafe: Boolean = false
    ): Bitmap {
        val key = WidgetBitmapHelper.backgroundCacheKey(widthDp, heightDp, colorHex, opacityPct, contrastSafe)
        WidgetBitmapHelper.cachedBackground(key)?.let { return it }
        val bitmap = createBackgroundBitmap(
            widthDp = widthDp,
            heightDp = heightDp,
            colorHex = colorHex,
            opacityPct = opacityPct,
            contrastSafe = contrastSafe,
            scale = 1.25f,
            maxSide = WidgetBitmapHelper.widgetBackgroundMaxSidePx().toFloat()
        )
        WidgetBitmapHelper.rememberBackground(key, bitmap)
        return bitmap
    }

    fun createBackgroundBitmap(
        widthDp: Int,
        heightDp: Int,
        colorHex: String,
        opacityPct: Int,
        contrastSafe: Boolean = false,
        scale: Float = 2.0f,
        maxSide: Float = 680f
    ): Bitmap {
        val rawW = (widthDp.coerceAtLeast(160) * scale)
        val rawH = (heightDp.coerceAtLeast(90) * scale)
        val fit = minOf(1f, maxSide / maxOf(rawW, rawH))
        val w = (rawW * fit).toInt().coerceAtLeast(120)
        val h = (rawH * fit).toInt().coerceAtLeast(80)

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val baseColor = runCatching { Color.parseColor(colorHex) }.getOrDefault(Color.BLACK)
        val clampedOpacity = opacityPct.coerceIn(0, 100)
        val minContrastOpacity = if (contrastSafe) 60 else 0
        val effectiveOpacity = maxOf(clampedOpacity, minContrastOpacity)
        val alpha = ((effectiveOpacity * 255f) / 100f).toInt().coerceIn(0, 255)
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

    private fun nbaSignature(
        widgetIds: IntArray,
        feed: ScheduleFeed?,
        isSyncing: Boolean,
        rowLimit: Int,
        bgColorHex: String,
        opacityPct: Int,
        layoutPreset: String,
        contrastSafe: Boolean,
        context: Context
    ): String {
        val games = (feed?.games.orEmpty() + feed?.playoffs.orEmpty()).joinToString(";") { game ->
            "${game.eventId}:${game.status}:${game.away.score}:${game.home.score}:${game.statusText}"
        }
        return listOf(
            widgetIds.joinToString(","),
            feed?.updatedAtEpoch ?: 0L,
            feed?.liveOverrideEpoch ?: 0L,
            feed?.stale ?: true,
            isSyncing,
            rowLimit,
            bgColorHex,
            opacityPct,
            layoutPreset,
            contrastSafe,
            NbaPreferences.getFavoriteTeams(context).sorted().joinToString(","),
            NbaPreferences.getFavoriteGames(context).sorted().joinToString(","),
            NbaPreferences.getPinnedGames(context).sorted().joinToString(","),
            NbaPreferences.getPinnedTeam(context),
            games
        ).joinToString("|")
    }
}
