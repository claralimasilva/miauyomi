package eu.kanade.tachiyomi.data.miau

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import java.util.UUID

/** Native monitor add v1. Receipts live only in the current screen's memory. */
internal sealed interface MiauboxdNativeSelection {
    data class Catalog(val provider: String, val id: String, val editionQualifier: String? = null) : MiauboxdNativeSelection
    data class Custom(val draft: MiauboxdCustomDraft, val editionQualifier: String? = null) : MiauboxdNativeSelection

    companion object {
        fun catalog(qualifiedId: String): Catalog? {
            val match = Regex("(anilist|mal|kitsu):manga:([1-9][0-9]{0,9})").matchEntire(qualifiedId) ?: return null
            return Catalog(match.groupValues[1], match.groupValues[2])
        }
    }
}

internal data class MiauboxdNativeCandidate(
    val receipt: String,
    val title: String,
    val author: String?,
    val edition: String?,
    val existing: Boolean,
    val expiresAt: Instant,
)

internal sealed interface MiauboxdNativePrepared {
    data class Choices(val candidates: List<MiauboxdNativeCandidate>) : MiauboxdNativePrepared
    data class Failed(val reason: MiauboxdNativeFailure) : MiauboxdNativePrepared
    data object AccountConsentRequired : MiauboxdNativePrepared
    data object NoExistingWork : MiauboxdNativePrepared
    data object Refine : MiauboxdNativePrepared
    data object Unavailable : MiauboxdNativePrepared
}

/** Only coarse, locally allowlisted failure categories. No HTTP body, token,
 * private record ID, title or provider payload enters a message or log. */
internal enum class MiauboxdNativeFailure(val retryable: Boolean) {
    CATALOG_UNAVAILABLE(true),
    CATALOG_TIMEOUT(true),
    CATALOG_REJECTED(false),
    CATALOG_QUOTA(false),
    CATALOG_AUTH(false),
    CATALOG_NETWORK(true),
    PREPARE_UNAVAILABLE(true),
    PREPARE_TIMEOUT(true),
    PREPARE_AUTH(false),
    PREPARE_QUOTA(false),
    PREPARE_CONFLICT(false),
    PREPARE_REJECTED(false),
    PREPARE_NETWORK(true),
    PREPARE_RETIRE_PENDING(true),
}

internal sealed interface MiauboxdCatalogVerification {
    data object Verified : MiauboxdCatalogVerification
    data class Failed(val reason: MiauboxdNativeFailure) : MiauboxdCatalogVerification
}

internal sealed interface MiauboxdNativeCommitted {
    data class Linked(val linkId: UUID, val recordId: String, val title: String) : MiauboxdNativeCommitted
    data object Conflict : MiauboxdNativeCommitted
    data object Retryable : MiauboxdNativeCommitted
    data object Unavailable : MiauboxdNativeCommitted
}

internal object MiauboxdNativeAddWire {
    const val PREPARE = "miauboxd_miauyomi_prepare_add_v1"
    const val COMMIT = "miauboxd_miauyomi_commit_add_v1"
    private val hex = Regex("[0-9a-f]{64}")
    private val decimal = Regex("[1-9][0-9]{0,9}")
    private val providers = setOf("anilist", "mal", "kitsu")

    private fun JsonObject.str(key: String): String? {
        val value = this[key] as? JsonPrimitive ?: return null
        return value.takeIf { it.isString }?.contentOrNull
    }

    fun safeText(value: String?, max: Int): String? =
        value?.takeIf {
            it.isNotBlank() && it.codePointCount(0, it.length) <= max &&
                it.codePoints().allMatch { p ->
                    p !in 0xD800..0xDFFF && p !in 0x202A..0x202E && p !in 0x2066..0x2069 &&
                        p != 0x061C && p != 0x200E && p != 0x200F &&
                        !Character.isISOControl(p) && p != 60 && p != 62
                } && !Regex("(?i)(?:https?://|content://|file://|ftp://|www\\.)").containsMatchIn(it)
        }

    private fun parse(raw: String): JsonObject? =
        runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()

    fun verifyBody(selection: MiauboxdNativeSelection.Catalog): JsonObject {
        require(selection.provider in providers && decimal.matches(selection.id))
        return buildJsonObject {
            put("provider", selection.provider)
            put("path", "/manga/verify")
            put("params", buildJsonObject { put("id", selection.id) })
        }
    }

    fun verified(status: Int, raw: String, selection: MiauboxdNativeSelection.Catalog): Boolean {
        if (status != 200) return false
        val result = parse(raw) ?: return false
        return result.str("provider") == selection.provider && result.str("id") == selection.id &&
            safeText(result.str("title"), 160) != null
    }

    fun verification(
        status: Int,
        raw: String,
        selection: MiauboxdNativeSelection.Catalog,
    ): MiauboxdCatalogVerification {
        if (verified(status, raw, selection)) return MiauboxdCatalogVerification.Verified
        val failure = when (status) {
            401, 403 -> MiauboxdNativeFailure.CATALOG_AUTH
            408 -> MiauboxdNativeFailure.CATALOG_TIMEOUT
            429 -> MiauboxdNativeFailure.CATALOG_QUOTA
            502 -> MiauboxdNativeFailure.CATALOG_REJECTED
            in 500..599 -> MiauboxdNativeFailure.CATALOG_UNAVAILABLE
            else -> MiauboxdNativeFailure.CATALOG_REJECTED
        }
        return MiauboxdCatalogVerification.Failed(failure)
    }

    fun verificationException(error: Exception): MiauboxdCatalogVerification.Failed =
        when (error) {
            is CancellationException -> throw error
            is SocketTimeoutException -> MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_TIMEOUT)
            is IOException -> MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_NETWORK)
            else -> MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_REJECTED)
        }

    fun prepareFailure(status: Int): MiauboxdNativePrepared.Failed? {
        if (status == 200) return null
        val failure = when (status) {
            401, 403 -> MiauboxdNativeFailure.PREPARE_AUTH
            408 -> MiauboxdNativeFailure.PREPARE_TIMEOUT
            409 -> MiauboxdNativeFailure.PREPARE_CONFLICT
            429 -> MiauboxdNativeFailure.PREPARE_QUOTA
            in 500..599 -> MiauboxdNativeFailure.PREPARE_UNAVAILABLE
            else -> MiauboxdNativeFailure.PREPARE_REJECTED
        }
        return MiauboxdNativePrepared.Failed(failure)
    }

    fun prepareBody(
        workKey: String,
        requestId: UUID,
        selection: MiauboxdNativeSelection,
        distinct: Boolean,
        accountConsent: Boolean,
    ): JsonObject {
        require(hex.matches(workKey) && requestId.version() == 4)
        val selected = when (selection) {
            is MiauboxdNativeSelection.Catalog -> buildJsonObject {
                require(selection.provider in providers && decimal.matches(selection.id) && !distinct)
                put("kind", "catalog")
                put("provider", selection.provider)
                put("id", selection.id)
                selection.editionQualifier?.let { put("edition_qualifier", requireNotNull(safeText(it, 80))) }
            }
            is MiauboxdNativeSelection.Custom -> buildJsonObject {
                put("kind", "custom")
                put("title", requireNotNull(safeText(selection.draft.title, 160)))
                selection.draft.author?.let { put("author", requireNotNull(safeText(it, 160))) }
                selection.draft.artist?.let { put("artist", requireNotNull(safeText(it, 160))) }
                selection.draft.synopsis?.let { put("synopsis", requireNotNull(safeText(it, 2400))) }
                require(selection.draft.genres.size <= 12)
                if (selection.draft.genres.isNotEmpty()) {
                    put("genres", JsonArray(selection.draft.genres.map { JsonPrimitive(requireNotNull(safeText(it, 60))) }))
                }
                selection.editionQualifier?.let { put("edition_qualifier", requireNotNull(safeText(it, 80))) }
            }
        }
        return buildJsonObject {
            put("p_work_key", workKey)
            put("p_request_id", requestId.toString())
            put("p_selection", selected)
            put("p_confirm_distinct", distinct)
            put("p_enable_account_consent", accountConsent)
        }.also { require(it.toString().encodeToByteArray().size <= 16384) }
    }

    fun commitBody(workKey: String, requestId: UUID, receipt: String, accountConsent: Boolean): JsonObject {
        require(hex.matches(workKey) && requestId.version() == 4 && hex.matches(receipt))
        return buildJsonObject {
            put("p_work_key", workKey)
            put("p_request_id", requestId.toString())
            put("p_receipt", receipt)
            put("p_consent", true)
            put("p_enable_account_consent", accountConsent)
        }
    }

    fun prepared(status: Int, raw: String): MiauboxdNativePrepared {
        if (status != 200) return MiauboxdNativePrepared.Unavailable
        val result = parse(raw) ?: return MiauboxdNativePrepared.Unavailable
        if (!result.keys.all { it in setOf("state", "candidates", "reason") }) return MiauboxdNativePrepared.Unavailable
        val rows = result["candidates"] as? JsonArray ?: return MiauboxdNativePrepared.Unavailable
        return when (result.str("state")) {
            "account_consent_required" -> if (rows.isEmpty()) {
                MiauboxdNativePrepared.AccountConsentRequired
            } else {
                MiauboxdNativePrepared.Unavailable
            }
            "unavailable" -> if (rows.isEmpty() && result.str("reason") == "refine_exact_edition") {
                MiauboxdNativePrepared.Refine
            } else {
                MiauboxdNativePrepared.Unavailable
            }
            "ready", "needs_choice" -> {
                if (rows.size !in 1..5 || (result.str("state") == "ready" && rows.size != 1)) {
                    return MiauboxdNativePrepared.Unavailable
                }
                val decoded = rows.map { row ->
                    val item = row as? JsonObject ?: return MiauboxdNativePrepared.Unavailable
                    if (!item.keys.all { it in setOf("receipt", "title", "author", "edition", "existing", "expires_at") }) {
                        return MiauboxdNativePrepared.Unavailable
                    }
                    val receipt = item.str("receipt")?.takeIf(hex::matches) ?: return MiauboxdNativePrepared.Unavailable
                    val title = safeText(item.str("title"), 160) ?: return MiauboxdNativePrepared.Unavailable
                    val existing = (item["existing"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                        ?: return MiauboxdNativePrepared.Unavailable
                    val expiration = item.str("expires_at") ?: return MiauboxdNativePrepared.Unavailable
                    val expires = runCatching { Instant.parse(expiration) }.getOrNull()
                        ?: return MiauboxdNativePrepared.Unavailable
                    val author = if (item["author"] == null || item["author"] == JsonNull) {
                        null
                    } else {
                        safeText(item.str("author"), 160) ?: return MiauboxdNativePrepared.Unavailable
                    }
                    val edition = if (item["edition"] == null || item["edition"] == JsonNull) {
                        null
                    } else {
                        safeText(item.str("edition"), 80) ?: return MiauboxdNativePrepared.Unavailable
                    }
                    MiauboxdNativeCandidate(receipt, title, author, edition, existing, expires)
                }
                if (decoded.map { it.receipt }.distinct().size != decoded.size) return MiauboxdNativePrepared.Unavailable
                MiauboxdNativePrepared.Choices(decoded)
            }
            else -> MiauboxdNativePrepared.Unavailable
        }
    }

    fun committed(status: Int, raw: String): MiauboxdNativeCommitted {
        if (status == 409) return MiauboxdNativeCommitted.Conflict
        if (status == 408 || status == 429 || status in 500..599) return MiauboxdNativeCommitted.Retryable
        if (status != 200) return MiauboxdNativeCommitted.Unavailable
        val result = parse(raw) ?: return MiauboxdNativeCommitted.Unavailable
        if (result.keys != setOf("state", "link_id", "record_id", "title") || result.str("state") != "linked") {
            return MiauboxdNativeCommitted.Unavailable
        }
        val id = result.str("link_id") ?: return MiauboxdNativeCommitted.Unavailable
        val uuid = runCatching { UUID.fromString(id) }.getOrNull()?.takeIf { it.toString() == id }
            ?: return MiauboxdNativeCommitted.Unavailable
        val record = safeText(result.str("record_id"), 256) ?: return MiauboxdNativeCommitted.Unavailable
        val title = safeText(result.str("title"), 160) ?: return MiauboxdNativeCommitted.Unavailable
        return MiauboxdNativeCommitted.Linked(uuid, record, title)
    }
}

internal interface MiauboxdNativeAddTransport {
    suspend fun prepare(requestId: UUID, selection: MiauboxdNativeSelection, distinct: Boolean, accountConsent: Boolean): MiauboxdNativePrepared
    suspend fun commit(requestId: UUID, candidate: MiauboxdNativeCandidate, accountConsent: Boolean): MiauboxdNativeCommitted
}

/** One attempt scoped to the exact work and account; editing/cancel invalidates delayed responses. */
internal class MiauboxdNativeAddCoordinator(
    private val transport: MiauboxdNativeAddTransport,
    private val current: suspend () -> Boolean,
) {
    private var generation = 0L
    private var attempt: UUID? = null
    private var prepared: List<MiauboxdNativeCandidate> = emptyList()
    private var accountConsent = false
    private var busy = false

    fun cancel() {
        generation++
        attempt = null
        prepared = emptyList()
        busy = false
    }

    suspend fun prepare(
        selection: MiauboxdNativeSelection,
        distinct: Boolean,
        accountConsent: Boolean,
        existingOnly: Boolean = false,
    ): MiauboxdNativePrepared {
        if (busy) return MiauboxdNativePrepared.Unavailable
        if (existingOnly && distinct) {
            cancel()
            return MiauboxdNativePrepared.Unavailable
        }
        val token = ++generation
        val request = UUID.randomUUID()
        attempt = request
        prepared = emptyList()
        this.accountConsent = accountConsent
        busy = true
        return try {
            if (!current() || generation != token) return MiauboxdNativePrepared.Unavailable
            val result = transport.prepare(request, selection, distinct, accountConsent)
            if (!current() || generation != token) return MiauboxdNativePrepared.Unavailable
            // The existing-library action must never commit an append receipt.
            // No change to the server wire protocol or consent semantics.
            if (existingOnly && result is MiauboxdNativePrepared.Choices) {
                prepared = result.candidates.filter { it.existing }
                if (prepared.isEmpty()) {
                    attempt = null
                    MiauboxdNativePrepared.NoExistingWork
                } else {
                    MiauboxdNativePrepared.Choices(prepared)
                }
            } else {
                prepared = (result as? MiauboxdNativePrepared.Choices)?.candidates.orEmpty()
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MiauboxdNativePrepared.Unavailable
        } finally {
            if (generation == token) busy = false
        }
    }

    suspend fun commit(candidate: MiauboxdNativeCandidate): MiauboxdNativeCommitted {
        val request = attempt ?: return MiauboxdNativeCommitted.Unavailable
        if (busy || candidate !in prepared) return MiauboxdNativeCommitted.Unavailable
        val token = generation
        busy = true
        return try {
            if (!current() || generation != token) return MiauboxdNativeCommitted.Unavailable
            val result = transport.commit(request, candidate, accountConsent)
            if (!current() || generation != token) return MiauboxdNativeCommitted.Unavailable
            if (result != MiauboxdNativeCommitted.Retryable) {
                prepared = emptyList()
                attempt = null
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MiauboxdNativeCommitted.Retryable
        } finally {
            if (generation == token) busy = false
        }
    }
}
