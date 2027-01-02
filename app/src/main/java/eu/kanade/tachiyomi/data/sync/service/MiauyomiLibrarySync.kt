package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.tachiyomi.data.backup.create.creators.SourcesBackupCreator
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.restore.restoreBackupSourceMetadata
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauSession
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.MangaMapper.mapManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class MiauyomiLibrarySync(
    private val context: Context,
    private val handler: DatabaseHandler = Injekt.get(),
    private val account: MiauAccount = MiauAccount.get(context),
    private val client: OkHttpClient = defaultClient,
    // KMK -->
    private val backupGateway: MiauyomiBackupGateway? = null,
    // KMK <--
) {
    // No app settings, source credentials, preferences, history logs, files, covers, downloads or notes.
    private val json = Json { encodeDefaults = true }
    private val emptyJson = JsonObject(emptyMap())

    @Serializable
    private data class Row(val revision: Long, val payload: MiauyomiLibrarySnapshot)

    @Serializable
    private data class SaveRequest(
        @SerialName("expected_revision") val revision: Long,
        val snapshot: MiauyomiLibrarySnapshot,
    )

    suspend fun sync() = syncLock.withLock {
        val session = account.session() ?: error("Entre na Conta Miau para sincronizar.")
        val local = readLibrary()
        repeat(3) {
            val row = fetch(session)
            val merged = MiauyomiLibrarySnapshot.merge(local, row?.payload ?: MiauyomiLibrarySnapshot())
            requireSameAccount(session)
            val accepted = if (row?.payload == merged) true else save(session, row?.revision ?: 0, merged)
            if (accepted) {
                requireSameAccount(session)
                apply(merged)
                return@withLock
            }
        }
        error("A biblioteca mudou em outro aparelho. Tente sincronizar novamente.")
    }

    // KMK -->
    suspend fun syncManually() {
        val v2 = MiauyomiBackupV2Client.forManualSync(account) ?: return sync()
        syncLock.withLock {
            val session = account.session() ?: error("Entre na Conta Miau para sincronizar.")
            val local = readLibrary(forBackup = true)
            val merged = v2.syncLibrary(session, local) {
                fetch(session)?.payload ?: MiauyomiLibrarySnapshot()
            }
            account.withCurrentRestoreSession(session) {
                apply(merged, largeSync = true)
            }
        }
    }

    suspend fun backupLibrary(): BackupManifest = syncLock.withLock {
        val backup = MiauyomiLibraryBackup(checkNotNull(backupGateway) { "Backup S3 indisponível." })
        val session = checkNotNull(account.session())
        backup.save(session, { readLibrary(forBackup = true) }, { requireSameAccount(session) })
    }

    suspend fun restoreLibrary(snapshotId: String) = syncLock.withLock {
        val backup = MiauyomiLibraryBackup(checkNotNull(backupGateway) { "Backup S3 indisponível." })
        val session = checkNotNull(account.session())
        val library = backup.readForRestore(session, snapshotId)
        // The V1 cloud snapshot has no aggregate membership or chapter ownership mappings.
        require(
            library.manga.none { it.sourceId.toLong() == MERGED_SOURCE_ID } &&
                library.sources.none { it.id.toLong() == MERGED_SOURCE_ID },
        ) { "Use um backup local do Miauyomi para restaurar fontes agregadas." }
        account.withCurrentRestoreSession(session) {
            apply(library, restoring = true)
        }
    }
    // KMK <--

    private suspend fun requireSameAccount(session: MiauSession) {
        check(account.session()?.ownerId == session.ownerId) { "A Conta Miau mudou durante a sincronização." }
    }

    private fun request(session: MiauSession, path: String): Request.Builder = Request.Builder()
        .url("${session.supabaseUrl.toString().trimEnd('/')}/rest/v1/$path")
        .header("apikey", session.publishableKey)
        .header("Authorization", "Bearer ${session.accessToken}")
        .header("Accept", "application/json")

    private suspend fun fetch(session: MiauSession): Row? =
        client.newCall(request(session, "miauyomi_library_sync?select=revision,payload&limit=2").build())
            .await().use { response ->
                if (!response.isSuccessful) throw IOException("Conta Miau: leitura indisponível (${response.code}).")
                val source = response.body.source()
                check(!source.request(MAX_BYTES + 4096L)) { "A biblioteca na nuvem excede o limite." }
                val rows = json.decodeFromString<List<Row>>(source.readUtf8())
                check(rows.size <= 1 && rows.all { it.revision > 0 }) { "Resposta inesperada da Conta Miau." }
                rows.singleOrNull()?.also { it.payload.validate() }
            }

    private suspend fun save(session: MiauSession, revision: Long, library: MiauyomiLibrarySnapshot): Boolean {
        val snapshot = json.encodeToString(library)
        check(snapshot.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "A biblioteca excede o limite da Conta Miau." }
        val body = json.encodeToString(SaveRequest(revision, library)).toRequestBody("application/json".toMediaType())
        val req = request(session, "rpc/miauyomi_save_library").post(body).build()
        return client.newCall(req).await().use { response ->
            if (!response.isSuccessful) throw IOException("Conta Miau: gravação indisponível (${response.code}).")
            when (val value = json.decodeFromString<Long?>(response.body.string())) {
                null -> false
                revision + 1 -> true
                else -> error("Revisão inesperada da Conta Miau: $value.")
            }
        }
    }

    // KMK -->
    internal suspend fun readLibrary(forBackup: Boolean = false): MiauyomiLibrarySnapshot {
        fun limitText(value: String, maximum: Int): String = if (forBackup) value else value.take(maximum)
        // KMK <--
        val (categories, works) = handler.await(inTransaction = true) {
            val categories = categoriesQueries.getCategories().executeAsList()
                // KMK -->
                // The unnamed system category (id 0) is implicit, not a DTO category.
                .filter { !forBackup || it.id != 0L }
                .map { it.name }
                .filter { forBackup || (it.isNotBlank() && it.length <= 256) }
            val categorySet = categories.toHashSet()
            // KMK <--
            // Only the large-backup export sees explicitly restored, untracked works.
            val restoredIds = if (forBackup) {
                miauyomi_backup_membershipQueries.getMangaIds().executeAsList().toHashSet()
            } else {
                emptySet()
            }
            val works = mangasQueries.getAllManga(::mapManga).executeAsList().mapNotNull { manga ->
                // KMK -->
                val skipInvalid = !forBackup &&
                    (manga.ogTitle.isBlank() || !MiauyomiLibrarySnapshot.isSafeLocator(manga.url))
                if ((!manga.favorite && manga.favoriteModifiedAt == null && manga.id !in restoredIds) ||
                    manga.source == 0L || manga.source == MERGED_SOURCE_ID || skipInvalid
                ) {
                    // KMK <--
                    return@mapNotNull null
                }
                val chapters = chaptersQueries.getChaptersByMangaId(
                    manga.id,
                    0,
                    Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                    Manga.CHAPTER_SHOW_BOOKMARKED,
                ).executeAsList().mapNotNull chapterMap@{ chapter ->
                    // KMK -->
                    val unstarted = !chapter.read && chapter.last_page_read == 0L && chapter.version == 0L
                    if (!forBackup &&
                        (unstarted || !MiauyomiLibrarySnapshot.isSafeLocator(chapter.url) || !chapter.chapter_number.isFinite())
                    ) {
                        // KMK <--
                        return@chapterMap null
                    }
                    MiauyomiLibrarySnapshot.Progress(
                        locator = chapter.url,
                        // KMK -->
                        title = limitText(chapter.name, 512),
                        // KMK <--
                        read = chapter.read,
                        page = chapter.last_page_read.coerceAtLeast(0),
                        version = chapter.version.coerceAtLeast(0),
                        number = chapter.chapter_number,
                        order = chapter.source_order,
                    )
                    // KMK -->
                }.let { if (forBackup) it else it.distinctBy { chapter -> chapter.locator } }.sortedBy { it.locator }
                // KMK <--
                MiauyomiLibrarySnapshot.Work(
                    sourceId = manga.source.toString(),
                    locator = manga.url,
                    // KMK -->
                    title = limitText(manga.ogTitle, 512),
                    // KMK <--
                    favorite = manga.favorite,
                    favoriteChangedAt = manga.favoriteModifiedAt?.coerceAtLeast(0) ?: 0,
                    addedAt = manga.dateAdded.coerceAtLeast(0),
                    categories = categoriesQueries.getCategoriesByMangaId(manga.id).executeAsList()
                        .map { it.name }.filter { it in categorySet }.distinct().sorted(),
                    chapters = chapters,
                )
            }
            // KMK -->
            val selectedWorks = if (forBackup) works else works.distinctBy { it.key }
            categories.distinct() to selectedWorks
            // KMK <--
        }
        val sources = SourcesBackupCreator()(works.map { BackupManga(source = it.sourceId.toLong(), url = it.locator) })
            .map {
                MiauyomiLibrarySnapshot.Source(
                    id = it.sourceId.toString(),
                    // KMK -->
                    name = limitText(it.name, 256),
                    language = limitText(it.lang, 32),
                    extensionName = it.extensionName?.let { name -> limitText(name, 256) },
                    // KMK <--
                    extensionPackage = MiauyomiLibrarySnapshot.safeExtensionPackage(it.extensionPackage),
                )
            }.sortedBy { it.id }
        return MiauyomiLibrarySnapshot(manga = works, categories = categories, sources = sources)
    }

    // KMK -->
    private suspend fun apply(
        library: MiauyomiLibrarySnapshot,
        restoring: Boolean = false,
        largeSync: Boolean = false,
    ) {
        // The gzip reader has already validated the entire snapshot before taking the account lock.
        if (!restoring) library.validate()
        // KMK <--
        handler.await(inTransaction = true) {
            val existing = categoriesQueries.getCategories().executeAsList()
            val categoryIds = existing.associate { it.name to it.id }.toMutableMap()
            var nextOrder = (existing.maxOfOrNull { it.order } ?: 0) + 1
            library.categories.forEach { name ->
                if (name !in categoryIds) {
                    categoriesQueries.insert(name = name, order = nextOrder++, flags = 0, hidden = 0L)
                    categoryIds[name] = categoriesQueries.selectLastInsertedRowId().executeAsOne()
                }
            }
            library.manga.forEach { work ->
                val source = work.sourceId.toLong()
                if (source == 0L || source == MERGED_SOURCE_ID) return@forEach
                val old = mangasQueries.getMangaByUrlAndSource(work.locator, source).executeAsOneOrNull()
                // KMK -->
                if (!restoring && !largeSync && old == null && !work.favorite) return@forEach
                // KMK <--
                val mangaId = old?._id ?: run {
                    mangasQueries.insert(
                        source = source, url = work.locator, artist = null, author = null,
                        description = null, genre = null, title = work.title, status = 0,
                        // KMK -->
                        thumbnailUrl = null, favorite = work.favorite, lastUpdate = 0, nextUpdate = 0,
                        // KMK <--
                        initialized = false, viewerFlags = 0, chapterFlags = 0, coverLastModified = 0,
                        dateAdded = work.addedAt, updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
                        calculateInterval = 0, version = 0, notes = "", memo = emptyJson,
                    )
                    mangasQueries.selectLastInsertedRowId().executeAsOne().also {
                        // KMK -->
                        if ((!restoring && !largeSync) || work.favoriteChangedAt != 0L) {
                            mangasQueries.setFavoriteModifiedAt(work.favoriteChangedAt, it)
                        }
                        // KMK <--
                    }
                }
                // KMK -->
                // Keep unknown favorite timestamps null. The backup-only marker is local and
                // transactional; ordinary catalog rows and V1 sync selection stay unchanged.
                if ((restoring || largeSync) && !(old?.favorite ?: work.favorite) &&
                    (if (old == null) work.favoriteChangedAt == 0L else old.favorite_modified_at == null)
                ) {
                    miauyomi_backup_membershipQueries.markRestored(mangaId)
                }
                val mergeFavorite = !restoring && old != null &&
                    work.favoriteChangedAt >= (old.favorite_modified_at ?: 0)
                if (mergeFavorite && old?.favorite != work.favorite) {
                    mangasQueries.applyMiauFavorite(work.favorite, mangaId)
                    mangasQueries.setFavoriteModifiedAt(work.favoriteChangedAt, mangaId)
                }
                if (work.categories.isNotEmpty() && (old == null || (work.favorite && mergeFavorite))) {
                    val assigned = if (old == null) {
                        emptySet()
                    } else {
                        categoriesQueries.getCategoriesByMangaId(mangaId).executeAsList().map { it.id }.toSet()
                    }
                    work.categories.distinct().mapNotNull(categoryIds::get).filterNot(assigned::contains).forEach {
                        mangas_categoriesQueries.insert(mangaId, it)
                    }
                }

                val localChapterUrls = if (restoring && old != null && work.chapters.isNotEmpty()) {
                    chaptersQueries.getChaptersByMangaId(
                        mangaId,
                        0,
                        Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                        Manga.CHAPTER_SHOW_BOOKMARKED,
                    ).executeAsList().mapTo(mutableSetOf()) { it.url }
                } else {
                    emptySet()
                }
                work.chapters.forEach chapterLoop@{ progress ->
                    if (progress.locator in localChapterUrls) return@chapterLoop
                    val chapter = if (restoring) {
                        null
                    } else {
                        val matches = chaptersQueries.getChapterByUrlAndMangaId(progress.locator, mangaId).executeAsList()
                        check(!largeSync || matches.size <= 1) { "Capítulo duplicado durante a sincronização." }
                        matches.singleOrNull()
                    }
                    if (chapter == null) {
                        // KMK <--
                        chaptersQueries.insert(
                            mangaId = mangaId, url = progress.locator, name = progress.title, scanlator = null,
                            read = progress.read, bookmark = false, lastPageRead = progress.page,
                            chapterNumber = progress.number, sourceOrder = progress.order, dateFetch = 0,
                            dateUpload = 0, version = progress.version, memo = emptyJson, manualOrder = null,
                        )
                    } else {
                        val readAdvanced = progress.read && !chapter.read
                        val pageAdvanced = progress.read == chapter.read && progress.page > chapter.last_page_read
                        val newer = progress.version > chapter.version ||
                            (progress.version == chapter.version && (readAdvanced || pageAdvanced))
                        if (newer) chaptersQueries.applyMiauProgress(progress.read, progress.page, progress.version, chapter._id)
                    }
                }
            }
            // KMK -->
            if (!restoring) {
                mangasQueries.resetIsSyncing()
                chaptersQueries.resetIsSyncing()
            }
            // KMK <--
        }
        restoreBackupSourceMetadata(
            context,
            library.sources.map {
                BackupSource(it.name, it.id.toLong(), it.language, it.extensionName, it.extensionPackage)
            },
            library.manga.map { it.sourceId.toLong() }.toSet(),
        )
    }

    private companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        val syncLock = Mutex()
        val defaultClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
