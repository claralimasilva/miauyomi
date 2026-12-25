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
    fun `handoff contains only a bounded public catalog identity`() {
        MiauboxdLocalReference(MiauboxdLocalReference.Provider.ANILIST, 42, "Title").handoffId() shouldBe "anilist:manga:42"
        MiauboxdLocalReference(MiauboxdLocalReference.Provider.MYANIMELIST, 42, "Title").handoffId() shouldBe "mal:manga:42"
        MiauboxdLocalReference(MiauboxdLocalReference.Provider.KITSU, 42, "Title").handoffId() shouldBe "kitsu:manga:42"
        MiauboxdLocalReference(MiauboxdLocalReference.Provider.KITSU, 0, "Title").handoffId() shouldBe "miauyomi:lookup"
        MiauboxdLocalReference(MiauboxdLocalReference.Provider.KITSU, Long.MAX_VALUE, "Title").handoffId() shouldBe "miauyomi:lookup"
    }

    @Test
    fun `separate accounts and original works even when extension URLs match`() {
        fun key(
            owner: String = "owner-a",
            source: Long = 100,
            locator: String = "/manga/42",
            project: String = "https://project-a.supabase.co",
            client: String = "client-a",
            redirect: String = "app://callback",
        ) = MiauboxdLocalReference.storageKey(owner, source, locator, project, client, redirect)

        val original = key()
        original shouldBe key()
        original shouldNotBe key(owner = "owner-b")
        original shouldNotBe key(source = 101)
        original shouldNotBe key(locator = "/manga/43")
        original shouldNotBe key(project = "https://project-b.supabase.co")
        original shouldNotBe key(client = "client-b")
        original shouldNotBe key(redirect = "other://callback")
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
