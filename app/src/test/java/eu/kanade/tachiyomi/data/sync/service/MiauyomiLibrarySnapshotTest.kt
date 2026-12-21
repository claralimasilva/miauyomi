package eu.kanade.tachiyomi.data.sync.service

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MiauyomiLibrarySnapshotTest {
    @Test
    fun firstSyncKeepsBothLibrariesAndRestoresProgress() {
        val local = MiauyomiLibrarySnapshot(manga = listOf(work("/local"), work("/both")))
        val remote = MiauyomiLibrarySnapshot(
            manga = listOf(work("/remote"), work("/both").copy(chapters = listOf(progress(read = true, version = 1)))),
        )
        val result = MiauyomiLibrarySnapshot.merge(local, remote)
        assertEquals(setOf("/local", "/both", "/remote"), result.manga.map { it.locator }.toSet())
        assertTrue(result.manga.single { it.locator == "/both" }.chapters.single().read)
    }

    @Test
    fun newerExplicitUnreadWinsAndOlderFavoriteCannotUndoRemoval() {
        val local = MiauyomiLibrarySnapshot(
            manga = listOf(work("/both").copy(chapters = listOf(progress(read = true, version = 1)))),
        )
        val remote = MiauyomiLibrarySnapshot(
            manga = listOf(
                work("/both").copy(
                    favorite = false,
                    favoriteChangedAt = 2,
                    chapters = listOf(progress(read = false, version = 2)),
                ),
            ),
        )
        val result = MiauyomiLibrarySnapshot.merge(local, remote).manga.single()
        assertFalse(result.favorite)
        assertFalse(result.chapters.single().read)
    }

    @Test
    fun payloadHasOnlyAllowListedFieldsAndRejectsSensitiveLocators() {
        val fixture = MiauyomiLibrarySnapshot(manga = listOf(work("/ok")))
        val json = Json { encodeDefaults = true }
        val wire = json.encodeToString(fixture)
        assertEquals(fixture, json.decodeFromString<MiauyomiLibrarySnapshot>(wire))
        listOf("thumbnail", "privatePreferences", "tracking", "download", "cookie", "notes").forEach {
            assertFalse(wire.contains(it, ignoreCase = true))
        }
        listOf(
            "file:///sdcard/book.cbz",
            "/storage/emulated/0/books",
            "https://name:pass@example.com/path",
            "https://example.com/manga?token=secret",
            "content://library",
            "//private.example/book",
        ).forEach { assertFalse(MiauyomiLibrarySnapshot.isSafeLocator(it)) }
    }

    private fun work(path: String) =
        MiauyomiLibrarySnapshot.Work("70", path, "Obra", true, 1, 1)

    private fun progress(read: Boolean, version: Long) =
        MiauyomiLibrarySnapshot.Progress("/chapter", "Capítulo", read, 0, version, 1.0, 1)
}
