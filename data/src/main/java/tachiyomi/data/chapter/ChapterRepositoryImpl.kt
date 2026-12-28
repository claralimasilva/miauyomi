package tachiyomi.data.chapter

import kotlinx.coroutines.flow.Flow
import logcat.LogPriority
import tachiyomi.core.common.util.lang.toLong
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga

class ChapterRepositoryImpl internal constructor(
    private val handler: DatabaseHandler,
    private val fixtureSession: () -> MiauboxdFixtureSession?,
    private val captureOwner: (suspend (suspend (String?) -> Unit) -> Unit)? = null,
    private val onQueued: () -> Unit = {},
) : ChapterRepository {

    // KMK -->
    // Normal application construction cannot capture events until a real session
    // and consent authority are independently implemented.
    constructor(handler: DatabaseHandler) : this(handler, { null })

    constructor(
        handler: DatabaseHandler,
        captureOwner: suspend (suspend (String?) -> Unit) -> Unit,
        onQueued: () -> Unit,
    ) : this(handler, { null }, captureOwner, onQueued)
    // KMK <--

    override suspend fun addAll(chapters: List<Chapter>): List<Chapter> {
        return try {
            handler.await(inTransaction = true) {
                chapters.map { chapter ->
                    val manualOrder = chapter.manualOrder ?: chaptersQueries.getManualOrder(
                        chapter.mangaId,
                        chapter.url,
                    ).executeAsOneOrNull()
                    chaptersQueries.insert(
                        chapter.mangaId,
                        chapter.url,
                        chapter.name,
                        chapter.scanlator,
                        chapter.read,
                        chapter.bookmark,
                        chapter.lastPageRead,
                        chapter.chapterNumber,
                        chapter.sourceOrder,
                        chapter.dateFetch,
                        chapter.dateUpload,
                        chapter.version,
                        chapter.memo,
                        manualOrder,
                    )
                    if (manualOrder != null) {
                        chaptersQueries.upsertManualOrder(
                            mangaId = chapter.mangaId,
                            chapterUrl = chapter.url,
                            manualOrder = manualOrder,
                        )
                    }
                    val lastInsertId = chaptersQueries.selectLastInsertedRowId().executeAsOne()
                    chapter.copy(id = lastInsertId)
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            emptyList()
        }
    }

    override suspend fun update(chapterUpdate: ChapterUpdate) {
        partialUpdate(chapterUpdate)
    }

    override suspend fun updateAll(chapterUpdates: List<ChapterUpdate>) {
        partialUpdate(*chapterUpdates.toTypedArray())
    }

    private suspend fun partialUpdate(vararg chapterUpdates: ChapterUpdate) {
        val capture = captureOwner
        if (capture != null && chapterUpdates.any { it.userCompletedChapter && it.read == true }) {
            var queued = false
            capture { owner -> queued = writeUpdates(chapterUpdates, owner) }
            if (queued) runCatching(onQueued)
        } else {
            writeUpdates(chapterUpdates, null)
        }
    }

    private suspend fun writeUpdates(chapterUpdates: Array<out ChapterUpdate>, owner: String?): Boolean =
        handler.await(inTransaction = true) {
            var queued = false
            chapterUpdates.forEach { chapterUpdate ->
                // KMK -->
                if (chapterUpdate.userCompletedChapter && chapterUpdate.read == true) {
                    fixtureSession()?.let { session ->
                        enqueueMiauboxdCompletion(chapterUpdate.id, session)
                    }
                    if (owner != null) {
                        val localGeneration = miauboxd_chapter_outboxQueries.localGenerationForCompletion(
                            chapterUpdate.id,
                            owner,
                        ).executeAsOneOrNull()
                        if (localGeneration != null) {
                            enqueueMiauboxdCompletion(chapterUpdate.id, owner, localGeneration)
                            queued = true
                        }
                    }
                }
                // KMK <--
                chaptersQueries.update(
                    mangaId = chapterUpdate.mangaId,
                    url = chapterUpdate.url,
                    name = chapterUpdate.name,
                    scanlator = chapterUpdate.scanlator,
                    read = chapterUpdate.read,
                    bookmark = chapterUpdate.bookmark,
                    lastPageRead = chapterUpdate.lastPageRead,
                    chapterNumber = chapterUpdate.chapterNumber,
                    sourceOrder = chapterUpdate.sourceOrder,
                    dateFetch = chapterUpdate.dateFetch,
                    dateUpload = chapterUpdate.dateUpload,
                    chapterId = chapterUpdate.id,
                    version = chapterUpdate.version,
                    isSyncing = 0,
                    memo = chapterUpdate.memo?.let(MemoColumnAdapter::encode),
                    manualOrder = chapterUpdate.manualOrder,
                )
            }
            queued
        }

    override suspend fun updateManualOrder(chapter: Chapter, manualOrder: Long) {
        updateManualOrder(listOf(chapter to manualOrder))
    }

    override suspend fun updateManualOrder(chapters: List<Pair<Chapter, Long>>) {
        handler.await(inTransaction = true) {
            chapters.forEach { (chapter, manualOrder) ->
                chaptersQueries.updateManualOrder(
                    manualOrder = manualOrder,
                    chapterId = chapter.id,
                )
                chaptersQueries.upsertManualOrder(
                    mangaId = chapter.mangaId,
                    chapterUrl = chapter.url,
                    manualOrder = manualOrder,
                )
            }
        }
    }

    override suspend fun removeChaptersWithIds(chapterIds: List<Long>) {
        try {
            handler.await { chaptersQueries.removeChaptersWithIds(chapterIds) }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }

    override suspend fun getChapterByMangaId(mangaId: Long, applyFilter: Boolean): List<Chapter> {
        return handler.awaitList {
            chaptersQueries.getChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getScanlatorsByMangaId(mangaId: Long): List<String> {
        return handler.awaitList {
            chaptersQueries.getScanlatorsByMangaId(mangaId) { it.orEmpty() }
        }
    }

    override fun getScanlatorsByMangaIdAsFlow(mangaId: Long): Flow<List<String>> {
        return handler.subscribeToList {
            chaptersQueries.getScanlatorsByMangaId(mangaId) { it.orEmpty() }
        }
    }

    override suspend fun getBookmarkedChaptersByMangaId(mangaId: Long): List<Chapter> {
        return handler.awaitList {
            chaptersQueries.getBookmarkedChaptersByMangaId(
                mangaId,
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getChapterById(id: Long): Chapter? {
        return handler.awaitOneOrNull { chaptersQueries.getChapterById(id, ChapterMapper::mapChapter) }
    }

    override suspend fun getChapterByMangaIdAsFlow(mangaId: Long, applyFilter: Boolean): Flow<List<Chapter>> {
        return handler.subscribeToList {
            chaptersQueries.getChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getChapterByUrlAndMangaId(url: String, mangaId: Long): Chapter? {
        return handler.awaitOneOrNull {
            chaptersQueries.getChapterByUrlAndMangaId(
                url,
                mangaId,
                ChapterMapper::mapChapter,
            )
        }
    }

    // SY -->
    override suspend fun getChapterByUrl(url: String): List<Chapter> {
        return handler.awaitList { chaptersQueries.getChapterByUrl(url, ChapterMapper::mapChapter) }
    }

    override suspend fun getMergedChapterByMangaId(mangaId: Long, applyFilter: Boolean): List<Chapter> {
        return handler.awaitList {
            chaptersQueries.getMergedChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getMergedChapterByMangaIdAsFlow(
        mangaId: Long,
        applyFilter: Boolean,
    ): Flow<List<Chapter>> {
        return handler.subscribeToList {
            chaptersQueries.getMergedChaptersByMangaId(
                mangaId,
                applyFilter.toLong(),
                // KMK -->
                Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                Manga.CHAPTER_SHOW_BOOKMARKED,
                // KMK <--
                ChapterMapper::mapChapter,
            )
        }
    }

    override suspend fun getScanlatorsByMergeId(mangaId: Long): List<String> {
        return handler.awaitList {
            chaptersQueries.getScanlatorsByMergeId(mangaId) { it.orEmpty() }
        }
    }

    override fun getScanlatorsByMergeIdAsFlow(mangaId: Long): Flow<List<String>> {
        return handler.subscribeToList {
            chaptersQueries.getScanlatorsByMergeId(mangaId) { it.orEmpty() }
        }
    }
    // SY <--
}
