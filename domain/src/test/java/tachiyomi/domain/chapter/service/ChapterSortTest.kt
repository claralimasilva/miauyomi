package tachiyomi.domain.chapter.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class ChapterSortTest {

    @Test
    fun `manual sorting uses persisted order instead of chapter number`() {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_MANUAL,
        )
        val chapters = listOf(
            chapter(id = 1, number = 50.0, manualOrder = 0),
            chapter(id = 2, number = -1.0, manualOrder = 1),
            chapter(id = 3, number = -1.0, manualOrder = 2),
            chapter(id = 4, number = 53.0, manualOrder = 3),
        )

        chapters.sortedWith(getChapterSort(manga)).map { it.id } shouldBe listOf(1, 2, 3, 4)
    }

    @Test
    fun `manual sorting places unknown order after persisted chapters`() {
        val manga = Manga.create().copy(
            chapterFlags = Manga.CHAPTER_SORTING_MANUAL,
        )
        val chapters = listOf(
            chapter(id = 1, number = 1.0, manualOrder = null),
            chapter(id = 2, number = 2.0, manualOrder = 0),
        )

        chapters.sortedWith(getChapterSort(manga)).map { it.id } shouldBe listOf(2, 1)
    }

    private fun chapter(id: Long, number: Double, manualOrder: Long?) = Chapter.create().copy(
        id = id,
        chapterNumber = number,
        manualOrder = manualOrder,
    )
}
