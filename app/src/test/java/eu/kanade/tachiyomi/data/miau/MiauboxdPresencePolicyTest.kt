package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

// KMK -->
class MiauboxdPresencePolicyTest {
    private val pkg = MiauboxdPresencePolicy.PACKAGE
    private val digest = MiauboxdPresencePolicy.CERTIFICATE_SHA256
    private val keys = setOf("kind", "value")

    @Test
    fun `only the sole verified current package signer and UID are accepted`() {
        MiauboxdPresencePolicy.authorized(10001, pkg, listOf(pkg), 10001, listOf(digest)) shouldBe true
        MiauboxdPresencePolicy.authorized(10001, null, listOf(pkg), 10001, listOf(digest)) shouldBe false
        MiauboxdPresencePolicy.authorized(10001, pkg, listOf(pkg, "other"), 10001, listOf(digest)) shouldBe false
        MiauboxdPresencePolicy.authorized(10001, pkg, listOf(pkg), 10002, listOf(digest)) shouldBe false
        MiauboxdPresencePolicy.authorized(10001, pkg, listOf(pkg), 10001, listOf(digest, digest)) shouldBe false
        MiauboxdPresencePolicy.authorized(10001, pkg, listOf(pkg), 10001, listOf("a".repeat(64))) shouldBe false
        MiauboxdPresencePolicy.authorized(10001, pkg, listOf(pkg), 10001, null) shouldBe false
    }

    @Test
    fun `only a single exact existing receiver request shape is accepted`() {
        fun request(kind: String, value: String) =
            MiauboxdPresencePolicy.request("presence", null, keys, kind, value)
        request("title", "Fog Land") shouldBe MiauboxdSearchRequest.Title("Fog Land")
        request("id", "mal:manga:42") shouldBe MiauboxdSearchRequest.restore("id", "mal:manga:42")
        request("id", "mal:manga:00042") shouldBe null
        request("title", "") shouldBe null
        request("title", " Fog Land") shouldBe null
        request("title", "Fog\nLand") shouldBe null
        request("title", "\uD800") shouldBe null
        request("title", "a".repeat(201)) shouldBe null
        request("all", "Fog Land") shouldBe null
        MiauboxdPresencePolicy.request("list", null, keys, "title", "Fog Land") shouldBe null
        MiauboxdPresencePolicy.request("presence", "extra", keys, "title", "Fog Land") shouldBe null
        MiauboxdPresencePolicy.request("presence", null, keys + "owner", "title", "Fog Land") shouldBe null
    }

    @Test
    fun `unique existing favourite is the only positive result and no ID is returned`() {
        MiauboxdPresencePolicy.result(uniqueMiauboxdFavoriteId(listOf(42L))) shouldBe "unique"
        MiauboxdPresencePolicy.result(uniqueMiauboxdFavoriteId(emptyList())) shouldBe "absent_or_ambiguous"
        MiauboxdPresencePolicy.result(uniqueMiauboxdFavoriteId(listOf(42L, 43L))) shouldBe "absent_or_ambiguous"
        MiauboxdPresencePolicy.result(uniqueMiauboxdFavoriteId(listOf(0L))) shouldBe "absent_or_ambiguous"
    }
}
// KMK <--
