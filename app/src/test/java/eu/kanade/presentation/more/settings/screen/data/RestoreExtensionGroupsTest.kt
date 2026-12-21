package eu.kanade.presentation.more.settings.screen.data

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class RestoreExtensionGroupsTest {
    @Test
    fun `counts each saved work once and drops ready and local entries`() {
        val library = listOf(
            RestoreLibraryWork(1, 12, "Zeta"),
            RestoreLibraryWork(1, 12, "Zeta"),
            RestoreLibraryWork(2, 12, "Alfa"),
            RestoreLibraryWork(3, 23, "Available"),
            RestoreLibraryWork(4, 0, "Local"),
        )
        val result = restoreExtensionGroups(library, setOf(23), mapOf(12L to RestoreSourceHint("Manga", null)))
        result.single().label shouldBe "Manga"
        result.single().works.map { it.title } shouldBe listOf("Alfa", "Zeta")
        restoreExtensionGroups(library, setOf(12, 23), emptyMap()) shouldBe emptyList()
    }

    @Test
    fun `groups exact shared packages but never guesses from identical names`() {
        val result = restoreExtensionGroups(
            library = (1L..4L).map { RestoreLibraryWork(it, it, "Work $it") },
            activeSources = emptySet(),
            hints = mapOf(
                1L to RestoreSourceHint("Library", "example.library"),
                2L to RestoreSourceHint("Library", "example.library"),
                3L to RestoreSourceHint("Same name", null),
                4L to RestoreSourceHint("Same name", null),
            ),
        )
        result.map { it.works.size } shouldBe listOf(2, 1, 1)
        result.map { it.sourceId } shouldBe listOf(1L, 3L, 4L)
    }
}
