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
    fun `suggest one verified catalog ID with the same full title`() {
        val officialTracks = listOf(
            track(TrackerManager.ANILIST, 42).copy(remoteUrl = "https://anilist.co/manga/42"),
            track(TrackerManager.MYANIMELIST, 42).copy(remoteUrl = "https://myanimelist.net/manga/42"),
            track(TrackerManager.KITSU, 42).copy(remoteUrl = "https://kitsu.app/manga/42"),
        )

        officialTracks.zip(listOf("anilist", "mal", "kitsu")).forEach { (official, namespace) ->
            val responses = listOf(official, official.copy(id = 2), track(TrackerManager.KAVITA, 42))
            MiauboxdLocalReference.suggestedCandidate(responses, " same title ")?.handoffId() shouldBe
                "$namespace:manga:42"
        }
    }

    @Test
    fun `keep multiple same-title IDs available only for manual choice`() {
        val aniList = track(TrackerManager.ANILIST, 42).copy(remoteUrl = "https://anilist.co/manga/42")
        val mal = track(TrackerManager.MYANIMELIST, 42).copy(remoteUrl = "https://myanimelist.net/manga/42")
        val otherAniList = aniList.copy(remoteId = 43, remoteUrl = "https://anilist.co/manga/43")

        listOf(listOf(aniList, mal), listOf(aniList, otherAniList)).forEach { responses ->
            MiauboxdLocalReference.suggestedCandidate(responses, aniList.title) shouldBe null
            MiauboxdLocalReference.candidates(responses, aniList.title).size shouldBe 2
        }
    }

    @Test
    fun `require catalog provenance and keep edition qualifiers in the comparison`() {
        val official = track(TrackerManager.MYANIMELIST, 42).copy(remoteUrl = "https://myanimelist.net/manga/42")
        val unverified = listOf(
            official.copy(title = ""),
            official.copy(remoteUrl = ""),
            official.copy(remoteUrl = "https://anilist.co/manga/42"),
            official.copy(remoteUrl = "https://myanimelist.net/manga/43"),
            official.copy(remoteId = Long.MAX_VALUE, remoteUrl = "https://myanimelist.net/manga/${Long.MAX_VALUE}"),
        )

        unverified.forEach { candidate ->
            MiauboxdLocalReference.suggestedCandidate(listOf(candidate), "Same title") shouldBe null
            MiauboxdLocalReference.candidates(listOf(candidate), "Same title").size shouldBe 1
        }
        MiauboxdLocalReference.suggestedCandidate(emptyList(), "Same title") shouldBe null
        MiauboxdLocalReference.suggestedCandidate(listOf(official), "") shouldBe null
        MiauboxdLocalReference.suggestedCandidate(listOf(official), "Same title (Deluxe)") shouldBe null
        MiauboxdLocalReference.suggestedCandidate(listOf(official), "Same title Vol. 2") shouldBe null
        MiauboxdLocalReference.suggestedCandidate(
            listOf(official, official.copy(id = 2, title = "Same title Vol. 2")),
            "Same title",
        ) shouldBe null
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
