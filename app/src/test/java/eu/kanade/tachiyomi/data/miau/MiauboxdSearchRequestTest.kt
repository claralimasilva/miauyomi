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

    private fun parse(query: String) = MiauboxdSearchRequest.parse(MiauboxdSearchRequest.ACTION, "$ROUTE?$query")

    private companion object {
        const val ROUTE = "miauyomi://miauboxd/v1/search"
    }
}
// KMK <--
