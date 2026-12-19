package eu.kanade.tachiyomi.data.updater

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

internal object MiauyomiVersionFeed {
    private const val URL = "https://miauyomi-versao.vercel.app/version.json"
    private const val CACHE_MS = 5 * 60 * 1000L
    private const val RETRY_MS = 30 * 1000L
    private const val MAX_BYTES = 4096
    private val stableTag = Regex("v(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})")
    private val mutex = Mutex()
    private val http = OkHttpClient.Builder()
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    data class Release(val tag: String, val versionCode: Int) {
        fun isNewerThan(installedCode: Int): Boolean = versionCode > installedCode

        fun isOlderThan(installedCode: Int): Boolean = versionCode < installedCode
    }

    private var cached: Release? = null
    private var expiresAt = 0L

    suspend fun latest(forceRefresh: Boolean = false): Release? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!forceRefresh && SystemClock.elapsedRealtime() < expiresAt) {
                return@withLock cached
            }
            cached = try {
                val request = Request.Builder().url(URL).header("Accept", "application/json").build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val source = response.body?.source() ?: return@use null
                    if (source.request(MAX_BYTES.toLong() + 1)) return@use null
                    parse(source.readUtf8())
                }
            } catch (_: IOException) {
                null
            }
            expiresAt = SystemClock.elapsedRealtime() + if (cached == null) RETRY_MS else CACHE_MS
            cached
        }
    }

    internal fun parse(body: String): Release? {
        val data = try {
            Json.parseToJsonElement(body) as? JsonObject ?: return null
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (data["schema"] != JsonPrimitive(1) || data["app"] != JsonPrimitive("miauyomi")) return null
        val tag = data["tag"] as? JsonPrimitive ?: return null
        if (!tag.isString || !stableTag.matches(tag.content)) return null
        val version = data["versionCode"] as? JsonPrimitive ?: return null
        if (version.isString) return null
        val code = version.intOrNull?.takeIf { it in 1..2_100_000_000 } ?: return null
        return Release(tag.content, code)
    }
}
