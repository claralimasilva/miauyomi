package tachiyomi.data.chapter

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant
import java.util.Properties
import java.util.UUID

// KMK -->
class MiauboxdChapterOutboxTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `real local capture only queues explicitly bound work and preserves pending after pause`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            val handler = AndroidDatabaseHandler(driver.database(), driver)
            val store = MiauboxdMonitorStore(handler)
            var scheduled = false
            runBlocking {
                val workKey = "a".repeat(64)
                assertTrue(store.canConfirm(1, 8, "/work"))
                assertFalse(store.canConfirm(1, 9, "/work"))
                assertFalse(store.canConfirm(1, 8, "/other"))
                assertFalse(store.bind(1, 9, "/work", OWNER, workKey, LINK))
                assertTrue(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                assertFalse(store.canConfirm(1, 8, "/work"))
                assertTrue(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                assertFalse(store.bind(1, 8, "/work", "other", workKey, LINK))
                var calls = 0
                assertFalse(
                    store.confirmIfUnbound(1, 8, "/work", false) {
                        calls++
                        true
                    },
                )
                assertEquals(0, calls)
                val chapters = ChapterRepositoryImpl(handler, { block -> block(OWNER) }, { scheduled = true })
                chapters.update(ChapterUpdate(4, read = true, userCompletedChapter = true))
                assertFalse(scheduled)
                chapters.update(ChapterUpdate(1, read = true, userCompletedChapter = true))
                assertTrue(scheduled)
                assertNull(store.next("other"))
                assertNull(store.next(OWNER))
                val initialCatalog = checkNotNull(store.nextCatalog(OWNER))
                store.markCatalogBegun(initialCatalog)
                store.acknowledgeCatalogPage(checkNotNull(store.nextCatalogPage(initialCatalog)))
                store.markCatalogDone(initialCatalog)
                val event = checkNotNull(store.next(OWNER))
                assertEquals(LINK, event.linkId)
                assertEquals(1L, event.consentEpoch)
                assertEquals(workKey, event.editionKey)
                assertEquals("Capítulo 3", event.chapterLabel)
                assertEquals(3.0, event.chapterNumber)
                val expected = java.security.MessageDigest.getInstance("SHA-256")
                    .digest("""["8","/work","/three"]""".encodeToByteArray()).toHexString()
                assertEquals(expected, event.chapterKey)
                assertFalse(store.stop(1, "other", 8, "/work", LINK))
                assertFalse(store.stop(1, OWNER, 8, "/work", "other-link"))
                assertEquals(event, store.next(OWNER))
                assertTrue(store.stop(1, OWNER, 8, "/work", LINK))
                // Under contract #264, a stopped link can be explicitly relinked with a NEW UUID.
                assertTrue(store.canConfirm(1, 8, "/work"))
                assertNull(store.next(OWNER))
                assertEquals(MiauboxdLinkRetire(OWNER, LINK), store.nextRetire(OWNER))
                scheduled = false
                chapters.update(ChapterUpdate(2, read = true, userCompletedChapter = true))
                assertFalse(scheduled)
                assertTrue(checkNotNull(chapters.getChapterById(2)).read)
                // Reusing the retired link UUID must be refused.
                assertFalse(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                // Explicit relink with a new UUID succeeds and captures a new catalog snapshot.
                val newLink = "33333333-3333-4333-8333-333333333333"
                assertTrue(store.bind(1, 8, "/work", OWNER, workKey, newLink))
                assertEquals(newLink, store.link(1, OWNER, 8, "/work"))
                assertTrue(checkNotNull(chapters.getChapterById(1)).read)
                val catalog = checkNotNull(store.nextCatalog(OWNER))
                assertEquals(newLink, catalog.linkId)
                assertEquals(2L, catalog.consentEpoch)
                assertEquals("pending", catalog.state)
                assertEquals(3L, catalog.totalChapters)
                assertEquals(1L, catalog.pageCount)
                // Old chapter event from previous link stays intact in history.
                assertEquals(listOf(1L to 0L), retainedEvents())
            }
        }
    }

    @Test
    fun `pending retire fence is scoped to the exact work and survives deletion`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            val store = MiauboxdMonitorStore(AndroidDatabaseHandler(driver.database(), driver))
            runBlocking {
                val workKey = "a".repeat(64)
                val otherKey = "b".repeat(64)
                val otherLink = "33333333-3333-4333-8333-333333333333"
                assertTrue(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                assertTrue(store.bind(2, 9, "/work", OWNER, otherKey, otherLink))
                assertTrue(store.stop(2, OWNER, 9, "/work", otherLink))
                assertNull(store.pendingRetireForWork(1, OWNER, 8, "/work", workKey))
                assertTrue(store.stop(1, OWNER, 8, "/work", LINK))
                val expected = MiauboxdLinkRetire(OWNER, LINK)
                assertEquals(expected, store.pendingRetireForWork(1, OWNER, 8, "/work", workKey))
                assertNull(store.pendingRetireForWork(1, "other", 8, "/work", workKey))
                assertNull(store.pendingRetireForWork(1, OWNER, 9, "/work", workKey))
                assertNull(store.pendingRetireForWork(1, OWNER, 8, "/other", workKey))
                // The current work's history survives the removal and re-add
                // of the local manga row; never select the unrelated first tombstone.
                driver.exec("DELETE FROM mangas WHERE _id = 1")
                driver.exec(
                    """
                    INSERT INTO mangas(_id, source, url, title, status, favorite, initialized, viewer, chapter_flags,
                        cover_last_modified, date_added)
                    VALUES (3, 8, '/work', 'Recreated', 0, 1, 1, 0, 0, 0, 0)
                    """.trimIndent(),
                )
                assertEquals(expected, store.pendingRetireForWork(3, OWNER, 8, "/work", workKey))
                store.acknowledgeRetire(expected)
                assertNull(store.pendingRetireForWork(3, OWNER, 8, "/work", workKey))
                assertFalse(store.bind(3, 8, "/work", OWNER, workKey, LINK))
                assertEquals(MiauboxdLinkRetire(OWNER, otherLink), store.nextRetire(OWNER))
            }
        }
    }

    @Test
    fun `header observes only current confirmed owner link across stop and relink`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            val store = MiauboxdMonitorStore(AndroidDatabaseHandler(driver.database(), driver))
            runBlocking {
                val events = Channel<String?>(Channel.UNLIMITED)
                val collector = launch {
                    store.observeLink(1, OWNER, 8, "/work").collect { events.send(it) }
                }
                suspend fun nextLink(): String? = withTimeout(5_000) { events.receive() }
                try {
                    // Mere eligibility is not a confirmed monitor.
                    assertTrue(store.canConfirm(1, 8, "/work"))
                    assertNull(nextLink())
                    val workKey = "a".repeat(64)
                    assertTrue(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                    assertEquals(LINK, nextLink())
                    // A pending catalog may follow a valid confirmation, but
                    // other owners, locators and works must not appear linked.
                    assertNull(store.observeLink(1, "other", 8, "/work").first())
                    assertNull(store.observeLink(1, OWNER, 9, "/work").first())
                    assertNull(store.observeLink(1, OWNER, 8, "/moved").first())
                    assertNull(store.observeLink(2, OWNER, 8, "/work").first())
                    assertTrue(store.stop(1, OWNER, 8, "/work", LINK))
                    assertNull(nextLink())
                    assertFalse(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                    val newLink = "33333333-3333-4333-8333-333333333333"
                    assertTrue(store.bind(1, 8, "/work", OWNER, workKey, newLink))
                    assertEquals(newLink, nextLink())
                } finally {
                    collector.cancelAndJoin()
                    events.close()
                }
            }
        }
    }

    @Test
    fun `linked open is scoped to active exact owner link and locator`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            val db = driver.database()
            val handler = AndroidDatabaseHandler(db, driver)
            val store = MiauboxdMonitorStore(handler)
            runBlocking {
                val workKey = "a".repeat(64)
                assertTrue(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                val queries = db.miauboxd_chapter_outboxQueries
                assertEquals(1L, queries.confirmedForLinkedOpen(OWNER, LINK).executeAsOne().manga_id)
                assertTrue(queries.confirmedForLinkedOpen("other", LINK).executeAsList().isEmpty())
                assertTrue(queries.confirmedForLinkedOpen(OWNER, "other").executeAsList().isEmpty())
                assertTrue(store.stop(1, OWNER, 8, "/work", LINK))
                assertTrue(queries.confirmedForLinkedOpen(OWNER, LINK).executeAsList().isEmpty())
                val next = "33333333-3333-4333-8333-333333333333"
                assertTrue(store.bind(1, 8, "/work", OWNER, workKey, next))
                assertEquals(2L, queries.confirmedForLinkedOpen(OWNER, next).executeAsOne().consent_epoch)
                driver.exec("UPDATE mangas SET url = '/changed' WHERE _id = 1")
                assertTrue(queries.confirmedForLinkedOpen(OWNER, next).executeAsList().isEmpty())
                driver.exec("DELETE FROM mangas WHERE _id = 1")
                assertTrue(queries.confirmedForLinkedOpen(OWNER, next).executeAsList().isEmpty())
            }
        }
    }

    @Test
    fun `catalog snapshot preserves original order, fractions, extras, omits URLs and fences new events`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            driver.exec("UPDATE chapters SET read = 1, last_page_read = 77 WHERE _id = 1")
            driver.exec("UPDATE chapters SET url = '/twelve-five' WHERE _id = 2")
            driver.exec(
                "UPDATE chapters SET url = '/unknown', chapter_number = -1, name = 'Extra Special' WHERE _id = 3",
            )
            val handler = AndroidDatabaseHandler(driver.database(), driver)
            val store = MiauboxdMonitorStore(handler)
            runBlocking {
                val workKey = "b".repeat(64)
                assertTrue(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                val chapters = ChapterRepositoryImpl(handler, { block -> block(OWNER) }, {})
                // Complete chapter 2 while initial catalog snapshot is still pending.
                chapters.update(ChapterUpdate(2, read = true, lastPageRead = 40, userCompletedChapter = true))
                // New event MUST be fenced behind catalog completion.
                assertNull(store.next(OWNER))

                val sync = checkNotNull(store.nextCatalog(OWNER))
                assertEquals(3L, sync.totalChapters)
                assertEquals(1L, sync.pageCount)
                assertEquals(0L, sync.expectedRevision)
                val page = checkNotNull(store.nextCatalogPage(sync))
                assertEquals(0L, page.pageIndex)
                // Must NEVER leak URLs, last_page_read, or timestamps.
                assertFalse(page.itemsJson.contains("/three"))
                assertFalse(page.itemsJson.contains("/work"))
                assertFalse(page.itemsJson.contains("last_page_read"))
                val items = Json.parseToJsonElement(page.itemsJson) as JsonArray
                for (item in items) {
                    assertEquals(
                        setOf("position", "chapter_key", "chapter_label", "chapter_number", "is_read"),
                        (item as JsonObject).keys,
                    )
                }
                assertFalse(page.itemsJson.contains("/twelve-five"))
                assertFalse(page.itemsJson.contains("/unknown"))
                assertFalse(page.itemsJson.contains("recorded_at"))
                // Fractional and extra (null) chapter numbers preserved.
                assertTrue(page.itemsJson.contains("12.5"))
                assertTrue(page.itemsJson.contains("\"chapter_number\":null"))
                assertTrue(page.itemsJson.contains("\"Extra Special\""))
                // Verify exact contract #264 manifest digest matches page rows.
                val lines = listOf(
                    Triple(0, Triple(miauboxdChapterKey(8, "/work", "/three"), true, 3.0), "Capítulo 3"),
                    Triple(1, Triple(miauboxdChapterKey(8, "/work", "/twelve-five"), false, 12.5), "Capítulo 12.5"),
                    Triple(2, Triple(miauboxdChapterKey(8, "/work", "/unknown"), false, null), "Extra Special"),
                ).map { (pos, meta, label) ->
                    miauboxdCatalogDigestLine(pos, meta.first, meta.second, meta.third, label)
                }
                assertEquals(miauboxdCatalogManifestDigest(lines), sync.manifestDigest)

                // Once catalog is marked done, the fenced completion event becomes visible.
                store.markCatalogBegun(sync)
                store.acknowledgeCatalogPage(page)
                store.markCatalogDone(sync)
                val event = checkNotNull(store.next(OWNER))
                assertEquals("Capítulo 12.5", event.chapterLabel)
                assertEquals(12.5, event.chapterNumber)
            }
        }
    }

    @Test
    fun `normal catalog refresh queues only changed linked work and survives restart`() {
        lateinit var latest: MiauboxdCatalogSync
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            val handler = AndroidDatabaseHandler(driver.database(), driver)
            val store = MiauboxdMonitorStore(handler)
            runBlocking {
                val workKey = "b".repeat(64)
                assertTrue(store.bind(1, 8, "/work", OWNER, workKey, LINK))
                val initial = checkNotNull(store.nextCatalog(OWNER))
                val initialPage = checkNotNull(store.nextCatalogPage(initial))
                store.markCatalogBegun(initial)
                store.acknowledgeCatalogPage(initialPage)
                store.markCatalogDone(initial)
                assertFalse(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                assertNull(store.nextCatalog(OWNER))

                driver.exec(
                    """
                    INSERT INTO chapters(_id, manga_id, url, name, read, bookmark, last_page_read, chapter_number,
                        source_order, date_fetch, date_upload)
                    VALUES (5, 1, '/new-private-locator', 'Capítulo 16', 0, 0, 0, 16, 0, 10, 9),
                           (6, 2, '/unlinked-private-locator', 'Obra não vinculada', 0, 0, 0, 18, 0, 10, 9)
                    """.trimIndent(),
                )
                assertTrue(store.hasActiveLocalLink(1, 8, "/work"))
                assertFalse(store.hasActiveLocalLink(2, 9, "/work"))
                assertFalse(store.hasActiveLocalLink(1, 8, "/different"))
                assertFalse(store.refreshCatalog(2, OWNER, 9, "/work", LINK))
                assertFalse(store.refreshCatalog(1, "other", 8, "/work", LINK))
                assertFalse(store.refreshCatalog(1, OWNER, 9, "/work", LINK))
                assertFalse(store.refreshCatalog(1, OWNER, 8, "/different", LINK))
                assertFalse(store.refreshCatalog(1, OWNER, 8, "/work", "old-link"))
                assertNull(store.nextCatalog(OWNER))
                assertTrue(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                val firstRefresh = checkNotNull(store.nextCatalog(OWNER))
                assertEquals(4L, firstRefresh.totalChapters)
                assertFalse(firstRefresh.batchId == initial.batchId)
                val firstRefreshPage = checkNotNull(store.nextCatalogPage(firstRefresh))
                val items = Json.parseToJsonElement(firstRefreshPage.itemsJson) as JsonArray
                val first = items.first() as JsonObject
                assertEquals(JsonPrimitive("Capítulo 16"), first["chapter_label"])
                assertEquals(JsonPrimitive(false), first["is_read"])
                assertFalse(firstRefreshPage.itemsJson.contains("private-locator"))
                assertFalse(firstRefreshPage.itemsJson.contains("Obra não vinculada"))
                assertFalse(firstRefreshPage.itemsJson.contains("recorded_at"))
                // Unchanged pending catalog can be scheduled again, but never gets a new batch.
                assertTrue(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                assertEquals(firstRefresh, store.nextCatalog(OWNER))

                store.markCatalogBegun(firstRefresh)
                // A real chapter completion stays behind the pending catalog fence.
                val chapters = ChapterRepositoryImpl(handler, { block -> block(OWNER) }, {})
                chapters.update(ChapterUpdate(5, read = true, lastPageRead = 17, userCompletedChapter = true))
                assertNull(store.next(OWNER))
                driver.exec("UPDATE chapters SET name='Capítulo 16 revisado' WHERE _id=5")
                assertTrue(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                latest = checkNotNull(store.nextCatalog(OWNER))
                assertFalse(latest.batchId == firstRefresh.batchId)
                // Delayed acknowledgement for a superseded batch must not drop new pages or unblock receipts.
                store.acknowledgeCatalogPage(firstRefreshPage)
                store.markCatalogDone(firstRefresh)
                assertEquals(latest, store.nextCatalog(OWNER))
                assertNull(store.next(OWNER))
                assertTrue(checkNotNull(store.nextCatalogPage(latest)).itemsJson.contains("Capítulo 16 revisado"))
            }
        }
        open().use { driver ->
            val store = MiauboxdMonitorStore(AndroidDatabaseHandler(driver.database(), driver))
            runBlocking {
                assertEquals(latest, store.nextCatalog(OWNER))
                assertTrue(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                assertEquals(latest, store.nextCatalog(OWNER))
                store.markCatalogBegun(latest)
                store.acknowledgeCatalogPage(checkNotNull(store.nextCatalogPage(latest)))
                store.markCatalogDone(latest)
                assertFalse(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                assertEquals(16.0, checkNotNull(store.next(OWNER)).chapterNumber)
                assertTrue(store.stop(1, OWNER, 8, "/work", LINK))
                assertFalse(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                assertNull(store.nextCatalog(OWNER))
                assertNull(store.next(OWNER))
                val newLink = UUID.randomUUID().toString()
                assertTrue(store.bind(1, 8, "/work", OWNER, "b".repeat(64), newLink))
                assertFalse(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                assertEquals(newLink, checkNotNull(store.nextCatalog(OWNER)).linkId)
            }
            // The monitor never modifies local history or reading state.
            assertEquals(1L, driver.count("SELECT COUNT(*) FROM chapters WHERE _id=5 AND read=1 AND last_page_read=17"))
            assertEquals(1L, driver.count("SELECT COUNT(*) FROM chapters WHERE _id=6 AND read=0"))
        }
    }

    @Test
    fun `refreshed catalog keeps ordered pages when CAS rebases the batch`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            val store = MiauboxdMonitorStore(AndroidDatabaseHandler(driver.database(), driver))
            runBlocking {
                assertTrue(store.bind(1, 8, "/work", OWNER, "b".repeat(64), LINK))
                val initial = checkNotNull(store.nextCatalog(OWNER))
                store.markCatalogDone(initial)
                driver.exec(
                    """
                    WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<99)
                    INSERT INTO chapters(_id, manga_id, url, name, read, bookmark, last_page_read, chapter_number,
                        source_order, date_fetch, date_upload)
                    SELECT n+100, 1, '/source-'||n, 'Novo '||n, 0, 0, 0, n+20, n+10, 0, 0 FROM seq
                    """.trimIndent(),
                )
                assertTrue(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
                val refresh = checkNotNull(store.nextCatalog(OWNER))
                assertEquals(102L, refresh.totalChapters)
                assertEquals(2L, refresh.pageCount)
                val oldPage = checkNotNull(store.nextCatalogPage(refresh))
                val newBatchId = store.resetCatalogBatch(refresh, 5)
                val rebased = checkNotNull(store.nextCatalog(OWNER))
                assertEquals(newBatchId, rebased.batchId)
                assertEquals(5L, rebased.expectedRevision)
                assertEquals(refresh.manifestDigest, rebased.manifestDigest)
                store.acknowledgeCatalogPage(oldPage)
                val firstPage = checkNotNull(store.nextCatalogPage(rebased))
                assertEquals(0L, firstPage.pageIndex)
                assertEquals(oldPage.itemsJson, firstPage.itemsJson)
                store.markCatalogBegun(rebased)
                store.acknowledgeCatalogPage(firstPage)
                val secondPage = checkNotNull(store.nextCatalogPage(rebased))
                assertEquals(1L, secondPage.pageIndex)
                val items = Json.parseToJsonElement(secondPage.itemsJson) as JsonArray
                assertEquals(2, items.size)
                assertEquals(JsonPrimitive(100), (items[0] as JsonObject)["position"])
                assertEquals(JsonPrimitive(101), (items[1] as JsonObject)["position"])
                store.acknowledgeCatalogPage(secondPage)
                assertNull(store.nextCatalogPage(rebased))
                store.markCatalogDone(rebased)
                assertFalse(store.refreshCatalog(1, OWNER, 8, "/work", LINK))
            }
        }
    }

    @Test
    fun `local monitor progress reads only exact link and not post-link receipt count`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            driver.exec("UPDATE chapters SET read = 1 WHERE _id IN (2, 3, 4)")
            driver.exec("UPDATE chapters SET chapter_number = -1, name = 'Capítulo 999' WHERE _id = 3")
            driver.exec("UPDATE chapters SET chapter_number = 1000 WHERE _id = 4")
            val handler = AndroidDatabaseHandler(driver.database(), driver)
            val store = MiauboxdMonitorStore(handler)
            runBlocking {
                val key = "e".repeat(64)
                assertTrue(store.bind(1, 8, "/work", OWNER, key, LINK))
                assertEquals(
                    MiauboxdLocalProgress(12.5, true, "pending", false),
                    store.localProgress(1, OWNER, 8, "/work", LINK),
                )
                assertNull(store.localProgress(1, "other", 8, "/work", LINK))
                assertNull(store.localProgress(1, OWNER, 9, "/work", LINK))
                assertNull(store.localProgress(1, OWNER, 8, "/other", LINK))
                assertNull(store.localProgress(1, OWNER, 8, "/work", "stale-link"))
                assertNull(store.localProgress(2, OWNER, 9, "/work", LINK))
                assertNull(store.next(OWNER))
                val catalog = checkNotNull(store.nextCatalog(OWNER))
                assertEquals(3L, catalog.totalChapters)
                store.markCatalogBegun(catalog)
                store.acknowledgeCatalogPage(checkNotNull(store.nextCatalogPage(catalog)))
                store.markCatalogDone(catalog)
                // Staging pages were removed, yet the known local chapter remains
                // 12.5 even though no new chapter receipt has ever been queued.
                assertNull(store.nextCatalogPage(catalog))
                assertNull(store.next(OWNER))
                assertEquals(
                    MiauboxdLocalProgress(12.5, true, "done", false),
                    store.localProgress(1, OWNER, 8, "/work", LINK),
                )
                val chapters = ChapterRepositoryImpl(handler, { block -> block(OWNER) }, {})
                chapters.update(ChapterUpdate(1, read = true, userCompletedChapter = true))
                assertEquals(
                    MiauboxdLocalProgress(12.5, true, "done", true),
                    store.localProgress(1, OWNER, 8, "/work", LINK),
                )
                store.acknowledge(checkNotNull(store.next(OWNER)))
                assertEquals(
                    MiauboxdLocalProgress(12.5, true, "done", false),
                    store.localProgress(1, OWNER, 8, "/work", LINK),
                )
                assertTrue(store.stop(1, OWNER, 8, "/work", LINK))
                assertNull(store.localProgress(1, OWNER, 8, "/work", LINK))
                val rebound = "33333333-3333-4333-8333-333333333333"
                assertTrue(store.bind(1, 8, "/work", OWNER, key, rebound))
                assertNull(store.localProgress(1, OWNER, 8, "/work", LINK))
                assertEquals(
                    MiauboxdLocalProgress(12.5, true, "pending", false),
                    store.localProgress(1, OWNER, 8, "/work", rebound),
                )
            }
        }
    }

    @Test
    fun `read-only progress preserves unknown number and duplicate chapter variants`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("DELETE FROM miauboxd_confirmed_link")
            driver.exec("UPDATE chapters SET read = 1, chapter_number = -1, name = 'Capítulo 999' WHERE _id = 1")
            val handler = AndroidDatabaseHandler(driver.database(), driver)
            val store = MiauboxdMonitorStore(handler)
            runBlocking {
                assertTrue(store.bind(1, 8, "/work", OWNER, "f".repeat(64), LINK))
                assertEquals(
                    MiauboxdLocalProgress(null, true, "pending", false),
                    store.localProgress(1, OWNER, 8, "/work", LINK),
                )
                // Distinct source variants may carry the same recognized chapter
                // number; they remain distinct catalog items, not extra progress.
                driver.exec("UPDATE chapters SET read = 1, chapter_number = 45.5 WHERE _id IN (2, 3)")
                assertEquals(
                    MiauboxdLocalProgress(45.5, true, "pending", false),
                    store.localProgress(1, OWNER, 8, "/work", LINK),
                )
                assertEquals(3L, checkNotNull(store.nextCatalog(OWNER)).totalChapters)
                assertNull(store.next(OWNER))
            }
        }
    }

    @Test
    fun `delete, unfavorite and locator change enqueue retirement tombstones surviving manga removal`() {
        val mutations = listOf(
            "delete" to "DELETE FROM mangas WHERE _id = 1",
            "unfavorite" to "UPDATE mangas SET favorite = 0 WHERE _id = 1",
            "url" to "UPDATE mangas SET url = '/moved' WHERE _id = 1",
            "source" to "UPDATE mangas SET source = 9 WHERE _id = 1",
        )
        for ((name, mutation) in mutations) {
            open(create = true, name = "$name.db").use { driver ->
                driver.seed()
                val db = driver.database()
                val store = MiauboxdMonitorStore(AndroidDatabaseHandler(db, driver))
                runBlocking {
                    fixtureRepository(db, driver).update(ChapterUpdate(1, read = true, userCompletedChapter = true))
                    assertEquals(LINK, checkNotNull(store.next(OWNER)).linkId)

                    driver.exec(mutation)
                    assertEquals(MiauboxdLinkRetire(OWNER, LINK), store.nextRetire(OWNER))
                    assertNull(store.nextRetire("other"))
                    assertNull(store.next(OWNER))
                    assertNull(store.link(1, OWNER, 8, "/work"))
                    assertNull(store.link(1, OWNER, 8, "/moved"))
                    assertNull(store.link(1, OWNER, 9, "/work"))
                    assertEquals(listOf(1L to 0L), retainedEvents("$name.db"))
                }
            }
        }
    }

    @Test
    fun `restart preserves completion order, stable IDs and local progress`() {
        val sent = mutableListOf<MiauboxdChapterEvent>()
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                val chapters = fixtureRepository(db, driver)
                // Complete a higher-numbered chapter before going back for a lower one.
                chapters.update(ChapterUpdate(2, read = true, lastPageRead = 40, userCompletedChapter = true))
                chapters.update(ChapterUpdate(1, read = true, lastPageRead = 20, userCompletedChapter = true))
                // A read flag from a non-user origin must stay local.
                chapters.update(ChapterUpdate(3, read = true))
            }
        }

        open().use { driver ->
            val db = driver.database()
            val receive: (MiauboxdChapterEvent) -> Boolean = { sent.add(it) }
            assertTrue(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, receive))
            assertTrue(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, receive))
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, receive))
            assertEquals(listOf("Capítulo 12.5", "Capítulo 3"), sent.map { it.chapterLabel })
            assertEquals(listOf(12.5, 3.0), sent.map { it.chapterNumber })
            assertEquals(2, sent.map { UUID.fromString(it.eventId) }.toSet().size)
            assertTrue(sent.all { it.ownerId == OWNER && it.linkId == LINK && it.editionKey == EDITION })
            assertTrue(sent.all { it.chapterKey.matches(Regex("[0-9a-f]{64}")) })
            runBlocking {
                val chapters = fixtureRepository(db, driver)
                val advanced = checkNotNull(chapters.getChapterById(2))
                assertTrue(advanced.read)
                assertEquals(40L, advanced.lastPageRead)
            }
        }
    }

    @Test
    fun `captured chapter number is immutable and unknown or legacy numbers remain absent`() {
        open(create = true).use { driver ->
            driver.seed()
            driver.exec("UPDATE chapters SET chapter_number = -1, name = 'Capítulo 999' WHERE _id = 3")
            val db = driver.database()
            runBlocking {
                val chapters = fixtureRepository(db, driver)
                chapters.update(ChapterUpdate(2, read = true, userCompletedChapter = true))
                chapters.update(ChapterUpdate(3, read = true, userCompletedChapter = true))
                // A changed catalog number must not mutate the already queued event.
                driver.exec("UPDATE chapters SET chapter_number = 99 WHERE _id IN (2, 3)")
                // The pre-migration insert omitted the column entirely.
                driver.exec(
                    "INSERT INTO miauboxd_chapter_event(event_id, owner_id, link_id, edition_key, consent_epoch, chapter_key, chapter_label) " +
                        "VALUES ('legacy', '$OWNER', '$LINK', '$EDITION', 1, 'legacy-key', 'Capítulo 777')",
                )
            }
        }
        open().use { driver ->
            val db = driver.database()
            val events = mutableListOf<MiauboxdChapterEvent>()
            repeat(3) {
                assertTrue(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION) { events.add(it) })
            }
            assertEquals(listOf(12.5, null, null), events.map { it.chapterNumber })
            assertEquals(listOf("Capítulo 12.5", "Capítulo 999", "Capítulo 777"), events.map { it.chapterLabel })
        }
    }

    @Test
    fun `lost receipt retries the same event and a reread never queues it twice`() {
        val receipts = mutableMapOf<String, MiauboxdChapterEvent>()
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                val chapters = fixtureRepository(db, driver)
                chapters.update(ChapterUpdate(1, read = true, userCompletedChapter = true))
                chapters.update(ChapterUpdate(2, read = true, userCompletedChapter = true))
            }
            assertFalse(
                db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION) { event ->
                    receipts[event.eventId] = event
                    false // Receiver applied the event, but the receipt never arrived.
                },
            )
        }

        open().use { driver ->
            val db = driver.database()
            assertTrue(
                db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION) { replay ->
                    assertEquals(receipts.values.single(), replay)
                    true
                },
            )
            runBlocking {
                val chapters = fixtureRepository(db, driver)
                chapters.update(ChapterUpdate(1, read = false))
                chapters.update(ChapterUpdate(1, read = true, userCompletedChapter = true))
            }
            assertTrue(
                db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION) {
                    assertEquals("Capítulo 12.5", it.chapterLabel)
                    true
                },
            )
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, ::unexpectedDelivery))
        }
    }

    @Test
    fun `wrong account, edition or source cannot deliver or reuse events`() {
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                val chapters = fixtureRepository(db, driver)
                chapters.update(ChapterUpdate(1, read = true, userCompletedChapter = true))
                // A different local work has no confirmed link.
                chapters.update(ChapterUpdate(4, read = true, userCompletedChapter = true))
            }
            assertFalse(
                db.deliverNextSyntheticMiauboxdEvent(
                    { SESSION.copy(ownerId = "other") },
                    LINK,
                    EDITION,
                    ::unexpectedDelivery,
                ),
            )
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, "deluxe", ::unexpectedDelivery))
            driver.exec("UPDATE miauboxd_confirmed_link SET edition_key = 'deluxe'")
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, ::unexpectedDelivery))
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, "deluxe", ::unexpectedDelivery))
            driver.exec("UPDATE miauboxd_confirmed_link SET edition_key = '$EDITION'")
            driver.exec("UPDATE miauboxd_confirmed_link SET source_id = 7")
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, ::unexpectedDelivery))
            driver.exec("UPDATE miauboxd_confirmed_link SET source_id = 8")
            assertTrue(
                db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION) {
                    assertEquals("Capítulo 3", it.chapterLabel)
                    true
                },
            )
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, ::unexpectedDelivery))
        }
    }

    @Test
    fun `revocation survives restart and preserves pending events and progress`() {
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                val chapters = fixtureRepository(db, driver)
                chapters.update(ChapterUpdate(1, read = true, lastPageRead = 19, userCompletedChapter = true))
                db.miauboxd_chapter_outboxQueries.revoke(OWNER, LINK, EDITION, SESSION.consentEpoch)
                chapters.update(ChapterUpdate(2, read = true, lastPageRead = 23, userCompletedChapter = true))
            }
        }

        open().use { driver ->
            val db = driver.database()
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, ::unexpectedDelivery))
            runBlocking {
                val chapters = fixtureRepository(db, driver)
                val earlier = checkNotNull(chapters.getChapterById(1))
                val later = checkNotNull(chapters.getChapterById(2))
                assertTrue(earlier.read && later.read)
                assertEquals(19L, earlier.lastPageRead)
                assertEquals(23L, later.lastPageRead)
            }
            // Re-authorization advances the fixture epoch. Old pending rows stay
            // retained but require explicit reconciliation rather than replay.
            driver.exec("UPDATE miauboxd_confirmed_link SET revoked = 0, consent_epoch = 2 WHERE link_id = '$LINK'")
            val newSession = SESSION.copy(consentEpoch = 2, sessionId = "new-session")
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, ::unexpectedDelivery))
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ newSession }, LINK, EDITION, ::unexpectedDelivery))
            runBlocking {
                // Old session cannot queue this completion even after re-enable.
                fixtureRepository(db, driver).update(ChapterUpdate(3, read = true, userCompletedChapter = true))
                assertTrue(checkNotNull(fixtureRepository(db, driver).getChapterById(3)).read)
                assertEquals(listOf(1L to 0L), retainedEvents())
                val chapters = fixtureRepository(db, driver) { newSession }
                chapters.update(ChapterUpdate(3, read = false))
                chapters.update(ChapterUpdate(3, read = true, userCompletedChapter = true))
            }
            assertTrue(
                db.deliverNextSyntheticMiauboxdEvent({ newSession }, LINK, EDITION) {
                    assertEquals("Outro capítulo", it.chapterLabel)
                    assertEquals(2L, it.consentEpoch)
                    true
                },
            )
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ newSession }, LINK, EDITION, ::unexpectedDelivery))
            val retained = retainedEvents()
            assertEquals(listOf(1L to 0L, 2L to 1L), retained)
        }
    }

    @Test
    fun `migration 51 creates empty gated tables and preserves existing local reading`() {
        Files.copy(Path.of("src/main/sqldelight/28.db"), directory.resolve("outbox.db"))
        open().use { driver ->
            Database.Schema.migrate(driver, 28, 51)
            driver.seedChapters()
            driver.exec("INSERT INTO history(chapter_id, last_read, time_read) VALUES (1, 123, 45)")
            val before = driver.database()
            runBlocking {
                ChapterRepositoryImpl(AndroidDatabaseHandler(before, driver))
                    .update(ChapterUpdate(1, read = true, lastPageRead = 17))
            }
            Database.Schema.migrate(driver, 51, Database.Schema.version)
            val after = driver.database()
            runBlocking {
                val normal = ChapterRepositoryImpl(AndroidDatabaseHandler(after, driver))
                val old = checkNotNull(normal.getChapterById(1))
                assertTrue(old.read)
                assertEquals(17L, old.lastPageRead)
                normal.update(ChapterUpdate(2, read = true, lastPageRead = 18, userCompletedChapter = true))
                assertTrue(checkNotNull(normal.getChapterById(2)).read)
            }
            assertEquals(
                1L,
                driver.count(
                    "SELECT COUNT(*) FROM history WHERE chapter_id = 1 AND last_read = 123 AND time_read = 45",
                ),
            )
            assertEquals(0L, driver.count("SELECT COUNT(*) FROM miauboxd_confirmed_link"))
            assertEquals(0L, driver.count("SELECT COUNT(*) FROM miauboxd_catalog_sync"))
            assertEquals(0L, driver.count("SELECT COUNT(*) FROM miauboxd_catalog_sync_page"))
            assertEquals(0L, driver.count("SELECT COUNT(*) FROM miauboxd_link_retire"))
            assertTrue(retainedEvents().isEmpty())
            assertFalse(after.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, ::unexpectedDelivery))
        }
    }

    @Test
    fun `default constructor logout and switched owner never capture completion`() {
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            var current: MiauboxdFixtureSession? = null
            runBlocking {
                val normal = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver))
                normal.update(ChapterUpdate(1, read = true, lastPageRead = 7, userCompletedChapter = true))
                val fixture = fixtureRepository(db, driver) { current }
                fixture.update(ChapterUpdate(2, read = true, lastPageRead = 8, userCompletedChapter = true))
                current = SESSION.copy(ownerId = "another-owner")
                fixture.update(ChapterUpdate(3, read = true, lastPageRead = 9, userCompletedChapter = true))
                assertTrue(checkNotNull(normal.getChapterById(1)).read)
                assertTrue(checkNotNull(normal.getChapterById(2)).read)
                assertTrue(checkNotNull(normal.getChapterById(3)).read)
            }
            assertTrue(retainedEvents().isEmpty())
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, ::unexpectedDelivery))
        }
    }

    @Test
    fun `session changes before or during receipt leave original event pending`() {
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                fixtureRepository(db, driver).update(ChapterUpdate(1, read = true, userCompletedChapter = true))
            }
            var current: MiauboxdFixtureSession? = null
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ current }, LINK, EDITION, ::unexpectedDelivery))
            current = SESSION.copy(ownerId = "another-owner")
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ current }, LINK, EDITION, ::unexpectedDelivery))
            current = SESSION
            assertFalse(
                db.deliverNextSyntheticMiauboxdEvent({ current }, LINK, EDITION) {
                    current = SESSION.copy(sessionId = "changed-session")
                    true
                },
            )
            assertEquals(listOf(1L to 0L), retainedEvents())
            current = SESSION
            assertTrue(db.deliverNextSyntheticMiauboxdEvent({ current }, LINK, EDITION) { true })
            assertEquals(listOf(1L to 1L), retainedEvents())
        }
    }

    @Test
    fun `wire fixture uses explicit receipt selection and exact chapter replay`() {
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            val scope = WireFixtureScope(SESSION, EDITION, 11, 12, 13)
            var current: WireFixtureScope? = scope
            val workKey = "a".repeat(64)
            val receipt = "b".repeat(64)
            val calls = mutableListOf<String>()
            val applied = linkedMapOf<Pair<String, String>, String>()
            var loseReceipt = true
            var mutateAfterCommit: WireFixtureScope? = null
            val adapter = WireFixtureAdapter(scope, { current }) { route, body ->
                calls.add(route)
                when (route) {
                    "miauboxd_miauyomi_match_v2" -> {
                        assertEquals(
                            wire(
                                "p_work_key" to JsonPrimitive(workKey),
                                "p_title" to JsonPrimitive("Fixture"),
                                "p_limit" to JsonPrimitive(5),
                            ),
                            body,
                        )
                        JsonArray(
                            listOf(
                                wire(
                                    "record_id" to JsonPrimitive("record"),
                                    "more_candidates" to JsonPrimitive(false),
                                    "selection_receipt" to JsonPrimitive(receipt),
                                    "receipt_expires_at" to JsonPrimitive("1970-01-01T00:05:00Z"),
                                ),
                            ),
                        )
                    }
                    "miauboxd_miauyomi_confirm_link_v2" -> {
                        assertEquals(
                            wire("p_receipt" to JsonPrimitive(receipt), "p_work_key" to JsonPrimitive(workKey)),
                            body,
                        )
                        JsonPrimitive(LINK)
                    }
                    "miauboxd_miauyomi_record_chapter_v1" -> {
                        assertEquals(setOf("p_link_id", "p_chapter_key", "p_chapter_label", "p_chapter_number"), body.keys)
                        val expectedNumber = if (body.string("p_chapter_label") == "Capítulo 3") 3.0 else 12.5
                        assertEquals(JsonPrimitive(expectedNumber), body["p_chapter_number"])
                        val key = body.string("p_chapter_key")!!
                        assertTrue(key.matches(Regex("[0-9a-f]{64}")))
                        val label = body.string("p_chapter_label")!!
                        val linkId = body.string("p_link_id")!!
                        assertEquals(LINK, linkId)
                        applied.putIfAbsent(linkId to key, label)
                        if (loseReceipt) {
                            loseReceipt = false
                            null
                        } else {
                            mutateAfterCommit?.let { current = it }
                            JsonPrimitive(true)
                        }
                    }
                    "miauboxd_miauyomi_read_link_v1" -> {
                        assertEquals(wire("p_link_id" to JsonPrimitive(LINK)), body)
                        wire("linked_chapter_reads" to JsonPrimitive(applied.size))
                    }
                    else -> error("Unexpected synthetic route")
                }
            }

            assertFalse(adapter.confirm("record", 0))
            assertEquals(emptyList<String>(), calls)
            assertEquals(listOf("record"), adapter.match(workKey, "Fixture", 0))
            assertFalse(adapter.confirm("wrong record", 0))
            assertTrue(adapter.confirm("record", 0))
            assertEquals(
                listOf("miauboxd_miauyomi_match_v2", "miauboxd_miauyomi_confirm_link_v2"),
                calls,
            )
            runBlocking {
                fixtureRepository(db, driver).update(ChapterUpdate(1, read = true, userCompletedChapter = true))
            }
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, adapter::receive))
            assertEquals(listOf(1L to 0L), retainedEvents())
            assertEquals(1, applied.size)
            assertTrue(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, adapter::receive))
            assertEquals(listOf(1L to 1L), retainedEvents())
            assertEquals(1, applied.size)
            assertEquals(1, checkNotNull(adapter.readLinkedCount()))

            runBlocking {
                fixtureRepository(db, driver).update(ChapterUpdate(2, read = true, userCompletedChapter = true))
            }
            val before = calls.size
            for (changed in listOf(
                scope.copy(session = SESSION.copy(ownerId = "another-owner")),
                scope.copy(session = SESSION.copy(sessionId = "another-session")),
                scope.copy(matchEpoch = 14),
                scope.copy(progressEpoch = 15),
                scope.copy(editionGeneration = 16),
                scope.copy(editionKey = "another-edition"),
                null,
            )) {
                current = changed
                assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, adapter::receive))
                assertNull(adapter.readLinkedCount())
            }
            assertEquals(before, calls.size)
            // Only this in-memory fixture restores its original authority. A real
            // revoked epoch cannot be restored. A late reply must still be ignored.
            current = scope
            mutateAfterCommit = scope.copy(progressEpoch = 17)
            assertFalse(db.deliverNextSyntheticMiauboxdEvent({ SESSION }, LINK, EDITION, adapter::receive))
            assertEquals(listOf(1L to 1L, 1L to 0L), retainedEvents())
            assertEquals(2, applied.size)
            assertNull(adapter.readLinkedCount())
        }
    }

    @Test
    fun `selection fixture fails closed on missing authority, truncation and expired receipt`() {
        val scope = WireFixtureScope(SESSION, EDITION, 11, 12, 13)
        var current: WireFixtureScope? = null
        var truncated = false
        var calls = 0
        val adapter = WireFixtureAdapter(scope, { current }) { route, _ ->
            calls++
            check(route == "miauboxd_miauyomi_match_v2")
            JsonArray(
                listOf(
                    wire(
                        "record_id" to JsonPrimitive("record"),
                        "more_candidates" to JsonPrimitive(truncated),
                        "selection_receipt" to JsonPrimitive("b".repeat(64)),
                        "receipt_expires_at" to JsonPrimitive("1970-01-01T00:05:00Z"),
                    ),
                ),
            )
        }
        val key = "a".repeat(64)
        assertTrue(adapter.match(key, "Fixture", 0).isEmpty())
        assertEquals(0, calls)
        current = scope
        truncated = true
        assertTrue(adapter.match(key, "Fixture", 0).isEmpty())
        assertFalse(adapter.confirm("record", 0))
        truncated = false
        assertTrue(adapter.match(key, "Fixture", 300).isEmpty())
        assertEquals(listOf("record"), adapter.match(key, "Fixture", 0))
        assertFalse(adapter.confirm("record", 300))
        current = scope.copy(matchEpoch = 14)
        assertFalse(adapter.confirm("record", 0))
        assertEquals(3, calls)
    }

    private fun fixtureRepository(
        db: Database,
        driver: JdbcSqliteDriver,
        session: () -> MiauboxdFixtureSession? = { SESSION },
    ) = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver), session)

    private fun retainedEvents(name: String = "outbox.db"): List<Pair<Long, Long>> =
        DriverManager.getConnection("jdbc:sqlite:${directory.resolve(name)}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(
                    "SELECT consent_epoch, acknowledged FROM miauboxd_chapter_event ORDER BY sequence",
                ).use { rows ->
                    buildList {
                        while (rows.next()) add(rows.getLong(1) to rows.getLong(2))
                    }
                }
            }
        }

    private fun unexpectedDelivery(event: MiauboxdChapterEvent): Nothing =
        error("Synthetic delivery should have been blocked for ${event.eventId}")

    private fun open(create: Boolean = false, name: String = "outbox.db"): JdbcSqliteDriver {
        val properties = Properties().apply { setProperty("foreign_keys", "true") }
        return JdbcSqliteDriver("jdbc:sqlite:${directory.resolve(name)}", properties).also {
            if (create) Database.Schema.create(it)
        }
    }

    private fun JdbcSqliteDriver.database() = Database(
        driver = this,
        historyAdapter = History.Adapter(last_readAdapter = DateColumnAdapter),
        mangasAdapter = Mangas.Adapter(
            genreAdapter = StringListColumnAdapter,
            update_strategyAdapter = UpdateStrategyColumnAdapter,
            memoAdapter = MemoColumnAdapter,
        ),
        chaptersAdapter = Chapters.Adapter(memoAdapter = MemoColumnAdapter),
    )

    private fun JdbcSqliteDriver.seedChapters() {
        exec(
            """
            INSERT INTO mangas(_id, source, url, title, status, favorite, initialized, viewer, chapter_flags,
                cover_last_modified, date_added)
            VALUES (1, 8, '/work', 'Fixture', 0, 1, 1, 0, 0, 0, 0),
                   (2, 9, '/work', 'Different work', 0, 1, 1, 0, 0, 0, 0)
            """.trimIndent(),
        )
        exec(
            """
            INSERT INTO chapters(_id, manga_id, url, name, read, bookmark, last_page_read, chapter_number,
                source_order, date_fetch, date_upload)
            VALUES (1, 1, '/three', 'Capítulo 3', 0, 0, 0, 3, 1, 0, 0),
                   (2, 1, '/twelve', 'Capítulo 12.5', 0, 0, 0, 12.5, 2, 0, 0),
                   (3, 1, '/other', 'Outro capítulo', 0, 0, 0, 15, 3, 0, 0),
                   (4, 2, '/three', 'Capítulo 3', 0, 0, 0, 3, 1, 0, 0)
            """.trimIndent(),
        )
    }

    private fun JdbcSqliteDriver.seed() {
        seedChapters()
        exec(
            """
            INSERT INTO miauboxd_confirmed_link(manga_id, source_id, work_locator, owner_id, link_id, edition_key, consent_epoch)
            VALUES (1, 8, '/work', '$OWNER', '$LINK', '$EDITION', 1)
            """.trimIndent(),
        )
    }

    private fun JdbcSqliteDriver.count(sql: String): Long =
        executeQuery(null, sql, { cursor ->
            check(cursor.next().value)
            QueryResult.Value(checkNotNull(cursor.getLong(0)))
        }, 0).value

    private fun JdbcSqliteDriver.exec(sql: String) {
        execute(null, sql, 0)
    }

    private companion object {
        const val OWNER = "10000000-0000-4000-8000-000000000001"
        const val LINK = "30000000-0000-4000-8000-000000000001"
        const val EDITION = "fixture-edition"
        val SESSION = MiauboxdFixtureSession(OWNER, "fixture-session", 1)
    }
}
// KMK <--

/**
 * Out-of-band authority supplied ONLY by this fixture. The real #240 wire
 * returns a receipt, UUID, Boolean and projection, not both consent epochs
 * or an edition generation. Never derive these fields from a receipt, title,
 * chapter count or account token. No production instance or persisted proof.
 */
private data class WireFixtureScope(
    val session: MiauboxdFixtureSession,
    val editionKey: String,
    val matchEpoch: Long,
    val progressEpoch: Long,
    val editionGeneration: Long,
)

private fun wire(vararg fields: Pair<String, JsonElement>): JsonObject = JsonObject(mapOf(*fields))

private fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private class WireFixtureAdapter(
    private val scope: WireFixtureScope,
    private val current: () -> WireFixtureScope?,
    private val rpc: (String, JsonObject) -> JsonElement?,
) {
    private data class Selection(val recordId: String, val receipt: String, val expiry: Long)

    private var selection = emptyList<Selection>()
    private var workKey: String? = null
    private var linkId: String? = null

    private fun valid() =
        current() == scope && scope.matchEpoch > 0 && scope.progressEpoch > 0 &&
            scope.editionGeneration > 0 && scope.session.consentEpoch > 0

    private fun call(route: String, body: JsonObject): JsonElement? {
        if (!valid()) return null
        val reply = rpc(route, body)
        return reply.takeIf { valid() }
    }

    fun match(key: String, title: String, now: Long): List<String> {
        selection = emptyList()
        workKey = null
        linkId = null
        if (!key.matches(Regex("[0-9a-f]{64}")) || title.length !in 3..256) return emptyList()
        val rows = call(
            "miauboxd_miauyomi_match_v2",
            wire("p_work_key" to JsonPrimitive(key), "p_title" to JsonPrimitive(title), "p_limit" to JsonPrimitive(5)),
        ) as? JsonArray ?: return emptyList()
        if (rows.size > 5) return emptyList()
        val candidates = rows.map { row ->
            val candidate = row as? JsonObject ?: return emptyList()
            if ((candidate["more_candidates"] as? JsonPrimitive)?.booleanOrNull != false) return emptyList()
            val recordId = candidate.string("record_id")?.takeIf { it.isNotBlank() } ?: return emptyList()
            val receipt = candidate.string("selection_receipt")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
                ?: return emptyList()
            val expiresAt = candidate.string("receipt_expires_at") ?: return emptyList()
            val expiry = runCatching { Instant.parse(expiresAt).epochSecond }.getOrNull() ?: return emptyList()
            if (expiry <= now || expiry - now > 300) return emptyList()
            Selection(recordId, receipt, expiry)
        }
        if (candidates.map { it.recordId }.toSet().size != candidates.size) return emptyList()
        workKey = key
        selection = candidates
        return candidates.map { it.recordId }
    }

    fun confirm(recordId: String, now: Long): Boolean {
        val chosen = selection.singleOrNull { it.recordId == recordId && it.expiry > now } ?: return false
        val key = workKey ?: return false
        val reply = call(
            "miauboxd_miauyomi_confirm_link_v2",
            wire("p_receipt" to JsonPrimitive(chosen.receipt), "p_work_key" to JsonPrimitive(key)),
        ) as? JsonPrimitive ?: return false
        val confirmed = reply.takeIf { it.isString }?.contentOrNull ?: return false
        if (runCatching { UUID.fromString(confirmed).toString() }.getOrNull() != confirmed) return false
        linkId = confirmed
        selection = emptyList()
        workKey = null
        return true
    }

    fun receive(event: MiauboxdChapterEvent): Boolean {
        if (event.ownerId != scope.session.ownerId || event.consentEpoch != scope.session.consentEpoch ||
            event.linkId != linkId || event.editionKey != scope.editionKey ||
            !event.chapterKey.matches(Regex("[0-9a-f]{64}"))
        ) {
            return false
        }
        val reply = call(
            "miauboxd_miauyomi_record_chapter_v1",
            JsonObject(
                buildMap {
                    put("p_link_id", JsonPrimitive(event.linkId))
                    put("p_chapter_key", JsonPrimitive(event.chapterKey))
                    put("p_chapter_label", JsonPrimitive(event.chapterLabel))
                    event.chapterNumber?.let { put("p_chapter_number", JsonPrimitive(it)) }
                },
            ),
        ) as? JsonPrimitive
        return reply != null && !reply.isString && reply.booleanOrNull == true
    }

    fun readLinkedCount(): Int? {
        val confirmed = linkId ?: return null
        val reply = call(
            "miauboxd_miauyomi_read_link_v1",
            wire("p_link_id" to JsonPrimitive(confirmed)),
        ) as? JsonObject ?: return null
        val count = reply["linked_chapter_reads"] as? JsonPrimitive ?: return null
        return count.takeUnless { it.isString }?.contentOrNull?.toIntOrNull()?.takeIf { it in 0..100000 }
    }
}
