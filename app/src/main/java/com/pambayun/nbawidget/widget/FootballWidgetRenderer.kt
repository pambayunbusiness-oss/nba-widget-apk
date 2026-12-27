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
import com.pambayun.nbawidget.data.FeedStatusHelper
import com.pambayun.nbawidget.data.FootballLeague
import com.pambayun.nbawidget.data.FootballPreferences
import com.pambayun.nbawidget.data.FootballRepository
import com.pambayun.nbawidget.data.FootballScheduleFeed
import com.pambayun.nbawidget.data.NbaPreferences
import com.pambayun.nbawidget.ui.FootballMatchDetailActivity
import com.pambayun.nbawidget.ui.MainActivity

object FootballWidgetRenderer {

    private data class PendingLeagueRender(
        val context: Context,
        val league: FootballLeague,
        val feed: FootballScheduleFeed?,
        val isSyncing: Boolean,
        val forceRefresh: Boolean
    )

    private val pendingLeague = mutableMapOf<String, PendingLeagueRender>()

    fun updateAllFootballWidgets(
        context: Context,
        isSyncing: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        updateLeagueWidgets(context, FootballLeague.EPL, isSyncing = isSyncing, forceRefresh = forceRefresh)
        updateLeagueWidgets(context, FootballLeague.SERIE_A, isSyncing = isSyncing, forceRefresh = forceRefresh)
        updateLeagueWidgets(context, FootballLeague.UCL, isSyncing = isSyncing, forceRefresh = forceRefresh)
    }

    fun updateLeagueWidgets(
        context: Context,
        league: FootballLeague,
        feed: FootballScheduleFeed? = null,
        isSyncing: Boolean = false,
        forceRefresh: Boolean = false,
        refreshNonceOverride: Int? = null
    ) {
        val appContext = context.applicationContext
        if (!WidgetPresence.hasFootballWidgets(appContext, league)) return
        val key = "football-${league.key}"
        synchronized(this) {
            val previous = pendingLeague[key]
            pendingLeague[key] = PendingLeagueRender(
                context = appContext,
                league = league,
                feed = feed ?: previous?.feed,
                isSyncing = isSyncing,
                forceRefresh = forceRefresh || previous?.forceRefresh == true
            )
        }
        WidgetUpdateDebouncer.scheduleRender(key, immediate = forceRefresh) {
            val request = synchronized(this) { pendingLeague.remove(key) } ?: return@scheduleRender
            renderLeagueWidgetsNow(
                context = request.context,
                league = request.league,
                feed = request.feed,
                isSyncing = request.isSyncing,
                forceRefresh = request.forceRefresh,
                refreshNonceOverride = refreshNonceOverride
            )
        }
    }

    fun updateLeagueWidgetsNow(
        context: Context,
        league: FootballLeague,
        feed: FootballScheduleFeed? = null,
        isSyncing: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        val appContext = context.applicationContext
        val key = "football-${league.key}"
        WidgetUpdateDebouncer.cancelRender(key)
        synchronized(this) { pendingLeague.remove(key) }
        if (WidgetUpdateDebouncer.isWidgetThread()) {
            renderLeagueWidgetsNow(appContext, league, feed, isSyncing, forceRefresh, null)
        } else if (forceRefresh) {
            WidgetUpdateDebouncer.postAtFront {
                renderLeagueWidgetsNow(appContext, league, feed, isSyncing, forceRefresh, null)
            }
        } else {
            WidgetUpdateDebouncer.postSerialized {
                renderLeagueWidgetsNow(appContext, league, feed, isSyncing, forceRefresh, null)
            }
        }
    }

    private fun renderLeagueWidgetsNow(
        context: Context,
        league: FootballLeague,
        feed: FootballScheduleFeed?,
        isSyncing: Boolean,
        forceRefresh: Boolean,
        refreshNonceOverride: Int?
    ) {
        val manager = AppWidgetManager.getInstance(context)
        val providerClass = providerClassFor(league)
        val component = ComponentName(context, providerClass)
        val widgetIds = manager.getAppWidgetIds(component)
        if (widgetIds.isEmpty()) return

        if (feed != null) {
            FootballRepository.persistScheduleForWidget(context, league, feed)
        }
        val resolvedFeed = feed ?: FootballRepository.loadScheduleForWidget(context, league)
        val hasAnyLive = resolvedFeed?.games?.any {
            FeedStatusHelper.normalizeStatus(it.status) == FeedStatusHelper.STATUS_LIVE
        } == true
        val isFeedStale = resolvedFeed == null || FeedStatusHelper.isFeedStale(
            updatedAtEpoch = resolvedFeed.updatedAtEpoch,
            explicitStale = resolvedFeed.stale,
            hasLiveGames = hasAnyLive
        )
        val fromCache = resolvedFeed?.fromCache ?: true
        val standingsFeed = if (WidgetPresetHelper.isStandingsPeek(context)) {
            FootballRepository.loadCachedStandings(context, league)
        } else {
            null
        }
        val freshness = WidgetPresetHelper.resolveFreshness(
            rawUpdatedAt = standingsFeed?.updatedAt?.ifBlank { resolvedFeed?.updatedAt.orEmpty() }
                ?: resolvedFeed?.updatedAt.orEmpty(),
            updatedAtEpoch = standingsFeed?.updatedAtEpoch?.takeIf { it > 0L }
                ?: resolvedFeed?.updatedAtEpoch ?: 0L,
            fromCache = standingsFeed?.fromCache ?: fromCache,
            isStale = standingsFeed?.stale ?: isFeedStale,
            isSyncing = isSyncing,
            isLiveOverride = resolvedFeed?.liveOverrideApplied == true && !fromCache && !isFeedStale
        )
        val contrastSafe = WidgetPresetHelper.usesContrastSafeChrome(context)
        val layoutPreset = WidgetPresetHelper.currentPreset(context)

        val refreshNonce = refreshNonceOverride ?: NbaPreferences.getWidgetRefreshNonce(context)
        val signature = footballSignature(
            widgetIds = widgetIds,
            league = league,
            feed = resolvedFeed,
            isSyncing = isSyncing,
            rowLimit = FootballPreferences.getWidgetRowCount(context),
            bgColorHex = FootballPreferences.getWidgetBgColorHex(context),
            opacityPct = FootballPreferences.getWidgetOpacity(context),
            layoutPreset = layoutPreset,
            contrastSafe = contrastSafe,
            context = context
        )
        val signatureKey = "football-${league.key}"
        if (WidgetUpdateDebouncer.shouldSkip(signatureKey, signature, forceRefresh)) {
            WidgetUpdateDebouncer.notifyViewDataChanged(
                manager,
                widgetIds,
                R.id.widget_list,
                signatureKey,
                immediate = forceRefresh
            )
            return
        }

        val layoutRes = layoutResFor(league)
        val shortTitle = shortTitleFor(league)
        val fallbackLogoRes = fallbackLogoResFor(league)
        val refreshAction = refreshActionFor(league)
        val rowLimit = FootballPreferences.getWidgetRowCount(context)
        val bgColorHex = FootballPreferences.getWidgetBgColorHex(context)
        val opacityPct = FootballPreferences.getWidgetOpacity(context)
        val leagueLogoBitmap = FootballRepository.getCachedLogoBitmap(context, "league_${league.key}")

        for (appWidgetId in widgetIds) {
            val views = RemoteViews(context.packageName, layoutRes)
            views.setTextViewText(R.id.widget_title, shortTitle)
            val rowBadgeLabel = if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                "$rowLimit klub"
            } else {
                "$rowLimit laga"
            }
            views.setTextViewText(R.id.widget_row_badge, rowBadgeLabel)
            WidgetPresetHelper.bindFreshnessHeader(context, views, freshness)
            views.setTextColor(R.id.widget_row_badge, ContextCompat.getColor(context, R.color.widget_text_on_contrast))
            val emptyLabel = if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                "Tap refresh untuk memuat klasemen $shortTitle"
            } else {
                "Tap refresh untuk memuat jadwal $shortTitle"
            }
            views.setTextViewText(R.id.widget_empty, emptyLabel)

            if (league == FootballLeague.UCL) {
                views.setImageViewResource(R.id.widget_league_logo, R.drawable.ic_league_ucl)
            } else if (leagueLogoBitmap != null) {
                val scaledLeagueLogo = WidgetBitmapHelper.forWidgetRow(leagueLogoBitmap) ?: leagueLogoBitmap
                views.setImageViewBitmap(R.id.widget_league_logo, scaledLeagueLogo)
            } else {
                views.setImageViewResource(R.id.widget_league_logo, fallbackLogoRes)
            }

            // Reuse exact NBA dynamic color + transparency + thin crisp border renderer
            val options = manager.getAppWidgetOptions(appWidgetId)
            val widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 320).coerceIn(180, 720)
            val heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 200).coerceIn(100, 720)
            val bgBitmap = WidgetRenderer.createWidgetBackgroundBitmap(widthDp, heightDp, bgColorHex, opacityPct, contrastSafe)
            views.setImageViewBitmap(R.id.widget_bg_image, bgBitmap)

            views.setInt(
                R.id.widget_row_badge,
                "setBackgroundResource",
                WidgetPresetHelper.headerBadgeBackground(opacityPct, contrastSafe)
            )

            // Header click opens MainActivity directly to Football tab for this league
            val appIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_OPEN_SPORT, MainActivity.SPORT_FOOTBALL)
                putExtra(MainActivity.EXTRA_OPEN_LEAGUE, league.key)
            }
            val requestBase = 2000 + league.ordinal * 200
            val appPending = PendingIntent.getActivity(
                context,
                requestBase + appWidgetId,
                appIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_title, appPending)
            views.setOnClickPendingIntent(R.id.widget_league_logo, appPending)
            views.setOnClickPendingIntent(R.id.widget_clock_wib, appPending)
            views.setOnClickPendingIntent(R.id.widget_freshness_badge, appPending)
            views.setOnClickPendingIntent(R.id.widget_row_badge, appPending)

            // Refresh button broadcast specific to this league widget
            val refreshIntent = Intent(context, providerClass).apply {
                action = refreshAction
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            val refreshPending = PendingIntent.getBroadcast(
                context,
                requestBase + 100 + appWidgetId,
                refreshIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_btn_refresh, refreshPending)

            // Unique URI per league, widget ID, and refresh nonce so XOS launcher never recycles stale adapter
            val serviceIntent = Intent(context, FootballWidgetListService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(FootballWidgetListService.EXTRA_LEAGUE_KEY, league.key)
                data = Uri.parse("footballwidget://${league.key}/$appWidgetId?nonce=$refreshNonce")
            }
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.widget_list, serviceIntent)
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)

            // Standings peek opens the football tab; score/ticker rows still open match detail.
            val detailTemplate = if (layoutPreset == WidgetPresetHelper.PRESET_STANDINGS_PEEK) {
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(MainActivity.EXTRA_OPEN_SPORT, MainActivity.SPORT_FOOTBALL)
                    putExtra(MainActivity.EXTRA_OPEN_LEAGUE, league.key)
                }
            } else {
                Intent(context, FootballMatchDetailActivity::class.java).apply {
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
                requestBase + 150 + appWidgetId,
                detailTemplate,
                templateFlags
            )
            views.setPendingIntentTemplate(R.id.widget_list, templatePending)

            manager.updateAppWidget(appWidgetId, views)
        }

        WidgetUpdateDebouncer.rememberSignature(signatureKey, signature)
        WidgetUpdateDebouncer.notifyViewDataChanged(
            manager,
            widgetIds,
            R.id.widget_list,
            signatureKey,
            immediate = forceRefresh
        )
    }

    fun dispatchAllLeagueUpdates(context: Context) {
        FootballLeague.values().forEach { dispatchLeagueWidgetUpdate(context, it) }
    }

    fun dispatchLeagueWidgetUpdate(context: Context, league: FootballLeague) {
        if (!WidgetPresence.hasFootballWidgets(context, league)) return
        updateLeagueWidgets(context, league, isSyncing = false, forceRefresh = false)
    }

    fun providerClassFor(league: FootballLeague): Class<*> = when (league) {
        FootballLeague.EPL -> EplWidgetProvider::class.java
        FootballLeague.SERIE_A -> SerieAWidgetProvider::class.java
        FootballLeague.UCL -> UclWidgetProvider::class.java
    }

    fun layoutResFor(league: FootballLeague): Int = when (league) {
        FootballLeague.EPL -> R.layout.widget_epl
        FootballLeague.SERIE_A -> R.layout.widget_seriea
        FootballLeague.UCL -> R.layout.widget_ucl
    }

    fun shortTitleFor(league: FootballLeague): String = when (league) {
        FootballLeague.EPL -> "Premier League"
        FootballLeague.SERIE_A -> "Serie A"
        FootballLeague.UCL -> "UCL"
    }

    fun fallbackLogoResFor(league: FootballLeague): Int = when (league) {
        FootballLeague.EPL -> R.drawable.ic_league_epl
        FootballLeague.SERIE_A -> R.drawable.ic_league_seriea
        FootballLeague.UCL -> R.drawable.ic_league_ucl
    }

    fun refreshActionFor(league: FootballLeague): String = when (league) {
        FootballLeague.EPL -> EplWidgetProvider.ACTION_REFRESH
        FootballLeague.SERIE_A -> SerieAWidgetProvider.ACTION_REFRESH
        FootballLeague.UCL -> UclWidgetProvider.ACTION_REFRESH
    }

    private fun footballSignature(
        widgetIds: IntArray,
        league: FootballLeague,
        feed: FootballScheduleFeed?,
        isSyncing: Boolean,
        rowLimit: Int,
        bgColorHex: String,
        opacityPct: Int,
        layoutPreset: String,
        contrastSafe: Boolean,
        context: Context
    ): String {
        val games = (feed?.games.orEmpty() + feed?.recentResults.orEmpty()).joinToString(";") { game ->
            "${game.eventId}:${game.status}:${game.home.score}:${game.away.score}:${game.statusText}:${game.matchClock}"
        }
        return listOf(
            widgetIds.joinToString(","),
            league.key,
            feed?.updatedAtEpoch ?: 0L,
            feed?.liveOverrideEpoch ?: 0L,
            feed?.stale ?: true,
            isSyncing,
            rowLimit,
            bgColorHex,
            opacityPct,
            layoutPreset,
            contrastSafe,
            FootballPreferences.getFavoriteClubs(context).sorted().joinToString(","),
            FootballPreferences.getFavoriteGames(context).sorted().joinToString(","),
            FootballPreferences.getPinnedGames(context, league.key).sorted().joinToString(","),
            FootballPreferences.getPinnedClub(context, league.key),
            games
        ).joinToString("|")
    }
}
