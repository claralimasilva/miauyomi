package eu.kanade.tachiyomi.data.miau

import app.cash.sqldelight.db.QueryResult
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import tachiyomi.data.chapter.MiauboxdCatalogSync
import tachiyomi.data.chapter.MiauboxdCatalogSyncPage
import tachiyomi.data.chapter.MiauboxdChapterEvent
import tachiyomi.data.chapter.MiauboxdLinkRetire
import tachiyomi.data.chapter.MiauboxdMonitorStore

// KMK -->
class MiauboxdMonitorDrainerTest {
    private val owner = "owner-fixture"
    private val linkId = "30000000-0000-4000-8000-000000000001"
    private val batchId = "40000000-0000-4000-8000-000000000001"
    private val digest = "d".repeat(64)
    private val editionKey = "e".repeat(64)
    private val chapterKey = "c".repeat(64)

    private val sync = MiauboxdCatalogSync(
        ownerId = owner,
        linkId = linkId,
        editionKey = editionKey,
        consentEpoch = 1L,
        batchId = batchId,
        expectedRevision = 0L,
        totalChapters = 1L,
        pageCount = 1L,
        manifestDigest = digest,
        state = "pending",
    )

    private val page = MiauboxdCatalogSyncPage(
        ownerId = owner,
        linkId = linkId,
        batchId = batchId,
        pageIndex = 0L,
        itemsJson = """[{"position":0,"chapter_key":"$chapterKey","chapter_label":"Cap 1.5","chapter_number":1.5,"is_read":true}]""",
    )

    private val event = MiauboxdChapterEvent(
        eventId = "evt-1",
        ownerId = owner,
        linkId = linkId,
        editionKey = editionKey,
        consentEpoch = 1L,
        chapterKey = chapterKey,
        chapterLabel = "Cap 2",
        chapterNumber = 2.0,
    )

    @Test
    fun `monitor gate remains off by default`() {
        MiauboxdMonitorGate.enabled shouldBe false
    }

    @Test
    fun `contract 264 rpc payloads match exact server schema without private fields`() {
        val retire = MiauboxdMonitorRpc.retireBody(MiauboxdLinkRetire(owner, linkId))
        retire.keys shouldBe setOf("p_link_id")
        retire["p_link_id"]?.jsonPrimitive?.content shouldBe linkId

        val state = MiauboxdMonitorRpc.catalogStateBody(linkId)
        state.keys shouldBe setOf("p_link_id")

        val begin = MiauboxdMonitorRpc.catalogBeginBody(sync)
        begin.keys shouldBe setOf(
            "p_link_id",
            "p_batch_id",
            "p_expected_revision",
            "p_total_chapters",
            "p_page_count",
            "p_manifest_digest",
        )

        val pageBody = MiauboxdMonitorRpc.catalogPageBody(page)
        pageBody.keys shouldBe setOf("p_link_id", "p_batch_id", "p_page_index", "p_items")
        val itemKeys = pageBody["p_items"]!!.jsonArray.single().jsonObject.keys
        itemKeys shouldBe setOf("position", "chapter_key", "chapter_label", "chapter_number", "is_read")

        val finalize = MiauboxdMonitorRpc.catalogFinalizeBody(sync)
        finalize.keys shouldBe setOf("p_link_id", "p_batch_id")
    }

    @Test
    fun `drainer enforces tombstone before catalog before chapter event order`() = runBlocking {
        val store = mockk<MiauboxdMonitorStore>(relaxed = true)
        val retire = MiauboxdLinkRetire(owner, linkId)
        coEvery { store.nextRetire(owner) } returns retire
        coEvery { store.nextCatalog(owner) } returns sync
        coEvery { store.next(owner) } returns event

        val calls = mutableListOf<Pair<String, JsonObject>>()
        val drainer = MiauboxdMonitorDrainer(
            store,
            post = { name, payload ->
                calls.add(name to payload)
                MiauboxdRpcReply(200, "true")
            },
        )

        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS
        calls.map { it.first } shouldBe listOf(MiauboxdMonitorRpc.RETIRE_RPC)
        coVerify(exactly = 1) { store.acknowledgeRetire(retire) }
        coVerify(exactly = 0) { store.nextCatalog(any()) }
        coVerify(exactly = 0) { store.next(any()) }
    }

    @Test
    fun `drainer runs full contract 264 catalog CAS flow and then delivers new event`() = runBlocking {
        val store = mockk<MiauboxdMonitorStore>(relaxed = true)
        var currentCatalog: MiauboxdCatalogSync? = sync
        var currentPage: MiauboxdCatalogSyncPage? = page
        var currentEvent: MiauboxdChapterEvent? = event

        coEvery { store.nextRetire(owner) } returns null
        coEvery { store.nextCatalog(owner) } answers { currentCatalog }
        coEvery { store.nextCatalogPage(any()) } answers { currentPage }
        coEvery { store.next(owner) } answers { if (currentCatalog == null) currentEvent else null }
        coEvery { store.markCatalogBegun(any()) } answers {
            currentCatalog = currentCatalog?.copy(state = "begun")
            QueryResult.Value(1L)
        }
        coEvery { store.acknowledgeCatalogPage(any()) } answers {
            currentPage = null
            QueryResult.Value(1L)
        }
        coEvery { store.markCatalogDone(any()) } answers {
            currentCatalog = null
            QueryResult.Value(1L)
        }
        coEvery { store.acknowledge(any()) } answers { currentEvent = null }

        val calls = mutableListOf<String>()
        val drainer = MiauboxdMonitorDrainer(
            store,
            post = { name, _ ->
                calls.add(name)
                when (name) {
                    MiauboxdMonitorRpc.CATALOG_STATE_RPC ->
                        MiauboxdRpcReply(200, """{"catalog_revision":0,"total_chapters":0,"manifest_digest":null}""")
                    MiauboxdMonitorRpc.CATALOG_BEGIN_RPC ->
                        MiauboxdRpcReply(200, """{"batch_id":"$batchId","current_revision":0,"finalized_revision":null}""")
                    MiauboxdMonitorRpc.CATALOG_PAGE_RPC -> MiauboxdRpcReply(200, "true")
                    MiauboxdMonitorRpc.CATALOG_FINALIZE_RPC ->
                        MiauboxdRpcReply(200, """{"catalog_revision":1,"total_chapters":1}""")
                    MiauboxdMonitorRpc.RECORD_RPC -> MiauboxdRpcReply(200, "true")
                    else -> error("Unexpected RPC $name")
                }
            },
        )

        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS // state + begin
        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS // page
        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS // finalize
        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS // record_chapter_v1
        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.DONE

        calls shouldBe listOf(
            MiauboxdMonitorRpc.CATALOG_STATE_RPC,
            MiauboxdMonitorRpc.CATALOG_BEGIN_RPC,
            MiauboxdMonitorRpc.CATALOG_PAGE_RPC,
            MiauboxdMonitorRpc.CATALOG_FINALIZE_RPC,
            MiauboxdMonitorRpc.RECORD_RPC,
        )
    }

    @Test
    fun `replay skips upload when server already holds identical manifest digest`() = runBlocking {
        val store = mockk<MiauboxdMonitorStore>(relaxed = true)
        coEvery { store.nextRetire(owner) } returns null
        coEvery { store.nextCatalog(owner) } returns sync

        val calls = mutableListOf<String>()
        val drainer = MiauboxdMonitorDrainer(
            store,
            post = { name, _ ->
                calls.add(name)
                MiauboxdRpcReply(200, """{"catalog_revision":3,"total_chapters":1,"manifest_digest":"$digest"}""")
            },
        )

        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS
        calls shouldBe listOf(MiauboxdMonitorRpc.CATALOG_STATE_RPC)
        coVerify(exactly = 1) { store.markCatalogDone(sync) }
    }

    @Test
    fun `retire conflict only acknowledges exact missing owner link`() = runBlocking {
        val store = mockk<MiauboxdMonitorStore>(relaxed = true)
        val retire = MiauboxdLinkRetire(owner, linkId)
        coEvery { store.nextRetire(owner) } returns retire
        val drainer = MiauboxdMonitorDrainer(store, post = { _, _ -> MiauboxdRpcReply(409, "") })
        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.DONE
        coVerify(exactly = 0) { store.acknowledgeRetire(any()) }
        coVerify(exactly = 0) { store.nextCatalog(any()) }

        val absent = MiauboxdMonitorDrainer(
            store,
            post = { _, _ -> MiauboxdRpcReply(409, """{"code":"PT409","message":"Monitor link unavailable"}""") },
        )
        absent.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS
        coVerify(exactly = 1) { store.acknowledgeRetire(retire) }
    }

    @Test
    fun `409 on deleted boxd work suspends link and preserves retryable 503`() = runBlocking {
        val store = mockk<MiauboxdMonitorStore>(relaxed = true)
        coEvery { store.nextRetire(owner) } returns null
        coEvery { store.nextCatalog(owner) } returns sync

        val retryDrainer = MiauboxdMonitorDrainer(store, post = { _, _ -> MiauboxdRpcReply(503, "") })
        retryDrainer.drainOne(owner) shouldBe MiauboxdDrainStep.RETRY
        coVerify(exactly = 0) { store.suspendCatalogLink(any()) }

        val deletedDrainer = MiauboxdMonitorDrainer(store, post = { _, _ -> MiauboxdRpcReply(409, "") })
        deletedDrainer.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS
        coVerify(exactly = 1) { store.suspendCatalogLink(sync) }
    }

    @Test
    fun `record_chapter 409 suspends link without acknowledging event`() = runBlocking {
        val store = mockk<MiauboxdMonitorStore>(relaxed = true)
        coEvery { store.nextRetire(owner) } returns null
        coEvery { store.nextCatalog(owner) } returns null
        coEvery { store.next(owner) } returns event

        val drainer = MiauboxdMonitorDrainer(
            store,
            post = { name, payload ->
                name shouldBe MiauboxdMonitorRpc.RECORD_RPC
                payload shouldBe Json.parseToJsonElement(
                    """{"p_link_id":"$linkId","p_chapter_key":"$chapterKey","p_chapter_label":"Cap 2","p_chapter_number":2.0}""",
                )
                MiauboxdRpcReply(409, "")
            },
        )

        drainer.drainOne(owner) shouldBe MiauboxdDrainStep.PROGRESS
        coVerify(exactly = 1) { store.suspendLink(event) }
        coVerify(exactly = 0) { store.acknowledge(any()) }
    }
}
// KMK <--
