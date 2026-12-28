package tachiyomi.data.chapter

import tachiyomi.data.DatabaseHandler

// KMK -->
/** The link UUID is the remote proof. edition_key / consent_epoch are historical names
 * for LOCAL work key and immutable first local enrollment generation; not server epochs.
 * No replacement or relink occurs without a future explicit server contract. */
class MiauboxdMonitorStore(private val handler: DatabaseHandler) {
    suspend fun bind(mangaId: Long, sourceId: Long, workLocator: String, ownerId: String, workKey: String, linkId: String): Boolean =
        handler.await(inTransaction = true) {
            val queries = miauboxd_chapter_outboxQueries
            queries.bindConfirmed(ownerId, linkId, workKey, mangaId, sourceId, workLocator)
            val link = queries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull()
            link?.let { it.source_id == sourceId && it.work_locator == workLocator && it.edition_key == workKey && it.link_id == linkId } == true
        }

    suspend fun link(mangaId: Long, ownerId: String, sourceId: Long, locator: String): String? = handler.await {
        miauboxd_chapter_outboxQueries.confirmedForWork(mangaId, ownerId).executeAsOneOrNull()
            ?.takeIf { it.source_id == sourceId && it.work_locator == locator }?.link_id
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
        miauboxd_chapter_outboxQueries.revoke(event.ownerId, event.linkId, event.editionKey, event.consentEpoch)
    }
}
// KMK <--
