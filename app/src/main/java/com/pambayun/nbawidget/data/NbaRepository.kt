package com.pambayun.nbawidget.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pambayun.nbawidget.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object NbaRepository {
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 12000
    private const val LOGO_TARGET_PX = 72

    private fun cacheDir(context: Context): File =
        File(context.filesDir, "nba_cache").apply { mkdirs() }

    private fun gamesCacheDir(context: Context): File =
        File(cacheDir(context), "games").apply { mkdirs() }

    private fun logosCacheDir(context: Context): File =
        File(cacheDir(context), "logos").apply { mkdirs() }

    private fun scheduleFile(context: Context): File =
        File(cacheDir(context), "schedule.json")

    private fun seasonResultsFile(context: Context): File =
        File(cacheDir(context), "season_results.json")

    private fun gameDetailFile(context: Context, eventId: String): File =
        File(gamesCacheDir(context), "$eventId.json")

    fun loadCachedSchedule(context: Context): ScheduleFeed? {
        val file = scheduleFile(context)
        if (!file.exists()) return null
        return runCatching {
            NbaJsonParser.parseSchedule(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedSeasonResults(context: Context): SeasonResultsFeed? {
        val file = seasonResultsFile(context)
        if (!file.exists()) return null
        return runCatching {
            NbaJsonParser.parseSeasonResults(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedGameDetail(context: Context, eventId: String): GameDetail? {
        val file = gameDetailFile(context, eventId)
        if (!file.exists()) return null
        return runCatching {
            NbaJsonParser.parseGameDetail(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    suspend fun fetchSchedule(context: Context): ScheduleFeed? = withContext(Dispatchers.IO) {
        val url = "${BuildConfig.FEED_BASE_URL}schedule.json?t=${System.currentTimeMillis()}"
        val body = httpGetText(url)
        if (!body.isNullOrBlank()) {
            val parsed = runCatching { NbaJsonParser.parseSchedule(body, fromCache = false) }.getOrNull()
            if (parsed != null) {
                runCatching { scheduleFile(context).writeText(body, Charsets.UTF_8) }
                // Pre-cache logos for the nearest 15 widget candidate games
                parsed.games.take(15).forEach { game ->
                    downloadAndCacheLogo(context, game.away.code, game.away.logo)
                    downloadAndCacheLogo(context, game.home.code, game.home.logo)
                }
                return@withContext parsed
            }
        }
        loadCachedSchedule(context)
    }

    suspend fun fetchSeasonResults(context: Context): SeasonResultsFeed? = withContext(Dispatchers.IO) {
        val url = "${BuildConfig.FEED_BASE_URL}season_results.json?t=${System.currentTimeMillis()}"
        val body = httpGetText(url)
        if (!body.isNullOrBlank()) {
            val parsed = runCatching { NbaJsonParser.parseSeasonResults(body, fromCache = false) }.getOrNull()
            if (parsed != null) {
                runCatching { seasonResultsFile(context).writeText(body, Charsets.UTF_8) }
                return@withContext parsed
            }
        }
        loadCachedSeasonResults(context)
    }

    suspend fun fetchGameDetail(context: Context, eventId: String): GameDetail? = withContext(Dispatchers.IO) {
        val url = "${BuildConfig.FEED_BASE_URL}games/$eventId.json?t=${System.currentTimeMillis()}"
        val body = httpGetText(url)
        if (!body.isNullOrBlank()) {
            val parsed = runCatching { NbaJsonParser.parseGameDetail(body, fromCache = false) }.getOrNull()
            if (parsed != null) {
                runCatching { gameDetailFile(context, eventId).writeText(body, Charsets.UTF_8) }
                downloadAndCacheLogo(context, parsed.away.code, parsed.away.logo)
                downloadAndCacheLogo(context, parsed.home.code, parsed.home.logo)
                return@withContext parsed
            }
        }
        loadCachedGameDetail(context, eventId)
    }

    fun getCachedLogoBitmap(context: Context, teamCode: String): Bitmap? {
        if (teamCode.isBlank()) return null
        val file = File(logosCacheDir(context), "${teamCode.uppercase()}.png")
        if (!file.exists()) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    suspend fun loadOrFetchLogoBitmap(
        context: Context,
        teamCode: String,
        logoUrl: String
    ): Bitmap? = withContext(Dispatchers.IO) {
        getCachedLogoBitmap(context, teamCode)?.let { return@withContext it }
        downloadAndCacheLogo(context, teamCode, logoUrl)
    }

    private fun downloadAndCacheLogo(context: Context, teamCode: String, logoUrl: String): Bitmap? {
        if (teamCode.isBlank() || logoUrl.isBlank()) return null
        val target = File(logosCacheDir(context), "${teamCode.uppercase()}.png")
        if (target.exists() && target.length() > 0L) {
            return runCatching { BitmapFactory.decodeFile(target.absolutePath) }.getOrNull()
        }
        val bytes = httpGetBytes(logoUrl) ?: return null
        return runCatching {
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
            val scaled = if (decoded.width > LOGO_TARGET_PX || decoded.height > LOGO_TARGET_PX) {
                Bitmap.createScaledBitmap(decoded, LOGO_TARGET_PX, LOGO_TARGET_PX, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
            FileOutputStream(target).use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            scaled
        }.getOrNull()
    }

    private fun httpGetText(urlString: String): String? {
        val bytes = httpGetBytes(urlString) ?: return null
        return String(bytes, Charsets.UTF_8)
    }

    private fun httpGetBytes(urlString: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", "NBA-Widget-Android/1.1")
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.use { it.readBytes() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
