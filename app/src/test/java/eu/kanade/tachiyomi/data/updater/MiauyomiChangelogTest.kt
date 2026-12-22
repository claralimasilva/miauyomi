package eu.kanade.tachiyomi.data.updater

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MiauyomiChangelogTest {
    @Test
    fun `exact Miauyomi notes are selected without upstream history`() {
        val notes = "## Miauyomi 2.0.2\n- Ícone Discord\n\n## Miauyomi 2.0.1\n- Conta Miau"
        MiauyomiChangelog.parseHistory(notes)["2.0.1"] shouldBe "- Conta Miau"
        MiauyomiChangelog.officialReleaseNotes("v2.0.2", notes) shouldBe "- Ícone Discord"
        MiauyomiChangelog.officialReleaseNotes("v2.0.1", notes) shouldBe null
        MiauyomiChangelog.officialReleaseNotes("v2.0.2", "## Komikku 1.14.2\nold") shouldBe null
    }
}
