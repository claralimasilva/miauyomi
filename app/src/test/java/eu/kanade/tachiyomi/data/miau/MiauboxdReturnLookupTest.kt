package eu.kanade.tachiyomi.data.miau

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauboxdReturnLookupTest {
    @Test
    fun `only genuine return after explicit dispatch consumes one lookup`() {
        val lookup = MiauboxdReturnLookup()
        lookup.onPause()
        lookup.onResume() shouldBe null
        lookup.arm("anilist:manga:42")
        lookup.onResume() shouldBe null
        lookup.onPause()
        lookup.onResume() shouldBe "anilist:manga:42"
        lookup.onPause()
        lookup.onResume() shouldBe null
    }

    @Test
    fun `manual query change cancels pending return and invalid input is not armed`() {
        val lookup = MiauboxdReturnLookup()
        lookup.arm("Título personalizado")
        lookup.onPause()
        lookup.cancel()
        lookup.onResume() shouldBe null
        lookup.arm("unknown:manga:42")
        lookup.onPause()
        lookup.onResume() shouldBe null
    }

    @Test
    fun `a second dispatch replaces the first pending operation`() {
        val lookup = MiauboxdReturnLookup()
        lookup.arm("anilist:manga:42")
        lookup.onPause()
        lookup.arm("Título personalizado")
        lookup.onResume() shouldBe null
        lookup.onPause()
        lookup.onResume() shouldBe "Título personalizado"
    }
}
