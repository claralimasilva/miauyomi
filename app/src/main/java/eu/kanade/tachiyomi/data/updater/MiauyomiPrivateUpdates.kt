package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.FileProvider
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal const val MIAUYOMI_RELEASES_URL = "https://github.com/claralimasilva/Swipeyomi/releases"

private const val API = "https://api.github.com/repos/claralimasilva/Swipeyomi"
private const val MAX_APK_BYTES = 200L * 1024 * 1024

internal class MiauyomiPrivateUpdates(
    private val context: Context,
) {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
    private var token: String? = null

    val hasAuthorization: Boolean get() = token != null

    data class DeviceCode(val value: String, val userCode: String, val interval: Long, val expiresAt: Long)
    data class Asset(val id: Long, val tag: String, val digest: String, val length: Long)
    class AccessRequired : Exception()

    suspend fun startAuthorization(): DeviceCode = withContext(Dispatchers.IO) {
        val response = post("https://github.com/login/device/code", "client_id" to BuildConfig.MIAUYOMI_UPDATES_CLIENT_ID)
        val interval = response.getLong("interval").coerceIn(5, 60) * 1000
        val lifetime = response.getLong("expires_in").coerceIn(1, 900) * 1000
        DeviceCode(
            value = response.getString("device_code"),
            userCode = response.getString("user_code").also { require(it.matches(Regex("[A-Z0-9-]{4,20}"))) },
            interval = interval,
            expiresAt = SystemClock.elapsedRealtime() + lifetime,
        )
    }

    suspend fun waitForAuthorization(code: DeviceCode) = withContext(Dispatchers.IO) {
        var interval = code.interval
        while (SystemClock.elapsedRealtime() < code.expiresAt) {
            delay(interval)
            if (SystemClock.elapsedRealtime() >= code.expiresAt) break
            val response = post(
                "https://github.com/login/oauth/access_token",
                "client_id" to BuildConfig.MIAUYOMI_UPDATES_CLIENT_ID,
                "device_code" to code.value,
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            )
            when (response.optString("error")) {
                "authorization_pending" -> continue
                "slow_down" -> interval += 5000
                "" -> {
                    require(response.getString("token_type").equals("bearer", ignoreCase = true))
                    token = response.getString("access_token").also { require(it.isNotBlank()) }
                    return@withContext
                }
                else -> throw AccessRequired()
            }
        }
        throw AccessRequired()
    }

    suspend fun check(): Asset? = withContext(Dispatchers.IO) {
        http.newCall(apiRequest("releases/latest")).execute().use { response ->
            checkAccess(response.code)
            check(response.isSuccessful)
            val release = JSONObject(checkNotNull(response.body).string())
            require(!release.getBoolean("draft") && !release.getBoolean("prerelease"))
            val tag = release.getString("tag_name")
            if (!isNewer(tag, BuildConfig.VERSION_NAME)) return@withContext null
            val assets = release.getJSONArray("assets")
            val asset = (0 until assets.length()).map(assets::getJSONObject)
                .single { it.getString("name") == "Miauyomi-$tag.apk" && it.getString("state") == "uploaded" }
            val size = asset.getLong("size")
            val digest = asset.getString("digest")
            require(size in 1..MAX_APK_BYTES && digest.matches(Regex("sha256:[0-9a-f]{64}")))
            Asset(asset.getLong("id").also { require(it > 0) }, tag, digest.removePrefix("sha256:"), size)
        }
    }

    suspend fun download(asset: Asset): File = withContext(Dispatchers.IO) {
        val file = File.createTempFile("miauyomi-update-", ".apk", context.cacheDir)
        try {
            http.newCall(apiRequest("releases/assets/${asset.id}", "application/octet-stream")).execute().use { response ->
                checkAccess(response.code)
                if (response.isRedirect) {
                    val url = checkNotNull(response.header("Location"))
                    val request = Request.Builder().url(url).build()
                    require(
                        request.url.isHttps &&
                            request.url.port == 443 &&
                            request.url.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com") &&
                            request.url.username.isEmpty() && request.url.password.isEmpty(),
                    )
                    // Never forward GitHub authorization to storage.
                    http.newCall(request).execute().use { storage ->
                        check(storage.isSuccessful)
                        saveVerifiedBytes(checkNotNull(storage.body), file, asset)
                    }
                } else {
                    check(response.isSuccessful)
                    saveVerifiedBytes(checkNotNull(response.body), file, asset)
                }
            }
            checkPackage(file)
            file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    fun installer(file: File): Intent = Intent(Intent.ACTION_VIEW).apply {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun post(url: String, vararg fields: Pair<String, String>): JSONObject {
        val form = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json").post(form).build()
        return http.newCall(request).execute().use {
            check(it.isSuccessful)
            JSONObject(checkNotNull(it.body).string())
        }
    }

    private fun apiRequest(path: String, accept: String = "application/vnd.github+json"): Request = Request.Builder()
        .url("$API/$path")
        .header("Authorization", "Bearer ${token ?: throw AccessRequired()}")
        .header("Accept", accept)
        .build()

    private fun checkAccess(code: Int) {
        if (code == 401 || code == 404) {
            token = null
            throw AccessRequired()
        }
    }

    private fun saveVerifiedBytes(body: okhttp3.ResponseBody, file: File, asset: Asset) {
        val digest = MessageDigest.getInstance("SHA-256")
        var count = 0L
        body.byteStream().use { input ->
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n == -1) break
                    count += n
                    require(count <= asset.length)
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
            }
        }
        require(count == asset.length)
        require(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == asset.digest)
    }

    @Suppress("DEPRECATION")
    private fun checkPackage(file: File) {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val current = manager.getPackageInfo(context.packageName, flags)
        val update = checkNotNull(manager.getPackageArchiveInfo(file.path, flags))
        require(update.packageName == current.packageName)
        require(versionCode(update) > versionCode(current))
        val signer = signingCertificate(current)
        require(signer != null && signer == signingCertificate(update))
    }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signingCertificate(info: PackageInfo) =
        if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.singleOrNull()
        } else {
            info.signatures?.singleOrNull()
        }

    companion object {
        val enabled: Boolean
            get() = BuildConfig.BUILD_TYPE == "release" && BuildConfig.MIAUYOMI_UPDATES_CLIENT_ID.isNotBlank()

        internal fun isNewer(tag: String, installed: String): Boolean {
            val format = Regex("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})")
            if (!tag.startsWith("v")) return false
            val remote = format.matchEntire(tag.removePrefix("v")) ?: return false
            val local = format.matchEntire(installed) ?: return false
            return (1..3).firstNotNullOfOrNull { index ->
                val value = remote.groupValues[index].toInt().compareTo(local.groupValues[index].toInt())
                value.takeIf { it != 0 }
            } == 1
        }
    }
}
