package eu.kanade.tachiyomi.data.backup.create

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.Calendar

class LocalBackupFilenameTest {
    private val filename = LocalBackupFilename("app.clarals.mangaswipe.beta")

    @Test
    fun `creates branded filename with existing date format and extension`() {
        val date = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.DECEMBER, 19, 12, 17)
        }.time
        filename.create(date) shouldBe "Miauyomi_2026-12-19_12-17.tachibk"
    }

    @Test
    fun `orders own legacy and branded backups by timestamp not prefix`() {
        val backups = listOf(
            "app.clarals.mangaswipe.beta_2026-12-19_12-17.tachibk",
            "Miauyomi_2026-12-21_12-17.tachibk",
            "app.clarals.mangaswipe.beta_2026-12-23_12-17.tachibk",
            "Miauyomi_2026-12-22_12-17.tachibk",
        )
        backups.sortedByDescending(filename::timestamp).drop(3) shouldBe listOf(backups.first())
    }

    @Test
    fun `does not rotate unrelated backups or malformed names`() {
        listOf(
            "app.komikku.beta_2026-12-19_12-17.tachibk",
            "app_clarals_mangaswipe_beta_2026-12-19_12-17.tachibk",
            "app.clarals.mangaswipe_2026-12-19_12-17.tachibk",
            "Miauyomi_2026-12-19_12-17Xtachibk",
            "Miauyomi_2026-12-19_12-17.tachibk.zip",
        ).forEach { filename.timestamp(it) shouldBe null }
        filename.timestamp(null) shouldBe null
        filename.timestamp("Miauyomi_2026-12-19_12-17.tachibk") shouldBe "2026-12-19_12-17"
    }
}
