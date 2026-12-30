package tachiyomi.data.chapter

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.Miauboxd_chapter_outboxQueries
import java.util.UUID

// KMK -->
/** Known read progress on this device, not a claim of remote history or receipt count. */
data class MiauboxdLocalProgress(
    val latestReadChapter: Double?,
    val hasReadChapters: Boolean,
    val catalogState: String?,
    val hasPendingEvents: Boolean,
)

/** The link UUID is the remote proof. edition_key / consent_epoch are historical names
 * for LOCAL work key and monotonically increasing enrollment generation.
 * Explicit relink generates a new UUID and retires the previous link tombstone. */
class MiauboxdMonitorStore(private val handler: DatabaseHandler) {
    suspend fun canConfirm(mangaId: Long, sourceId: Long, locator: String): Boolean = handler.await {
        miauboxd_chapter_outboxQueries.canConfirmWork(mangaId, sourceId, locator).executeAsOne() == 1L
    }

    suspend fun <T> confirmIfUnbound(
        mangaId: Long,
        sourceId: Long,
        locator: String,
        blocked: T,
        confirm: suspend () -> T,
    ): T = if (canConfirm(mangaId, sourceId, locator)) confirm() else blocked

    suspend fun stop(mangaId: Long, ownerId: String, sourceId: Long, locator: String, linkId: String): Boolean =
        handler.await(inTransaction = true) {
            val queries = miauboxd_chapter_outboxQueries
            val link = queries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull()
                ?.takeIf { it.source_id == sourceId && it.work_locator == locator && it.link_id == linkId }
                ?: return@await false
            queries.enqueueRetire(ownerId, linkId)
            queries.suspendCatalogSync(ownerId, linkId)
            queries.revoke(ownerId, linkId, link.edition_key, link.consent_epoch)
            queries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull() == null
        }

    suspend fun bind(
        mangaId: Long,
        sourceId: Long,
        workLocator: String,
        ownerId: String,
        workKey: String,
        linkId: String,
    ): Boolean = handler.await(inTransaction = true) {
        val queries = miauboxd_chapter_outboxQueries
        val existing = queries.existingLinkForManga(mangaId).executeAsOneOrNull()
        val consentEpoch = when {
            existing == null -> {
                if (queries.isLinkIdKnown(ownerId, linkId).executeAsOne() > 0L) return@await false
                queries.bindConfirmed(ownerId, linkId, workKey, mangaId, sourceId, workLocator)
                val bound = queries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull()
                    ?.takeIf {
                        it.source_id == sourceId &&
                            it.work_locator == workLocator &&
                            it.edition_key == workKey &&
                            it.link_id == linkId
                    } ?: return@await false
                bound.consent_epoch
            }
            existing.revoked == 0L -> {
                // Idempotent only when the exact active link matches.
                return@await existing.owner_id == ownerId &&
                    existing.source_id == sourceId &&
                    existing.work_locator == workLocator &&
                    existing.edition_key == workKey &&
                    existing.link_id == linkId
            }
            else -> {
                // Explicit relink: refuse any previously known link UUID.
                if (queries.isLinkIdKnown(ownerId, linkId).executeAsOne() > 0L) return@await false
                queries.enqueueRetire(existing.owner_id, existing.link_id)
                queries.suspendCatalogSync(existing.owner_id, existing.link_id)
                queries.rebindConfirmed(
                    sourceId = sourceId,
                    workLocator = workLocator,
                    ownerId = ownerId,
                    linkId = linkId,
                    workKey = workKey,
                    mangaId = mangaId,
                )
                val rebound = queries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull()
                    ?.takeIf {
                        it.source_id == sourceId &&
                            it.work_locator == workLocator &&
                            it.edition_key == workKey &&
                            it.link_id == linkId &&
                            it.consent_epoch > existing.consent_epoch
                    } ?: return@await false
                rebound.consent_epoch
            }
        }
        queries.captureCatalogSnapshot(
            mangaId = mangaId,
            sourceId = sourceId,
            workLocator = workLocator,
            ownerId = ownerId,
            linkId = linkId,
            workKey = workKey,
            consentEpoch = consentEpoch,
        )
        true
    }

    /**
     * Called only after a successful normal source sync for this exact locally
     * confirmed link. The account capture lock also serializes worker delivery.
     * False means no work to schedule; an unchanged pending batch is resumable.
     */
    suspend fun refreshCatalog(
        mangaId: Long,
        ownerId: String,
        sourceId: Long,
        locator: String,
        linkId: String,
    ): Boolean = handler.await(inTransaction = true) {
        val queries = miauboxd_chapter_outboxQueries
        val link = queries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull()
            ?.takeIf { it.source_id == sourceId && it.work_locator == locator && it.link_id == linkId }
            ?: return@await false
        if (queries.catalogChapterCount(mangaId).executeAsOne() > 50_000L) return@await false
        queries.captureCatalogSnapshot(
            mangaId = mangaId,
            sourceId = sourceId,
            workLocator = locator,
            ownerId = ownerId,
            linkId = linkId,
            workKey = link.edition_key,
            consentEpoch = link.consent_epoch,
            refresh = true,
        )
    }

    private fun Miauboxd_chapter_outboxQueries.captureCatalogSnapshot(
        mangaId: Long,
        sourceId: Long,
        workLocator: String,
        ownerId: String,
        linkId: String,
        workKey: String,
        consentEpoch: Long,
        refresh: Boolean = false,
    ): Boolean {
        val rawChapters = chaptersForCatalogSnapshot(mangaId).executeAsList()
        val seenKeys = HashSet<String>(rawChapters.size)
        val items = ArrayList<CatalogItem>(rawChapters.size)
        for (chapter in rawChapters) {
            if (chapter.chapter_locator.isBlank()) continue
            val key = miauboxdChapterKey(sourceId, workLocator, chapter.chapter_locator)
            if (!seenKeys.add(key)) continue
            items.add(
                CatalogItem(
                    position = items.size,
                    chapterKey = key,
                    chapterLabel = miauboxdChapterLabel(chapter.chapter_label),
                    chapterNumber = miauboxdChapterNumber(chapter.chapter_number),
                    isRead = chapter.is_read,
                ),
            )
        }
        val digestLines = items.map { item ->
            miauboxdCatalogDigestLine(
                position = item.position,
                chapterKey = item.chapterKey,
                isRead = item.isRead,
                chapterNumber = item.chapterNumber,
                chapterLabel = item.chapterLabel,
            )
        }
        val manifestDigest = miauboxdCatalogManifestDigest(digestLines)
        val previous = if (refresh) {
            catalogForRefresh(ownerId, linkId, ::MiauboxdCatalogSync).executeAsOneOrNull()
        } else {
            null
        }
        if (previous != null) {
            if (
                previous.editionKey != workKey ||
                previous.consentEpoch != consentEpoch ||
                previous.state == "suspended"
            ) {
                return false
            }
            if (previous.manifestDigest == manifestDigest) {
                return previous.state == "pending" || previous.state == "begun"
            }
            // Never reuse a partially delivered batch ID. The server begin RPC
            // supersedes unfinalized staging only after checking its revision.
            // The fresh pages and delivery fence are published atomically here.
            deleteCatalogPagesForBatch(ownerId, linkId, previous.batchId)
            deleteCatalogForRefresh(ownerId, linkId, previous.batchId, workKey, consentEpoch)
        }
        val pageCount = if (items.isEmpty()) 0 else (items.size + 99) / 100
        val batchId = UUID.randomUUID().toString()
        insertCatalogSync(
            ownerId = ownerId,
            linkId = linkId,
            editionKey = workKey,
            consentEpoch = consentEpoch,
            batchId = batchId,
            expectedRevision = 0L,
            totalChapters = items.size.toLong(),
            pageCount = pageCount.toLong(),
            manifestDigest = manifestDigest,
        )
        for (pageIndex in 0 until pageCount) {
            val from = pageIndex * 100
            val to = minOf(from + 100, items.size)
            val pageArray = buildJsonArray {
                for (i in from until to) {
                    val item = items[i]
                    add(
                        buildJsonObject {
                            put("position", item.position)
                            put("chapter_key", item.chapterKey)
                            put("chapter_label", item.chapterLabel)
                            if (item.chapterNumber != null) {
                                put("chapter_number", item.chapterNumber)
                            } else {
                                put("chapter_number", JsonNull)
                            }
                            put("is_read", item.isRead)
                        },
                    )
                }
            }
            insertCatalogSyncPage(
                ownerId = ownerId,
                linkId = linkId,
                batchId = batchId,
                pageIndex = pageIndex.toLong(),
                itemsJson = pageArray.toString(),
            )
        }
        return true
    }

    /** Cheap per-work prefilter; no owner or locator is exposed to callers. */
    suspend fun hasActiveLocalLink(mangaId: Long, sourceId: Long, locator: String): Boolean = handler.await {
        miauboxd_chapter_outboxQueries.existingLinkForManga(mangaId).executeAsOneOrNull()
            ?.let { it.revoked == 0L && it.source_id == sourceId && it.work_locator == locator } == true
    }

    suspend fun link(mangaId: Long, ownerId: String, sourceId: Long, locator: String): String? = handler.await {
        miauboxd_chapter_outboxQueries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull()
            ?.takeIf { it.source_id == sourceId && it.work_locator == locator }?.link_id
    }

    /** Observe the same confirmed, non-revoked owner/work/locator used by delivery. */
    fun observeLink(mangaId: Long, ownerId: String, sourceId: Long, locator: String): Flow<String?> =
        handler.subscribeToOneOrNull {
            miauboxd_chapter_outboxQueries.confirmedForWork(mangaId, ownerId)
        }.map { link ->
            link?.takeIf { it.source_id == sourceId && it.work_locator == locator }?.link_id
        }.distinctUntilChanged()

    /**
     * Reads only an exact confirmed work for the current owner. Catalog pages are
     * intentionally deleted after finalize, so this is current local read evidence,
     * not a reconstruction of historical timestamps or a remote snapshot.
     */
    suspend fun localProgress(
        mangaId: Long,
        ownerId: String,
        sourceId: Long,
        locator: String,
        linkId: String,
    ): MiauboxdLocalProgress? = handler.await(inTransaction = true) {
        val queries = miauboxd_chapter_outboxQueries
        val link = queries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull()
            ?.takeIf { it.source_id == sourceId && it.work_locator == locator && it.link_id == linkId }
            ?: return@await null
        val seenLocators = HashSet<String>()
        var latest: Double? = null
        var hasRead = false
        // Same bounded, ordered rows and duplicate locator policy as the initial snapshot.
        for (chapter in queries.chaptersForCatalogSnapshot(mangaId).executeAsList()) {
            if (chapter.chapter_locator.isBlank() || !seenLocators.add(chapter.chapter_locator) || !chapter.is_read) continue
            hasRead = true
            val number = miauboxdChapterNumber(chapter.chapter_number) ?: continue
            latest = latest?.let { maxOf(it, number) } ?: number
        }
        val catalogState = queries.catalogStateForLink(
            ownerId,
            linkId,
            link.edition_key,
            link.consent_epoch,
        ).executeAsOneOrNull()
        val hasPendingEvents = queries.pendingEventsForLink(
            ownerId,
            linkId,
            link.edition_key,
            link.consent_epoch,
        ).executeAsOne() > 0L
        MiauboxdLocalProgress(latest, hasRead, catalogState, hasPendingEvents)
    }

    suspend fun nextRetire(ownerId: String): MiauboxdLinkRetire? = handler.await {
        miauboxd_chapter_outboxQueries.nextPendingRetire(ownerId, ::MiauboxdLinkRetire).executeAsOneOrNull()
    }

    suspend fun pendingRetireForWork(
        mangaId: Long,
        ownerId: String,
        sourceId: Long,
        locator: String,
        workKey: String,
    ): MiauboxdLinkRetire? = handler.await {
        miauboxd_chapter_outboxQueries.nextPendingRetireForWork(
            ownerId = ownerId,
            mangaId = mangaId,
            sourceId = sourceId,
            workLocator = locator,
            workKey = workKey,
            mapper = ::MiauboxdLinkRetire,
        ).executeAsOneOrNull()
    }

    suspend fun acknowledgeRetire(retire: MiauboxdLinkRetire) = handler.await(inTransaction = true) {
        miauboxd_chapter_outboxQueries.acknowledgeRetire(retire.ownerId, retire.linkId)
    }

    suspend fun nextCatalog(ownerId: String): MiauboxdCatalogSync? = handler.await {
        miauboxd_chapter_outboxQueries.nextPendingCatalog(ownerId, ::MiauboxdCatalogSync).executeAsOneOrNull()
    }

    suspend fun nextCatalogPage(sync: MiauboxdCatalogSync): MiauboxdCatalogSyncPage? = handler.await {
        miauboxd_chapter_outboxQueries
            .nextPendingCatalogPage(sync.ownerId, sync.linkId, sync.batchId, ::MiauboxdCatalogSyncPage)
            .executeAsOneOrNull()
    }

    suspend fun markCatalogBegun(sync: MiauboxdCatalogSync) = handler.await(inTransaction = true) {
        miauboxd_chapter_outboxQueries.markCatalogBegun(sync.ownerId, sync.linkId, sync.batchId)
    }

    suspend fun resetCatalogBatch(sync: MiauboxdCatalogSync, newExpectedRevision: Long): String =
        handler.await(inTransaction = true) {
            val newBatchId = UUID.randomUUID().toString()
            val queries = miauboxd_chapter_outboxQueries
            queries.resetCatalogBatch(
                newBatchId = newBatchId,
                expectedRevision = newExpectedRevision,
                ownerId = sync.ownerId,
                linkId = sync.linkId,
                oldBatchId = sync.batchId,
            )
            queries.retargetCatalogPageBatch(
                newBatchId = newBatchId,
                ownerId = sync.ownerId,
                linkId = sync.linkId,
                oldBatchId = sync.batchId,
            )
            newBatchId
        }

    suspend fun acknowledgeCatalogPage(page: MiauboxdCatalogSyncPage) = handler.await(inTransaction = true) {
        miauboxd_chapter_outboxQueries.acknowledgeCatalogPage(
            ownerId = page.ownerId,
            linkId = page.linkId,
            batchId = page.batchId,
            pageIndex = page.pageIndex,
        )
    }

    suspend fun markCatalogDone(sync: MiauboxdCatalogSync) = handler.await(inTransaction = true) {
        val queries = miauboxd_chapter_outboxQueries
        queries.markCatalogDone(sync.ownerId, sync.linkId, sync.batchId)
        queries.deleteCatalogPagesForBatch(sync.ownerId, sync.linkId, sync.batchId)
    }

    suspend fun suspendCatalogLink(sync: MiauboxdCatalogSync) = handler.await(inTransaction = true) {
        val queries = miauboxd_chapter_outboxQueries
        queries.enqueueRetire(sync.ownerId, sync.linkId)
        queries.suspendCatalogSync(sync.ownerId, sync.linkId)
        queries.revoke(sync.ownerId, sync.linkId, sync.editionKey, sync.consentEpoch)
    }

    suspend fun next(ownerId: String): MiauboxdChapterEvent? = handler.await {
        miauboxd_chapter_outboxQueries.nextPendingForOwner(ownerId, ::MiauboxdChapterEvent).executeAsOneOrNull()
    }

    suspend fun acknowledge(event: MiauboxdChapterEvent) = handler.await(inTransaction = true) {
        val queries = miauboxd_chapter_outboxQueries
        if (queries.nextPendingForOwner(event.ownerId, ::MiauboxdChapterEvent).executeAsOneOrNull() == event) {
            queries.acknowledge(event.eventId)
        }
    }

    suspend fun suspendLink(event: MiauboxdChapterEvent) = handler.await(inTransaction = true) {
        val queries = miauboxd_chapter_outboxQueries
        queries.enqueueRetire(event.ownerId, event.linkId)
        queries.suspendCatalogSync(event.ownerId, event.linkId)
        queries.revoke(event.ownerId, event.linkId, event.editionKey, event.consentEpoch)
    }

    private data class CatalogItem(
        val position: Int,
        val chapterKey: String,
        val chapterLabel: String,
        val chapterNumber: Double?,
        val isRead: Boolean,
    )
}
// KMK <--
