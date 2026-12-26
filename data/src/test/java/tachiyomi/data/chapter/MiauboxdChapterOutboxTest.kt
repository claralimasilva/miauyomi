package tachiyomi.data.chapter

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import java.nio.file.Path
import java.util.UUID

// KMK -->
class MiauboxdChapterOutboxTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `restart preserves completion order, stable IDs and local progress`() {
        val sent = mutableListOf<MiauboxdChapterEvent>()
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                val chapters = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver))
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
            assertTrue(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, receive))
            assertTrue(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, receive))
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, receive))
            assertEquals(listOf("Capítulo 12.5", "Capítulo 3"), sent.map { it.chapterLabel })
            assertEquals(2, sent.map { UUID.fromString(it.eventId) }.toSet().size)
            assertTrue(sent.all { it.ownerId == OWNER && it.linkId == LINK && it.editionKey == EDITION })
            assertTrue(sent.all { it.chapterKey.matches(Regex("[0-9a-f]{64}")) })
            runBlocking {
                val chapters = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver))
                val advanced = checkNotNull(chapters.getChapterById(2))
                assertTrue(advanced.read)
                assertEquals(40L, advanced.lastPageRead)
            }
        }
    }

    @Test
    fun `lost receipt retries the same event and a reread never queues it twice`() {
        val receipts = mutableMapOf<String, MiauboxdChapterEvent>()
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                val chapters = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver))
                chapters.update(ChapterUpdate(1, read = true, userCompletedChapter = true))
                chapters.update(ChapterUpdate(2, read = true, userCompletedChapter = true))
            }
            assertFalse(
                db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION) { event ->
                    receipts[event.eventId] = event
                    false // Receiver applied the event, but the receipt never arrived.
                },
            )
        }

        open().use { driver ->
            val db = driver.database()
            assertTrue(
                db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION) { replay ->
                    assertEquals(receipts.values.single(), replay)
                    true
                },
            )
            runBlocking {
                val chapters = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver))
                chapters.update(ChapterUpdate(1, read = false))
                chapters.update(ChapterUpdate(1, read = true, userCompletedChapter = true))
            }
            assertTrue(
                db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION) {
                    assertEquals("Capítulo 12.5", it.chapterLabel)
                    true
                },
            )
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, ::unexpectedDelivery))
        }
    }

    @Test
    fun `wrong account, edition or source cannot deliver or reuse events`() {
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                val chapters = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver))
                chapters.update(ChapterUpdate(1, read = true, userCompletedChapter = true))
                // A different local work has no confirmed link.
                chapters.update(ChapterUpdate(4, read = true, userCompletedChapter = true))
            }
            assertFalse(db.deliverNextSyntheticMiauboxdEvent("other", LINK, EDITION, ::unexpectedDelivery))
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, "deluxe", ::unexpectedDelivery))
            driver.exec("UPDATE miauboxd_confirmed_link SET edition_key = 'deluxe'")
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, ::unexpectedDelivery))
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, "deluxe", ::unexpectedDelivery))
            driver.exec("UPDATE miauboxd_confirmed_link SET edition_key = '$EDITION'")
            driver.exec("UPDATE mangas SET source = 9 WHERE _id = 1")
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, ::unexpectedDelivery))
            driver.exec("UPDATE mangas SET source = 8 WHERE _id = 1")
            assertTrue(
                db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION) {
                    assertEquals("Capítulo 3", it.chapterLabel)
                    true
                },
            )
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, ::unexpectedDelivery))
        }
    }

    @Test
    fun `revocation survives restart and preserves pending events and progress`() {
        open(create = true).use { driver ->
            driver.seed()
            val db = driver.database()
            runBlocking {
                val chapters = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver))
                chapters.update(ChapterUpdate(1, read = true, lastPageRead = 19, userCompletedChapter = true))
                db.miauboxd_chapter_outboxQueries.revoke(OWNER, LINK, EDITION)
                chapters.update(ChapterUpdate(2, read = true, lastPageRead = 23, userCompletedChapter = true))
            }
        }

        open().use { driver ->
            val db = driver.database()
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, ::unexpectedDelivery))
            runBlocking {
                val chapters = ChapterRepositoryImpl(AndroidDatabaseHandler(db, driver))
                val earlier = checkNotNull(chapters.getChapterById(1))
                val later = checkNotNull(chapters.getChapterById(2))
                assertTrue(earlier.read && later.read)
                assertEquals(19L, earlier.lastPageRead)
                assertEquals(23L, later.lastPageRead)
            }
            // Explicit authorization of the same fixture link releases only the original event.
            driver.exec("UPDATE miauboxd_confirmed_link SET revoked = 0 WHERE link_id = '$LINK'")
            assertTrue(
                db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION) {
                    assertEquals("Capítulo 3", it.chapterLabel)
                    true
                },
            )
            assertFalse(db.deliverNextSyntheticMiauboxdEvent(OWNER, LINK, EDITION, ::unexpectedDelivery))
        }
    }

    private fun unexpectedDelivery(event: MiauboxdChapterEvent): Nothing =
        error("Synthetic delivery should have been blocked for ${event.eventId}")

    private fun open(create: Boolean = false): JdbcSqliteDriver =
        JdbcSqliteDriver("jdbc:sqlite:${directory.resolve("outbox.db")}").also {
            if (create) Database.Schema.create(it)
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

    private fun JdbcSqliteDriver.seed() {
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
        exec(
            """
            INSERT INTO miauboxd_confirmed_link(manga_id, source_id, work_locator, owner_id, link_id, edition_key)
            VALUES (1, 8, '/work', '$OWNER', '$LINK', '$EDITION')
            """.trimIndent(),
        )
    }

    private fun JdbcSqliteDriver.exec(sql: String) {
        execute(null, sql, 0)
    }

    private companion object {
        const val OWNER = "10000000-0000-4000-8000-000000000001"
        const val LINK = "30000000-0000-4000-8000-000000000001"
        const val EDITION = "fixture-edition"
    }
}
// KMK <--
