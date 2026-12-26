// Modified in Miauyomi, an independent fork of Komikku (Apache-2.0).

package eu.kanade.tachiyomi.data.updater

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal sealed interface MiauyomiDownloadProgress {
    data class Transfer(val percent: Int?) : MiauyomiDownloadProgress
    data object Verifying : MiauyomiDownloadProgress
}

// Only report a percentage when the HTTP length agrees with validated,
// official release metadata. An unknown or mismatched length never relaxes
// the existing metadata byte-count and digest checks.
internal suspend fun copyMiauyomiVerifiedBytes(
    input: InputStream,
    output: OutputStream,
    expectedLength: Long,
    expectedDigest: String,
    declaredLength: Long,
    onProgress: suspend (MiauyomiDownloadProgress) -> Unit,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    var count = 0L
    val knownLength = expectedLength > 0 && declaredLength == expectedLength
    var lastPercent: Int? = if (knownLength) 0 else null
    onProgress(MiauyomiDownloadProgress.Transfer(lastPercent))
    val buffer = ByteArray(64 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = input.read(buffer)
        if (n == -1) break
        count += n
        require(count <= expectedLength)
        digest.update(buffer, 0, n)
        output.write(buffer, 0, n)
        if (knownLength) {
            val percent = (count * 100 / expectedLength).toInt()
            if (percent != lastPercent) {
                lastPercent = percent
                onProgress(MiauyomiDownloadProgress.Transfer(percent))
            }
        }
    }
    currentCoroutineContext().ensureActive()
    require(count == expectedLength)
    require(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == expectedDigest)
}
