package eu.kanade.tachiyomi.data.backup.create

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.util.Calendar

class LocalBackupFilenameTest {
    private val date = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.DECEMBER, 19, 12, 17)
    }.time

    @Test
    fun `isolates variant names even when timestamps match`() {
        val prefixes = mapOf(
            "app.clarals.mangaswipe" to "Miauyomi",
            "app.clarals.mangaswipe.beta" to "Miauyomi_beta",
            "app.clarals.mangaswipe.dev" to "Miauyomi_dev",
            "app.clarals.mangaswipe.rt" to "Miauyomi_rt",
            "app.clarals.mangaswipe.foss" to "Miauyomi_foss",
            "app.clarals.mangaswipe.benchmark" to "Miauyomi_benchmark",
            "app.example.unknown" to "app.example.unknown",
        )
        val names = prefixes.mapValues { (_, prefix) -> "${prefix}_2026-12-19_12-17.tachibk" }
        prefixes.keys.forEach { appId ->
            val filename = LocalBackupFilename(appId)
            filename.create(date) shouldBe names.getValue(appId)
            prefixes.keys.forEach { otherId ->
                val expected = if (appId == otherId) "2026-12-19_12-17" else null
                filename.timestamp(names.getValue(otherId)) shouldBe expected
                filename.timestamp("${otherId}_2026-12-19_12-17.tachibk") shouldBe expected
            }
        }
        names.values.toSet().size shouldBe prefixes.size
    }

    @Test
    fun `rotates only eligible own files chronologically keeping the freshly written backup`() {
        val filename = LocalBackupFilename("app.clarals.mangaswipe")
        data class File(val name: String, val isFile: Boolean = true)
        val oldest = File("app.clarals.mangaswipe_2026-12-19_12-17.tachibk")
        val fresh = File("Miauyomi_2026-12-18_12-17.tachibk")
        val backups = listOf(
            oldest,
            File("Miauyomi_2026-12-21_12-17.tachibk"),
            File("app.clarals.mangaswipe_2026-12-23_12-17.tachibk"),
            File("Miauyomi_2026-12-22_12-17.tachibk"),
            File("Miauyomi_2026-12-17_12-17.tachibk", isFile = false),
            File("Miauyomi_beta_2026-12-16_12-17.tachibk"),
            File("app.komikku.beta_2026-12-15_12-17.tachibk"),
            fresh,
        )
        filename.olderBackups(
            files = backups,
            keep = 3,
            name = { it.name },
            eligible = { it.isFile && it != fresh },
        ) shouldBe listOf(oldest)
    }

    @Test
    fun `does not rotate unrelated backups or malformed names`() {
        val filename = LocalBackupFilename("app.clarals.mangaswipe.beta")
        listOf(
            "app.komikku.beta_2026-12-19_12-17.tachibk",
            "app_clarals_mangaswipe_beta_2026-12-19_12-17.tachibk",
            "app.clarals.mangaswipe_2026-12-19_12-17.tachibk",
            "Miauyomi_2026-12-19_12-17.tachibk",
            "Miauyomi_beta_2026-12-19_12-17Xtachibk",
            "Miauyomi_beta_2026-12-19_12-17.tachibk.zip",
        ).forEach { filename.timestamp(it) shouldBe null }
        filename.timestamp(null) shouldBe null
        filename.timestamp("Miauyomi_beta_2026-12-19_12-17.tachibk") shouldBe "2026-12-19_12-17"
    }
}
