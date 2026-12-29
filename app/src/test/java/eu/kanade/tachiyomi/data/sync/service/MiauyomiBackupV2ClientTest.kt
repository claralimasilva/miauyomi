package eu.kanade.tachiyomi.data.sync.service

import eu.kanade.tachiyomi.data.miau.MiauSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.Random
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class MiauyomiBackupV2ClientTest {
    // KMK -->
    @Test
    fun privatePilotNeedsExplicitFlagAndBothExactOrigins() {
        val control = "https://miauyomi.vercel.app"
        val storage = "https://miau-buckets-privados-miauboxdeebooks-deomuhbhconq.s3.us-east-2.amazonaws.com"
        assertNull(backupV2PrivatePilotOrigins(false, "", ""))
        assertNull(backupV2PrivatePilotOrigins(false, control, storage))
        val (approvedControl, approvedStorage) = requireNotNull(backupV2PrivatePilotOrigins(true, control, storage))
        assertEquals("miauyomi.vercel.app", approvedControl.host)
        assertEquals("miau-buckets-privados-miauboxdeebooks-deomuhbhconq.s3.us-east-2.amazonaws.com", approvedStorage.host)
        for ((badControl, badStorage) in listOf(
            "" to storage,
            control to "",
            "http://miauyomi.vercel.app" to storage,
            "$control/" to storage,
            "$control:443" to storage,
            "$control.evil.invalid" to storage,
            control to "$storage/other",
            control to "https://another-bucket.s3.us-east-2.amazonaws.com",
            storage to control,
        )) {
            val error = assertThrows(BackupV2Failure::class.java) {
                backupV2PrivatePilotOrigins(true, badControl, badStorage)
            }
            assertEquals(BackupV2Error.INVALID, error.reason)
        }
    }

    @Test
    fun uncertainOrConflictingBackupDoesNotEncourageBlindRetry() {
        for (reason in listOf(BackupV2Error.CONFLICT, BackupV2Error.TRANSPORT, BackupV2Error.EXPIRED)) {
            val message = requireNotNull(BackupV2Failure(reason).message)
            assertTrue(message.contains("biblioteca local foi mantida"))
            assertTrue(
                message.contains("Não tente novamente antes da verificação") ||
                    message.contains("verifique o backup antes de tentar novamente"),
            )
        }
    }

    @Test
    fun manualSyncImportsLegacyOnceAndAvoidsReuploadingUnchangedLibrary() = runBlocking {
        val fixture = Fixture()
        val client = fixture.client()
        val local = MiauyomiLibrarySnapshot(categories = listOf("Local"))
        val legacy = MiauyomiLibrarySnapshot(categories = listOf("Cloud"))
        val initial = client.syncLibrary(fixture.session, local) { legacy }
        assertEquals(listOf("Cloud", "Local"), initial.categories)
        val repeated = client.syncLibrary(fixture.session, initial) { error("Unexpected legacy fetch") }
        assertEquals(initial, repeated)
        assertEquals(1, fixture.putCalls)
        assertEquals(1, fixture.reserveBodies.size)
    }

    @Test
    fun manualSyncUsesRevisionBeforeLegacyImportAndDoesNotTransferAfterConflict() = runBlocking {
        val fixture = Fixture()
        val client = fixture.client()
        val failure = runCatching {
            client.syncLibrary(fixture.session, MiauyomiLibrarySnapshot()) {
                fixture.rejectReserve = true
                MiauyomiLibrarySnapshot(categories = listOf("Cloud"))
            }
        }.exceptionOrNull() as BackupV2Failure
        assertEquals(BackupV2Error.CONFLICT, failure.reason)
        assertEquals("0", fixture.reserveBodies.single().text("expectedRevision"))
        assertEquals(0, fixture.putCalls)
    }
    // KMK <--

    @Test
    fun largeBackupReplaysExactRequestAndRestoresExactVersion() = runBlocking {
        val fixture = Fixture()
        val client = fixture.client()
        val snapshot = largeSnapshot()
        val prepared = client.prepare(fixture.session, snapshot)
        assertTrue(prepared.integrity.bytes in 4 * 1024 * 1024..MiauyomiBackupGzip.MAX_COMPRESSED)
        val first = client.reserve(prepared).reserved()
        val repeated = client.reserve(prepared).reserved()
        assertEquals(first.id, repeated.id)
        assertEquals(fixture.reserveBodies[0], fixture.reserveBodies[1])
        val uploaded = client.upload(repeated)
        val manifest = client.commit(uploaded)
        assertEquals(fixture.version, manifest.versionId)
        assertEquals(manifest, client.commit(uploaded))
        assertEquals(manifest, (client.reserve(prepared) as BackupV2ReserveResult.Committed).manifest)
        assertEquals(snapshot, client.readForRestore(fixture.session, manifest.id).snapshot)
        assertEquals(1, fixture.putCalls)
        assertEquals(1, fixture.getCalls)
        assertEquals(listOf(fixture.version), fixture.downloadVersions)
    }

    @Test
    fun lostPutResponseUsesExplicitRecoveryNotNewUpload() = runBlocking {
        val fixture = Fixture()
        val client = fixture.client()
        val reservation = client.reserve(client.prepare(fixture.session, MiauyomiLibrarySnapshot())).reserved()
        fixture.losePutResponse = true
        val error = runCatching { client.upload(reservation) }.exceptionOrNull() as BackupV2Failure
        assertEquals(BackupV2Error.TRANSPORT, error.reason)
        assertFalse(error.message!!.contains("synthetic-provider-secret"))
        assertNull(fixture.manifest)
        assertEquals(1, fixture.putCalls)
        assertEquals(
            BackupV2Error.CONFLICT,
            (runCatching { client.upload(reservation) }.exceptionOrNull() as BackupV2Failure).reason,
        )
        val recovered = client.recoverUpload(reservation)
        assertEquals(fixture.version, recovered.versionId)
        assertNull(fixture.manifest)
        assertEquals(fixture.version, client.commit(recovered).versionId)
        assertEquals(1, fixture.putCalls)
    }

    @Test
    fun changedSessionOrExpiredPutStopsBeforeDataTransfer() = runBlocking {
        val fixture = Fixture()
        val client = fixture.client()
        val reservation = client.reserve(client.prepare(fixture.session, MiauyomiLibrarySnapshot())).reserved()
        fixture.current = newSession(localGeneration = 2)
        assertEquals(
            BackupV2Error.SESSION_CHANGED,
            (runCatching { client.upload(reservation) }.exceptionOrNull() as BackupV2Failure).reason,
        )
        fixture.current = fixture.session
        fixture.clock = fixture.start.plusSeconds(121)
        assertEquals(
            BackupV2Error.EXPIRED,
            (runCatching { client.upload(reservation) }.exceptionOrNull() as BackupV2Failure).reason,
        )
        assertEquals(0, fixture.putCalls)
    }

    @Test
    fun rejectsUnapprovedOriginPathPortHeadersAndDuplicateQuery() = runBlocking {
        for (change in listOf<(String) -> String>(
            { it.replace("bucket.invalid", "other.invalid") },
            { it.replace("bucket.invalid", "bucket.invalid:444") },
            { it.replace("/miauyomi-v2/", "/other/") },
            { "$it&X-Amz-Expires=120" },
            { "$it&versionId=unexpected" },
        )) {
            val fixture = Fixture()
            fixture.changeUrl = change
            val client = fixture.client()
            val prepared = client.prepare(fixture.session, MiauyomiLibrarySnapshot())
            assertEquals(
                BackupV2Error.INVALID,
                (runCatching { client.reserve(prepared) }.exceptionOrNull() as BackupV2Failure).reason,
            )
            assertEquals(0, fixture.putCalls)
        }
        val fixture = Fixture()
        fixture.extraSignedHeader = true
        val client = fixture.client()
        val prepared = client.prepare(fixture.session, MiauyomiLibrarySnapshot())
        assertEquals(
            BackupV2Error.INVALID,
            (runCatching { client.reserve(prepared) }.exceptionOrNull() as BackupV2Failure).reason,
        )
    }

    @Test
    fun lateSessionChangeAfterPutPreventsSuccess() = runBlocking {
        val fixture = Fixture()
        val client = fixture.client()
        val reservation = client.reserve(client.prepare(fixture.session, MiauyomiLibrarySnapshot())).reserved()
        fixture.changeAfterPut = true
        assertEquals(
            BackupV2Error.SESSION_CHANGED,
            (runCatching { client.upload(reservation) }.exceptionOrNull() as BackupV2Failure).reason,
        )
        assertEquals(1, fixture.putCalls)
        assertNull(fixture.manifest)
    }

    @Test
    fun rejectsExpiredDownloadWrongVersionAndCorruptedBytes() = runBlocking {
        val fixture = Fixture()
        val client = fixture.client()
        val reservation = client.reserve(client.prepare(fixture.session, MiauyomiLibrarySnapshot())).reserved()
        val manifest = client.commit(client.upload(reservation))
        fixture.expiredDownload = true
        assertEquals(
            BackupV2Error.EXPIRED,
            (runCatching { client.readForRestore(fixture.session, manifest.id) }.exceptionOrNull() as BackupV2Failure).reason,
        )
        assertEquals(0, fixture.getCalls)
        fixture.expiredDownload = false
        fixture.wrongVersion = true
        assertEquals(
            BackupV2Error.INVALID,
            (runCatching { client.readForRestore(fixture.session, manifest.id) }.exceptionOrNull() as BackupV2Failure).reason,
        )
        fixture.wrongVersion = false
        fixture.corruptDownload = true
        assertEquals(
            BackupV2Error.INVALID,
            (runCatching { client.readForRestore(fixture.session, manifest.id) }.exceptionOrNull() as BackupV2Failure).reason,
        )
        assertEquals(2, fixture.getCalls)
    }

    @Test
    fun cancellationCancelsCallAndRedirectNeverFollows() = runBlocking {
        val fixture = Fixture()
        val client = fixture.client()
        val reservation = client.reserve(client.prepare(fixture.session, MiauyomiLibrarySnapshot())).reserved()
        fixture.redirectPut = true
        assertEquals(
            BackupV2Error.INVALID,
            (runCatching { client.upload(reservation) }.exceptionOrNull() as BackupV2Failure).reason,
        )
        assertEquals(1, fixture.putCalls)
        val blocked = Fixture()
        val blockingClient = blocked.client()
        val pending = blockingClient.reserve(blockingClient.prepare(blocked.session, MiauyomiLibrarySnapshot())).reserved()
        blocked.blockPut = true
        val job = async { blockingClient.upload(pending) }
        withContext(Dispatchers.IO) {
            assertTrue(blocked.entered.await(5, TimeUnit.SECONDS))
        }
        job.cancelAndJoin()
        withContext(Dispatchers.IO) {
            assertTrue(blocked.cancelled.await(5, TimeUnit.SECONDS))
        }
        assertNull(blocked.manifest)
    }

    @Test
    fun duplicateJsonKeysRejectedEvenWhenEscaped() {
        assertThrows(BackupV2Failure::class.java) {
            backupV2Object("""{"id":"one","\u0069d":"two"}""")
        }
        assertThrows(BackupV2Failure::class.java) {
            backupV2Object("""{"headers":{"host":"a","host":"b"}}""")
        }
    }

    @Test
    fun singleExchangeGateRejectsRewrittenAndRepeatedRequests() {
        val url = HttpUrl.Builder().scheme("https").host("control.invalid")
            .addPathSegments("v2/miauyomi/backups/head").build()
        val request = Request.Builder().url(url).get().build()
        val gate = BackupV2SingleExchange(url, "GET")
        val changed = request.newBuilder().url(url.newBuilder().addPathSegment("other").build()).build()
        assertThrows(IOException::class.java) { gate.enter(changed) }
        val wrongMethod = request.newBuilder().post(ByteArray(0).toRequestBody()).build()
        assertThrows(IOException::class.java) { gate.enter(wrongMethod) }
        gate.enter(request)
        assertThrows(IOException::class.java) { gate.enter(request) }
        // An independently authorized protocol operation starts with a new gate.
        BackupV2SingleExchange(url, "GET").enter(request)
    }

    @Test
    fun oneShotBodyPreservesMediaAndLengthButCannotWriteTwice() {
        val payload = "{}".toRequestBody("application/json".toMediaType())
        val oneShot = BackupV2OneShotBody(payload)
        assertTrue(oneShot.isOneShot())
        assertEquals(payload.contentType(), oneShot.contentType())
        assertEquals(payload.contentLength(), oneShot.contentLength())
        val first = Buffer()
        oneShot.writeTo(first)
        assertEquals("{}", first.readUtf8())
        val second = Buffer()
        assertThrows(IOException::class.java) { oneShot.writeTo(second) }
        assertEquals(0L, second.size)
    }

    private fun BackupV2ReserveResult.reserved(): BackupV2Reservation =
        (this as BackupV2ReserveResult.Reserved).reservation

    private class Fixture {
        val start = Instant.parse("2026-12-26T00:00:00Z")

        @Volatile
        var clock = start
        val session = newSession()

        @Volatile
        var current: MiauSession? = session
        val generation = UUID.randomUUID().toString()
        val id = UUID.randomUUID().toString()
        val version = "opaque/+version=="
        var manifest: JsonObject? = null
        lateinit var packed: ByteArray
        private lateinit var expected: BackupIntegrity
        val reserveBodies = mutableListOf<JsonObject>()
        val downloadVersions = mutableListOf<String>()
        var putCalls = 0
        var getCalls = 0
        // KMK -->
        var rejectReserve = false
        // KMK <--
        var losePutResponse = false
        var changeAfterPut = false
        var changeUrl: (String) -> String = { it }
        var extraSignedHeader = false
        var expiredDownload = false
        var wrongVersion = false
        var corruptDownload = false
        var redirectPut = false
        var blockPut = false
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)

        fun client() = MiauyomiBackupV2Client.forFixture(
            "https://control.invalid",
            "https://bucket.invalid",
            { current },
            { clock },
            Interceptor { chain -> handle(chain) },
        )

        private fun json(request: Request, body: JsonObject): Response =
            response(request)
                .header("Cache-Control", "no-store")
                .body(body.toString().toResponseBody("application/json".toMediaType()))
                .build()

        private fun response(request: Request, code: Int = 200) = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("fixture")

        private fun requestBody(request: Request): JsonObject {
            val buffer = Buffer()
            val body = requireNotNull(request.body)
            assertTrue(body.isOneShot())
            body.writeTo(buffer)
            return backupV2Object(buffer.readUtf8())
        }

        private fun handle(chain: Interceptor.Chain): Response {
            val request = chain.request()
            assertTrue(request.tag(BackupV2SingleExchange::class.java) != null)
            if (request.url.host == "control.invalid") {
                assertEquals("Bearer fake-token", request.header("Authorization"))
                assertNull(request.header("apikey"))
                return when (request.url.encodedPath) {
                    "/v2/miauyomi/backups/head" -> json(
                        request,
                        buildJsonObject {
                            put("generation", generation)
                            put("consentEpoch", "1")
                            put("revision", if (manifest == null) "0" else "1")
                            if (manifest == null) put("activeId", kotlinx.serialization.json.JsonNull) else put("activeId", id)
                        },
                    )
                    "/v2/miauyomi/backups/reserve" -> {
                        val body = requestBody(request)
                        reserveBodies += body
                        // KMK -->
                        if (rejectReserve) return response(request, 409).body(ByteArray(0).toResponseBody()).build()
                        // KMK <--
                        expected = body.integrity()
                        val committed = manifest
                        if (committed != null) {
                            json(
                                request,
                                buildJsonObject {
                                    put("state", "committed")
                                    put("manifest", committed)
                                },
                            )
                        } else {
                            json(
                                request,
                                buildJsonObject {
                                    put("state", "reserved")
                                    put("id", id)
                                    put("generation", generation)
                                    put("consentEpoch", "1")
                                    put("expectedRevision", "0")
                                    put("bytes", expected.bytes)
                                    put("sha256", expected.sha256)
                                    put("upload", grant(upload = true))
                                },
                            )
                        }
                    }
                    "/v2/miauyomi/backups/$id/recover-upload" -> json(
                        request,
                        buildJsonObject { put("versionId", version) },
                    )
                    "/v2/miauyomi/backups/$id/commit" -> {
                        assertEquals(version, requestBody(request).text("versionId"))
                        val committed = buildJsonObject {
                            put("id", id)
                            put("generation", generation)
                            put("revision", "1")
                            put("versionId", version)
                            put("bytes", expected.bytes)
                            put("sha256", expected.sha256)
                        }
                        manifest = committed
                        json(request, committed)
                    }
                    "/v2/miauyomi/backups/$id" -> json(request, requireNotNull(manifest))
                    "/v2/miauyomi/backups/$id/download" -> {
                        assertEquals(version, requestBody(request).text("versionId"))
                        json(
                            request,
                            buildJsonObject {
                                put("manifest", requireNotNull(manifest))
                                put("download", grant(upload = false))
                            },
                        )
                    }
                    else -> throw AssertionError("Unexpected control route")
                }
            }

            assertEquals("bucket.invalid", request.url.host)
            assertNull(request.header("Authorization"))
            assertNull(request.header("apikey"))
            assertNull(request.header("Cookie"))
            assertEquals("/miauyomi-v2/$id.json.gz", request.url.encodedPath)
            if (request.method == "PUT") {
                putCalls++
                if (redirectPut) {
                    return response(request, 302)
                        .header("Location", "https://other.invalid/stolen")
                        .body(ByteArray(0).toResponseBody())
                        .build()
                }
                if (blockPut) {
                    entered.countDown()
                    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (!chain.call().isCanceled() && System.nanoTime() < until) Thread.sleep(5)
                    if (chain.call().isCanceled()) cancelled.countDown()
                    throw IOException("fixture")
                }
                val buffer = Buffer()
                val body = requireNotNull(request.body)
                assertTrue(body.isOneShot())
                body.writeTo(buffer)
                packed = buffer.readByteArray()
                assertEquals(expected.bytes, packed.size)
                assertEquals(expected.sha256, MiauyomiBackupGzip.sha256(packed))
                assertEquals("*", request.header("If-None-Match"))
                assertEquals(expected.bytes.toString(), request.header("Content-Length"))
                if (losePutResponse) throw IOException("synthetic-provider-secret")
                if (changeAfterPut) current = newSession(localGeneration = 2)
                return response(request)
                    .header("x-amz-version-id", version)
                    .body(ByteArray(0).toResponseBody())
                    .build()
            }
            getCalls++
            assertEquals("GET", request.method)
            downloadVersions += requireNotNull(request.url.queryParameter("versionId"))
            val data = packed.copyOf()
            if (corruptDownload) data[2] = (data[2].toInt() xor 1).toByte()
            return response(request)
                .header("x-amz-version-id", if (wrongVersion) "wrong" else version)
                .body(data.toResponseBody("application/gzip".toMediaType()))
                .build()
        }

        private fun grant(upload: Boolean): JsonObject {
            val ttl = if (upload) 120 else 60
            val signedAt = if (!upload && expiredDownload) clock.minusSeconds(120) else clock
            val names = if (upload) "content-length;content-type;host;if-none-match;x-amz-checksum-sha256" else "host"
            val date = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'", Locale.ROOT)
                .withZone(ZoneOffset.UTC)
                .format(signedAt)
            val url = HttpUrl.Builder()
                .scheme("https")
                .host("bucket.invalid")
                .addPathSegments("miauyomi-v2/$id.json.gz")
                .addQueryParameter("X-Amz-Algorithm", "AWS4-HMAC-SHA256")
                .addQueryParameter("X-Amz-Date", date)
                .addQueryParameter("X-Amz-Expires", ttl.toString())
                .addQueryParameter("X-Amz-Credential", "fixture")
                .addQueryParameter("X-Amz-Signature", "fixture")
                .addQueryParameter("X-Amz-SignedHeaders", names)
                .apply { if (!upload) addQueryParameter("versionId", version) }
                .build()
            return buildJsonObject {
                put("method", if (upload) "PUT" else "GET")
                put("url", changeUrl(url.toString()))
                put("ttlSeconds", ttl)
                put("expiresAt", signedAt.plusSeconds(ttl.toLong()).toString())
                put(
                    "headers",
                    buildJsonObject {
                        if (upload) {
                            put("Content-Type", "application/gzip")
                            put("Content-Length", expected.bytes.toString())
                            put("If-None-Match", "*")
                            put(
                                "x-amz-checksum-sha256",
                                Base64.getEncoder().encodeToString(
                                    expected.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray(),
                                ),
                            )
                            if (extraSignedHeader) put("Authorization", "forbidden")
                        }
                    },
                )
            }
        }
    }

    private companion object {
        fun newSession(localGeneration: Long = 1) = MiauSession(
            "01234567-89ab-4def-8123-456789abcdef",
            "fake-token",
            "https://account.invalid",
            "fake-key",
            localGeneration,
        )

        fun largeSnapshot(): MiauyomiLibrarySnapshot {
            val random = Random(104729)
            return MiauyomiLibrarySnapshot(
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
        }
    }
}
