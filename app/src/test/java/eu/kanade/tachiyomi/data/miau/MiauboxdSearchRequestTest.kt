package eu.kanade.tachiyomi.data.miau

import eu.kanade.tachiyomi.data.track.TrackerManager
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class MiauboxdSearchRequestTest {
    @Test
    fun `decode UTF-8 titles and keep encoded delimiters literal`() {
        parse("title=%20%E6%BC%AB%E7%95%AB%20%26%20A%2BB%3D%2520%23%20") shouldBe
            MiauboxdSearchRequest.Title("漫畫 & A+B=%20#")
        parse("title=anilist%3Amanga%3A42") shouldBe MiauboxdSearchRequest.Title("anilist:manga:42")
        parse("title=${"a".repeat(200)}") shouldBe MiauboxdSearchRequest.Title("a".repeat(200))
        parse("title=Baby%20Dragon%20to%20the%20Duke%E2%80%99s%20Rescue") shouldBe
            MiauboxdSearchRequest.Title("Baby Dragon to the Duke\u2019s Rescue")
    }

    @Test
    fun `qualify the numeric catalog identity by provider`() {
        parse("id=anilist%3Amanga%3A42") shouldBe
            MiauboxdSearchRequest.CatalogId("anilist:manga:42", TrackerManager.ANILIST, 42)
        parse("id=mal%3Amanga%3A42") shouldBe
            MiauboxdSearchRequest.CatalogId("mal:manga:42", TrackerManager.MYANIMELIST, 42)
        parse("id=kitsu%3Amanga%3A999999999") shouldBe
            MiauboxdSearchRequest.CatalogId("kitsu:manga:999999999", TrackerManager.KITSU, 999_999_999)
    }

    @Test
    fun `reject invalid routes and non-search actions`() {
        val uris = listOf(
            "https://miauboxd/v1/search?title=Example",
            "miauyomi://miauboxd:443/v1/search?title=Example",
            "miauyomi://user@miauboxd/v1/search?title=Example",
            "miauyomi://other/v1/search?title=Example",
            "miauyomi://miauboxd/v2/search?title=Example",
            "miauyomi://miauboxd/v1/open?title=Example",
            "miauyomi://miauboxd/v1/%73earch?title=Example",
            "miauyomi://miauboxd/v1/search?title=Example#fragment",
        )
        uris.forEach { MiauboxdSearchRequest.parse(MiauboxdSearchRequest.ACTION, it) shouldBe null }
        MiauboxdSearchRequest.parse("android.intent.action.VIEW", "$ROUTE?title=Example") shouldBe null
        MiauboxdSearchRequest.parse(MiauboxdSearchRequest.ACTION, null) shouldBe null
    }

    @Test
    fun `reject mixed duplicate unknown or malformed parameters`() {
        listOf(
            "",
            "title=",
            "title=%20",
            "title=%00Example",
            "title=Example%0A",
            "title=Example%0D",
            "title=Example%E2%80%A8",
            "title=%C3%28",
            "title=%ED%A0%80",
            "title=%ZZ",
            "title=one+two",
            "title=one=two",
            "title=one&title=two",
            "title=one&id=mal%3Amanga%3A42",
            "title=one&token=anything",
            "token=anything",
            "t%69tle=one",
            "title=${"a".repeat(201)}",
            "title=${"%20".repeat(700)}",
        ).forEach { parse(it) shouldBe null }
    }

    @Test
    fun `reject unqualified or noncanonical catalog IDs`() {
        listOf(
            "42", "Anilist:manga:42", "mal:anime:42", "kitsu:manga:0", "kitsu:manga:042", "mal:manga:-42",
            "mal:manga:1000000000", "mangadex:manga:42", "mal:manga:４２", "mal:manga:42 ",
        ).forEach { id -> parse("id=${id.replace(":", "%3A").replace(" ", "%20")}") shouldBe null }
    }

    @Test
    fun `cold and warm requests retain only the newest pending search across recreation`() {
        val inbox = MiauboxdSearchInbox()
        inbox.receive(MiauboxdSearchRequest.ACTION, "$ROUTE?title=Cold") shouldBe true
        inbox.receive(MiauboxdSearchRequest.ACTION, "$ROUTE?title=Warm") shouldBe true
        inbox.receive(MiauboxdSearchRequest.ACTION, "$ROUTE?token=invalid") shouldBe false
        val saved = requireNotNull(inbox.savedRequest())
        val recreated = MiauboxdSearchInbox()
        recreated.restore(saved.first, saved.second)
        recreated.consume() shouldBe MiauboxdSearchRequest.Title("Warm")
        recreated.consume() shouldBe null
        recreated.savedRequest() shouldBe null
    }

    @Test
    fun `restored consumed requests cannot be replayed and new warm searches still work`() {
        val inbox = MiauboxdSearchInbox()
        inbox.receive(MiauboxdSearchRequest.ACTION, "$ROUTE?id=mal%3Amanga%3A42") shouldBe true
        val saved = requireNotNull(inbox.savedRequest())
        val recreated = MiauboxdSearchInbox()
        recreated.restore(saved.first, saved.second)
        recreated.consume() shouldBe MiauboxdSearchRequest.CatalogId("mal:manga:42", TrackerManager.MYANIMELIST, 42)
        val consumed = recreated.savedRequest()
        val restored = MiauboxdSearchInbox()
        restored.restore(consumed?.first, consumed?.second)
        restored.consume() shouldBe null
        restored.receive(MiauboxdSearchRequest.ACTION, "$ROUTE?title=Next") shouldBe true
        restored.consume() shouldBe MiauboxdSearchRequest.Title("Next")
    }

    @Test
    fun `saved state is revalidated and duplicate pending intents are consumed once`() {
        val inbox = MiauboxdSearchInbox()
        inbox.restore("id", "mal:manga:042")
        inbox.consume() shouldBe null
        inbox.restore("title", "Invalid\nTitle")
        inbox.consume() shouldBe null
        inbox.restore("token", "private")
        inbox.consume() shouldBe null
        repeat(2) {
            inbox.receive(MiauboxdSearchRequest.ACTION, "$ROUTE?title=Same") shouldBe true
        }
        inbox.consume() shouldBe MiauboxdSearchRequest.Title("Same")
        inbox.consume() shouldBe null
    }

    @Test
    fun `bounded candidates preserve order and explicitly indicate refinement`() {
        val exact = boundedMiauboxdSearchPage((1..50).toList())
        exact.items shouldBe (1..50).toList()
        exact.hasMore shouldBe false
        val broad = boundedMiauboxdSearchPage((1..51).toList())
        broad.items shouldBe (1..50).toList()
        broad.hasMore shouldBe true
    }

    @Test
    fun `only a single proven local favorite can navigate directly`() {
        uniqueMiauboxdFavoriteId(emptyList()) shouldBe null
        uniqueMiauboxdFavoriteId(listOf(42L)) shouldBe 42L
        uniqueMiauboxdFavoriteId(listOf(42L, 43L)) shouldBe null
        uniqueMiauboxdFavoriteId(listOf(42L, 42L)) shouldBe null
        uniqueMiauboxdFavoriteId(listOf(0L)) shouldBe null
    }

    @Test
    fun `manual global search forwards only an editable validated title`() {
        val title = requireNotNull(parse("title=%E6%BC%AB%E7%95%AB%20A"))
        miauboxdSourceSearchTitle(title, true, true) shouldBe "漫畫 A"
        miauboxdSourceSearchTitle(title, false, true) shouldBe null
        miauboxdSourceSearchTitle(title, true, false) shouldBe null
        val id = requireNotNull(parse("id=mal%3Amanga%3A42"))
        miauboxdSourceSearchTitle(id, true, true) shouldBe null
        val edited = requireNotNull(MiauboxdSearchRequest.title("  Outra obra  "))
        miauboxdSourceSearchTitle(edited, true, true) shouldBe "Outra obra"
        miauboxdSourceSearchTitle(MiauboxdSearchRequest.Title("Invalid\nTitle"), true, true) shouldBe null
    }

    @Test
    fun `ambiguous or missing favorite remains a manual choice`() {
        val title = requireNotNull(parse("title=Example"))
        uniqueMiauboxdFavoriteId(emptyList()) shouldBe null
        uniqueMiauboxdFavoriteId(listOf(42L, 43L)) shouldBe null
        miauboxdSourceSearchTitle(title, true, true) shouldBe "Example"
        // A direct favorite is handled first by the private local navigator.
        uniqueMiauboxdFavoriteId(listOf(42L)) shouldBe 42L
    }

    @Test
    fun `source search keeps the current onboarding and lock policy`() {
        miauboxdSearchAccessAllowed(false, false, false) { error("Not onboarded") } shouldBe false
        miauboxdSearchAccessAllowed(true, false, true) { error("No authenticator") } shouldBe true
        miauboxdSearchAccessAllowed(true, true, true) { error("Locked") } shouldBe false
        miauboxdSearchAccessAllowed(true, true, false) { false } shouldBe false
        miauboxdSearchAccessAllowed(true, true, false) { true } shouldBe true
    }

    private fun parse(query: String) = MiauboxdSearchRequest.parse(MiauboxdSearchRequest.ACTION, "$ROUTE?$query")

    private companion object {
        const val ROUTE = "miauyomi://miauboxd/v1/search"
    }
}
// KMK <--
