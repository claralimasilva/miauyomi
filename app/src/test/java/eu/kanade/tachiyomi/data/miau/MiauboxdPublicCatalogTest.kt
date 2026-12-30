package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauboxdPublicCatalogTest {
    @Test
    fun `public request normalizes apostrophe and contains only the title`() {
        val request = MiauboxdPublicCatalogCodec.request("Tenrai", "  Baby  Dragon to the Duke’s Rescue ")
        request.url.host shouldBe "api.tenrai.org"
        request.url.encodedPath shouldBe "/v1/manga"
        request.url.queryParameter("q") shouldBe "baby dragon to the duke's rescue"
        request.url.queryParameter("limit") shouldBe "10"
        request.url.queryParameter("sfw") shouldBe "true"
        request.header("Authorization") shouldBe null
        request.header("Cookie") shouldBe null
        request.url.queryParameterNames shouldBe setOf("q", "page", "limit", "sfw")
    }

    @Test
    fun `public rows need real manga identity and rejected covers are not loaded`() {
        val result = MiauboxdPublicCatalogCodec.parse(
            "AniList",
            """
                {"data":{"Page":{"media":[
                  {"id":42,"idMal":9,"title":{"english":"Baby Dragon"},"isAdult":false,"format":"MANGA","coverImage":{"large":"https://s4.anilist.co/file/cover.jpg"}},
                  {"id":43,"title":{"romaji":"Another"},"isAdult":false,"format":"MANGA","coverImage":{"large":"https://private.example/secret"}},
                  {"id":44,"title":{"english":"Novel"},"isAdult":false,"format":"NOVEL"},
                  {"id":45,"title":{"english":"Adult"},"isAdult":true,"format":"MANGA"},
                  {"id":"invalid","title":{"english":"Bad"},"isAdult":false,"format":"MANGA"}
                ]}}}
            """.trimIndent(),
        )
        result.map { it.id } shouldBe listOf("anilist:manga:42", "anilist:manga:43")
        result.first().aliases shouldBe setOf("mal:manga:9")
        result.first().cover shouldBe "https://s4.anilist.co/file/cover.jpg"
        result.last().cover shouldBe null
    }

    @Test
    fun `same title in two providers is not sufficient to merge editions`() {
        val a = MiauboxdPublicCandidate("anilist:manga:42", "Mesmo título", null, "AniList")
        val b = MiauboxdPublicCandidate("mal:manga:7", "Mesmo título", null, "Tenrai")
        MiauboxdPublicCatalogCodec.combine(listOf(a), listOf(a, b)) shouldBe listOf(a, b)
    }

    @Test
    fun `Watchmen does not return unrelated fuzzy matches and alternate titles remain searchable`() {
        val witch = MiauboxdPublicCandidate("mal:manga:1", "Witch Watch", null, "Tenrai")
        val unrelated = MiauboxdPublicCandidate("mal:manga:2", "Munou wa Fuyou", null, "Tenrai")
        val correct = MiauboxdPublicCandidate("mal:manga:3", "Japanese title", null, "Tenrai", searchTitles = setOf("Watchmen"))
        MiauboxdPublicCatalogCodec.relevant("Watchmen", listOf(witch, unrelated)) shouldBe emptyList()
        MiauboxdPublicCatalogCodec.relevant("Watchmen", listOf(witch, correct)) shouldBe listOf(correct)
        MiauboxdPublicCatalogCodec.relevant("Witch Wat", listOf(witch, unrelated)) shouldBe listOf(witch)
    }

    @Test
    fun `Kitsu and Tenrai parse the same public IDs as Boxd`() {
        val k = MiauboxdPublicCatalogCodec.parse("Kitsu", """{"data":[{"id":"8","attributes":{"nsfw":false,"subtype":"manhwa","canonicalTitle":"Teste"}}]}""")
        k.single().id shouldBe "kitsu:manga:8"
        val m = MiauboxdPublicCatalogCodec.parse("Tenrai", """{"data":[{"mal_id":9,"type":"Manhwa","title":"Teste"}]}""")
        m.single().id shouldBe "mal:manga:9"
    }

    @Test
    fun `private failure renders pending public fallback before launched effect then shows results without private error`() {
        val query = "Baby Dragon to the Duke’s Rescue"
        val privateFailure = MiauboxdSearchState.Failed
        miauboxdPublicFallbackKey(privateFailure, query, 0, true) shouldBe null
        val key = requireNotNull(miauboxdPublicFallbackKey(privateFailure, query, 0, false))
        miauboxdPublicFallbackView(key, null) shouldBe MiauboxdPublicFallbackView.Pending
        val item = MiauboxdPublicCandidate("anilist:manga:42", query, null, "AniList")
        val successful = MiauboxdPublicFallbackSnapshot(key, listOf(item))
        miauboxdPublicFallbackView(key, successful) shouldBe MiauboxdPublicFallbackView.Found(listOf(item))
        miauboxdPublicFallbackView(key, MiauboxdPublicFallbackSnapshot(key, emptyList())) shouldBe MiauboxdPublicFallbackView.Empty
        miauboxdPublicFallbackView(key, MiauboxdPublicFallbackSnapshot(key, null)) shouldBe MiauboxdPublicFallbackView.Failed
    }

    @Test
    fun `late public results and repeated or edited queries never satisfy the next search generation`() {
        val query = "Synthetic comic"
        val old = requireNotNull(miauboxdPublicFallbackKey(MiauboxdSearchState.Empty, query, 1, false))
        val stale = MiauboxdPublicFallbackSnapshot(old, listOf(MiauboxdPublicCandidate("mal:manga:42", query, null, "Tenrai")))
        val repeated = requireNotNull(miauboxdPublicFallbackKey(MiauboxdSearchState.Empty, query, 2, false))
        val edited = requireNotNull(miauboxdPublicFallbackKey(MiauboxdSearchState.Empty, "Another comic", 3, false))
        miauboxdPublicFallbackView(repeated, stale) shouldBe MiauboxdPublicFallbackView.Pending
        miauboxdPublicFallbackView(edited, stale) shouldBe MiauboxdPublicFallbackView.Pending
        miauboxdPublicFallbackView(null, stale) shouldBe MiauboxdPublicFallbackView.Hidden
        miauboxdPublicFallbackKey(MiauboxdSearchState.Empty, "mal:manga:42", 4, false) shouldBe null
        miauboxdPublicFallbackKey(MiauboxdSearchState.Ready, query, 4, false) shouldBe null
    }
}
