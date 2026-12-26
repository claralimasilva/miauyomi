package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class MiauyomiDownloadProgressTest {
    private val bytes = ByteArray(128 * 1024) { (it % 251).toByte() }
    private val length = bytes.size.toLong()
    private val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test
    fun `known matching length reports real monotonic bytes`(): Unit = runBlocking {
        val output = ByteArrayOutputStream()
        val updates = mutableListOf<MiauyomiDownloadProgress>()
        copyMiauyomiVerifiedBytes(ByteArrayInputStream(bytes), output, length, digest, length) { updates.add(it) }
        output.toByteArray().contentEquals(bytes) shouldBe true
        updates shouldBe listOf(
            MiauyomiDownloadProgress.Transfer(0),
            MiauyomiDownloadProgress.Transfer(50),
            MiauyomiDownloadProgress.Transfer(100),
        )
    }

    @Test
    fun `missing or inconsistent HTTP total stays indeterminate without skipping integrity`(): Unit = runBlocking {
        for (declared in listOf(-1L, 0L, length + 1)) {
            val output = ByteArrayOutputStream()
            val updates = mutableListOf<MiauyomiDownloadProgress>()
            copyMiauyomiVerifiedBytes(ByteArrayInputStream(bytes), output, length, digest, declared) { updates.add(it) }
            output.toByteArray().contentEquals(bytes) shouldBe true
            updates shouldBe listOf(MiauyomiDownloadProgress.Transfer(null))
        }
    }

    @Test
    fun `truncated oversized and wrong digest remain rejected`(): Unit = runBlocking {
        for ((input, expectedDigest) in listOf(
            bytes.copyOf(bytes.size - 1) to digest,
            bytes.copyOf(bytes.size + 1) to digest,
            bytes to "0".repeat(64),
        )) {
            val result = runCatching {
                copyMiauyomiVerifiedBytes(
                    ByteArrayInputStream(input),
                    ByteArrayOutputStream(),
                    length,
                    expectedDigest,
                    -1L,
                ) {}
            }
            (result.exceptionOrNull() is IllegalArgumentException) shouldBe true
        }
    }

    @Test
    fun `cancel during transfer propagates and does not copy remaining bytes`(): Unit = runBlocking {
        val output = ByteArrayOutputStream()
        val result = runCatching {
            copyMiauyomiVerifiedBytes(ByteArrayInputStream(bytes), output, length, digest, length) {
                if (it == MiauyomiDownloadProgress.Transfer(50)) throw CancellationException("fixture cancellation")
            }
        }
        (result.exceptionOrNull() is CancellationException) shouldBe true
        output.size() shouldBe bytes.size / 2
    }
}
