package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import tachiyomi.data.chapter.MiauboxdChapterEvent
import tachiyomi.data.chapter.MiauboxdMonitorStore
import java.io.ByteArrayOutputStream
import java.net.URL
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

internal object MiauboxdMonitorRpc {
    const val RECORD_RPC = "miauboxd_miauyomi_record_chapter_v1"
    private val methods = setOf(MiauboxdReceiptWire.MATCH_RPC, MiauboxdReceiptWire.CONFIRM_RPC, MiauboxdReceiptWire.READ_RPC, RECORD_RPC)

    fun chapterBody(event: MiauboxdChapterEvent): JsonObject {
        require(UUID.fromString(event.linkId).toString() == event.linkId)
        require(Regex("[0-9a-f]{64}").matches(event.chapterKey))
        require(event.chapterLabel.isNotBlank() && event.chapterLabel.codePointCount(0, event.chapterLabel.length) <= 160)
        require(event.chapterLabel.none(Char::isISOControl))
        return buildJsonObject {
            put("p_link_id", event.linkId)
            put("p_chapter_key", event.chapterKey)
            put("p_chapter_label", event.chapterLabel)
            event.chapterNumber?.takeIf { it.isFinite() && it >= 0.0 }?.let { put("p_chapter_number", it) }
        }
    }

    /** Exact configured account origin only; no redirects, retries, logs or arbitrary host. */
    suspend fun post(session: MiauSession, name: String, payload: JsonObject): MiauboxdRpcReply =
        withContext(Dispatchers.IO) {
            check(MiauboxdMonitorGate.enabled)
            require(name in methods && Regex("https://[a-z0-9-]+\\.supabase\\.co").matches(session.supabaseUrl))
            val startedMs = android.os.SystemClock.elapsedRealtime()
            val conn = URL("${session.supabaseUrl}/rest/v1/rpc/$name").openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "POST"
                conn.connectTimeout = 8000
                conn.readTimeout = 10000
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer ${session.accessToken}")
                conn.setRequestProperty("apikey", session.publishableKey)
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Accept", "application/json")
                val bytes = payload.toString().encodeToByteArray()
                require(bytes.size <= 8192)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
                val status = conn.responseCode
                val body = if (status == 200) {
                    conn.inputStream.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            require(output.size() + n <= 32768)
                            output.write(buffer, 0, n)
                        }
                        output.toByteArray().decodeToString(throwOnInvalidSequence = true)
                    }
                } else {
                    ""
                }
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
            val reply = MiauboxdMonitorRpc.post(session, MiauboxdReceiptWire.MATCH_RPC, MiauboxdReceiptWire.matchBody(scope, query))
            val clock = if (reply.status == 200) requireNotNull(reply.receiptClock) else null
            MiauboxdReceiptWire.decodeLookup(reply.status, reply.body, scope, query, Instant.now(), clock)
        }
    }

    override suspend fun confirm(scope: MiauboxdSearchScope, receipt: MiauboxdSelectionReceipt): MiauboxdConfirmResult {
        val session = session(scope) ?: return MiauboxdConfirmResult.Unavailable
        return account.withConfirmedMonitorScope(session, scope, sourceId, sourceUrl) {
            store.confirmIfUnbound<MiauboxdConfirmResult>(mangaId, sourceId, sourceUrl, MiauboxdConfirmResult.Conflict) {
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
// KMK <--
