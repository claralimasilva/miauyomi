package eu.kanade.tachiyomi.ui.manga

internal fun <T> inclusiveChapterRange(
    chapters: List<T>,
    startId: Long,
    endId: Long,
    id: (T) -> Long,
): List<T> {
    val start = chapters.indexOfFirst { id(it) == startId }
    val end = chapters.indexOfFirst { id(it) == endId }
    if (start < 0 || end < 0) return emptyList()
    return chapters.subList(minOf(start, end), maxOf(start, end) + 1)
}
