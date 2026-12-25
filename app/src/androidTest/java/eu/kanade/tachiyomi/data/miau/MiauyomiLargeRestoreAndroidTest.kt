package eu.kanade.tachiyomi.data.miau

import android.net.Uri
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.DefaultAndroidxSqliteConnectionFactory
import com.eygraber.sqldelight.androidx.driver.FileProvider
import eu.kanade.tachiyomi.data.backup.restore.readBackupExtensionReference
import eu.kanade.tachiyomi.data.sync.service.BackupHead
import eu.kanade.tachiyomi.data.sync.service.BackupIntegrity
import eu.kanade.tachiyomi.data.sync.service.BackupManifest
import eu.kanade.tachiyomi.data.sync.service.BackupUpload
import eu.kanade.tachiyomi.data.sync.service.MiauyomiBackupGateway
import eu.kanade.tachiyomi.data.sync.service.MiauyomiBackupGzip
import eu.kanade.tachiyomi.data.sync.service.MiauyomiLibrarySnapshot
import eu.kanade.tachiyomi.data.sync.service.MiauyomiLibrarySync
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.Chapters
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.DateColumnAdapter
import tachiyomi.data.History
import tachiyomi.data.Mangas
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.domain.source.repository.StubSourceRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.InputStream
import java.util.zip.GZIPInputStream

@RunWith(AndroidJUnit4::class)
class MiauyomiLargeRestoreAndroidTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database: DatabaseHandler = Injekt.get()
    private var owner = OWNER
    private val request: (String, Map<String, String>?, String?) -> JSONObject = { path, _, _ ->
        when (path) {
            "token" -> JSONObject()
                .put("access_token", "restore-fixture-access")
                .put("expires_in", 3600)
                .put("token_type", "Bearer")
                .put("refresh_token", "restore-fixture-refresh")
            "userinfo" -> JSONObject()
                .put("sub", owner)
                .put("email_verified", true)
                .put("email", "restore-fixture@example.invalid")
            else -> error("Unexpected fixture endpoint")
        }
    }
    private val account = MiauAccount(context, request)

    @Test
    fun largeRestoreAddsMissingRowsAndKeepsLocalChangesOnRetry() = runBlocking {
        val sourceId = 62844709010902L
        val category = "Estante da restauração grande"
        val localCategory = "Estante local"
        val source = MiauyomiLibrarySnapshot.Source(
            id = sourceId.toString(),
            name = "Fonte sintética local",
            language = "pt",
            extensionName = "Extensão local",
            extensionPackage = "fixture.restore.local",
        )
        val existingWork = work("/large-restore/0", sourceId, localCategory).copy(
            title = "Título editado localmente",
            favorite = true,
            favoriteChangedAt = 1,
            chapters = listOf(chapter("/large-restore/0", 0).copy(title = "Capítulo local", version = 1, page = 2)),
        )
        val localOnly = work("/large-restore/only-local", sourceId, localCategory)
        val local = MiauyomiLibrarySnapshot(
            manga = listOf(existingWork, localOnly),
            categories = listOf(localCategory),
            sources = listOf(source),
        )
        val restored = MiauyomiLibrarySnapshot(
            manga = List(210) { index ->
                work("/large-restore/$index", sourceId, category).copy(
                    favorite = index != 0 && index % 2 == 0,
                    favoriteChangedAt = if (index == 209) 0 else 42,
                    addedAt = if (index == 209) 0 else 7,
                    categories = if (index == 209) emptyList() else listOf(category),
                    chapters = List(100) { chapterIndex ->
                        val chapter = chapter("/large-restore/$index", chapterIndex)
                        when {
                            index == 0 && chapterIndex == 0 -> chapter.copy(read = true, version = 42)
                            index == 209 -> chapter.copy(read = false, page = 0, version = 0)
                            else -> chapter
                        }
                    },
                )
            },
            categories = listOf(category),
            sources = listOf(source.copy(name = "Fonte do backup", extensionName = "Extensão do backup")),
        )
        val gateway = RestoreGateway(local)
        val sync = MiauyomiLibrarySync(context, database, account, backupGateway = gateway)
        signIn(OWNER)
        try {
            sync.restoreLibrary(SNAPSHOT_ID)
            gateway.load(restored)
            assertTrue(gateway.expandedBytes() > 2 * 1024 * 1024)
            repeat(2) { sync.restoreLibrary(SNAPSHOT_ID) }
            database.await(inTransaction = true) {
                assertEquals(1, categoriesQueries.getCategories().executeAsList().count { it.name == category })
                assertEquals(
                    211,
                    mangasQueries.getAllMangaSourceAndUrl().executeAsList().count { it.source == sourceId },
                )
                restored.manga.forEach { expected ->
                    val existing = expected.locator == existingWork.locator
                    val manga = mangasQueries.getMangaByUrlAndSource(expected.locator, sourceId).executeAsOne()
                    assertEquals(if (existing) existingWork.title else expected.title, manga.title)
                    assertEquals(if (existing) existingWork.favorite else expected.favorite, manga.favorite)
                    val favoriteChangedAt = if (existing) 1L else expected.favoriteChangedAt.takeUnless { it == 0L }
                    assertEquals(favoriteChangedAt, manga.favorite_modified_at)
                    assertEquals(expected.addedAt, manga.date_added)
                    assertEquals(
                        if (existing) listOf(localCategory) else expected.categories,
                        categoriesQueries.getCategoriesByMangaId(manga._id).executeAsList().map { it.name },
                    )
                    val chapters = chaptersQueries.getChaptersByMangaId(manga._id, 0, 0, 0).executeAsList()
                    assertEquals(expected.chapters.size, chapters.size)
                    val byLocator = chapters.associateBy { it.url }
                    for ((index, backupChapter) in expected.chapters.withIndex()) {
                        val preserved = if (existing && index == 0) existingWork.chapters.single() else backupChapter
                        val actual = byLocator.getValue(backupChapter.locator)
                        assertEquals(preserved.title, actual.name)
                        assertEquals(preserved.read, actual.read)
                        assertEquals(preserved.page, actual.last_page_read)
                        assertEquals(preserved.version, actual.version)
                        assertEquals(preserved.number, actual.chapter_number, 0.0)
                        assertEquals(preserved.order, actual.source_order)
                    }
                }
                assertFalse(mangasQueries.getMangaByUrlAndSource(localOnly.locator, sourceId).executeAsOne().favorite)
            }
            assertEquals(source.name, Injekt.get<StubSourceRepository>().getStubSource(sourceId)?.name)
            val extension = readBackupExtensionReference(context, sourceId)
            assertEquals(source.extensionName, extension.name)
            assertEquals(source.extensionPackage, extension.packageName)

            // Exercise the exact large-backup export, gzip and checksum after reopening the service.
            val reopened = MiauyomiLibrarySync(context, database, account, backupGateway = gateway)
            val zero = restored.manga.last()
            val cacheLocator = "/large-restore/catalog-cache"
            database.await(inTransaction = true) {
                assertEquals("", categoriesQueries.getCategory(0).executeAsOne().name)
                insertCacheWork(sourceId, cacheLocator)
            }
            gateway.allowBackup = true
            val manifest = reopened.backupLibrary()
            val roundtrip = gateway.decodeBackup(manifest)
            assertTrue(roundtrip.categories.none { it.isBlank() })
            assertTrue(category in roundtrip.categories && localCategory in roundtrip.categories)
            val works = roundtrip.manga.filter { it.sourceId == sourceId.toString() }.associateBy { it.locator }
            assertEquals(211, works.size)
            assertFalse(works.containsKey(cacheLocator))
            assertEquals(zero.copy(chapters = zero.chapters.sortedBy { it.locator }), works.getValue(zero.locator))
            assertEquals(21_000, restored.manga.sumOf { works.getValue(it.locator).chapters.size })
            assertEquals(
                existingWork.chapters.single(),
                works.getValue(existingWork.locator).chapters.first { it.locator == existingWork.chapters.single().locator },
            )
            assertEquals(localOnly, works.getValue(localOnly.locator))
            assertFalse(reopened.readLibrary().manga.any { it.sourceId == zero.sourceId && it.locator == zero.locator })

            // An ordinary cleanup/delete must clear membership, even if the URL returns to the catalog.
            database.await(inTransaction = true) {
                val id = mangasQueries.getMangaByUrlAndSource(zero.locator, sourceId).executeAsOne()._id
                assertTrue(id in miauyomi_backup_membershipQueries.getMangaIds().executeAsList())
                mangasQueries.deleteById(id)
                assertFalse(id in miauyomi_backup_membershipQueries.getMangaIds().executeAsList())
                insertCacheWork(sourceId, zero.locator)
            }
            assertFalse(reopened.readLibrary(forBackup = true).manga.any { it.key == zero.key })
        } finally {
            account.signOut()
        }
    }

    @Test
    fun aggregateSourceIsRejectedBeforeAnyWrites() = runBlocking {
        val sourceId = 62844709010903L
        val category = "Estante inválida"
        val valid = work("/restore/regular", sourceId, category)
        val merged = work("/restore/aggregate", MERGED_SOURCE_ID, category)
        val aggregate = MiauyomiLibrarySnapshot.Source(MERGED_SOURCE_ID.toString(), "Agregada")
        val gateway = RestoreGateway(MiauyomiLibrarySnapshot(manga = listOf(valid, merged), categories = listOf(category)))
        signIn(OWNER)
        try {
            val sync = MiauyomiLibrarySync(context, database, account, backupGateway = gateway)
            repeat(2) {
                val failure = runCatching { sync.restoreLibrary(SNAPSHOT_ID) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException && failure.message.orEmpty().contains("agregadas"))
                assertMissing(valid, category)
                assertMissing(merged, category)
                gateway.load(
                    MiauyomiLibrarySnapshot(manga = listOf(valid), categories = listOf(category), sources = listOf(aggregate)),
                )
            }
            assertNull(Injekt.get<StubSourceRepository>().getStubSource(MERGED_SOURCE_ID))
        } finally {
            account.signOut()
        }
    }

    @Test
    fun accountSwitchAndSameOwnerSignInInvalidatePendingRestore() = runBlocking {
        val sourceId = 62844709010904L
        val category = "Estante da sessão antiga"
        val pending = work("/restore/stale-session", sourceId, category)
        val gateway = RestoreGateway(MiauyomiLibrarySnapshot(manga = listOf(pending), categories = listOf(category)))
        val sync = MiauyomiLibrarySync(context, database, account, backupGateway = gateway)
        // Another MiauAccount instance simulates sign-out and sign-in through a separate app entry point.
        val otherAccount = MiauAccount(context, request)
        try {
            for (nextOwner in listOf(OTHER_OWNER, OWNER)) {
                signIn(OWNER)
                gateway.onDownload = {
                    otherAccount.signOut()
                    signIn(nextOwner, otherAccount)
                }
                val failure = runCatching { sync.restoreLibrary(SNAPSHOT_ID) }.exceptionOrNull()
                assertTrue(failure is IllegalStateException && failure.message.orEmpty().contains("sessão"))
                assertMissing(pending, category)
            }
            gateway.onDownload = {}
            sync.restoreLibrary(SNAPSHOT_ID)
            database.await {
                assertEquals(pending.title, mangasQueries.getMangaByUrlAndSource(pending.locator, sourceId).executeAsOne().title)
            }
        } finally {
            otherAccount.signOut()
        }
    }

    @Test
    fun migrationAddsEmptyMembershipAndCascadesOnDelete() {
        val name = "miauyomi-membership-migration-fixture.db"
        context.deleteDatabase(name)
        val driver = AndroidxSqliteDriver(
            connectionFactory = DefaultAndroidxSqliteConnectionFactory(BundledSQLiteDriver()),
            databaseType = AndroidxSqliteDatabaseType.FileProvider(context, name),
            schema = Database.Schema,
            configuration = AndroidxSqliteConfiguration(isForeignKeyConstraintsEnabled = true),
        )
        try {
            val db = Database(
                driver = driver,
                historyAdapter = History.Adapter(last_readAdapter = DateColumnAdapter),
                mangasAdapter = Mangas.Adapter(
                    genreAdapter = StringListColumnAdapter,
                    update_strategyAdapter = UpdateStrategyColumnAdapter,
                    memoAdapter = MemoColumnAdapter,
                ),
                chaptersAdapter = Chapters.Adapter(memoAdapter = MemoColumnAdapter),
            )
            // The preceding schema differs only by this table. Recreate its structure
            // in the isolated database, then exercise the generated 50 -> 51 migration.
            db.insertCacheWork(62844709010905L, "/migration/old")
            val original = db.mangasQueries.getMangaByUrlAndSource("/migration/old", 62844709010905L).executeAsOne()
            driver.execute(null, "DROP TABLE miauyomi_backup_membership", 0)
            Database.Schema.migrate(driver, 50, 51)
            assertTrue(db.miauyomi_backup_membershipQueries.getMangaIds().executeAsList().isEmpty())
            assertEquals(
                original,
                db.mangasQueries.getMangaByUrlAndSource("/migration/old", 62844709010905L).executeAsOne(),
            )
            repeat(2) { db.miauyomi_backup_membershipQueries.markRestored(original._id) }
            assertEquals(listOf(original._id), db.miauyomi_backup_membershipQueries.getMangaIds().executeAsList())
            db.mangasQueries.deleteById(original._id)
            assertTrue(db.miauyomi_backup_membershipQueries.getMangaIds().executeAsList().isEmpty())
        } finally {
            driver.close()
            context.deleteDatabase(name)
        }
    }

    private fun Database.insertCacheWork(sourceId: Long, locator: String) {
        mangasQueries.insert(
            source = sourceId, url = locator, artist = null, author = null,
            description = null, genre = null, title = "Catálogo", status = 0,
            thumbnailUrl = null, favorite = false, lastUpdate = 0, nextUpdate = 0,
            initialized = false, viewerFlags = 0, chapterFlags = 0, coverLastModified = 0,
            dateAdded = 0, updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
            calculateInterval = 0, version = 0, notes = "", memo = JsonObject(emptyMap()),
        )
    }

    private suspend fun signIn(nextOwner: String, target: MiauAccount = account) {
        owner = nextOwner
        val authorization = target.prepareSignIn()
        target.completeSignIn(
            Uri.parse(authorization.getQueryParameter("redirect_uri")).buildUpon()
                .appendQueryParameter("code", "restore-fixture-code")
                .appendQueryParameter("state", authorization.getQueryParameter("state"))
                .build(),
        )
    }

    private suspend fun assertMissing(work: MiauyomiLibrarySnapshot.Work, category: String) = database.await {
        assertNull(mangasQueries.getMangaByUrlAndSource(work.locator, work.sourceId.toLong()).executeAsOneOrNull())
        assertFalse(categoriesQueries.getCategories().executeAsList().any { it.name == category })
    }

    private fun work(locator: String, sourceId: Long, category: String) = MiauyomiLibrarySnapshot.Work(
        sourceId = sourceId.toString(),
        locator = locator,
        title = "Obra $locator",
        favorite = false,
        favoriteChangedAt = 42,
        addedAt = 7,
        categories = listOf(category),
    )

    private fun chapter(locator: String, index: Int) = MiauyomiLibrarySnapshot.Progress(
        locator = "$locator/chapter/$index",
        title = "Capítulo $index",
        read = index % 4 == 2,
        page = index.toLong() % 3,
        version = index.toLong() % 3,
        number = index + 0.5,
        order = index.toLong(),
    )

    private class RestoreGateway(snapshot: MiauyomiLibrarySnapshot) : MiauyomiBackupGateway {
        private var packed = MiauyomiBackupGzip.encode(snapshot)
        var onDownload: suspend () -> Unit = {}
        var allowBackup = false
        private var uploaded: ByteArray? = null

        fun load(snapshot: MiauyomiLibrarySnapshot) {
            packed = MiauyomiBackupGzip.encode(snapshot)
        }

        fun expandedBytes(): Int = GZIPInputStream(packed.inputStream()).use { it.readBytes().size }

        override suspend fun manifest(session: MiauSession, snapshotId: String): BackupManifest = BackupManifest(
            head = BackupHead("fixture-generation", 1),
            id = snapshotId,
            integrity = BackupIntegrity(packed.size, MiauyomiBackupGzip.sha256(packed)),
        )

        override suspend fun download(session: MiauSession, manifest: BackupManifest): InputStream {
            onDownload()
            return packed.inputStream()
        }

        fun decodeBackup(manifest: BackupManifest): MiauyomiLibrarySnapshot =
            MiauyomiBackupGzip.decode(checkNotNull(uploaded).inputStream(), manifest.integrity)

        override suspend fun head(session: MiauSession): BackupHead {
            check(allowBackup) { "Restore must not write to the gateway" }
            return BackupHead("fixture-generation", 1)
        }

        override suspend fun reserve(session: MiauSession, head: BackupHead, integrity: BackupIntegrity): BackupUpload {
            check(allowBackup)
            return BackupUpload("roundtrip", head, integrity)
        }

        override suspend fun upload(session: MiauSession, reservation: BackupUpload, packed: ByteArray): String {
            check(allowBackup)
            assertEquals(reservation.integrity.bytes, packed.size)
            assertEquals(reservation.integrity.sha256, MiauyomiBackupGzip.sha256(packed))
            uploaded = packed.copyOf()
            return "fixture-version"
        }

        override suspend fun commit(session: MiauSession, reservation: BackupUpload, objectVersion: String): BackupManifest {
            check(allowBackup && uploaded != null)
            assertEquals("fixture-version", objectVersion)
            return BackupManifest(
                reservation.head.copy(revision = reservation.head.revision + 1),
                reservation.id,
                reservation.integrity,
            )
        }
    }

    private companion object {
        const val OWNER = "dc6a6325-b91c-4d1b-a2d0-13b74744ff44"
        const val OTHER_OWNER = "ec6a6325-b91c-4d1b-a2d0-13b74744ff44"
        const val SNAPSHOT_ID = "fixture-restore"
    }
}
