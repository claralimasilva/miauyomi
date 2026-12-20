package eu.kanade.tachiyomi.data.backup.restore

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BackupSourceMetadataTest {
    @Test
    fun `known catalog name wins`() {
        missingExtensionLabel(42L, listOf("Cat Manga", "Cat Manga"), "Old name", "Source") shouldBe "Cat Manga"
    }

    @Test
    fun `ambiguous catalog uses restored name`() {
        missingExtensionLabel(42L, listOf("First", "Second"), "Saved Extension", "Source") shouldBe "Saved Extension"
    }

    @Test
    fun `source IDs are not labels even in an old backup`() {
        missingExtensionLabel(42L, emptyList(), "42", "42") shouldBe null
        missingExtensionLabel(42L, emptyList(), null, "Old Source") shouldBe "Old Source"
    }
}
