package eu.kanade.presentation.track

import eu.kanade.tachiyomi.data.miau.MiauboxdLinkProjection
import tachiyomi.data.chapter.MiauboxdLocalProgress
import java.math.BigDecimal

// KMK -->
internal enum class MiauboxdDisplayStatus {
    PLANNED,
    READING,
    COMPLETED,
    PAUSED,
    DROPPED,
}

internal enum class MiauboxdProgressNotice {
    PENDING,
    UNAVAILABLE,
    UNVERIFIED,
    LOCAL,
}

/** Keep receipts, chapter numbers and work status separate. No inferred dates or rating. */
internal data class MiauboxdMonitorFields(
    val status: MiauboxdDisplayStatus?,
    val statusFromLocal: Boolean,
    val chapter: String?,
    val chapterFromLocal: Boolean,
    val score: String?,
    val notice: MiauboxdProgressNotice?,
)

internal fun miauboxdMonitorFields(
    remote: MiauboxdLinkProjection?,
    local: MiauboxdLocalProgress?,
    refreshing: Boolean = false,
): MiauboxdMonitorFields {
    val remoteStatus = when (remote?.status) {
        "planned" -> MiauboxdDisplayStatus.PLANNED
        "active" -> MiauboxdDisplayStatus.READING
        "completed" -> MiauboxdDisplayStatus.COMPLETED
        "paused" -> MiauboxdDisplayStatus.PAUSED
        "dropped" -> MiauboxdDisplayStatus.DROPPED
        else -> null
    }
    val localReading = remoteStatus == null && local?.hasReadChapters == true
    val remoteChapter = remote?.maxChapterNumber?.validChapterNumber()
    val localChapter = local?.latestReadChapter?.validChapterNumber()
    val chapterFromLocal = localChapter != null && (remoteChapter == null || localChapter > remoteChapter)
    val chapter = if (chapterFromLocal) localChapter else remoteChapter
    val notice = when {
        local == null -> null
        remote == null && !refreshing -> MiauboxdProgressNotice.UNAVAILABLE
        local.hasPendingEvents || local.catalogState == "pending" || local.catalogState == "begun" -> MiauboxdProgressNotice.PENDING
        local.catalogState != "done" -> MiauboxdProgressNotice.UNVERIFIED
        refreshing || chapterFromLocal || localReading -> MiauboxdProgressNotice.LOCAL
        else -> null
    }
    return MiauboxdMonitorFields(
        status = remoteStatus ?: MiauboxdDisplayStatus.READING.takeIf { localReading },
        statusFromLocal = localReading,
        chapter = chapter?.displayNumber(),
        chapterFromLocal = chapterFromLocal,
        score = remote?.rating5?.takeIf { it.isFinite() && it > 0 && it <= 5 }?.displayNumber(),
        notice = notice,
    )
}

private fun Double.validChapterNumber(): Double? =
    takeIf { it.isFinite() && it >= 0 && it <= 1_000_000_000 }

private fun Double.displayNumber(): String = BigDecimal.valueOf(this).stripTrailingZeros().toPlainString()
// KMK <--
