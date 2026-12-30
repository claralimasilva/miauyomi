package eu.kanade.presentation.track

import eu.kanade.tachiyomi.data.miau.MiauboxdLinkProjection
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.data.chapter.MiauboxdLocalProgress

// KMK -->
class MiauboxdMonitorFieldsTest {
    private val remote = MiauboxdLinkProjection("Fixture", "active", null, 0)

    @Test
    fun `initial catalog progress is chapter number not new receipt count`() {
        val local = MiauboxdLocalProgress(45.0, true, "done", false)
        val fields = miauboxdMonitorFields(remote, local)
        fields.status shouldBe MiauboxdDisplayStatus.READING
        fields.chapter shouldBe "45"
        fields.chapterFromLocal shouldBe true
        fields.score shouldBe null
        fields.notice shouldBe null
    }

    @Test
    fun `fractions survive and remote latest known chapter is not a count`() {
        val local = MiauboxdLocalProgress(45.5, true, "done", false)
        miauboxdMonitorFields(remote, local).chapter shouldBe "45.5"
        val later = remote.copy(linkedChapterReads = 1, maxChapterNumber = 46.75, rating5 = 4.5)
        val fields = miauboxdMonitorFields(later, local)
        fields.chapter shouldBe "46.75"
        fields.chapterFromLocal shouldBe false
        fields.score shouldBe "4.5"
        miauboxdMonitorFields(remote.copy(maxChapterNumber = 0.0), null).chapter shouldBe "0"
    }

    @Test
    fun `unknown values stay unset and no remote status is fabricated`() {
        val unknown = MiauboxdLocalProgress(null, true, "done", false)
        val planned = miauboxdMonitorFields(remote.copy(status = "planned"), unknown)
        planned.status shouldBe MiauboxdDisplayStatus.PLANNED
        planned.chapter shouldBe null
        val missing = miauboxdMonitorFields(remote.copy(status = null), unknown)
        missing.status shouldBe MiauboxdDisplayStatus.READING
        missing.statusFromLocal shouldBe true
        miauboxdMonitorFields(remote.copy(status = null), null).status shouldBe null
    }

    @Test
    fun `pending unavailable and unverified progress show compact actual states`() {
        val local = MiauboxdLocalProgress(45.0, true, "done", false)
        miauboxdMonitorFields(remote, local.copy(catalogState = "pending")).notice shouldBe MiauboxdProgressNotice.PENDING
        miauboxdMonitorFields(remote, local.copy(catalogState = "begun")).notice shouldBe MiauboxdProgressNotice.PENDING
        miauboxdMonitorFields(remote, local.copy(hasPendingEvents = true)).notice shouldBe MiauboxdProgressNotice.PENDING
        miauboxdMonitorFields(remote, local.copy(catalogState = null)).notice shouldBe MiauboxdProgressNotice.UNVERIFIED
        miauboxdMonitorFields(null, local).notice shouldBe MiauboxdProgressNotice.UNAVAILABLE
        miauboxdMonitorFields(null, local).chapter shouldBe "45"
    }
}
// KMK <--
