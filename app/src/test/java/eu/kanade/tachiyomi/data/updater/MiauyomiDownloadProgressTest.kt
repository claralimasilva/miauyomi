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
            MiauyomiDownloadProgress.Transfer(0, length),
            MiauyomiDownloadProgress.Transfer(length / 2, length),
            MiauyomiDownloadProgress.Transfer(length, length),
        )
    }

    @Test
    fun `missing HTTP total uses validated asset size for actual percentage`(): Unit = runBlocking {
        for (declared in listOf(-1L, 0L)) {
            val output = ByteArrayOutputStream()
            val updates = mutableListOf<MiauyomiDownloadProgress>()
            copyMiauyomiVerifiedBytes(ByteArrayInputStream(bytes), output, length, digest, declared) { updates.add(it) }
            output.toByteArray().contentEquals(bytes) shouldBe true
            updates shouldBe listOf(
                MiauyomiDownloadProgress.Transfer(0, length),
                MiauyomiDownloadProgress.Transfer(length / 2, length),
                MiauyomiDownloadProgress.Transfer(length, length),
            )
            updates.map { (it as MiauyomiDownloadProgress.Transfer).percent } shouldBe listOf(0, 50, 100)
        }
    }

    @Test
    fun `contradictory HTTP total reports real bytes and stays indeterminate`(): Unit = runBlocking {
        val large = ByteArray(640 * 1024) { (it % 251).toByte() }
        val expected = large.size.toLong()
        val hash = MessageDigest.getInstance("SHA-256").digest(large)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val output = ByteArrayOutputStream()
        val updates = mutableListOf<MiauyomiDownloadProgress>()
        copyMiauyomiVerifiedBytes(ByteArrayInputStream(large), output, expected, hash, expected + 1) { updates.add(it) }
        output.toByteArray().contentEquals(large) shouldBe true
        updates shouldBe listOf(
            MiauyomiDownloadProgress.Transfer(0, null),
            MiauyomiDownloadProgress.Transfer(256L * 1024, null),
            MiauyomiDownloadProgress.Transfer(512L * 1024, null),
            MiauyomiDownloadProgress.Transfer(expected, null),
        )
        updates.map { (it as MiauyomiDownloadProgress.Transfer).percent } shouldBe listOf(null, null, null, null)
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
            copyMiauyomiVerifiedBytes(ByteArrayInputStream(bytes), output, length, digest, -1) {
                if (it == MiauyomiDownloadProgress.Transfer(length / 2, length)) throw CancellationException("fixture cancellation")
            }
        }
        (result.exceptionOrNull() is CancellationException) shouldBe true
        output.size() shouldBe bytes.size / 2
    }
}
