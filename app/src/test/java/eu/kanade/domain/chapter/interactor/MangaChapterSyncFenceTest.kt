package eu.kanade.domain.chapter.interactor

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

// KMK -->
class MangaChapterSyncFenceTest {
    @Test
    fun `same work source writes and final catalog capture serialize but other works proceed`() = runBlocking<Unit> {
        withTimeout(5000) {
            val fence = MangaChapterSyncFence()
            val localChapters = mutableListOf(1, 2)
            val captured = mutableListOf<List<Int>>()
            val halfWritten = CompletableDeferred<Unit>()
            val finishFirst = CompletableDeferred<Unit>()
            val secondEntered = CompletableDeferred<Unit>()

            val first = launch(start = CoroutineStart.UNDISPATCHED) {
                fence.withManga(1) {
                    localChapters.clear()
                    localChapters.add(1)
                    halfWritten.complete(Unit)
                    finishFirst.await()
                    localChapters.addAll(listOf(2, 3))
                    // The real source interactor captures the catalog within
                    // this same fence, after its successful chapter writes.
                    captured.add(localChapters.toList())
                }
            }
            halfWritten.await()
            val second = launch(start = CoroutineStart.UNDISPATCHED) {
                fence.withManga(1) {
                    secondEntered.complete(Unit)
                    localChapters.clear()
                    localChapters.addAll(listOf(1, 2, 3, 4))
                    captured.add(localChapters.toList())
                }
            }
            secondEntered.isCompleted shouldBe false
            captured shouldBe emptyList<List<Int>>()
            async { fence.withManga(2) { "other manga" } }.await() shouldBe "other manga"

            finishFirst.complete(Unit)
            first.join()
            second.join()
            captured shouldBe listOf(listOf(1, 2, 3), listOf(1, 2, 3, 4))
        }
    }

    @Test
    fun `cancelled writer and waiting request release fence without capturing partial state`() = runBlocking<Unit> {
        withTimeout(5000) {
            val fence = MangaChapterSyncFence()
            val localChapters = mutableListOf(1, 2)
            val captured = mutableListOf<List<Int>>()
            val halfWritten = CompletableDeferred<Unit>()
            val neverFinish = CompletableDeferred<Unit>()
            val waitingEntered = CompletableDeferred<Unit>()

            val cancelledWriter = launch(start = CoroutineStart.UNDISPATCHED) {
                fence.withManga(1) {
                    localChapters.clear()
                    halfWritten.complete(Unit)
                    neverFinish.await()
                    captured.add(localChapters.toList())
                }
            }
            halfWritten.await()
            val cancelledWaiter = launch(start = CoroutineStart.UNDISPATCHED) {
                fence.withManga(1) { waitingEntered.complete(Unit) }
            }
            cancelledWaiter.cancelAndJoin()
            waitingEntered.isCompleted shouldBe false
            val next = launch(start = CoroutineStart.UNDISPATCHED) {
                fence.withManga(1) {
                    localChapters.clear()
                    localChapters.addAll(listOf(1, 2, 3))
                    captured.add(localChapters.toList())
                }
            }
            captured shouldBe emptyList<List<Int>>()
            cancelledWriter.cancelAndJoin()
            next.join()
            captured shouldBe listOf(listOf(1, 2, 3))
            // Reuse of the same key after both cancellation paths is safe.
            fence.withManga(1) { captured.add(localChapters.toList()) }
            captured shouldBe listOf(listOf(1, 2, 3), listOf(1, 2, 3))
        }
    }
}
// KMK <--
