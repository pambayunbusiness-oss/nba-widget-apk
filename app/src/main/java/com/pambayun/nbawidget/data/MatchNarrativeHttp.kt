package com.pambayun.nbawidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Short-timeout GET used only by the Share Match Card narrative chain.
 * Failures return null so the resolver can fall through without blocking UI.
 */
internal object MatchNarrativeHttp {

    const val CONNECT_TIMEOUT_MS = 1200
    const val READ_TIMEOUT_MS = 1500

    suspend fun getText(urlString: String): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            coroutineContext.ensureActive()
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                useCaches = false
                defaultUseCaches = false
                setRequestProperty("User-Agent", "NBA-Football-Widget-Android/1.0")
                setRequestProperty("Accept", "application/json, application/rss+xml, application/xml, text/xml, */*")
                setRequestProperty("Cache-Control", "no-cache")
            }
            coroutineContext.ensureActive()
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            body.takeIf { it.isNotBlank() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
