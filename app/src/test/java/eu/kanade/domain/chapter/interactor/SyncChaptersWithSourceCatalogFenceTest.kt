package eu.kanade.domain.chapter.interactor

import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import java.security.MessageDigest

// KMK -->
class SyncChaptersWithSourceCatalogFenceTest {
    @Test
    fun `two real interactor instances cannot capture another source write mid-update`() = runBlocking<Unit> {
        withTimeout(5000) {
            val fixture = Fixture(11L)
            val first = async(start = CoroutineStart.UNDISPATCHED) {
                fixture.interactor().await(fixture.raw(2, 3), fixture.linked, fixture.source)
            }
            fixture.removed.await()
            fixture.rows.getValue(fixture.linked.id).isEmpty() shouldBe true
            val second = async(start = CoroutineStart.UNDISPATCHED) {
                fixture.interactor().await(fixture.raw(4, 5), fixture.linked, fixture.source)
            }
            // Even reaching prepare for this work must wait for the first write
            // and its monitor capture (the interactor is a factory).
            fixture.prepareCount shouldBe 1
            fixture.captures shouldBe emptyList<String>()
            fixture.interactor().await(fixture.raw(7), fixture.other, fixture.source)
            fixture.captures shouldBe emptyList<String>()

            fixture.continueWrite.complete(Unit)
            first.await()
            second.await()
            fixture.captures shouldBe listOf(fixture.digest(2, 3), fixture.digest(4, 5))
            fixture.interactor().await(fixture.raw(4, 5), fixture.linked, fixture.source)
            fixture.captures shouldBe listOf(fixture.digest(2, 3), fixture.digest(4, 5))
        }
    }

    @Test
    fun `cancel after removal never captures partial catalog and next real update recovers`() = runBlocking<Unit> {
        withTimeout(5000) {
            val fixture = Fixture(21L)
            val writer = launch(start = CoroutineStart.UNDISPATCHED) {
                fixture.interactor().await(fixture.raw(2, 3), fixture.linked, fixture.source)
            }
            fixture.removed.await()
            val next = async(start = CoroutineStart.UNDISPATCHED) {
                fixture.interactor().await(fixture.raw(4, 5), fixture.linked, fixture.source)
            }
            fixture.prepareCount shouldBe 1
            writer.cancelAndJoin()
            next.await()
            fixture.captures shouldBe listOf(fixture.digest(4, 5))
            fixture.rows.getValue(fixture.linked.id).map { it.chapterNumber } shouldBe listOf(4.0, 5.0)
        }
    }

    /**
     * Real source interactor with synthetic in-memory chapter writes. The
     * capture callback emulates the already-authorized linked scope and
     * records only changed complete catalogs; persisted
     * canonical digest/page behavior is covered by MiauboxdChapterOutboxTest.
     */
    private class Fixture(mangaId: Long) {
        val linked = Manga.create().copy(
            id = mangaId,
            source = 1234L,
            url = "/linked",
            ogTitle = "Fixture",
        )
        val other = linked.copy(id = mangaId + 1, url = "/other")
        val source = mockk<Source>(relaxed = true)
        val rows = mutableMapOf(
            linked.id to mutableListOf(
                Chapter.create().copy(id = 1, mangaId = linked.id, url = "/old", name = "Antigo", chapterNumber = 1.0),
            ),
            other.id to mutableListOf<Chapter>(),
        )
        val removed = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        val captures = mutableListOf<String>()
        var prepareCount = 0
        private var nextId = 10L

        private val repository = mockk<ChapterRepository>(relaxed = true) {
            coEvery { getChapterByMangaId(any(), any()) } coAnswers {
                rows.getValue(firstArg<Long>()).toList()
            }
            coEvery { removeChaptersWithIds(any()) } coAnswers {
                val ids = firstArg<List<Long>>().toSet()
                rows.values.forEach { list -> list.removeAll { it.id in ids } }
                if (1L in ids) {
                    removed.complete(Unit)
                    continueWrite.await()
                }
            }
            coEvery { addAll(any()) } coAnswers {
                firstArg<List<Chapter>>().map { it.copy(id = nextId++) }.also { added ->
                    added.forEach { rows.getValue(it.mangaId).add(it) }
                }
            }
        }

        private val preferences = mockk<LibraryPreferences>(relaxed = true) {
            every { markDuplicateReadChapterAsRead().get() } returns emptySet()
        }

        fun interactor() = SyncChaptersWithSource(
            downloadManager = mockk(relaxed = true),
            downloadProvider = mockk(relaxed = true),
            chapterRepository = repository,
            shouldUpdateDbChapter = ShouldUpdateDbChapter(),
            updateManga = mockk<UpdateManga>(relaxed = true),
            updateChapter = mockk(relaxed = true),
            getChaptersByMangaId = GetChaptersByMangaId(repository),
            getExcludedScanlators = mockk<GetExcludedScanlators> {
                coEvery { await(any()) } returns emptySet()
            },
            libraryPreferences = preferences,
            prepareCatalogRefresh = { manga ->
                if (manga.id == linked.id) {
                    prepareCount++
                    val capture: suspend () -> Unit = {
                        val snapshot = digest(*rows.getValue(manga.id).map { it.chapterNumber.toInt() }.toIntArray())
                        if (captures.lastOrNull() != snapshot) captures.add(snapshot)
                    }
                    capture
                } else {
                    {}
                }
            },
        )

        fun raw(vararg numbers: Int): List<SChapter> = numbers.map { number ->
            SChapter.create().apply {
                url = "/chapter-$number"
                name = "Capítulo $number"
                date_upload = 100
                chapter_number = number.toFloat()
            }
        }

        fun digest(vararg numbers: Int): String =
            MessageDigest.getInstance("SHA-256").digest(numbers.joinToString(",").encodeToByteArray()).toHexString()
    }
}
// KMK <--
