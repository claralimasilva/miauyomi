package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauSession
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * V2 transport for manual library sync. Network composition is restricted to
 * an explicitly configured private signed release pilot until production activation is reviewed.
 */
internal class MiauyomiBackupV2Client private constructor(
    private val controlOrigin: HttpUrl,
    private val storageOrigin: HttpUrl,
    private val currentSession: suspend () -> MiauSession?,
    private val calls: Call.Factory,
    private val now: () -> Instant,
) {
    private suspend fun current(binding: BackupV2Binding): MiauSession {
        val session = try {
            currentSession()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw BackupV2Failure(BackupV2Error.SESSION_CHANGED)
        }
        backupV2Require(
            session != null && binding.matches(session),
            BackupV2Error.SESSION_CHANGED,
        )
        return requireNotNull(session)
    }

    private fun endpoint(vararg segments: String): HttpUrl =
        controlOrigin.newBuilder()
            .addPathSegments("v2/miauyomi/backups")
            .apply { segments.forEach { addPathSegment(it) } }
            .build()

    // Keep cancellation connected to the Call through the entire response
    // read, not just until headers arrive. Never propagate raw HTTP/provider
    // exceptions (they can contain signed URLs or credential material).
    private suspend fun <T> exchange(request: Request, consume: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            // retryOnConnectionFailure(false) alone does not forbid all HTTP
            // protocol follow-ups (e.g. 503 Retry-After: 0 or HTTP/2 421).
            val guarded = request.newBuilder()
                .apply {
                    request.body?.let { method(request.method, BackupV2OneShotBody(it)) }
                    tag(BackupV2SingleExchange::class.java, BackupV2SingleExchange(request.url, request.method))
                }
                .build()
            val call = calls.newCall(guarded)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(BackupV2Failure(BackupV2Error.TRANSPORT))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            backupV2Require(it.priorResponse == null && it.request.url == request.url)
                            consume(it)
                        }
                        if (continuation.isActive) continuation.resume(result)
                    } catch (failure: BackupV2Failure) {
                        if (continuation.isActive) continuation.resumeWithException(failure)
                    } catch (_: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(BackupV2Failure(BackupV2Error.TRANSPORT))
                        }
                    } catch (_: Exception) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(BackupV2Failure(BackupV2Error.INVALID))
                        }
                    }
                }
            })
        }

    private fun checkStatus(response: Response) {
        if (response.code == 200) return
        throw BackupV2Failure(
            when (response.code) {
                401, 403 -> BackupV2Error.DENIED
                409, 412 -> BackupV2Error.CONFLICT
                413 -> BackupV2Error.LIMIT
                in 500..599 -> BackupV2Error.UNAVAILABLE
                else -> BackupV2Error.INVALID
            },
        )
    }

    private suspend fun control(
        binding: BackupV2Binding,
        url: HttpUrl,
        body: JsonObject? = null,
    ): JsonObject {
        val session = current(binding)
        backupV2Require(session.accessToken.length in 1..8192 && Regex("[A-Za-z0-9._-]+").matches(session.accessToken))
        val request = Request.Builder().url(url)
            .header("Authorization", "Bearer ${session.accessToken}")
            .header("Accept", "application/json")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-store")
            .apply {
                if (body != null) {
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    backupV2Require(bytes.size <= BACKUP_V2_CONTROL_LIMIT, BackupV2Error.LIMIT)
                    post(bytes.toRequestBody("application/json".toMediaType()))
                }
            }
            .build()
        val result = exchange(request) { response ->
            checkStatus(response)
            val type = response.body.contentType()
            backupV2Require(type?.let { it.type == "application" && it.subtype == "json" } == true)
            backupV2Require(response.header("Content-Encoding") in listOf(null, "identity"))
            backupV2Require(response.cacheControl.noStore)
            val size = response.body.contentLength()
            backupV2Require(size <= BACKUP_V2_REPLY_LIMIT, BackupV2Error.LIMIT)
            val source = response.body.source()
            backupV2Require(!source.request(BACKUP_V2_REPLY_LIMIT + 1), BackupV2Error.LIMIT)
            backupV2Object(source.readByteArray().decodeToString(throwOnInvalidSequence = true))
        }
        current(binding)
        return result
    }

    private suspend fun head(binding: BackupV2Binding): BackupV2Head =
        backupV2Head(control(binding, endpoint("head")))

    suspend fun prepare(session: MiauSession, snapshot: MiauyomiLibrarySnapshot): BackupV2Prepared {
        // KMK -->
        return prepare(session, snapshot, readHead(session))
    }

    suspend fun readHead(session: MiauSession): BackupV2Head = head(BackupV2Binding.from(session))

    suspend fun prepare(
        session: MiauSession,
        snapshot: MiauyomiLibrarySnapshot,
        head: BackupV2Head,
    ): BackupV2Prepared {
        val binding = BackupV2Binding.from(session)
        // KMK <--
        val packed = try {
            withContext(Dispatchers.Default) { MiauyomiBackupGzip.encode(snapshot) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IllegalArgumentException) {
            val reason = if (failure.message == "Limite de tamanho do backup excedido.") {
                BackupV2Error.LIMIT
            } else {
                BackupV2Error.INVALID
            }
            throw BackupV2Failure(reason)
        } catch (_: Exception) {
            throw BackupV2Failure(BackupV2Error.INVALID)
        }
        current(binding)
        return BackupV2Prepared(binding, head, UUID.randomUUID().toString(), packed)
    }

    // KMK -->
    suspend fun syncLibrary(
        session: MiauSession,
        local: MiauyomiLibrarySnapshot,
        readLegacy: suspend () -> MiauyomiLibrarySnapshot,
    ): MiauyomiLibrarySnapshot {
        val base = readHead(session)
        val remote = base.activeId?.let { id ->
            val restored = readForRestore(session, id)
            backupV2Require(
                restored.manifest.generation == base.generation && restored.manifest.revision == base.revision,
                BackupV2Error.CONFLICT,
            )
            restored.snapshot
        } ?: readLegacy()

        val merged = MiauyomiLibrarySnapshot.merge(local, remote)
        val unsupportedSources = setOf("0", MERGED_SOURCE_ID.toString())
        backupV2Require(
            merged.manga.none { it.sourceId in unsupportedSources } && merged.sources.none { it.id in unsupportedSources },
        )

        val expected = if (base.activeId != null && merged == remote) {
            base
        } else {
            // Bind CAS to the revision actually merged, even if another writer commits during encoding.
            val prepared = prepare(session, merged, base)
            val committed = when (val result = retryControl { reserve(prepared) }) {
                is BackupV2ReserveResult.Committed -> result.manifest
                is BackupV2ReserveResult.Reserved -> {
                    val reservation = result.reservation
                    val uploaded = try {
                        upload(reservation)
                    } catch (failure: BackupV2Failure) {
                        if (failure.reason != BackupV2Error.TRANSPORT) throw failure
                        recoverUpload(reservation)
                    }
                    retryControl { commit(uploaded) }
                }
            }
            base.copy(revision = committed.revision, activeId = committed.id)
        }
        backupV2Require(readHead(session) == expected, BackupV2Error.CONFLICT)
        return merged
    }

    private suspend fun <T> retryControl(request: suspend () -> T): T =
        try {
            request()
        } catch (failure: BackupV2Failure) {
            if (failure.reason != BackupV2Error.TRANSPORT) throw failure
            request()
        }
    // KMK <--

    private fun compareManifest(
        prepared: BackupV2Prepared,
        manifest: BackupV2Manifest,
        reservationId: String? = null,
        version: String? = null,
    ) {
        backupV2Require(
            manifest.generation == prepared.head.generation &&
                manifest.revision == prepared.head.revision + 1 &&
                manifest.integrity == prepared.integrity &&
                (reservationId == null || manifest.id == reservationId) &&
                (version == null || manifest.versionId == version),
        )
    }

    suspend fun reserve(prepared: BackupV2Prepared): BackupV2ReserveResult {
        val response = control(
            prepared.binding,
            endpoint("reserve"),
            buildJsonObject {
                put("generation", prepared.head.generation)
                put("consentEpoch", prepared.head.consentEpoch.toString())
                put("expectedRevision", prepared.head.revision.toString())
                put("requestId", backupV2Uuid(prepared.requestId))
                put("bytes", prepared.integrity.bytes)
                put("sha256", prepared.integrity.sha256)
            },
        )
        return when (response.text("state")) {
            "committed" -> {
                response.only(setOf("state", "manifest"))
                val saved = backupV2Manifest(response.objectField("manifest"))
                compareManifest(prepared, saved)
                prepared.bindId(saved.id)
                prepared.bindVersion(saved.versionId)
                BackupV2ReserveResult.Committed(saved)
            }
            "reserved" -> {
                response.only(
                    setOf("state", "id", "generation", "consentEpoch", "expectedRevision", "bytes", "sha256", "upload"),
                )
                backupV2Require(
                    response.text("generation") == prepared.head.generation &&
                        backupV2Revision(response.text("consentEpoch")) == prepared.head.consentEpoch &&
                        backupV2Revision(response.text("expectedRevision")) == prepared.head.revision &&
                        response.integrity() == prepared.integrity,
                )
                val id = backupV2Uuid(response.text("id"))
                val grant = BackupV2Grant.parse(
                    response.objectField("upload"),
                    storageOrigin,
                    id,
                    prepared.integrity,
                    versionId = null,
                    now = now(),
                )
                prepared.bindId(id)
                BackupV2ReserveResult.Reserved(BackupV2Reservation(id, prepared, grant))
            }
            else -> throw BackupV2Failure(BackupV2Error.INVALID)
        }
    }

    suspend fun upload(reservation: BackupV2Reservation): BackupV2Uploaded {
        val prepared = reservation.prepared
        current(prepared.binding)
        val grant = reservation.grant
        grant.requireLive(now())
        val request = Request.Builder()
            .url(grant.url)
            .header("Accept-Encoding", "identity")
            .apply { grant.headers.forEach { (name, value) -> header(name, value) } }
            .put(prepared.body().toRequestBody("application/gzip".toMediaType()))
            .build()
        // A new PUT cannot be blindly retried after an uncertain outcome.
        current(prepared.binding)
        grant.requireLive(now())
        prepared.beginUpload(reservation.id)
        // No token, apikey, cookies, auth interceptor, or redirect on data plane.
        val version = exchange(request) { response ->
            checkStatus(response)
            grant.requireLive(now())
            backupV2Version(
                response.headers.values("x-amz-version-id").singleOrNull()
                    ?: throw BackupV2Failure(BackupV2Error.INVALID),
            )
        }
        current(prepared.binding)
        prepared.bindVersion(version)
        return BackupV2Uploaded(reservation, version)
    }

    // Explicit recovery only after uncertain PUT. No blind new PUT or new ID.
    // Server HEAD must be restricted to the immutable reservation key, and
    // commit will still verify/read the exact opaque version before publication.
    suspend fun recoverUpload(reservation: BackupV2Reservation): BackupV2Uploaded {
        reservation.prepared.requireUploadAttempted(reservation.id)
        val result = control(
            reservation.prepared.binding,
            endpoint(reservation.id, "recover-upload"),
            buildJsonObject {},
        ).only(setOf("versionId"))
        val version = backupV2Version(result.text("versionId"))
        reservation.prepared.bindVersion(version)
        return BackupV2Uploaded(reservation, version)
    }

    suspend fun commit(uploaded: BackupV2Uploaded): BackupV2Manifest {
        val reservation = uploaded.reservation
        val prepared = reservation.prepared
        val manifest = backupV2Manifest(
            control(
                prepared.binding,
                endpoint(reservation.id, "commit"),
                buildJsonObject { put("versionId", backupV2Version(uploaded.versionId)) },
            ),
        )
        compareManifest(prepared, manifest, reservation.id, uploaded.versionId)
        prepared.bindVersion(manifest.versionId)
        return manifest
    }

    suspend fun readForRestore(session: MiauSession, snapshotId: String): BackupV2Restored {
        val binding = BackupV2Binding.from(session)
        val before = head(binding)
        val id = backupV2Uuid(snapshotId)
        val manifest = backupV2Manifest(control(binding, endpoint(id)))
        backupV2Require(
            manifest.id == id && manifest.generation == before.generation &&
                manifest.revision <= before.revision,
        )
        val response = control(
            binding,
            endpoint(id, "download"),
            buildJsonObject {
                put("generation", manifest.generation)
                put("revision", manifest.revision.toString())
                put("versionId", manifest.versionId)
                put("bytes", manifest.integrity.bytes)
                put("sha256", manifest.integrity.sha256)
            },
        ).only(setOf("manifest", "download"))
        backupV2Require(backupV2Manifest(response.objectField("manifest")) == manifest)
        val grant = BackupV2Grant.parse(
            response.objectField("download"),
            storageOrigin,
            id,
            manifest.integrity,
            manifest.versionId,
            now(),
        )
        current(binding)
        grant.requireLive(now())
        val request = Request.Builder()
            .url(grant.url)
            .header("Accept-Encoding", "identity")
            .get()
            .build()
        val packed = exchange(request) { data ->
            checkStatus(data)
            grant.requireLive(now())
            backupV2Require(data.headers.values("x-amz-version-id").singleOrNull() == manifest.versionId)
            backupV2Require(data.header("Content-Encoding") in listOf(null, "identity"))
            val media = data.body.contentType()
            backupV2Require(media?.let { it.type == "application" && it.subtype == "gzip" } == true)
            backupV2Require(data.body.contentLength() == manifest.integrity.bytes.toLong())
            val source = data.body.source()
            backupV2Require(!source.request(manifest.integrity.bytes.toLong() + 1), BackupV2Error.LIMIT)
            val result = source.readByteArray()
            grant.requireLive(now())
            backupV2Require(
                result.size == manifest.integrity.bytes &&
                    MiauyomiBackupGzip.sha256(result) == manifest.integrity.sha256,
            )
            result
        }
        current(binding)
        val snapshot = try {
            withContext(Dispatchers.Default) {
                MiauyomiBackupGzip.decode(packed.inputStream(), manifest.integrity)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw BackupV2Failure(BackupV2Error.INVALID)
        }
        // Recheck generation/epoch after the transfer and verification.
        // The host must still acquire withCurrentRestoreSession before applying.
        val after = head(binding)
        backupV2Require(
            before.generation == after.generation && before.consentEpoch == after.consentEpoch,
            BackupV2Error.SESSION_CHANGED,
        )
        return BackupV2Restored(manifest, snapshot)
    }

    companion object {
        // KMK -->
        internal fun forManualSync(account: MiauAccount): MiauyomiBackupV2Client? {
            val (controlOrigin, storageOrigin) = backupV2PrivatePilotOrigins(
                BuildConfig.MIAUYOMI_BACKUP_V2_PRIVATE_PILOT,
                BuildConfig.MIAUYOMI_BACKUP_V2_CONTROL_ORIGIN,
                BuildConfig.MIAUYOMI_BACKUP_V2_STORAGE_ORIGIN,
            ) ?: return null
            return MiauyomiBackupV2Client(controlOrigin, storageOrigin, account::session, httpClient().build(), Instant::now)
        }
        // KMK <--

        internal fun forFixture(
            control: String,
            storage: String,
            currentSession: suspend () -> MiauSession?,
            now: () -> Instant,
            interceptor: Interceptor,
        ): MiauyomiBackupV2Client {
            val controlOrigin = backupV2Origin(control)
            val storageOrigin = backupV2Origin(storage)
            backupV2Require(
                controlOrigin.host.endsWith(".invalid") &&
                    storageOrigin.host.endsWith(".invalid") &&
                    controlOrigin.host != storageOrigin.host,
            )
            val client = httpClient()
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        throw UnknownHostException("Fixture only")
                })
                .addInterceptor(interceptor)
                .build()
            return MiauyomiBackupV2Client(controlOrigin, storageOrigin, currentSession, client, now)
        }

        // KMK -->
        private fun httpClient(): OkHttpClient.Builder =
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .cookieJar(CookieJar.NO_COOKIES)
                .proxy(Proxy.NO_PROXY)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(90, TimeUnit.SECONDS)
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val gate = request.tag(BackupV2SingleExchange::class.java)
                        ?: throw IOException("Backup exchange blocked")
                    gate.enter(request)
                    chain.proceed(request)
                }
        // KMK <--
    }
}

/** Real endpoints are allowed only for this explicitly configured signed pilot.
 * A malformed enabled build fails closed; it must not silently fall back to V1.
 */
internal fun backupV2PrivatePilotOrigins(enabled: Boolean, control: String, storage: String): Pair<HttpUrl, HttpUrl>? {
    if (!enabled) return null
    backupV2Require(
        control == "https://miauyomi.vercel.app" &&
            storage == "https://miau-buckets-privados-miauboxdeebooks-deomuhbhconq.s3.us-east-2.amazonaws.com",
    )
    val controlOrigin = backupV2Origin(control)
    val storageOrigin = backupV2Origin(storage)
    backupV2Require(controlOrigin.host != storageOrigin.host)
    return controlOrigin to storageOrigin
}

/** One HTTP request body per explicit protocol operation. */
internal class BackupV2OneShotBody(private val delegate: RequestBody) : RequestBody() {
    private val written = AtomicBoolean()

    override fun contentType(): MediaType? = delegate.contentType()
    override fun contentLength(): Long = delegate.contentLength()
    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        if (!written.compareAndSet(false, true)) throw IOException("Backup body replay blocked")
        delegate.writeTo(sink)
    }
}

/**
 * Tag shared by every network exchange of a single Call. A missing tag,
 * method/URL rewrite or second send is refused before chain.proceed().
 * A new explicit protocol call receives a fresh tag; never reuse this gate.
 */
internal class BackupV2SingleExchange(
    private val url: HttpUrl,
    private val method: String,
) {
    private val entered = AtomicBoolean()

    fun enter(request: Request) {
        if (
            request.url != url || request.method != method ||
            !entered.compareAndSet(false, true)
        ) {
            throw IOException("Backup exchange blocked")
        }
    }
}
