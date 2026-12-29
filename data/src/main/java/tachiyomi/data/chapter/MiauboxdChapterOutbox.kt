package tachiyomi.data.chapter

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import tachiyomi.data.Database
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.util.UUID

// KMK -->
/** Fixture-only scope; never populated from production auth or stored tokens. */
internal data class MiauboxdFixtureSession(
    val ownerId: String,
    val sessionId: String,
    val consentEpoch: Long,
)

internal fun miauboxdChapterKey(sourceId: Long, workLocator: String, chapterLocator: String): String {
    val chapterIdentity = buildJsonArray {
        add(sourceId.toString())
        add(workLocator)
        add(chapterLocator)
    }
    return MessageDigest.getInstance("SHA-256")
        .digest(chapterIdentity.toString().encodeToByteArray())
        .toHexString()
}

internal fun miauboxdChapterLabel(rawLabel: String): String {
    val label = rawLabel.filterNot(Char::isISOControl).trim().ifEmpty { "Capítulo" }
    val labelLength = label.codePointCount(0, label.length).coerceAtMost(160)
    return label.substring(0, label.offsetByCodePoints(0, labelLength))
}

internal fun miauboxdChapterNumber(rawNumber: Double): Double? =
    rawNumber.takeIf { it.isFinite() && it >= 0.0 && it <= 1_000_000_000.0 }

internal fun miauboxdCatalogDigestLine(
    position: Int,
    chapterKey: String,
    isRead: Boolean,
    chapterNumber: Double?,
    chapterLabel: String,
): String {
    val numberPart = chapterNumber?.let {
        BigDecimal.valueOf(it)
            .multiply(BigDecimal(1000))
            .setScale(0, RoundingMode.HALF_UP)
            .toLong()
            .toString()
    }.orEmpty()
    val labelHash = MessageDigest.getInstance("SHA-256")
        .digest(chapterLabel.encodeToByteArray())
        .toHexString()
    return "$position|$chapterKey|${if (isRead) "1" else "0"}|$numberPart|$labelHash"
}

internal fun miauboxdCatalogManifestDigest(digestLines: List<String>): String =
    MessageDigest.getInstance("SHA-256")
        .digest(digestLines.joinToString("\n").encodeToByteArray())
        .toHexString()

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

    outbox.enqueue(
        eventId = UUID.randomUUID().toString(),
        ownerId = completion.owner_id,
        linkId = completion.link_id,
        editionKey = completion.edition_key,
        consentEpoch = completion.consent_epoch,
        chapterKey = miauboxdChapterKey(completion.source_id, completion.work_locator, completion.chapter_locator),
        chapterLabel = miauboxdChapterLabel(completion.chapter_label),
        chapterNumber = miauboxdChapterNumber(completion.chapter_number),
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

data class MiauboxdLinkRetire(
    val ownerId: String,
    val linkId: String,
)

data class MiauboxdCatalogSync(
    val ownerId: String,
    val linkId: String,
    val editionKey: String,
    val consentEpoch: Long,
    val batchId: String,
    val expectedRevision: Long,
    val totalChapters: Long,
    val pageCount: Long,
    val manifestDigest: String,
    val state: String,
)

data class MiauboxdCatalogSyncPage(
    val ownerId: String,
    val linkId: String,
    val batchId: String,
    val pageIndex: Long,
    val itemsJson: String,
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
