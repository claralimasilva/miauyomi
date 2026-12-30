package eu.kanade.presentation.track

import eu.kanade.tachiyomi.data.miau.MiauboxdLinkProjection
import eu.kanade.tachiyomi.ui.manga.track.optionalMiauboxdSession
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.data.chapter.MiauboxdLocalProgress
import java.io.IOException

// KMK -->
class MiauboxdMonitorFieldsTest {
    private val remote = MiauboxdLinkProjection("Fixture", "active", null, 0)

    @Test
    fun `offline session refresh leaves local progress and does not swallow cancellation`(): Unit = runBlocking {
        val local = MiauboxdLocalProgress(45.0, true, "done", false)
        val session = optionalMiauboxdSession<String> { throw IOException("Synthetic offline") }
        session shouldBe null
        miauboxdMonitorFields(null, local).chapter shouldBe "45"
        miauboxdMonitorFields(null, local).notice shouldBe MiauboxdProgressNotice.UNAVAILABLE
        miauboxdMonitorFields(null, local, refreshing = true).notice shouldBe MiauboxdProgressNotice.LOCAL
        var cancelled = false
        try {
            optionalMiauboxdSession<String> { throw CancellationException("Synthetic cancellation") }
        } catch (_: CancellationException) {
            cancelled = true
        }
        cancelled shouldBe true
    }

    @Test
    fun `initial catalog progress is chapter number not new receipt count`() {
        val local = MiauboxdLocalProgress(45.0, true, "done", false)
        val fields = miauboxdMonitorFields(remote, local)
        fields.status shouldBe MiauboxdDisplayStatus.READING
        fields.chapter shouldBe "45"
        fields.chapterFromLocal shouldBe true
        fields.score shouldBe null
        fields.notice shouldBe MiauboxdProgressNotice.LOCAL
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
        fields.notice shouldBe null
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
        missing.notice shouldBe MiauboxdProgressNotice.LOCAL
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
