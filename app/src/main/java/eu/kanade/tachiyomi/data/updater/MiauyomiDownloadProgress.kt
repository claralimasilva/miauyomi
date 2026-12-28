// Modified in Miauyomi, an independent fork of Komikku (Apache-2.0).

package eu.kanade.tachiyomi.data.updater

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal sealed interface MiauyomiDownloadProgress {
    data class Transfer(
        val downloadedBytes: Long,
        val totalBytes: Long?,
    ) : MiauyomiDownloadProgress {
        val percent: Int?
            get() = totalBytes?.takeIf { it > 0 && downloadedBytes in 0..it }
                ?.let { (downloadedBytes * 100 / it).toInt() }
    }

    data object Verifying : MiauyomiDownloadProgress
}

// The validated GitHub asset size is the expected number of APK bytes.
// Storage may omit Content-Length (e.g. chunked HTTP or transparent decoding).
// A positive contradictory header suppresses the percentage, not integrity checks.
internal suspend fun copyMiauyomiVerifiedBytes(
    input: InputStream,
    output: OutputStream,
    expectedLength: Long,
    expectedDigest: String,
    declaredLength: Long,
    onProgress: suspend (MiauyomiDownloadProgress) -> Unit,
) {
    require(expectedLength > 0)
    val digest = MessageDigest.getInstance("SHA-256")
    var count = 0L
    val total = expectedLength.takeIf { declaredLength <= 0 || declaredLength == it }
    var lastProgress = MiauyomiDownloadProgress.Transfer(0, total)
    onProgress(lastProgress)
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buffer)
        if (n == -1) break
        count += n
        require(count <= expectedLength)
        digest.update(buffer, 0, n)
        output.write(buffer, 0, n)
        val progress = MiauyomiDownloadProgress.Transfer(count, total)
        val changedPercent = total != null && progress.percent != lastProgress.percent
        val changedBytes = total == null && count - lastProgress.downloadedBytes >= 256 * 1024
        if (changedPercent || changedBytes) {
            lastProgress = progress
            onProgress(progress)
        }
    }
    currentCoroutineContext().ensureActive()
    require(count == expectedLength)
    if (lastProgress.downloadedBytes != count) {
        onProgress(MiauyomiDownloadProgress.Transfer(count, total))
    }
    currentCoroutineContext().ensureActive()
    require(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == expectedDigest)
}
