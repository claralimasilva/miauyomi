package eu.kanade.presentation.manga.components

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class MangaTrackingCountTest {
    @Test
    fun `only one confirmed Miauboxd link contributes to the native count`() {
        trackingCountWithMiauboxd(0, false) shouldBe 0
        trackingCountWithMiauboxd(2, false) shouldBe 2
        trackingCountWithMiauboxd(0, true) shouldBe 1
        trackingCountWithMiauboxd(2, true) shouldBe 3
        trackingCountWithMiauboxd(2, false) shouldBe 2
    }
}
// KMK <--
