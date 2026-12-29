package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test

class MiauboxdCustomDraftTest {
    @Test
    fun `only reviewed metadata keys and no source urls are serialized`() {
        val draft = MiauboxdCustomDraft.from(
            "Obra",
            "Autor",
            "Artista",
            "<p>Sinopse</p> https://private.test/token",
            listOf("Aventura", "Aventura", "Suspense"),
        )!!
        draft.title shouldBe "Obra"
        draft.synopsis shouldBe "Sinopse"
        draft.genres shouldBe listOf("Aventura", "Suspense")
        Json.parseToJsonElement(draft.json()).jsonObject.keys shouldBe setOf("author", "artist", "synopsis", "genres")
    }

    @Test
    fun `bounded metadata preserves codepoints and omits absent fields`() {
        val draft = MiauboxdCustomDraft.from("🐈".repeat(161), null, null, null, null)!!
        draft.title.codePointCount(0, draft.title.length) shouldBe 160
        draft.json() shouldBe "{}"
        MiauboxdCustomDraft.from("", null, null, null, null) shouldBe null
    }
}
