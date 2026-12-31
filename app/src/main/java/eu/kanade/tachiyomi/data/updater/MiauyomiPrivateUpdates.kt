// Modified in Miauyomi, an independent fork of Komikku (Apache-2.0).

package eu.kanade.tachiyomi.data.updater

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.json.JSONObject
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal const val MIAUYOMI_RELEASES_URL = "https://github.com/claralimasilva/miauyomi-downloads/releases"

private val officialRepos = listOf("claralimasilva/miauyomi-downloads", "claralimasilva/miauyomi")
private val officialAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
private val officialTag = Regex("v(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})")
private const val MAX_METADATA_BYTES = 256 * 1024

internal fun miauyomiPublicAssetUrl(repo: String, tag: String, name: String = "Miauyomi-$tag.apk"): String {
    require(repo in officialRepos && officialTag.matches(tag))
    require(name == "Miauyomi-$tag.apk" || officialAbis.any { name == "Miauyomi-$it-$tag.apk" })
    return "https://github.com/$repo/releases/download/miauyomi-$tag/$name"
}

internal fun miauyomiPreferredAssetName(tag: String, supportedAbis: List<String>, uploadedNames: List<String>): String {
    require(officialTag.matches(tag))
    val names = supportedAbis.filter { it in officialAbis }.distinct().map { "Miauyomi-$it-$tag.apk" } +
        "Miauyomi-$tag.apk"
    return names.firstOrNull { name ->
        require(uploadedNames.count { it == name } <= 1)
        name in uploadedNames
    } ?: throw IllegalArgumentException("Official APK unavailable")
}

internal enum class MiauyomiMetadataStatus {
    OK,
    MISSING,
    BLOCKED,
    INVALID,
}

internal fun miauyomiMetadataStatus(code: Int): MiauyomiMetadataStatus = when (code) {
    200 -> MiauyomiMetadataStatus.OK
    401, 404 -> MiauyomiMetadataStatus.MISSING
    403, 429 -> MiauyomiMetadataStatus.BLOCKED
    else -> MiauyomiMetadataStatus.INVALID
}

internal fun miauyomiPublicMetadataRequest(repo: String, tag: String): Request {
    require(repo in officialRepos && officialTag.matches(tag))
    return Request.Builder()
        .url("https://api.github.com/repos/$repo/releases/tags/miauyomi-$tag")
        .header("Accept", "application/vnd.github+json")
        .build()
}
private const val MAX_APK_BYTES = 200L * 1024 * 1024

internal fun miauyomiAssetFromVersionFeed(
    candidate: MiauyomiVersionFeed.Release,
    supportedAbis: List<String>,
    repository: String = officialRepos.first(),
): MiauyomiPrivateUpdates.Asset? {
    if (candidate.assets.isEmpty()) return null
    val name = runCatching {
        miauyomiPreferredAssetName(candidate.tag, supportedAbis, candidate.assets.keys.toList())
    }.getOrNull() ?: return null
    val info = candidate.assets[name] ?: return null
    if (info.size !in 1..MAX_APK_BYTES || !info.sha256.matches(Regex("[0-9a-f]{64}"))) return null
    return MiauyomiPrivateUpdates.Asset(
        id = 0L,
        tag = candidate.tag,
        digest = info.sha256,
        length = info.size,
        versionCode = candidate.versionCode,
        repository = repository,
        releaseNotes = null,
        name = name,
    )
}

internal class MiauyomiPrivateUpdates(
    private val context: Context,
) {
    private val http = Injekt.get<NetworkHelper>().client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    data class Asset(
        val id: Long,
        val tag: String,
        val digest: String,
        val length: Long,
        val versionCode: Int,
        val repository: String,
        val releaseNotes: String? = null,
        val name: String = "Miauyomi-$tag.apk",
    )
    class AccessRequired : Exception()
    class MetadataBlocked : Exception()
    class PackageRejected : Exception()
    class SignerMismatch : Exception()

    suspend fun assetFor(candidate: MiauyomiVersionFeed.Release): Asset = withContext(Dispatchers.IO) {
        coroutineScope {
            val activeCall = AtomicReference<Call?>()
            // Like the APK transfer, cancellation also interrupts a blocked
            // metadata read. Never query the alternate repo on dismissal.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    activeCall.getAndSet(null)?.cancel()
                }
            }
            try {
                require(candidate.isNewerThan(BuildConfig.VERSION_CODE))
                // Prefer signed-release metadata embedded in version.json so updates
                // do not depend on api.github.com rate limits.
                miauyomiAssetFromVersionFeed(candidate, Build.SUPPORTED_ABIS.toList())?.let {
                    return@coroutineScope it
                }
                val tag = candidate.tag
                val releaseTag = "miauyomi-$tag"
                // The public APK-only mirror is the normal download channel. Try the
                // other official repo at most once if it is absent or access-limited.
                // Never fall back from malformed or inconsistent release metadata.
                var blocked = false
                for (repo in officialRepos) {
                    currentCoroutineContext().ensureActive()
                    val call = http.newCall(miauyomiPublicMetadataRequest(repo, tag))
                    activeCall.set(call)
                    currentCoroutineContext().ensureActive()
                    val asset = call.execute().use { response ->
                        when (miauyomiMetadataStatus(response.code)) {
                            MiauyomiMetadataStatus.MISSING -> return@use null
                            MiauyomiMetadataStatus.BLOCKED -> {
                                blocked = true
                                return@use null
                            }
                            MiauyomiMetadataStatus.INVALID -> error("Invalid official metadata response")
                            MiauyomiMetadataStatus.OK -> Unit
                        }
                        val source = checkNotNull(response.body).source()
                        check(!source.request(MAX_METADATA_BYTES + 1L))
                        val release = JSONObject(source.readUtf8())
                        require(!release.getBoolean("draft") && !release.getBoolean("prerelease"))
                        require(release.getString("tag_name") == releaseTag)
                        val assets = release.getJSONArray("assets")
                        val uploaded = (0 until assets.length()).map(assets::getJSONObject)
                            .filter { it.getString("state") == "uploaded" }
                        // Prefer a verified APK for an ABI declared by this device.
                        // Only the official universal APK is the fallback.
                        val name = miauyomiPreferredAssetName(
                            tag,
                            Build.SUPPORTED_ABIS.toList(),
                            uploaded.map { it.getString("name") },
                        )
                        val official = uploaded.single { it.getString("name") == name }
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
                            name = name,
                        )
                    }
                    activeCall.compareAndSet(call, null)
                    currentCoroutineContext().ensureActive()
                    if (asset != null) return@coroutineScope asset
                }
                currentCoroutineContext().ensureActive()
                if (blocked) throw MetadataBlocked()
                throw AccessRequired()
            } finally {
                watcher.cancel()
            }
        }
    }

    suspend fun download(
        asset: Asset,
        onProgress: suspend (MiauyomiDownloadProgress) -> Unit = {},
    ): File {
        var temporary: File? = null
        return try {
            coroutineScope {
                val activeCall = AtomicReference<Call?>()
                // Cancellation must interrupt a blocked read/execute, not just the next
                // UI update. The watcher stays alive across the official CDN redirect.
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        activeCall.getAndSet(null)?.cancel()
                    }
                }
                suspend fun execute(request: Request): okhttp3.Response {
                    currentCoroutineContext().ensureActive()
                    val call = http.newCall(request)
                    activeCall.set(call)
                    currentCoroutineContext().ensureActive()
                    return call.execute()
                }
                try {
                    withContext(Dispatchers.IO) {
                        val file = File.createTempFile("miauyomi-update-", ".apk", context.cacheDir)
                        temporary = file
                        val request = Request.Builder().url(miauyomiPublicAssetUrl(asset.repository, asset.tag, asset.name)).build()
                        execute(request).use { response ->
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
                                execute(request).use { storage ->
                                    check(storage.isSuccessful)
                                    saveVerifiedBytes(checkNotNull(storage.body), file, asset, onProgress)
                                }
                            } else {
                                check(response.isSuccessful)
                                saveVerifiedBytes(checkNotNull(response.body), file, asset, onProgress)
                            }
                        }
                        currentCoroutineContext().ensureActive()
                        onProgress(MiauyomiDownloadProgress.Verifying)
                        checkPackage(file, asset.versionCode)
                        currentCoroutineContext().ensureActive()
                        file
                    }
                } finally {
                    watcher.cancel()
                }
            }
        } catch (e: Exception) {
            temporary?.delete()
            throw e
        }
    }

    fun installer(file: File): Intent = Intent(Intent.ACTION_VIEW).apply {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private suspend fun saveVerifiedBytes(
        body: okhttp3.ResponseBody,
        file: File,
        asset: Asset,
        onProgress: suspend (MiauyomiDownloadProgress) -> Unit,
    ) {
        body.byteStream().use { input ->
            file.outputStream().use { out ->
                copyMiauyomiVerifiedBytes(input, out, asset.length, asset.digest, body.contentLength(), onProgress)
            }
        }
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
        val update = manager.getPackageArchiveInfo(file.path, flags) ?: throw PackageRejected()
        if (
            update.packageName != current.packageName ||
            versionCode(update) != expectedVersionCode.toLong() ||
            versionCode(update) <= versionCode(current)
        ) {
            throw PackageRejected()
        }
        val signer = signingCertificate(current) ?: throw PackageRejected()
        val updateSigner = signingCertificate(update) ?: throw PackageRejected()
        if (signer != updateSigner) throw SignerMismatch()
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
