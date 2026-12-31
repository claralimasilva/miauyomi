package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import tachiyomi.data.chapter.MiauboxdCatalogSync
import tachiyomi.data.chapter.MiauboxdCatalogSyncPage
import tachiyomi.data.chapter.MiauboxdChapterEvent
import tachiyomi.data.chapter.MiauboxdLinkRetire
import tachiyomi.data.chapter.MiauboxdMonitorStore
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

// KMK -->
internal object MiauboxdMonitorGate {
    val enabled: Boolean get() = BuildConfig.MIAUBOXD_MONITOR_ENABLED
}

internal data class MiauboxdRpcReply(
    val status: Int,
    val body: String,
    val receiptClock: MiauboxdReceiptClock? = null,
)

internal data class MiauboxdCatalogStateReply(
    val catalogRevision: Long,
    val totalChapters: Long,
    val manifestDigest: String?,
)

internal data class MiauboxdCatalogBeginReply(
    val batchId: String,
    val currentRevision: Long,
    val finalizedRevision: Long?,
)

internal object MiauboxdMonitorRpc {
    const val RECORD_RPC = "miauboxd_miauyomi_record_chapter_v1"
    const val RETIRE_RPC = "miauboxd_miauyomi_retire_link_v1"
    const val CATALOG_STATE_RPC = "miauboxd_miauyomi_catalog_state_v1"
    const val CATALOG_BEGIN_RPC = "miauboxd_miauyomi_catalog_begin_v1"
    const val CATALOG_PAGE_RPC = "miauboxd_miauyomi_catalog_page_v1"
    const val CATALOG_FINALIZE_RPC = "miauboxd_miauyomi_catalog_finalize_v1"

    private const val DEFAULT_MAX_REQUEST_BYTES = 8192
    private const val CATALOG_PAGE_MAX_REQUEST_BYTES = 73728

    private val methods = setOf(
        MiauboxdReceiptWire.MATCH_RPC,
        MiauboxdReceiptWire.CONFIRM_RPC,
        MiauboxdReceiptWire.READ_RPC,
        MiauboxdNativeAddWire.PREPARE,
        MiauboxdNativeAddWire.COMMIT,
        RECORD_RPC,
        RETIRE_RPC,
        CATALOG_STATE_RPC,
        CATALOG_BEGIN_RPC,
        CATALOG_PAGE_RPC,
        CATALOG_FINALIZE_RPC,
    )

    private val json = Json { ignoreUnknownKeys = false }

    fun retireBody(retire: MiauboxdLinkRetire): JsonObject {
        require(UUID.fromString(retire.linkId).toString() == retire.linkId)
        return buildJsonObject {
            put("p_link_id", retire.linkId)
        }
    }

    fun catalogStateBody(linkId: String): JsonObject {
        require(UUID.fromString(linkId).toString() == linkId)
        return buildJsonObject {
            put("p_link_id", linkId)
        }
    }

    fun catalogBeginBody(sync: MiauboxdCatalogSync): JsonObject {
        require(UUID.fromString(sync.linkId).toString() == sync.linkId)
        require(UUID.fromString(sync.batchId).toString() == sync.batchId)
        require(sync.expectedRevision >= 0L)
        require(sync.totalChapters in 0L..50_000L)
        require(sync.pageCount in 0L..500L)
        require(Regex("[0-9a-f]{64}").matches(sync.manifestDigest))
        return buildJsonObject {
            put("p_link_id", sync.linkId)
            put("p_batch_id", sync.batchId)
            put("p_expected_revision", sync.expectedRevision)
            put("p_total_chapters", sync.totalChapters)
            put("p_page_count", sync.pageCount)
            put("p_manifest_digest", sync.manifestDigest)
        }
    }

    fun catalogPageBody(page: MiauboxdCatalogSyncPage): JsonObject {
        require(UUID.fromString(page.linkId).toString() == page.linkId)
        require(UUID.fromString(page.batchId).toString() == page.batchId)
        require(page.pageIndex in 0L..499L)
        val items = json.parseToJsonElement(page.itemsJson) as? JsonArray
            ?: throw IllegalArgumentException("Catalog page items must be a JSON array")
        require(items.size in 1..100)
        return buildJsonObject {
            put("p_link_id", page.linkId)
            put("p_batch_id", page.batchId)
            put("p_page_index", page.pageIndex)
            put("p_items", items)
        }
    }

    fun catalogFinalizeBody(sync: MiauboxdCatalogSync): JsonObject {
        require(UUID.fromString(sync.linkId).toString() == sync.linkId)
        require(UUID.fromString(sync.batchId).toString() == sync.batchId)
        return buildJsonObject {
            put("p_link_id", sync.linkId)
            put("p_batch_id", sync.batchId)
        }
    }

    fun decodeCatalogState(status: Int, body: String): MiauboxdCatalogStateReply? {
        if (status != 200) return null
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val rev = obj["catalog_revision"]?.jsonPrimitive?.longOrNull ?: return null
        val total = obj["total_chapters"]?.jsonPrimitive?.longOrNull ?: return null
        val digest = obj["manifest_digest"]?.jsonPrimitive?.contentOrNull
        if (rev < 0L || total !in 0L..50_000L) return null
        if (digest != null && !Regex("[0-9a-f]{64}").matches(digest)) return null
        return MiauboxdCatalogStateReply(rev, total, digest)
    }

    fun decodeCatalogBegin(status: Int, body: String, expectedBatchId: String): MiauboxdCatalogBeginReply? {
        if (status != 200) return null
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val batchId = obj["batch_id"]?.jsonPrimitive?.contentOrNull ?: return null
        val currentRev = obj["current_revision"]?.jsonPrimitive?.longOrNull ?: return null
        val finalizedRev = obj["finalized_revision"]?.jsonPrimitive?.longOrNull
        if (batchId != expectedBatchId || currentRev < 0L) return null
        if (finalizedRev != null && finalizedRev <= 0L) return null
        return MiauboxdCatalogBeginReply(batchId, currentRev, finalizedRev)
    }

    fun decodeCatalogFinalize(status: Int, body: String, expectedTotal: Long): Boolean {
        if (status != 200) return false
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return false
        val rev = obj["catalog_revision"]?.jsonPrimitive?.longOrNull ?: return false
        val total = obj["total_chapters"]?.jsonPrimitive?.longOrNull ?: return false
        return rev > 0L && total == expectedTotal
    }

    fun chapterBody(event: MiauboxdChapterEvent): JsonObject {
        require(UUID.fromString(event.linkId).toString() == event.linkId)
        require(Regex("[0-9a-f]{64}").matches(event.chapterKey))
        require(event.chapterLabel.isNotBlank() && event.chapterLabel.codePointCount(0, event.chapterLabel.length) <= 160)
        require(event.chapterLabel.none(Char::isISOControl))
        return buildJsonObject {
            put("p_link_id", event.linkId)
            put("p_chapter_key", event.chapterKey)
            put("p_chapter_label", event.chapterLabel)
            event.chapterNumber?.takeIf { it.isFinite() && it >= 0.0 && it <= 1_000_000_000.0 }?.let { put("p_chapter_number", it) }
        }
    }

    /** Exact configured account origin only; no redirects, retries, logs or arbitrary host. */
    suspend fun post(session: MiauSession, name: String, payload: JsonObject): MiauboxdRpcReply {
        require(name in methods)
        return postPath(session, "/rest/v1/rpc/$name", name, payload)
    }

    suspend fun verifyCatalog(
        session: MiauSession,
        selection: MiauboxdNativeSelection.Catalog,
    ): MiauboxdCatalogVerification = try {
        val reply = postPath(
            session,
            "/functions/v1/miau-catalog",
            "native_catalog_verify",
            MiauboxdNativeAddWire.verifyBody(selection),
        )
        MiauboxdNativeAddWire.verification(reply.status, reply.body, selection)
    } catch (e: CancellationException) {
        throw e
    } catch (error: Exception) {
        MiauboxdNativeAddWire.verificationException(error)
    }

    internal fun readTimeoutFor(name: String): Int = if (name == "native_catalog_verify") 45_000 else 10_000

    private suspend fun postPath(session: MiauSession, path: String, name: String, payload: JsonObject): MiauboxdRpcReply =
        withContext(Dispatchers.IO) {
            check(MiauboxdMonitorGate.enabled)
            require(Regex("https://[a-z0-9-]+\\.supabase\\.co").matches(session.supabaseUrl))
            val startedMs = android.os.SystemClock.elapsedRealtime()
            val conn = URL("${session.supabaseUrl}$path").openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "POST"
                conn.connectTimeout = 8000
                // The verifier includes authenticated gateway checks, cache work
                // and a bounded 12 s provider request. Only this route gets a
                // longer bounded read; the receipt/catalog/commit RPCs keep 10 s.
                conn.readTimeout = readTimeoutFor(name)
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
                conn.setRequestProperty("apikey", session.publishableKey)
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Accept", "application/json")
                val bytes = payload.toString().encodeToByteArray()
                val maxBytes = when (name) {
                    CATALOG_PAGE_RPC -> CATALOG_PAGE_MAX_REQUEST_BYTES
                    MiauboxdNativeAddWire.PREPARE -> 16384
                    else -> DEFAULT_MAX_REQUEST_BYTES
                }
                require(bytes.size <= maxBytes)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
                val status = conn.responseCode
                // KMK -->
                val body = when {
                    status == 200 -> readBoundedUtf8(conn.inputStream)
                    name == RETIRE_RPC && status == 409 -> readBoundedUtf8(conn.errorStream)
                    else -> ""
                }
                // KMK <--
                val receiptClock = if (name == MiauboxdReceiptWire.MATCH_RPC && status == 200) {
                    val date = conn.headerFields.entries.filter { it.key?.equals("Date", ignoreCase = true) == true }
                        .flatMap { it.value }.singleOrNull()
                    MiauboxdReceiptClock(date, startedMs, android.os.SystemClock.elapsedRealtime()) {
                        android.os.SystemClock.elapsedRealtime()
                    }
                } else {
                    null
                }
                MiauboxdRpcReply(status, body, receiptClock)
            } finally {
                conn.disconnect()
            }
        }

    internal fun readBoundedUtf8(stream: InputStream?, maxBytes: Int = 32768): String {
        if (stream == null) return ""
        return stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(output.size() + n <= maxBytes)
                output.write(buffer, 0, n)
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
    }
}

/** A stop is local first; the old remote UUID must be retired before a new
 * receipt is prepared. The normal owner worker may still have it queued.
 * Retire only already authorized tombstones for this exact work, never an
 * active or unrelated link. A failed retirement stays durable/offline. */
internal enum class MiauboxdRelinkReadiness {
    READY,
    PENDING,
    AUTH,
    CHANGED,
}

internal fun MiauboxdRpcReply.retireAcknowledged(): Boolean {
    if (status == 200) return body.trim() == "true"
    if (status != 409) return false
    val failure = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return false
    if (!failure.keys.all { it in setOf("code", "message", "details", "hint") }) return false
    val code = failure["code"] as? JsonPrimitive ?: return false
    val message = failure["message"] as? JsonPrimitive ?: return false
    // The retire RPC raises precisely this PT409 only when its exact own
    // link row is absent. The owner/session OAuth lock uses 42501, not PT409.
    return code.isString && code.content == "PT409" &&
        message.isString && message.content == "Monitor link unavailable"
}

internal fun miauboxdRelinkWorkKeyMatches(workKey: String, sourceId: Long, sourceUrl: String): Boolean {
    val tuple = JsonArray(listOf(JsonPrimitive(sourceId.toString()), JsonPrimitive(sourceUrl)))
    val exactKey = MessageDigest.getInstance("SHA-256").digest(tuple.toString().encodeToByteArray()).toHexString()
    return workKey == exactKey
}

internal suspend fun drainMiauboxdRelinkRetires(
    current: suspend () -> Boolean,
    next: suspend () -> MiauboxdLinkRetire?,
    post: suspend (MiauboxdLinkRetire) -> MiauboxdRpcReply,
    acknowledge: suspend (MiauboxdLinkRetire) -> Unit,
): MiauboxdRelinkReadiness {
    // Bounded work-local cleanup, not a library-wide drain or a retry loop.
    repeat(4) {
        if (!current()) return MiauboxdRelinkReadiness.CHANGED
        val retire = next() ?: return if (current()) MiauboxdRelinkReadiness.READY else MiauboxdRelinkReadiness.CHANGED
        if (!current()) return MiauboxdRelinkReadiness.CHANGED
        val reply = try {
            post(retire)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return MiauboxdRelinkReadiness.PENDING
        }
        if (!current()) return MiauboxdRelinkReadiness.CHANGED
        when {
            reply.retireAcknowledged() -> acknowledge(retire)
            reply.status == 401 || reply.status == 403 -> return MiauboxdRelinkReadiness.AUTH
            else -> return MiauboxdRelinkReadiness.PENDING
        }
    }
    if (!current()) return MiauboxdRelinkReadiness.CHANGED
    return if (next() == null) MiauboxdRelinkReadiness.READY else MiauboxdRelinkReadiness.PENDING
}

private suspend fun finishPriorMiauboxdRetires(
    session: MiauSession,
    store: MiauboxdMonitorStore,
    scope: MiauboxdSearchScope,
    mangaId: Long,
    sourceId: Long,
    sourceUrl: String,
): MiauboxdRelinkReadiness {
    // The catalog/event fallback is keyed by the same opaque source tuple
    // used by bindSearch. Do not trust an unrelated hash supplied to scope.
    if (!miauboxdRelinkWorkKeyMatches(scope.workKey, sourceId, sourceUrl)) return MiauboxdRelinkReadiness.CHANGED
    return drainMiauboxdRelinkRetires(
        current = { store.canConfirm(mangaId, sourceId, sourceUrl) },
        next = { store.pendingRetireForWork(mangaId, scope.ownerId, sourceId, sourceUrl, scope.workKey) },
        post = { MiauboxdMonitorRpc.post(session, MiauboxdMonitorRpc.RETIRE_RPC, MiauboxdMonitorRpc.retireBody(it)) },
        acknowledge = {
            store.acknowledgeRetire(it)
            MiauboxdMonitorJob.projectionChanges.update { count -> count + 1 }
        },
    )
}

/** Real configured client. A confirmation is linked only after fresh remote read
 * and local transaction bind the exact owner, work and server-issued UUID. */
internal class AuthenticatedMiauboxdMonitorTransport(
    private val account: MiauAccount,
    private val store: MiauboxdMonitorStore,
    private val mangaId: Long,
    private val sourceId: Long,
    private val sourceUrl: String,
) : MiauboxdRemoteSearchTransport {
    private suspend fun session(scope: MiauboxdSearchScope): MiauSession? =
        if (!MiauboxdMonitorGate.enabled) {
            null
        } else {
            account.session()
                ?.takeIf { it.ownerId == scope.ownerId && it.localGeneration == scope.sessionEpoch }
        }

    override suspend fun lookup(scope: MiauboxdSearchScope, query: MiauboxdLookupQuery): MiauboxdLookupResult {
        val session = session(scope) ?: return MiauboxdLookupResult.Unavailable
        return account.withConfirmedMonitorScope(session, scope, sourceId, sourceUrl) {
            val readiness = finishPriorMiauboxdRetires(session, store, scope, mangaId, sourceId, sourceUrl)
            if (readiness != MiauboxdRelinkReadiness.READY) return@withConfirmedMonitorScope MiauboxdLookupResult.Unavailable
            val reply = MiauboxdMonitorRpc.post(session, MiauboxdReceiptWire.MATCH_RPC, MiauboxdReceiptWire.matchBody(scope, query))
            val clock = if (reply.status == 200) requireNotNull(reply.receiptClock) else null
            MiauboxdReceiptWire.decodeLookup(reply.status, reply.body, scope, query, Instant.now(), clock)
        }
    }

    override suspend fun confirm(scope: MiauboxdSearchScope, receipt: MiauboxdSelectionReceipt): MiauboxdConfirmResult {
        val session = session(scope) ?: return MiauboxdConfirmResult.Unavailable
        return account.withConfirmedMonitorScope(session, scope, sourceId, sourceUrl) {
            store.confirmIfUnbound<MiauboxdConfirmResult>(mangaId, sourceId, sourceUrl, MiauboxdConfirmResult.Conflict) {
                if (store.pendingRetireForWork(mangaId, scope.ownerId, sourceId, sourceUrl, scope.workKey) != null) {
                    return@confirmIfUnbound MiauboxdConfirmResult.Conflict
                }
                val reply = try {
                    MiauboxdMonitorRpc.post(session, MiauboxdReceiptWire.CONFIRM_RPC, receipt.confirmationBody(scope, Instant.now()))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: java.io.IOException) {
                    return@confirmIfUnbound MiauboxdConfirmResult.Retryable
                }
                val result = MiauboxdReceiptWire.decodeConfirmation(reply.status, reply.body)
                if (result !is MiauboxdConfirmResult.Acknowledged) return@confirmIfUnbound result
                val read = try {
                    MiauboxdMonitorRpc.post(session, MiauboxdReceiptWire.READ_RPC, MiauboxdReceiptWire.readBody(result.linkId))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: java.io.IOException) {
                    return@confirmIfUnbound MiauboxdConfirmResult.Retryable
                }
                if (read.status == 408 || read.status == 429 || read.status in 500..599) return@confirmIfUnbound MiauboxdConfirmResult.Retryable
                if (MiauboxdReceiptWire.decodeProjection(read.status, read.body) == null) return@confirmIfUnbound MiauboxdConfirmResult.Conflict
                if (!store.bind(mangaId, sourceId, sourceUrl, scope.ownerId, scope.workKey, result.linkId.toString())) {
                    return@confirmIfUnbound MiauboxdConfirmResult.Conflict
                }
                MiauboxdMonitorJob.projectionChanges.update { it + 1 }
                MiauboxdConfirmResult.Confirmed
            }
        }
    }
}

/** Narrow native add RPC access, never a Boxd snapshot writer or generic route. */
internal class AuthenticatedMiauboxdNativeAddTransport(
    private val account: MiauAccount,
    private val store: MiauboxdMonitorStore,
    private val scope: MiauboxdSearchScope,
    private val mangaId: Long,
    private val sourceId: Long,
    private val sourceUrl: String,
) : MiauboxdNativeAddTransport {
    // The token is retained only in the current in-memory operation; even a
    // refresh between consent preparation and commit requires preparation again.
    private var preparedSession: MiauSession? = null
    private var preparedRequest: UUID? = null

    private suspend fun session(): MiauSession? =
        if (!MiauboxdMonitorGate.enabled) {
            null
        } else {
            account.session()?.takeIf { it.ownerId == scope.ownerId && it.localGeneration == scope.sessionEpoch }
        }

    override suspend fun prepare(
        requestId: UUID,
        selection: MiauboxdNativeSelection,
        distinct: Boolean,
        accountConsent: Boolean,
    ): MiauboxdNativePrepared {
        preparedSession = null
        preparedRequest = null
        if (!MiauboxdMonitorGate.enabled) return MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_UNAVAILABLE)
        val session = session() ?: return MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_AUTH)
        return account.withConfirmedMonitorScope(session, scope, sourceId, sourceUrl) {
            when (finishPriorMiauboxdRetires(session, store, scope, mangaId, sourceId, sourceUrl)) {
                MiauboxdRelinkReadiness.READY -> Unit
                MiauboxdRelinkReadiness.PENDING -> return@withConfirmedMonitorScope MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_RETIRE_PENDING)
                MiauboxdRelinkReadiness.AUTH -> return@withConfirmedMonitorScope MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_AUTH)
                MiauboxdRelinkReadiness.CHANGED -> return@withConfirmedMonitorScope MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_CONFLICT)
            }
            if (selection is MiauboxdNativeSelection.Catalog) {
                val verification = MiauboxdMonitorRpc.verifyCatalog(session, selection)
                if (verification is MiauboxdCatalogVerification.Failed) {
                    return@withConfirmedMonitorScope MiauboxdNativePrepared.Failed(verification.reason)
                }
            }
            if (!store.canConfirm(mangaId, sourceId, sourceUrl) ||
                store.pendingRetireForWork(mangaId, scope.ownerId, sourceId, sourceUrl, scope.workKey) != null
            ) {
                return@withConfirmedMonitorScope MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_CONFLICT)
            }
            val reply = try {
                MiauboxdMonitorRpc.post(
                    session,
                    MiauboxdNativeAddWire.PREPARE,
                    MiauboxdNativeAddWire.prepareBody(scope.workKey, requestId, selection, distinct, accountConsent),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: SocketTimeoutException) {
                return@withConfirmedMonitorScope MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_TIMEOUT)
            } catch (_: IOException) {
                return@withConfirmedMonitorScope MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_NETWORK)
            } catch (_: Exception) {
                return@withConfirmedMonitorScope MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_REJECTED)
            }
            val result = MiauboxdNativeAddWire.prepareFailure(reply.status)
                ?: MiauboxdNativeAddWire.prepared(reply.status, reply.body)
            if (result is MiauboxdNativePrepared.Choices) {
                preparedSession = session
                preparedRequest = requestId
            }
            result
        }
    }

    override suspend fun commit(
        requestId: UUID,
        candidate: MiauboxdNativeCandidate,
        accountConsent: Boolean,
    ): MiauboxdNativeCommitted {
        val session = session() ?: return MiauboxdNativeCommitted.Unavailable
        if (preparedRequest != requestId || preparedSession?.accessToken != session.accessToken) {
            return MiauboxdNativeCommitted.Conflict
        }
        return account.withConfirmedMonitorScope(session, scope, sourceId, sourceUrl) {
            store.confirmIfUnbound<MiauboxdNativeCommitted>(mangaId, sourceId, sourceUrl, MiauboxdNativeCommitted.Conflict) {
                if (store.pendingRetireForWork(mangaId, scope.ownerId, sourceId, sourceUrl, scope.workKey) != null) {
                    return@confirmIfUnbound MiauboxdNativeCommitted.Conflict
                }
                val reply = MiauboxdMonitorRpc.post(
                    session,
                    MiauboxdNativeAddWire.COMMIT,
                    MiauboxdNativeAddWire.commitBody(scope.workKey, requestId, candidate.receipt, accountConsent),
                )
                val result = MiauboxdNativeAddWire.committed(reply.status, reply.body)
                if (result !is MiauboxdNativeCommitted.Linked) return@confirmIfUnbound result
                val read = MiauboxdMonitorRpc.post(session, MiauboxdReceiptWire.READ_RPC, MiauboxdReceiptWire.readBody(result.linkId))
                if (read.status == 408 || read.status == 429 || read.status in 500..599) {
                    return@confirmIfUnbound MiauboxdNativeCommitted.Retryable
                }
                val projection = MiauboxdReceiptWire.decodeProjection(read.status, read.body)
                if (projection == null || projection.title != result.title) {
                    return@confirmIfUnbound MiauboxdNativeCommitted.Conflict
                }
                if (!store.bind(mangaId, sourceId, sourceUrl, scope.ownerId, scope.workKey, result.linkId.toString())) {
                    return@confirmIfUnbound MiauboxdNativeCommitted.Conflict
                }
                MiauboxdMonitorJob.projectionChanges.update { it + 1 }
                result
            }
        }
    }
}
// KMK <--
