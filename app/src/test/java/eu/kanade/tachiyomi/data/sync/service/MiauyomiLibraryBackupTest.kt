package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.miau.MiauSession
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64
import java.util.Random
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class MiauyomiLibraryBackupTest {
    @Test
    fun completeLibraryAboveLegacyLimitRoundTripsThroughStaging() = runBlocking {
        val random = Random(104729)
        val snapshot = MiauyomiLibrarySnapshot(
            categories = listOf("Lendo"),
            sources = listOf(MiauyomiLibrarySnapshot.Source("123", "Fonte fictícia")),
            manga = List(500) { work ->
                MiauyomiLibrarySnapshot.Work(
                    sourceId = "123",
                    locator = "/obra/$work",
                    title = "Obra fictícia $work",
                    favorite = true,
                    favoriteChangedAt = 10L,
                    addedAt = 1L,
                    categories = listOf("Lendo"),
                    chapters = List(100) { chapter ->
                        val entropy = ByteArray(100).also(random::nextBytes)
                        MiauyomiLibrarySnapshot.Progress(
                            locator = "/obra/$work/cap/$chapter/" + Base64.getUrlEncoder().encodeToString(entropy),
                            title = "Capítulo $chapter",
                            read = chapter % 2 == 0,
                            page = chapter.toLong() % 3,
                            version = chapter.toLong(),
                            number = chapter.toDouble(),
                            order = chapter.toLong(),
                        )
                    },
                )
            },
        )
        val gateway = FixtureGateway()
        val backup = MiauyomiLibraryBackup(gateway)
        val committed = backup.save(session, { snapshot }, {})
        assertEquals(1L, committed.head.revision)
        assertTrue(committed.integrity.bytes in 4 * 1024 * 1024..MiauyomiBackupGzip.MAX_COMPRESSED)
        val expandedBytes = GZIPInputStream(gateway.packed.inputStream()).use { it.readBytes().size }
        assertTrue(expandedBytes > MiauyomiBackupGzip.MAX_COMPRESSED)
        backup.restore(session, committed.id, { assertEquals(snapshot, it) }, {})
        assertEquals(listOf("head", "reserve", "put", "commit", "manifest", "get"), gateway.calls)
    }

    @Test
    fun corruptedOrOversizedRestoreNeverApplies() {
        val gateway = FixtureGateway()
        val backup = MiauyomiLibraryBackup(gateway)
        var applied = false
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                val manifest = backup.save(session, { MiauyomiLibrarySnapshot() }, {})
                gateway.packed[12] = (gateway.packed[12].toInt() xor 1).toByte()
                backup.restore(session, manifest.id, { applied = true }, {})
            }
        }
        assertFalse(applied)

        val bomb = gzip(ByteArray(MiauyomiBackupGzip.MAX_EXPANDED + 1))
        assertThrows(IllegalArgumentException::class.java) { decode(bomb) }
        assertThrows(IllegalArgumentException::class.java) {
            BackupIntegrity(MiauyomiBackupGzip.MAX_COMPRESSED + 1, "0".repeat(64))
        }

        val valid = MiauyomiBackupGzip.encode(MiauyomiLibrarySnapshot())
        assertThrows(IllegalArgumentException::class.java) { decode(valid + 0.toByte()) }
        assertThrows(IllegalArgumentException::class.java) { decode(valid.copyOf(valid.size - 1)) }
    }

    @Test
    fun accountChangeAfterUploadPreventsCommitAndRestoreRechecksSession() {
        val gateway = FixtureGateway()
        val backup = MiauyomiLibraryBackup(gateway)
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                backup.save(session, { MiauyomiLibrarySnapshot() }, {
                    check("put" !in gateway.calls)
                })
            }
        }
        assertEquals(listOf("head", "reserve", "put"), gateway.calls)

        var applied = false
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                val manifest = backup.save(session, { MiauyomiLibrarySnapshot() }, {})
                backup.restore(session, manifest.id, { applied = true }, { error("session changed") })
            }
        }
        assertFalse(applied)
    }

    private fun decode(packed: ByteArray) = MiauyomiBackupGzip.decode(
        packed.inputStream(),
        BackupIntegrity(packed.size, MiauyomiBackupGzip.sha256(packed)),
    )

    private fun gzip(raw: ByteArray): ByteArray = ByteArrayOutputStream().also { buffer ->
        GZIPOutputStream(buffer).use { it.write(raw) }
    }.toByteArray()

    private class FixtureGateway : MiauyomiBackupGateway {
        val calls = mutableListOf<String>()
        lateinit var packed: ByteArray
        private lateinit var latest: BackupManifest

        override suspend fun head(session: MiauSession): BackupHead =
            BackupHead("generation", 0).also { calls += "head" }

        override suspend fun reserve(session: MiauSession, head: BackupHead, integrity: BackupIntegrity): BackupUpload =
            BackupUpload("snapshot", head, integrity).also { calls += "reserve" }

        override suspend fun upload(session: MiauSession, reservation: BackupUpload, packed: ByteArray): String {
            calls += "put"
            this.packed = packed.copyOf()
            return "version"
        }

        override suspend fun commit(
            session: MiauSession,
            reservation: BackupUpload,
            objectVersion: String,
        ): BackupManifest {
            calls += "commit"
            latest = BackupManifest(reservation.head.copy(revision = 1), reservation.id, reservation.integrity)
            return latest
        }

        override suspend fun manifest(session: MiauSession, snapshotId: String): BackupManifest =
            latest.also { calls += "manifest" }

        override suspend fun download(session: MiauSession, manifest: BackupManifest): InputStream =
            packed.inputStream().also { calls += "get" }
    }

    private companion object {
        val session = MiauSession("synthetic", "fake-token", "https://fixture.invalid", "fake-key")
    }
}
