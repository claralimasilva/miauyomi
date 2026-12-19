package eu.kanade.tachiyomi.ui.manga

import io.kotest.matchers.collections.shouldContainExactly
import org.junit.jupiter.api.Test

class ChapterDownloadRangeTest {
    // Represents the visible order, which can be descending, filtered or manually arranged.
    private val chapters = listOf(7L, 3L, 8L, 2L, 1L)

    @Test
    fun `includes both endpoints in either tap direction`() {
        inclusiveChapterRange(chapters, 3, 2) { it } shouldContainExactly listOf(3L, 8L, 2L)
        inclusiveChapterRange(chapters, 2, 3) { it } shouldContainExactly listOf(3L, 8L, 2L)
    }

    @Test
    fun `choosing the same endpoint downloads only one chapter`() {
        inclusiveChapterRange(chapters, 8, 8) { it } shouldContainExactly listOf(8L)
    }

    @Test
    fun `cancels when a chapter disappears from the visible list`() {
        inclusiveChapterRange(chapters, 99, 2) { it } shouldContainExactly emptyList()
        inclusiveChapterRange(chapters, 2, 99) { it } shouldContainExactly emptyList()
    }
}
