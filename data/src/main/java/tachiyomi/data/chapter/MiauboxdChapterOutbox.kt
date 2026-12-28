package tachiyomi.data.chapter

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import tachiyomi.data.Database
import java.security.MessageDigest
import java.util.UUID

// KMK -->
/** Fixture-only scope; never populated from production auth or stored tokens. */
internal data class MiauboxdFixtureSession(
    val ownerId: String,
    val sessionId: String,
    val consentEpoch: Long,
)

/** Called inside the chapter write transaction, before the unread-to-read transition. */
internal fun Database.enqueueMiauboxdCompletion(chapterId: Long, session: MiauboxdFixtureSession) =
    enqueueMiauboxdCompletion(chapterId, session.ownerId, session.consentEpoch)

internal fun Database.enqueueMiauboxdCompletion(chapterId: Long, ownerId: String, localGeneration: Long) {
    val outbox = miauboxd_chapter_outboxQueries
    val completion = outbox.findCompletion(
        chapterId = chapterId,
        ownerId = ownerId,
        consentEpoch = localGeneration,
    ).executeAsOneOrNull() ?: return
    if (completion.chapter_locator.isBlank()) return

    val chapterIdentity = buildJsonArray {
        add(completion.source_id.toString())
        add(completion.work_locator)
        add(completion.chapter_locator)
    }
    val chapterKey = MessageDigest.getInstance("SHA-256")
        .digest(chapterIdentity.toString().encodeToByteArray())
        .toHexString()
    val label = completion.chapter_label.filterNot(Char::isISOControl).trim().ifEmpty { "Capítulo" }
    val labelLength = label.codePointCount(0, label.length).coerceAtMost(160)
    outbox.enqueue(
        eventId = UUID.randomUUID().toString(),
        ownerId = completion.owner_id,
        linkId = completion.link_id,
        editionKey = completion.edition_key,
        consentEpoch = completion.consent_epoch,
        chapterKey = chapterKey,
        chapterLabel = label.substring(0, label.offsetByCodePoints(0, labelLength)),
        chapterNumber = completion.chapter_number.takeIf { it.isFinite() && it >= 0.0 },
    )
}

data class MiauboxdChapterEvent(
    val eventId: String,
    val ownerId: String,
    val linkId: String,
    val editionKey: String,
    val consentEpoch: Long,
    val chapterKey: String,
    val chapterLabel: String,
    val chapterNumber: Double? = null,
)

/**
 * One attempt for a confirmed synthetic link. Keep validation, immediate fixture receipt and
 * acknowledgement in the same transaction. The callback is synchronous and must stay in memory.
 * There is no application caller, network transport or scheduler for this candidate.
 */
internal fun Database.deliverNextSyntheticMiauboxdEvent(
    currentSession: () -> MiauboxdFixtureSession?,
    linkId: String,
    editionKey: String,
    receive: (MiauboxdChapterEvent) -> Boolean,
): Boolean = transactionWithResult {
    val session = currentSession() ?: return@transactionWithResult false
    val outbox = miauboxd_chapter_outboxQueries
    val event = outbox.nextPending(
        ownerId = session.ownerId,
        linkId = linkId,
        editionKey = editionKey,
        consentEpoch = session.consentEpoch,
        mapper = ::MiauboxdChapterEvent,
    ).executeAsOneOrNull() ?: return@transactionWithResult false
    if (currentSession() != session) return@transactionWithResult false
    // Claim the write before calling the fixture so revocation cannot commit in between.
    outbox.acknowledge(event.eventId)
    if (!receive(event) || currentSession() != session) rollback(false)
    true
}
// KMK <--
