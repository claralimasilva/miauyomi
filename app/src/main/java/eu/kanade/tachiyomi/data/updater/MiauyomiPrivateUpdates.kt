// Modified in Miauyomi, an independent fork of Komikku (Apache-2.0).

package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal const val MIAUYOMI_RELEASES_URL = "https://github.com/claralimasilva/miauyomi-downloads/releases"

private val officialRepos = listOf("claralimasilva/miauyomi", "claralimasilva/miauyomi-downloads")
private val officialTag = Regex("v(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})")
private const val MAX_METADATA_BYTES = 256 * 1024

internal fun miauyomiPublicAssetUrl(repo: String, tag: String): String {
    require(repo in officialRepos && officialTag.matches(tag))
    return "https://github.com/$repo/releases/download/miauyomi-$tag/Miauyomi-$tag.apk"
}

internal fun miauyomiPublicMetadataRequest(repo: String, tag: String): Request {
    require(repo in officialRepos && officialTag.matches(tag))
    return Request.Builder()
        .url("https://api.github.com/repos/$repo/releases/tags/miauyomi-$tag")
        .header("Accept", "application/vnd.github+json")
        .build()
}
private const val MAX_APK_BYTES = 200L * 1024 * 1024

internal class MiauyomiPrivateUpdates(
    private val context: Context,
) {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
    data class Asset(
        val id: Long,
        val tag: String,
        val digest: String,
        val length: Long,
        val versionCode: Int,
        val repository: String,
        val releaseNotes: String? = null,
    )
    class AccessRequired : Exception()

    suspend fun assetFor(candidate: MiauyomiVersionFeed.Release): Asset = withContext(Dispatchers.IO) {
        require(candidate.isNewerThan(BuildConfig.VERSION_CODE))
        val tag = candidate.tag
        val releaseTag = "miauyomi-$tag"
        // Source first; an official APK-only mirror works while source remains private.
        for (repo in officialRepos) {
            val asset = http.newCall(miauyomiPublicMetadataRequest(repo, tag)).execute().use { response ->
                if (response.code in setOf(401, 404)) return@use null
                check(response.isSuccessful)
                val source = checkNotNull(response.body).source()
                check(!source.request(MAX_METADATA_BYTES + 1L))
                val release = JSONObject(source.readUtf8())
                require(!release.getBoolean("draft") && !release.getBoolean("prerelease"))
                require(release.getString("tag_name") == releaseTag)
                val assets = release.getJSONArray("assets")
                // Universal APK preserves the device ABI compatibility.
                val official = (0 until assets.length()).map(assets::getJSONObject)
                    .single { it.getString("name") == "Miauyomi-$tag.apk" && it.getString("state") == "uploaded" }
                val size = official.getLong("size")
                val digest = official.getString("digest")
                require(size in 1..MAX_APK_BYTES && digest.matches(Regex("sha256:[0-9a-f]{64}")))
                Asset(
                    id = official.getLong("id").also { require(it > 0) },
                    tag = tag,
                    digest = digest.removePrefix("sha256:"),
                    length = size,
                    versionCode = candidate.versionCode,
                    repository = repo,
                    releaseNotes = MiauyomiChangelog.officialReleaseNotes(tag, release.optString("body")),
                )
            }
            if (asset != null) return@withContext asset
        }
        throw AccessRequired()
    }

    suspend fun download(asset: Asset): File = withContext(Dispatchers.IO) {
        val file = File.createTempFile("miauyomi-update-", ".apk", context.cacheDir)
        try {
            val request = Request.Builder().url(miauyomiPublicAssetUrl(asset.repository, asset.tag)).build()
            http.newCall(request).execute().use { response ->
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
            checkPackage(file, asset.versionCode)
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
    private fun checkPackage(file: File, expectedVersionCode: Int) {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val current = manager.getPackageInfo(context.packageName, flags)
        val update = checkNotNull(manager.getPackageArchiveInfo(file.path, flags))
        require(update.packageName == current.packageName)
        require(versionCode(update) == expectedVersionCode.toLong() && versionCode(update) > versionCode(current))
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
            get() = BuildConfig.BUILD_TYPE == "release"
    }
}
