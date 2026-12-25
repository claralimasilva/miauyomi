package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.miau.MiauSession
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import java.util.zip.Inflater

internal data class BackupIntegrity(val bytes: Int, val sha256: String) {
    init {
        require(bytes in 1..MiauyomiBackupGzip.MAX_COMPRESSED)
        require(sha256.matches(Regex("[0-9a-f]{64}")))
    }
}

internal data class BackupHead(val generation: String, val revision: Long)
internal data class BackupManifest(val head: BackupHead, val id: String, val integrity: BackupIntegrity)
internal data class BackupUpload(val id: String, val head: BackupHead, val integrity: BackupIntegrity)

// The hosted gateway must derive ownership from the verified access token on every call.
internal interface MiauyomiBackupGateway {
    suspend fun head(session: MiauSession): BackupHead
    suspend fun reserve(session: MiauSession, head: BackupHead, integrity: BackupIntegrity): BackupUpload
    suspend fun upload(session: MiauSession, reservation: BackupUpload, packed: ByteArray): String
    suspend fun commit(session: MiauSession, reservation: BackupUpload, objectVersion: String): BackupManifest
    suspend fun manifest(session: MiauSession, snapshotId: String): BackupManifest
    suspend fun download(session: MiauSession, manifest: BackupManifest): InputStream
}

internal class MiauyomiLibraryBackup(private val gateway: MiauyomiBackupGateway) {
    suspend fun save(
        session: MiauSession,
        read: suspend () -> MiauyomiLibrarySnapshot,
        checkSession: suspend () -> Unit,
    ): BackupManifest {
        val head = gateway.head(session)
        val packed = MiauyomiBackupGzip.encode(read())
        val integrity = BackupIntegrity(packed.size, MiauyomiBackupGzip.sha256(packed))
        checkSession()
        val reservation = gateway.reserve(session, head, integrity)
        check(reservation.head == head && reservation.integrity == integrity)
        val objectVersion = gateway.upload(session, reservation, packed)
        checkSession()
        val committed = gateway.commit(session, reservation, objectVersion)
        check(committed == BackupManifest(head.copy(revision = head.revision + 1), reservation.id, integrity))
        return committed
    }

    suspend fun restore(
        session: MiauSession,
        snapshotId: String,
        apply: suspend (MiauyomiLibrarySnapshot) -> Unit,
        checkSession: suspend () -> Unit,
    ) {
        val manifest = gateway.manifest(session, snapshotId)
        check(manifest.id == snapshotId && manifest.head.revision > 0)
        val library = gateway.download(session, manifest).use { MiauyomiBackupGzip.decode(it, manifest.integrity) }
        checkSession()
        apply(library)
    }
}

@OptIn(ExperimentalSerializationApi::class)
internal object MiauyomiBackupGzip {
    const val MAX_COMPRESSED = 6 * 1024 * 1024
    const val MAX_EXPANDED = 24 * 1024 * 1024
    private val json = Json { encodeDefaults = true }

    @Serializable
    private data class Wire(
        val schema: Int,
        val manga: List<MiauyomiLibrarySnapshot.Work>,
        val categories: List<String>,
        val sources: List<MiauyomiLibrarySnapshot.Source>,
    )

    fun encode(snapshot: MiauyomiLibrarySnapshot): ByteArray {
        snapshot.validate()
        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(LimitedOutput(compressed, MAX_COMPRESSED)).use { gzip ->
            val wire = Wire(snapshot.schema, snapshot.manga, snapshot.categories, snapshot.sources)
            json.encodeToStream(Wire.serializer(), wire, LimitedOutput(gzip, MAX_EXPANDED))
        }
        return compressed.toByteArray()
    }

    fun decode(input: InputStream, integrity: BackupIntegrity): MiauyomiLibrarySnapshot {
        val packed = readBounded(input, integrity.bytes)
        require(packed.size == integrity.bytes && sha256(packed) == integrity.sha256)
        val raw = expand(packed)
        val wire = json.decodeFromString<Wire>(raw.decodeToString(throwOnInvalidSequence = true))
        return MiauyomiLibrarySnapshot(wire.schema, wire.manga, wire.categories, wire.sources).also { it.validate() }
    }

    private fun expand(packed: ByteArray): ByteArray {
        // The wire format is one gzip member with no optional header fields.
        require(packed.size >= 18 && packed.take(4) == listOf<Byte>(31, -117, 8, 0))
        val inflater = Inflater(true)
        val expanded = ByteArrayOutputStream()
        val limited = LimitedOutput(expanded, MAX_EXPANDED)
        val crc = CRC32()
        try {
            inflater.setInput(packed, 10, packed.size - 10)
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                require(count > 0 || inflater.finished()) { "Backup gzip incompleto." }
                limited.write(buffer, 0, count)
                crc.update(buffer, 0, count)
            }
            require(inflater.remaining == 8) { "Final gzip inválido." }
            val trailer = ByteBuffer.wrap(packed, packed.size - 8, 8).order(ByteOrder.LITTLE_ENDIAN)
            require(trailer.int == crc.value.toInt() && trailer.int == expanded.size()) { "Final gzip inválido." }
        } finally {
            inflater.end()
        }
        return expanded.toByteArray()
    }

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        input.copyTo(LimitedOutput(output, limit))
        return output.toByteArray()
    }

    private class LimitedOutput(private val output: OutputStream, private var remaining: Int) : OutputStream() {
        override fun write(value: Int) {
            consume(1)
            output.write(value)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            consume(length)
            output.write(bytes, offset, length)
        }

        private fun consume(length: Int) {
            require(length <= remaining) { "Limite de tamanho do backup excedido." }
            remaining -= length
        }
    }
}
