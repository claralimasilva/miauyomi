package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Instant
import java.util.UUID

class MiauboxdNativeAddTest {
    private val request = UUID.fromString("fd2eddb2-2151-46f6-8a7e-39e3317a5bff")
    private val link = UUID.fromString("fd2eddb2-2151-46f6-8a7e-39e3317a5bfe")
    private val workKey = "a".repeat(64)
    private val receipt = "b".repeat(64)
    private val title = "Baby Dragon to the Duke’s Rescue"
    private val publicSelection = MiauboxdNativeSelection.Catalog("anilist", "42")
    private val candidate = MiauboxdNativeCandidate(
        receipt,
        title,
        null,
        null,
        false,
        Instant.parse("2027-01-01T12:00:00Z"),
    )

    @Test
    fun `verifier failures expose only a fixed category and a bounded explicit retry`() {
        MiauboxdNativeAddWire.verification(503, """{"error":"synthetic private string"}""", publicSelection) shouldBe
            MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_UNAVAILABLE)
        MiauboxdNativeAddWire.verification(429, "", publicSelection) shouldBe
            MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_QUOTA)
        MiauboxdNativeAddWire.verification(403, "", publicSelection) shouldBe
            MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_AUTH)
        MiauboxdNativeAddWire.verification(200, """{"provider":"mal","id":"42","title":"Synthetic"}""", publicSelection) shouldBe
            MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_REJECTED)
        MiauboxdNativeAddWire.verificationException(SocketTimeoutException("synthetic private string")) shouldBe
            MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_TIMEOUT)
        MiauboxdNativeAddWire.verificationException(IOException("synthetic private string")) shouldBe
            MiauboxdCatalogVerification.Failed(MiauboxdNativeFailure.CATALOG_NETWORK)
        MiauboxdNativeFailure.CATALOG_UNAVAILABLE.retryable shouldBe true
        MiauboxdNativeFailure.CATALOG_TIMEOUT.retryable shouldBe true
        MiauboxdNativeFailure.CATALOG_QUOTA.retryable shouldBe false
        MiauboxdNativeFailure.CATALOG_AUTH.retryable shouldBe false
        MiauboxdMonitorRpc.readTimeoutFor("native_catalog_verify") shouldBe 45_000
        MiauboxdMonitorRpc.readTimeoutFor(MiauboxdNativeAddWire.PREPARE) shouldBe 10_000
        MiauboxdMonitorRpc.readTimeoutFor(MiauboxdNativeAddWire.COMMIT) shouldBe 10_000
        MiauboxdMonitorRpc.readTimeoutFor(MiauboxdReceiptWire.MATCH_RPC) shouldBe 10_000
    }

    @Test
    fun `prepare state retains a separate coarse failure without trusting error payloads`() {
        MiauboxdNativeAddWire.prepareFailure(200) shouldBe null
        MiauboxdNativeAddWire.prepareFailure(503) shouldBe
            MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_UNAVAILABLE)
        MiauboxdNativeAddWire.prepareFailure(409) shouldBe
            MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_CONFLICT)
        MiauboxdNativeAddWire.prepareFailure(429) shouldBe
            MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.PREPARE_QUOTA)
        MiauboxdNativeFailure.PREPARE_CONFLICT.retryable shouldBe false
    }

    @Test
    fun `verifier failure never commits and explicit retry requires a fresh preparation`(): Unit = runBlocking {
        val fake = Fixture()
        fake.next = MiauboxdNativePrepared.Failed(MiauboxdNativeFailure.CATALOG_UNAVAILABLE)
        val coordinator = MiauboxdNativeAddCoordinator(fake) { true }
        coordinator.prepare(publicSelection, false, false) shouldBe fake.next
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Unavailable
        fake.commits.size shouldBe 0
        fake.next = MiauboxdNativePrepared.Choices(listOf(candidate))
        coordinator.prepare(publicSelection, false, false) shouldBe fake.next
        fake.commits.size shouldBe 0
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Retryable
        fake.commits.size shouldBe 1
    }

    @Test
    fun `public verify and prepare use only exact provider id and qualified edition`() {
        MiauboxdNativeSelection.catalog("anilist:manga:42") shouldBe publicSelection
        MiauboxdNativeSelection.catalog("anilist:manga:0") shouldBe null
        MiauboxdNativeAddWire.verified(200, """{"provider":"anilist","id":"42","title":"Title"}""", publicSelection) shouldBe true
        MiauboxdNativeAddWire.verified(200, """{"provider":"mal","id":"42","title":"Title"}""", publicSelection) shouldBe false
        MiauboxdNativeAddWire.verified(503, """{"provider":"anilist","id":"42","title":"Title"}""", publicSelection) shouldBe false
        val body = MiauboxdNativeAddWire.prepareBody(workKey, request, publicSelection, false, false)
        body.keys shouldBe setOf("p_work_key", "p_request_id", "p_selection", "p_confirm_distinct", "p_enable_account_consent")
        body.getValue("p_selection").jsonObject.keys shouldBe setOf("kind", "provider", "id")
        val refine = MiauboxdNativeAddWire.prepareBody(
            workKey,
            request,
            publicSelection.copy(editionQualifier = "Editora · PT · 2026"),
            false,
            false,
        )
        refine.getValue("p_selection").jsonObject.keys shouldBe setOf("kind", "provider", "id", "edition_qualifier")
    }

    @Test
    fun `custom metadata sanitizes source urls and excludes private ids images and progress`() {
        val draft = requireNotNull(
            MiauboxdCustomDraft.from(title, "Author", "Artist", "<p>Synopsis https://private.example/secret</p>", listOf("Drama")),
        )
        val body = MiauboxdNativeAddWire.prepareBody(
            workKey,
            request,
            MiauboxdNativeSelection.Custom(draft),
            false,
            false,
        )
        val fields = body.getValue("p_selection") as JsonObject
        fields.keys shouldBe setOf("kind", "title", "author", "artist", "synopsis", "genres")
        body.toString().contains("private.example") shouldBe false
        body.toString().contains("Duke’s") shouldBe true
    }

    @Test
    fun `prepare rejects over five choices and refuses unknown states and malformed receipts`() {
        val row = """{"receipt":"$receipt","title":"Title","existing":false,"expires_at":"2027-01-01T12:00:00Z"}"""
        MiauboxdNativeAddWire.prepared(
            200,
            """{"state":"unavailable","reason":"refine_exact_edition","candidates":[]}""",
        ) shouldBe MiauboxdNativePrepared.Refine
        MiauboxdNativeAddWire.prepared(
            200,
            """{"state":"account_consent_required","candidates":[]}""",
        ) shouldBe MiauboxdNativePrepared.AccountConsentRequired
        MiauboxdNativeAddWire.prepared(
            200,
            """{"state":"needs_choice","candidates":[${List(6) { row }.joinToString(",")}]}""",
        ) shouldBe MiauboxdNativePrepared.Unavailable
        MiauboxdNativeAddWire.prepared(
            200,
            """{"state":"ready","candidates":[$row,$row]}""",
        ) shouldBe MiauboxdNativePrepared.Unavailable
        MiauboxdNativeAddWire.committed(200, """{"state":"linked","link_id":"$link","record_id":"one","title":"Title"}""") shouldBe
            MiauboxdNativeCommitted.Linked(link, "one", "Title")
        MiauboxdNativeAddWire.committed(409, "") shouldBe MiauboxdNativeCommitted.Conflict
    }

    @Test
    fun `prepare allows missing or null optional descriptions but refuses malformed present values`() {
        val row = """{"receipt":"$receipt","title":"Title","existing":true,"expires_at":"2027-01-01T12:00:00Z"}"""
        fun prepare(extra: String): MiauboxdNativePrepared {
            val candidateRow = row.dropLast(1) + extra + "}"
            return MiauboxdNativeAddWire.prepared(
                200,
                """{"state":"ready","candidates":[$candidateRow]}""",
            )
        }
        val valid = MiauboxdNativePrepared.Choices(
            listOf(candidate.copy(title = "Title", existing = true)),
        )
        prepare("") shouldBe valid
        prepare(",\"author\":null,\"edition\":null") shouldBe valid
        prepare(",\"author\":42") shouldBe MiauboxdNativePrepared.Unavailable
        prepare(",\"edition\":{}") shouldBe MiauboxdNativePrepared.Unavailable
        prepare(",\"edition\":\"<script>\"") shouldBe MiauboxdNativePrepared.Unavailable
        prepare(",\"author\":\"${"x".repeat(161)}\"") shouldBe MiauboxdNativePrepared.Unavailable
        prepare(",\"edition\":\"${"x".repeat(81)}\"") shouldBe MiauboxdNativePrepared.Unavailable
        prepare(",\"author\":\"\"") shouldBe MiauboxdNativePrepared.Unavailable
        prepare(",\"author\":\"Author\",\"edition\":\"Publisher · PT · 2026\"") shouldBe
            MiauboxdNativePrepared.Choices(
                listOf(candidate.copy(title = "Title", author = "Author", edition = "Publisher · PT · 2026", existing = true)),
            )
    }

    @Test
    fun `prepare alone never commits and exact selection plus explicit retry reuses request and receipt`(): Unit = runBlocking {
        val fake = Fixture()
        val coordinator = MiauboxdNativeAddCoordinator(fake) { true }
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Unavailable
        coordinator.prepare(publicSelection, false, false) shouldBe MiauboxdNativePrepared.Choices(listOf(candidate))
        fake.commits.size shouldBe 0
        coordinator.commit(candidate.copy(receipt = "c".repeat(64))) shouldBe MiauboxdNativeCommitted.Unavailable
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Retryable
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Linked(link, "one", title)
        fake.commits.size shouldBe 2
        fake.commits[0] shouldBe fake.commits[1]
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Unavailable
    }

    @Test
    fun `account permission is never granted at prepare or with mismatched receipts`(): Unit = runBlocking {
        val fake = Fixture()
        fake.next = MiauboxdNativePrepared.AccountConsentRequired
        val coordinator = MiauboxdNativeAddCoordinator(fake) { true }
        coordinator.prepare(publicSelection, false, false) shouldBe MiauboxdNativePrepared.AccountConsentRequired
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Unavailable
        fake.next = MiauboxdNativePrepared.Choices(listOf(candidate))
        coordinator.prepare(publicSelection, false, true)
        fake.commits.size shouldBe 0
        coordinator.commit(candidate)
        fake.commits.single().third shouldBe true
    }

    @Test
    fun `session change and cancellation discard an in flight result`(): Unit = runBlocking {
        var current = true
        val fake = Fixture()
        val completion = CompletableDeferred<Unit>()
        fake.wait = completion
        val coordinator = MiauboxdNativeAddCoordinator(fake) { current }
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.prepare(publicSelection, false, false) shouldBe MiauboxdNativePrepared.Unavailable
        }
        current = false
        coordinator.cancel()
        completion.complete(Unit)
        job.join()
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Unavailable
        fake.commits.size shouldBe 0
    }

    @Test
    fun `existing-only lookup cannot commit a new record receipt`(): Unit = runBlocking {
        val fake = Fixture()
        val coordinator = MiauboxdNativeAddCoordinator(fake) { true }
        val draft = requireNotNull(MiauboxdCustomDraft.from("Watchmen", null, null, null, emptyList()))
        val selection = MiauboxdNativeSelection.Custom(draft)
        coordinator.prepare(selection, false, false, existingOnly = true) shouldBe MiauboxdNativePrepared.NoExistingWork
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Unavailable
        fake.commits.size shouldBe 0
        val existing = candidate.copy(receipt = "c".repeat(64), existing = true)
        fake.next = MiauboxdNativePrepared.Choices(listOf(candidate, existing))
        coordinator.prepare(selection, false, false, existingOnly = true) shouldBe MiauboxdNativePrepared.Choices(listOf(existing))
        coordinator.commit(candidate) shouldBe MiauboxdNativeCommitted.Unavailable
        fake.commits.size shouldBe 0
        coordinator.commit(existing) shouldBe MiauboxdNativeCommitted.Retryable
        fake.commits.size shouldBe 1
    }

    private inner class Fixture : MiauboxdNativeAddTransport {
        var next: MiauboxdNativePrepared = MiauboxdNativePrepared.Choices(listOf(candidate))
        var wait: CompletableDeferred<Unit>? = null
        val commits = mutableListOf<Triple<UUID, String, Boolean>>()

        override suspend fun prepare(
            requestId: UUID,
            selection: MiauboxdNativeSelection,
            distinct: Boolean,
            accountConsent: Boolean,
        ): MiauboxdNativePrepared {
            wait?.await()
            return next
        }

        override suspend fun commit(
            requestId: UUID,
            candidate: MiauboxdNativeCandidate,
            accountConsent: Boolean,
        ): MiauboxdNativeCommitted {
            commits += Triple(requestId, candidate.receipt, accountConsent)
            return if (commits.size == 1) {
                MiauboxdNativeCommitted.Retryable
            } else {
                MiauboxdNativeCommitted.Linked(link, "one", title)
            }
        }
    }
}
