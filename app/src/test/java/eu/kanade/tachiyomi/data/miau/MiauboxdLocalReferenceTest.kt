package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.data.track.TrackerManager
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.track.model.Track

// KMK -->
class MiauboxdLocalReferenceTest {
    @Test
    fun `keep distinct confirmed IDs even when the candidate titles are identical`() {
        val aniList = track(TrackerManager.ANILIST, 42)
        val mal = track(TrackerManager.MYANIMELIST, 42)
        val kitsu = track(TrackerManager.KITSU, 21).copy(title = "")
        val candidates = MiauboxdLocalReference.candidates(
            listOf(aniList, aniList.copy(id = 2), mal, kitsu, track(TrackerManager.KAVITA, 1), aniList.copy(remoteId = 0)),
            "Local title",
        )

        candidates shouldBe listOf(
            MiauboxdLocalReference(MiauboxdLocalReference.Provider.ANILIST, 42, "Same title"),
            MiauboxdLocalReference(MiauboxdLocalReference.Provider.MYANIMELIST, 42, "Same title"),
            MiauboxdLocalReference(MiauboxdLocalReference.Provider.KITSU, 21, "Local title"),
        )
    }

    @Test
    fun `separate accounts and original works even when extension URLs match`() {
        val key = MiauboxdLocalReference.storageKey("owner-a", 100, "/manga/42")
        key shouldBe MiauboxdLocalReference.storageKey("owner-a", 100, "/manga/42")
        key shouldNotBe MiauboxdLocalReference.storageKey("owner-b", 100, "/manga/42")
        key shouldNotBe MiauboxdLocalReference.storageKey("owner-a", 101, "/manga/42")
        key shouldNotBe MiauboxdLocalReference.storageKey("owner-a", 100, "/manga/43")
    }

    private fun track(trackerId: Long, remoteId: Long) = Track(
        id = 1,
        mangaId = 1,
        trackerId = trackerId,
        remoteId = remoteId,
        libraryId = 101,
        title = "Same title",
        lastChapterRead = 12.5,
        totalChapters = 15,
        status = 1,
        score = 9.0,
        remoteUrl = "",
        startDate = 0,
        finishDate = 0,
        private = true,
    )
}
// KMK <--
