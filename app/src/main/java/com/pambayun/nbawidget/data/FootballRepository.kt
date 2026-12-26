package com.pambayun.nbawidget.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.net.http.HttpResponseCache
import android.util.LruCache
import com.pambayun.nbawidget.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

object FootballRepository {
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 12000
    private const val LOGO_TARGET_PX = 72
    private const val MINIFACE_TARGET_PX = 96

    private val requestNonce = AtomicInteger(0)

    // Memory caches (team/league logos + player minifaces) to prevent flicker in lists & pitch view
    private val logoMemoryCache = object : LruCache<String, Bitmap>(96) {}
    private val minifaceMemoryCache = object : LruCache<String, Bitmap>(160) {}

    private fun cacheDir(context: Context): File =
        File(context.filesDir, "football_cache").apply { mkdirs() }

    private fun gamesCacheDir(context: Context): File =
        File(cacheDir(context), "football_games").apply { mkdirs() }

    private fun logosCacheDir(context: Context): File =
        File(cacheDir(context), "logos").apply { mkdirs() }

    private fun minifacesCacheDir(context: Context): File =
        File(cacheDir(context), "minifaces").apply { mkdirs() }

    private fun scheduleFile(context: Context, league: FootballLeague): File =
        File(cacheDir(context), league.scheduleFileName)

    private fun standingsFile(context: Context, league: FootballLeague): File =
        File(cacheDir(context), league.standingsFileName)

    private fun gameDetailFile(context: Context, eventId: String): File =
        File(gamesCacheDir(context), "$eventId.json")

    private fun uclKnockoutFile(context: Context): File =
        File(cacheDir(context), "ucl_knockout.json")

    private fun clearHttpResponseCache() {
        runCatching {
            HttpResponseCache.getInstalled()?.delete()
        }
    }

    private fun buildFreshUrl(relativePath: String, forceRefresh: Boolean): String {
        val ts = System.currentTimeMillis()
        val nonce = requestNonce.incrementAndGet()
        val flag = if (forceRefresh) "&fresh=1" else ""
        return "${BuildConfig.FEED_BASE_URL}$relativePath?t=$ts&r=$nonce$flag"
    }

    private fun writeTextAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        runCatching {
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }.onFailure {
            runCatching { tmp.delete() }
            runCatching { target.writeText(content, Charsets.UTF_8) }
        }
    }

    fun loadCachedSchedule(context: Context, league: FootballLeague): FootballScheduleFeed? {
        val file = scheduleFile(context, league)
        if (!file.exists()) return null
        return runCatching {
            FootballJsonParser.parseSchedule(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedStandings(context: Context, league: FootballLeague): FootballStandingsFeed? {
        val file = standingsFile(context, league)
        if (!file.exists()) return null
        return runCatching {
            FootballJsonParser.parseStandings(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedGameDetail(context: Context, eventId: String): FootballGameDetail? {
        val file = gameDetailFile(context, eventId)
        if (!file.exists()) return null
        return runCatching {
            FootballJsonParser.parseGameDetail(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    fun loadCachedUclKnockout(context: Context): UclKnockoutFeed? {
        val file = uclKnockoutFile(context)
        if (!file.exists()) return null
        return runCatching {
            FootballJsonParser.parseUclKnockout(file.readText(Charsets.UTF_8), fromCache = true)
        }.getOrNull()
    }

    suspend fun fetchSchedule(
        context: Context,
        league: FootballLeague,
        forceRefresh: Boolean = false
    ): FootballScheduleFeed? = withContext(Dispatchers.IO) {
        if (forceRefresh) {
            clearHttpResponseCache()
        }
        val url = buildFreshUrl(league.scheduleFileName, forceRefresh)
        val body = httpGetText(url, forceNoCache = true)
        if (!body.isNullOrBlank()) {
            val parsed = runCatching { FootballJsonParser.parseSchedule(body, fromCache = false) }.getOrNull()
            if (parsed != null) {
                writeTextAtomic(scheduleFile(context, league), body)
                runCatching { downloadAndCacheLogo(context, "league_${league.key}", parsed.leagueLogoUrl) }
                parsed.games.take(15).forEach { game ->
                    runCatching { downloadAndCacheLogo(context, "${league.key}_${game.home.code}", game.home.logo) }
                    runCatching { downloadAndCacheLogo(context, "${league.key}_${game.away.code}", game.away.logo) }
                }
                return@withContext parsed
            }
        }
        loadCachedSchedule(context, league)
    }

    suspend fun fetchStandings(
        context: Context,
        league: FootballLeague,
        forceRefresh: Boolean = false
    ): FootballStandingsFeed? = withContext(Dispatchers.IO) {
        if (forceRefresh) {
            clearHttpResponseCache()
        }
        val url = buildFreshUrl(league.standingsFileName, forceRefresh)
        val body = httpGetText(url, forceNoCache = true)
        if (!body.isNullOrBlank()) {
            val parsed = runCatching { FootballJsonParser.parseStandings(body, fromCache = false) }.getOrNull()
            if (parsed != null) {
                writeTextAtomic(standingsFile(context, league), body)
                runCatching { downloadAndCacheLogo(context, "league_${league.key}", parsed.leagueLogoUrl) }
                return@withContext parsed
            }
        }
        loadCachedStandings(context, league)
    }

    suspend fun fetchUclKnockout(
        context: Context,
        forceRefresh: Boolean = false
    ): UclKnockoutFeed? = withContext(Dispatchers.IO) {
        if (forceRefresh) {
            clearHttpResponseCache()
        }
        val url = buildFreshUrl("ucl_knockout.json", forceRefresh)
        val body = httpGetText(url, forceNoCache = true)
        if (!body.isNullOrBlank()) {
            val parsed = runCatching { FootballJsonParser.parseUclKnockout(body, fromCache = false) }.getOrNull()
            if (parsed != null) {
                writeTextAtomic(uclKnockoutFile(context), body)
                val allTies = parsed.rounds.playoffs + parsed.rounds.roundOf16 +
                    parsed.rounds.quarterFinals + parsed.rounds.semiFinals + parsed.rounds.finalTie
                allTies.forEach { tie ->
                    runCatching { downloadAndCacheLogo(context, "ucl_${tie.home.code}", tie.home.logo) }
                    runCatching { downloadAndCacheLogo(context, "ucl_${tie.away.code}", tie.away.logo) }
                }
                return@withContext parsed
            }
        }
        loadCachedUclKnockout(context)
    }

    suspend fun fetchGameDetail(
        context: Context,
        eventId: String,
        forceRefresh: Boolean = false
    ): FootballGameDetail? = withContext(Dispatchers.IO) {
        if (forceRefresh) {
            clearHttpResponseCache()
        }
        val url = buildFreshUrl("football_games/$eventId.json", forceRefresh)
        val body = httpGetText(url, forceNoCache = true)
        if (!body.isNullOrBlank()) {
            val parsed = runCatching { FootballJsonParser.parseGameDetail(body, fromCache = false) }.getOrNull()
            if (parsed != null) {
                writeTextAtomic(gameDetailFile(context, eventId), body)
                runCatching { downloadAndCacheLogo(context, "league_${parsed.leagueKey}", parsed.leagueLogoUrl) }
                runCatching { downloadAndCacheLogo(context, "${parsed.leagueKey}_${parsed.home.code}", parsed.home.logo) }
                runCatching { downloadAndCacheLogo(context, "${parsed.leagueKey}_${parsed.away.code}", parsed.away.logo) }
                return@withContext parsed
            }
        }
        loadCachedGameDetail(context, eventId)
    }

    fun getCachedLogoBitmap(context: Context, cacheKey: String): Bitmap? {
        if (cacheKey.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        logoMemoryCache.get(safeKey)?.let { if (!it.isRecycled) return it }
        val file = File(logosCacheDir(context), "$safeKey.png")
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            BitmapFactory.decodeFile(file.absolutePath)?.also { logoMemoryCache.put(safeKey, it) }
        }.getOrNull()
    }

    suspend fun loadOrFetchLogoBitmap(
        context: Context,
        cacheKey: String,
        logoUrl: String
    ): Bitmap? = withContext(Dispatchers.IO) {
        getCachedLogoBitmap(context, cacheKey)?.let { return@withContext it }
        downloadAndCacheLogo(context, cacheKey, logoUrl)
    }

    private fun downloadAndCacheLogo(context: Context, cacheKey: String, logoUrl: String): Bitmap? {
        if (cacheKey.isBlank() || logoUrl.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        logoMemoryCache.get(safeKey)?.let { if (!it.isRecycled) return it }
        val target = File(logosCacheDir(context), "$safeKey.png")
        if (target.exists() && target.length() > 0L) {
            return runCatching {
                BitmapFactory.decodeFile(target.absolutePath)?.also { logoMemoryCache.put(safeKey, it) }
            }.getOrNull()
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
            logoMemoryCache.put(safeKey, scaled)
            scaled
        }.getOrNull()
    }

    fun getCachedMinifaceBitmap(context: Context, cacheKey: String): Bitmap? {
        if (cacheKey.isBlank()) return null
        val safeKey = sanitizeCacheKey(cacheKey)
        minifaceMemoryCache.get(safeKey)?.let { if (!it.isRecycled) return it }
        val file = File(minifacesCacheDir(context), "$safeKey.png")
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            BitmapFactory.decodeFile(file.absolutePath)?.also { minifaceMemoryCache.put(safeKey, it) }
        }.getOrNull()
    }

    suspend fun loadOrFetchMinifaceBitmap(
        context: Context,
        cacheKey: String,
        imageUrl: String
    ): Bitmap? = withContext(Dispatchers.IO) {
        if (cacheKey.isBlank() || imageUrl.isBlank()) return@withContext null
        getCachedMinifaceBitmap(context, cacheKey)?.let { return@withContext it }
        val safeKey = sanitizeCacheKey(cacheKey)
        val target = File(minifacesCacheDir(context), "$safeKey.png")
        val bytes = httpGetBytes(imageUrl) ?: return@withContext null
        runCatching {
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
            val circular = cropCircle(decoded, MINIFACE_TARGET_PX)
            if (circular !== decoded) decoded.recycle()
            FileOutputStream(target).use { out ->
                circular.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            minifaceMemoryCache.put(safeKey, circular)
            circular
        }.getOrNull()
    }

    suspend fun loadOrFetchMinifaceForPlayer(
        context: Context,
        player: FootballLineupPlayer
    ): Bitmap? {
        val headshot = player.headshotUrl?.takeIf { it.isNotBlank() }
        if (headshot != null) {
            loadOrFetchMinifaceBitmap(context, "${player.cacheKey}_hs", headshot)?.let { return it }
        }
        val jerseyImg = player.jerseyImageUrl?.takeIf { it.isNotBlank() }
        if (jerseyImg != null) {
            loadOrFetchMinifaceBitmap(context, "${player.cacheKey}_jr", jerseyImg)?.let { return it }
        }
        return null
    }

    private fun cropCircle(src: Bitmap, targetSize: Int): Bitmap {
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF(0f, 0f, targetSize.toFloat(), targetSize.toFloat())
        canvas.drawOval(rect, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val side = minOf(src.width, src.height)
        val left = ((src.width - side) / 2).coerceAtLeast(0)
        val srcRect = Rect(left, 0, left + side, side.coerceAtMost(src.height))
        canvas.drawBitmap(src, srcRect, rect, paint)
        return output
    }

    private fun sanitizeCacheKey(raw: String): String {
        return raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64)
    }

    private fun httpGetText(urlString: String, forceNoCache: Boolean = false): String? {
        val bytes = httpGetBytes(urlString, forceNoCache = forceNoCache) ?: return null
        return String(bytes, Charsets.UTF_8)
    }

    private fun httpGetBytes(urlString: String, forceNoCache: Boolean = false): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                defaultUseCaches = false
                setRequestProperty("User-Agent", "NBA-Football-Widget-Android/1.0")
                if (forceNoCache) {
                    setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                    setRequestProperty("Pragma", "no-cache")
                    setRequestProperty("Expires", "0")
                }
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
