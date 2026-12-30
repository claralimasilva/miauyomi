package eu.kanade.domain.chapter.interactor

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// KMK -->
/**
 * One source write sequence per local manga, including its final monitor
 * snapshot. Different manga may still update concurrently. The registry
 * lock only protects reference counts; it never covers a suspended operation.
 */
internal class MangaChapterSyncFence {
    private class Entry {
        val mutex = Mutex()
        var users = 0
    }

    private val entries = mutableMapOf<Long, Entry>()

    suspend fun <T> withManga(mangaId: Long, action: suspend () -> T): T {
        val entry = synchronized(entries) {
            entries.getOrPut(mangaId) { Entry() }.also { it.users++ }
        }
        try {
            return entry.mutex.withLock { action() }
        } finally {
            // Runs even if cancellation happened before taking the mutex.
            synchronized(entries) {
                entry.users--
                if (entry.users == 0) {
                    entries.remove(mangaId)
                }
                Unit
            }
        }
    }
}
// KMK <--
