package eu.kanade.domain.extension.interactor

import eu.kanade.tachiyomi.extension.model.Extension
import io.kotest.matchers.shouldBe
import mihon.domain.extension.model.ExtensionStore
import org.junit.jupiter.api.Test
import tachiyomi.domain.source.model.StubSource

class GetExtensionsByTypeTest {
    @Test
    fun `normal browsing keeps enabled languages`() {
        shouldExposeExtensionSource(42L, "en", setOf("pt-BR"), null) shouldBe false
        shouldExposeExtensionSource(43L, "pt-BR", setOf("pt-BR"), null) shouldBe true
    }

    @Test
    fun `missing source lookup matches only its exact ID even in a disabled language`() {
        shouldExposeExtensionSource(42L, "en", setOf("pt-BR"), 42L) shouldBe true
        shouldExposeExtensionSource(43L, "pt-BR", setOf("pt-BR"), 42L) shouldBe false
        shouldExposeExtensionSource(43L, "en", emptySet(), 42L) shouldBe false
    }

    @Test
    fun `same display name with different package or signature is a conflict`() {
        val first = available("com.example.first", "key1")
        val second = available("com.example.second", "key1")
        val differentSigner = available("com.example.first", "key2")
        resolveMissingSource(42L, emptyList(), listOf(first, second)) shouldBe
            MissingSourceResolution(conflict = true)
        resolveMissingSource(42L, emptyList(), listOf(first, differentSigner)) shouldBe
            MissingSourceResolution(conflict = true)
    }

    @Test
    fun `same package and signer across stores is one identity with exact source label`() {
        val first = available("com.example.first", "key1")
        val repeat = first.copy(storeName = "another")
        val unrelated = available("com.example.second", "key2", sourceId = 43L)
        resolveMissingSource(42L, emptyList(), listOf(first, repeat, unrelated)) shouldBe
            MissingSourceResolution(MissingExtensionIdentity("com.example.first", "key1"), "Same Source (EN)")
    }

    @Test
    fun `blocked content and untrusted signed package cannot supply a label or conflict`() {
        val allowed = available("com.example.first", "key1")
        val blocked = available("com.example.nsfw", "key2", nsfw = true)
        val untrusted = available("com.example.untrusted", "key3")
        val untrustedInstalled = Extension.Untrusted(
            name = "Untrusted",
            pkgName = untrusted.pkgName,
            versionName = "1",
            versionCode = 1,
            libVersion = 1.4,
            signatureHash = untrusted.signatureHash,
        )
        val permitted = permittedAvailableExtensions(
            listOf(allowed, blocked, untrusted),
            emptyList(),
            listOf(untrustedInstalled),
            false,
        )
        permitted shouldBe listOf(allowed)
        val otherSigner = untrusted.copy(signatureHash = "different")
        permittedAvailableExtensions(listOf(allowed, otherSigner), emptyList(), listOf(untrustedInstalled), false) shouldBe
            listOf(allowed, otherSigner)
        permittedAvailableExtensions(
            listOf(allowed, otherSigner),
            emptyList(),
            listOf(untrustedInstalled),
            false,
            exactLookup = true,
        ) shouldBe listOf(allowed)
        resolveMissingSource(42L, emptyList(), permitted) shouldBe
            MissingSourceResolution(MissingExtensionIdentity("com.example.first", "key1"), "Same Source (EN)")
        resolveMissingSource(42L, emptyList(), emptyList()) shouldBe MissingSourceResolution()
    }

    @Test
    fun `installed package with another signer and no target source blocks only exact lookup`() {
        val candidate = available("com.example.first", "key1")
        val installed = Extension.Installed(
            name = "Other Extension",
            pkgName = candidate.pkgName,
            versionName = "1",
            versionCode = 1,
            libVersion = 1.4,
            lang = "en",
            isNsfw = false,
            signatureHash = "different",
            pkgFactory = null,
            sources = emptyList(),
            icon = null,
            isShared = true,
        )
        permittedAvailableExtensions(listOf(candidate), listOf(installed), emptyList(), false) shouldBe listOf(candidate)
        val permitted = permittedAvailableExtensions(
            listOf(candidate),
            listOf(installed),
            emptyList(),
            false,
            exactLookup = true,
        )
        permitted shouldBe emptyList()
        resolveMissingSource(42L, listOf(installed), permitted) shouldBe MissingSourceResolution()
        val matchingInstalled = installed.copy(sources = listOf(StubSource(42L, "en", "Installed Source")))
        resolveMissingSource(42L, listOf(matchingInstalled), permitted) shouldBe
            MissingSourceResolution(MissingExtensionIdentity(installed.pkgName, installed.signatureHash), "Installed Source (EN)")
    }

    @Test
    fun `identical duplicate source metadata is benign but conflicting metadata in one APK is not`() {
        val candidate = available("com.example.first", "key1")
        val source = candidate.sources.single()
        val expected = MissingSourceResolution(MissingExtensionIdentity(candidate.pkgName, candidate.signatureHash), "Same Source (EN)")
        resolveMissingSource(42L, emptyList(), listOf(candidate.copy(sources = listOf(source, source)))) shouldBe expected
        listOf(
            source.copy(name = "Another Source"),
            source.copy(lang = "pt-BR"),
            source.copy(baseUrl = "https://other.invalid"),
        ).forEach { conflicting ->
            resolveMissingSource(42L, emptyList(), listOf(candidate.copy(sources = listOf(source, conflicting)))) shouldBe
                MissingSourceResolution(conflict = true)
        }
    }

    @Test
    fun `missing signing identity never supplies a candidate`() {
        resolveMissingSource(42L, emptyList(), listOf(available("com.example.first", ""))) shouldBe
            MissingSourceResolution()
    }

    private fun available(
        pkgName: String,
        signature: String,
        sourceId: Long = 42L,
        nsfw: Boolean = false,
    ): Extension.Available {
        val store = ExtensionStore(
            indexUrl = "https://example.invalid/repo.json",
            name = "Synthetic",
            badgeLabel = "Synthetic",
            signingKey = signature,
            contact = ExtensionStore.Contact(website = "", discord = null),
            isLegacy = true,
            extensionListUrl = null,
        )
        return Extension.Available(
            name = "Same Extension",
            pkgName = pkgName,
            versionName = "1",
            versionCode = 1,
            libVersion = 1.4,
            lang = "en",
            isNsfw = nsfw,
            signatureHash = signature,
            storeName = store.name,
            sources = listOf(Extension.Available.Source(sourceId, "en", "Same Source", "https://example.invalid")),
            apkUrl = "https://example.invalid/test.apk",
            iconUrl = "",
            store = store,
        )
    }
}
