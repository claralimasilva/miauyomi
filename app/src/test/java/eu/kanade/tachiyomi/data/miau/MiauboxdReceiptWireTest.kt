package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import tachiyomi.data.chapter.MiauboxdChapterEvent
import java.time.Instant
import java.util.UUID

// KMK -->
class MiauboxdReceiptWireTest {
    private val scope = MiauboxdSearchScope("owner-fixture", "local-key", 1, "edition-fixture", "a".repeat(64))
    private val now = Instant.parse("2026-12-26T12:00:00Z")
    private val token = "b".repeat(64)
    private val expiry = "2026-12-26T12:05:00+00:00"
    private val query = MiauboxdLookupQuery.CatalogId("anilist:manga:70")
    private val uuid = UUID.fromString("30000000-0000-4000-8000-000000000001")
    // Exact fields of #240 match_v2, without any real work/account.
    private val row = """{"record_id":"fixture-1","title":"Synthetic Work","author":null,"source":"AniList","publisher":null,"language":"pt","release_year":"2020","external_ids":["anilist:manga:70"],"more_candidates":false,"selection_receipt":"$token","receipt_expires_at":"$expiry"}"""
    private val body = "[$row]"

    @Test
    fun `local stop scope rejects stale owner session reference and work key`() {
        val expected = MiauboxdLocalSelection("owner", "work-key", 7, "generation", null)
        monitorSelectionCurrent(expected, "owner", 7, "work-key", "generation") shouldBe true
        monitorSelectionCurrent(expected, "account-changed", 7, "work-key", "generation") shouldBe false
        monitorSelectionCurrent(expected, "owner", 8, "work-key", "generation") shouldBe false
        monitorSelectionCurrent(expected, "owner", 7, "other-work", "generation") shouldBe false
        monitorSelectionCurrent(expected, "owner", 7, "work-key", "new-generation") shouldBe false
    }

    @Test
    fun `production chapter payload contains only the server documented fields`() {
        val event = MiauboxdChapterEvent("event", "owner", uuid.toString(), "a".repeat(64), 1, "c".repeat(64), "Capítulo 12")
        MiauboxdMonitorRpc.chapterBody(event) shouldBe Json.parseToJsonElement(
            """{"p_link_id":"$uuid","p_chapter_key":"${event.chapterKey}","p_chapter_label":"Capítulo 12"}""",
        )
        for (number in listOf(0.0, 12.5)) {
            MiauboxdMonitorRpc.chapterBody(event.copy(chapterNumber = number)) shouldBe Json.parseToJsonElement(
                """{"p_link_id":"$uuid","p_chapter_key":"${event.chapterKey}","p_chapter_label":"Capítulo 12","p_chapter_number":$number}""",
            )
        }
        for (unknown in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            MiauboxdMonitorRpc.chapterBody(event.copy(chapterNumber = unknown)) shouldBe MiauboxdMonitorRpc.chapterBody(event)
        }
        runCatching { MiauboxdMonitorRpc.chapterBody(event.copy(chapterKey = "invalid")) }.isFailure shouldBe true
    }

    @Test
    fun `wire confirmation copies only selected opaque receipt and work key`() {
        MiauboxdReceiptWire.matchBody(scope, query) shouldBe Json.parseToJsonElement(
            """{"p_work_key":"${scope.workKey}","p_limit":5,"p_ids":["anilist:manga:70"]}""",
        )
        MiauboxdReceiptWire.matchBody(scope, MiauboxdLookupQuery.Title("Synthetic Work")) shouldBe Json.parseToJsonElement(
            """{"p_work_key":"${scope.workKey}","p_limit":5,"p_title":"Synthetic Work"}""",
        )
        val match = MiauboxdReceiptWire.decodeLookup(200, body, scope, query, now) as MiauboxdLookupResult.Matches
        val receipt = requireNotNull(match.candidates.single().receipt)
        receipt.confirmationBody(scope, now) shouldBe Json.parseToJsonElement(
            """{"p_receipt":"$token","p_work_key":"${scope.workKey}"}""",
        )
        receipt.toString().contains(token) shouldBe false
        for (other in listOf(
            scope.copy(ownerId = "other"),
            scope.copy(sessionEpoch = 2),
            scope.copy(storageKey = "different"),
            scope.copy(referenceGeneration = "other-edition"),
            scope.copy(workKey = "c".repeat(64)),
        )) {
            runCatching { receipt.confirmationBody(other, now) }.isFailure shouldBe true
        }
        runCatching { receipt.confirmationBody(scope, now.plusSeconds(300)) }.isFailure shouldBe true
        MiauboxdReceiptWire.decodeConfirmation(200, "\"$uuid\"") shouldBe MiauboxdConfirmResult.Acknowledged(uuid)
        MiauboxdReceiptWire.decodeConfirmation(403, "") shouldBe MiauboxdConfirmResult.Unavailable
        MiauboxdReceiptWire.decodeConfirmation(409, "") shouldBe MiauboxdConfirmResult.Conflict
        MiauboxdReceiptWire.decodeConfirmation(503, "") shouldBe MiauboxdConfirmResult.Retryable
        MiauboxdReceiptWire.decodeConfirmation(200, "{\"link\":\"$uuid\"}") shouldBe MiauboxdConfirmResult.Invalid
    }

    @Test
    fun `malformed duplicate expired and partial receipts fail closed`() {
        for (invalid in listOf(
            body.replace(token, "B".repeat(64)),
            body.replace(token, "b".repeat(63)),
            body.replace(expiry, "2026-12-26T11:59:59Z"),
            body.replace(expiry, "2026-12-26T12:05:01Z"),
            body.replace("\"$expiry\"", "null"),
            body.replace("\"title\":\"Synthetic Work\"", "\"title\":\"Wrong\",\"title\":\"Synthetic Work\""),
            body.replace("\"title\":\"Synthetic Work\"", "\"title\":\"Wrong\",\"titl\\u0065\":\"Synthetic Work\""),
            body.replace("\"author\":null,", ""),
            body.replace("\"author\":null", "\"author\":null,\"unexpected\":false"),
            body.replace("anilist:manga:70", "anilist:manga:71"),
            "[$row,$row]",
            "[$row,${row.replace("fixture-1", "fixture-2")}]",
            List(6) { row }.joinToString(",", "[", "]"),
        )) {
            runCatching { MiauboxdReceiptWire.decodeLookup(200, invalid, scope, query, now) }.isFailure shouldBe true
        }
        val noReceipt = body.replace("\"$token\"", "null").replace("\"$expiry\"", "null")
        val matches = MiauboxdReceiptWire.decodeLookup(200, noReceipt, scope, query, now) as MiauboxdLookupResult.Matches
        matches.candidates.single().receipt shouldBe null
        MiauboxdReceiptWire.decodeLookup(403, body, scope, query, now) shouldBe MiauboxdLookupResult.Unavailable
    }

    @Test
    fun `HTTPS date and elapsed time validate selection despite handset clock skew`() {
        val fixture = body
            .replace("fixture-1", "anilist:manga:123456")
            .replace("Synthetic Work", "Test Map")
            .replace("\"author\":null", "\"author\":\"Test\"")
            .replace("\"language\":\"pt\"", "\"language\":null")
            .replace("anilist:manga:70", "anilist:manga:123456\",\"mal:manga:654321")
            .replace(expiry, "2026-12-26T12:05:00.250123+00:00")
        val title = MiauboxdLookupQuery.Title("TEST MAP")
        val behind = Instant.parse("2026-12-26T12:00:00.100Z")
        runCatching { MiauboxdReceiptWire.decodeLookup(200, fixture, scope, title, behind) }.isFailure shouldBe true
        var elapsed = 1_100L
        val clock = MiauboxdReceiptClock("Sat, 26 Dec 2026 12:00:00 GMT", 1_000L, elapsed) { elapsed }
        val matches = MiauboxdReceiptWire.decodeLookup(200, fixture, scope, title, behind, clock) as MiauboxdLookupResult.Matches
        val receipt = requireNotNull(matches.candidates.single().receipt)
        receipt.validAt(behind, scope) shouldBe true
        // Civil clock changes cannot extend or expire the monotonic deadline.
        receipt.validAt(behind.plusSeconds(3600), scope) shouldBe true
        receipt.validAt(behind.minusSeconds(3600), scope.copy(sessionEpoch = 2)) shouldBe false
        elapsed += 299_149L
        receipt.validAt(behind, scope) shouldBe true
        elapsed += 1
        receipt.validAt(behind.minusSeconds(3600), scope) shouldBe false
        runCatching { receipt.confirmationBody(scope, behind) }.isFailure shouldBe true
    }

    @Test
    fun `missing malformed or stale server date and excessive expiry fail closed`() {
        val date = "Sat, 26 Dec 2026 12:00:00 GMT"
        for (header in listOf(null, "invalid", "Sat, 26 Dec 2026 11:00:00 GMT", "Sat, 26 Dec 2026 13:00:00 GMT")) {
            val clock = MiauboxdReceiptClock(header, 1_000L, 1_100L) { 1_100L }
            val error = runCatching { MiauboxdReceiptWire.decodeLookup(200, body, scope, query, now, clock) }.exceptionOrNull()
            (error is MiauboxdReceiptTimeUnavailable) shouldBe true
        }
        val clock = MiauboxdReceiptClock(date, 1_000L, 1_100L) { 1_100L }
        for (invalidExpiry in listOf("2026-12-26T11:59:59Z", "2026-12-26T12:05:01.001Z")) {
            val error = runCatching {
                MiauboxdReceiptWire.decodeLookup(200, body.replace(expiry, invalidExpiry), scope, query, now, clock)
            }.exceptionOrNull()
            (error is MiauboxdReceiptTimeUnavailable) shouldBe true
        }
    }

    @Test
    fun `one-link projection rejects invented progress dates and unbounded counts`() {
        val projection = """{"title":"Synthetic Work","status":"active","rating_5":4.5,"linked_chapter_reads":2,"total_chapters":null,"started_at":null,"completed_at":null}"""
        MiauboxdReceiptWire.readBody(uuid) shouldBe Json.parseToJsonElement("""{"p_link_id":"$uuid"}""")
        MiauboxdReceiptWire.decodeProjection(200, projection) shouldBe MiauboxdLinkProjection("Synthetic Work", "active", 4.5, 2)
        val withNumber = projection.dropLast(1) + ""","max_chapter_number":12.5}"""
        MiauboxdReceiptWire.decodeProjection(200, withNumber) shouldBe MiauboxdLinkProjection("Synthetic Work", "active", 4.5, 2, 12.5)
        MiauboxdReceiptWire.decodeProjection(200, withNumber.replace("12.5", "null")) shouldBe MiauboxdLinkProjection("Synthetic Work", "active", 4.5, 2)
        MiauboxdReceiptWire.decodeProjection(200, withNumber.replace("12.5", "0")) shouldBe MiauboxdLinkProjection("Synthetic Work", "active", 4.5, 2, 0.0)
        for (invalidNumber in listOf("-1", "\"12.5\"", "true", "1e999", "[]", "{}")) {
            runCatching { MiauboxdReceiptWire.decodeProjection(200, withNumber.replace("12.5", invalidNumber)) }.isFailure shouldBe true
        }
        runCatching { MiauboxdReceiptWire.decodeProjection(200, withNumber.dropLast(1) + ""","extra":1}""") }.isFailure shouldBe true
        for (invalid in listOf(
            projection.replace("\"total_chapters\":null", "\"total_chapters\":12"),
            projection.replace("\"started_at\":null", "\"started_at\":\"2026-12-26\""),
            projection.replace("\"linked_chapter_reads\":2", "\"linked_chapter_reads\":100001"),
            projection.replace("\"linked_chapter_reads\":2", "\"linked_chapter_reads\":-1"),
            projection.replace("\"rating_5\":4.5", "\"rating_5\":6"),
            projection.replace("\"rating_5\":4.5", "\"rating_5\":\"4.5\""),
            projection.replace("\"status\":\"active\"", "\"status\":\"reading\""),
        )) {
            runCatching { MiauboxdReceiptWire.decodeProjection(200, invalid) }.isFailure shouldBe true
        }
        MiauboxdReceiptWire.decodeProjection(403, projection) shouldBe null
        MiauboxdReceiptWire.decodeProjection(409, projection) shouldBe null
    }

    @Test
    fun `coordinator roundtrips exact synthetic wire and retries without persisting a link`(): Unit = runBlocking {
        val requests = mutableListOf<Pair<String, JsonObject>>()
        var reply = 503
        val fixture = object : MiauboxdRemoteSearchTransport {
            override suspend fun lookup(scope: MiauboxdSearchScope, query: MiauboxdLookupQuery): MiauboxdLookupResult {
                requests.add(MiauboxdReceiptWire.MATCH_RPC to MiauboxdReceiptWire.matchBody(scope, query))
                return MiauboxdReceiptWire.decodeLookup(200, body, scope, query, now)
            }

            override suspend fun confirm(scope: MiauboxdSearchScope, receipt: MiauboxdSelectionReceipt): MiauboxdConfirmResult {
                requests.add(MiauboxdReceiptWire.CONFIRM_RPC to receipt.confirmationBody(scope, now))
                return MiauboxdReceiptWire.decodeConfirmation(reply, "\"$uuid\"")
            }
        }
        val coordinator = MiauboxdSearchCoordinator(scope, fixture, { now }) { true }
        coordinator.lookup("anilist:manga:70")
        val displayed = coordinator.state.value as MiauboxdSearchState.Results
        displayed.toString().contains(token) shouldBe false
        coordinator.confirm()
        requests.size shouldBe 1
        coordinator.select(displayed.items.single())
        coordinator.confirm()
        reply = 200
        coordinator.confirm()
        requests.size shouldBe 3
        requests[1] shouldBe requests[2]
        requests[1].first shouldBe "miauboxd_miauyomi_confirm_link_v2"
        coordinator.state.value shouldBe MiauboxdSearchState.FixtureAcknowledged
        coordinator.confirm()
        requests.size shouldBe 3
    }
}
// KMK <--
