package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.miau.MiauSession
import java.util.UUID

internal enum class BackupV2Error {
    INVALID,
    DENIED,
    CONFLICT,
    LIMIT,
    UNAVAILABLE,
    TRANSPORT,
    SESSION_CHANGED,
    EXPIRED,
}

internal class BackupV2Failure(val reason: BackupV2Error) :
    IllegalStateException(
        when (reason) {
            BackupV2Error.INVALID -> "Não foi possível validar o backup. Sua biblioteca local foi mantida; verifique o backup antes de tentar novamente."
            BackupV2Error.DENIED -> "A Conta Miau não está autorizada neste piloto. Sua biblioteca local foi mantida."
            BackupV2Error.CONFLICT -> "O backup mudou ou há um envio pendente. Sua biblioteca local foi mantida. Não tente novamente antes da verificação."
            BackupV2Error.LIMIT -> "O backup excedeu o limite. Nenhuma obra ou capítulo foi descartado."
            BackupV2Error.UNAVAILABLE -> "O backup grande está indisponível. Sua biblioteca local foi mantida; verifique o backup antes de tentar novamente."
            BackupV2Error.TRANSPORT -> "A sincronização foi interrompida. Sua biblioteca local foi mantida; verifique o backup antes de tentar novamente."
            BackupV2Error.SESSION_CHANGED -> "A sessão da Conta Miau mudou. Sua biblioteca local foi mantida."
            BackupV2Error.EXPIRED -> "O prazo do envio ou download expirou. Sua biblioteca local foi mantida; verifique o backup antes de tentar novamente."
        },
    )

internal fun backupV2Require(condition: Boolean, reason: BackupV2Error = BackupV2Error.INVALID) {
    if (!condition) throw BackupV2Failure(reason)
}

internal fun backupV2Uuid(value: String): String {
    backupV2Require(runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false))
    return value
}

internal fun backupV2Revision(value: String): Long {
    backupV2Require(Regex("0|[1-9][0-9]{0,18}").matches(value))
    val number = value.toLongOrNull()
    backupV2Require(number != null && number < Long.MAX_VALUE)
    return requireNotNull(number)
}

internal fun backupV2Version(value: String): String {
    val utf8 = runCatching { value.encodeToByteArray(throwOnInvalidSequence = true) }.getOrNull()
    backupV2Require(
        value.isNotEmpty() && value != "null" && utf8 != null && utf8.size <= 1024 &&
            value.none { it.code < 32 || it.code in 127..159 },
    )
    return value
}

// No access token, refresh, publishable key, or signed URL in this binding.
internal data class BackupV2Binding(
    val owner: String,
    val localGeneration: Long,
    val sessionOrigin: String,
) {
    fun matches(session: MiauSession): Boolean =
        owner == session.ownerId &&
            localGeneration == session.localGeneration &&
            sessionOrigin == session.supabaseUrl

    companion object {
        fun from(session: MiauSession) = BackupV2Binding(
            backupV2Uuid(session.ownerId),
            session.localGeneration,
            session.supabaseUrl,
        )
    }
}

internal data class BackupV2Head(
    val generation: String,
    val consentEpoch: Long,
    val revision: Long,
    val activeId: String?,
)

internal data class BackupV2Manifest(
    val id: String,
    val generation: String,
    val revision: Long,
    val versionId: String,
    val integrity: BackupIntegrity,
)

// The exact bytes/request ID survive *explicit in-memory* replay. Never
// regenerate after a lost response. The eventual host must implement durable
// private staging before claiming restart recovery (not included here).
internal class BackupV2Prepared(
    val binding: BackupV2Binding,
    val head: BackupV2Head,
    val requestId: String,
    packed: ByteArray,
) {
    private val bytes = packed.copyOf()
    val integrity = BackupIntegrity(bytes.size, MiauyomiBackupGzip.sha256(bytes))

    private var reservationId: String? = null
    private var uploadAttempted = false
    private var objectVersion: String? = null

    @Synchronized
    internal fun bindId(id: String) {
        backupV2Require(reservationId == null || reservationId == id)
        reservationId = id
    }

    @Synchronized
    internal fun beginUpload(id: String) {
        backupV2Require(reservationId == id && !uploadAttempted, BackupV2Error.CONFLICT)
        uploadAttempted = true
    }

    @Synchronized
    internal fun requireUploadAttempted(id: String) {
        backupV2Require(reservationId == id && uploadAttempted, BackupV2Error.CONFLICT)
    }

    @Synchronized
    internal fun bindVersion(version: String) {
        backupV2Require(objectVersion == null || objectVersion == version)
        objectVersion = backupV2Version(version)
    }

    internal fun body(): ByteArray = bytes.copyOf()
}

internal class BackupV2Reservation internal constructor(
    val id: String,
    val prepared: BackupV2Prepared,
    internal val grant: BackupV2Grant,
)

internal sealed interface BackupV2ReserveResult {
    class Reserved(val reservation: BackupV2Reservation) : BackupV2ReserveResult
    class Committed(val manifest: BackupV2Manifest) : BackupV2ReserveResult
}

internal class BackupV2Uploaded internal constructor(
    val reservation: BackupV2Reservation,
    val versionId: String,
)

internal data class BackupV2Restored(
    val manifest: BackupV2Manifest,
    val snapshot: MiauyomiLibrarySnapshot,
)
