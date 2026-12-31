package eu.kanade.tachiyomi.data.miau

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.chapter.MiauboxdCatalogSync
import tachiyomi.data.chapter.MiauboxdMonitorStore
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

// KMK -->
internal enum class MiauboxdDrainStep {
    DONE,
    PROGRESS,
    RETRY,
}

/**
 * Ordered drain fence per contract #264:
 * 1) Retire tombstones (miauboxd_miauyomi_retire_link_v1)
 * 2) Catalog snapshot CAS (catalog_state_v1 -> begin -> page* -> finalize)
 * 3) New chapter completion receipts (record_chapter_v1)
 */
internal class MiauboxdMonitorDrainer(
    private val store: MiauboxdMonitorStore,
    private val post: suspend (name: String, payload: JsonObject) -> MiauboxdRpcReply,
    private val onProjectionChanged: () -> Unit = {},
) {
    suspend fun drainOne(ownerId: String): MiauboxdDrainStep {
        val retire = store.nextRetire(ownerId)
        if (retire != null) {
            val response = post(MiauboxdMonitorRpc.RETIRE_RPC, MiauboxdMonitorRpc.retireBody(retire))
            return when {
                response.retireAcknowledged() -> {
                    store.acknowledgeRetire(retire)
                    onProjectionChanged()
                    MiauboxdDrainStep.PROGRESS
                }
                response.status.isRetryable() -> MiauboxdDrainStep.RETRY
                else -> MiauboxdDrainStep.DONE
            }
        }

        val catalog = store.nextCatalog(ownerId)
        if (catalog != null) {
            return drainCatalogStep(catalog)
        }

        val event = store.next(ownerId) ?: return MiauboxdDrainStep.DONE
        val response = post(MiauboxdMonitorRpc.RECORD_RPC, MiauboxdMonitorRpc.chapterBody(event))
        return when {
            response.status == 200 && response.body.trim() == "true" -> {
                store.acknowledge(event)
                onProjectionChanged()
                MiauboxdDrainStep.PROGRESS
            }
            response.status == 409 -> {
                // Keep history and queue; tombstone and revoke this link locally.
                store.suspendLink(event)
                onProjectionChanged()
                MiauboxdDrainStep.PROGRESS
            }
            response.status.isRetryable() -> MiauboxdDrainStep.RETRY
            else -> MiauboxdDrainStep.DONE // Auth/consent or malformed response: keep pending and stop.
        }
    }

    private suspend fun drainCatalogStep(catalog: MiauboxdCatalogSync): MiauboxdDrainStep {
        if (catalog.state == "pending") {
            val stateReply = post(
                MiauboxdMonitorRpc.CATALOG_STATE_RPC,
                MiauboxdMonitorRpc.catalogStateBody(catalog.linkId),
            )
            if (stateReply.status == 409) {
                store.suspendCatalogLink(catalog)
                onProjectionChanged()
                return MiauboxdDrainStep.PROGRESS
            }
            if (stateReply.status.isRetryable()) return MiauboxdDrainStep.RETRY
            val state = MiauboxdMonitorRpc.decodeCatalogState(stateReply.status, stateReply.body)
                ?: return MiauboxdDrainStep.DONE

            if (state.manifestDigest == catalog.manifestDigest) {
                store.markCatalogDone(catalog)
                onProjectionChanged()
                return MiauboxdDrainStep.PROGRESS
            }

            val effectiveSync = if (state.catalogRevision != catalog.expectedRevision) {
                val newBatchId = store.resetCatalogBatch(catalog, state.catalogRevision)
                catalog.copy(batchId = newBatchId, expectedRevision = state.catalogRevision)
            } else {
                catalog
            }

            val beginReply = post(
                MiauboxdMonitorRpc.CATALOG_BEGIN_RPC,
                MiauboxdMonitorRpc.catalogBeginBody(effectiveSync),
            )
            if (beginReply.status == 409) {
                // Could be revision race or retired link; suspend only if state confirms unavailable on next pass.
                val retryStateReply = post(
                    MiauboxdMonitorRpc.CATALOG_STATE_RPC,
                    MiauboxdMonitorRpc.catalogStateBody(effectiveSync.linkId),
                )
                if (retryStateReply.status == 409) {
                    store.suspendCatalogLink(effectiveSync)
                    onProjectionChanged()
                    return MiauboxdDrainStep.PROGRESS
                }
                if (retryStateReply.status.isRetryable()) return MiauboxdDrainStep.RETRY
                val retryState = MiauboxdMonitorRpc.decodeCatalogState(retryStateReply.status, retryStateReply.body)
                    ?: return MiauboxdDrainStep.DONE
                if (retryState.manifestDigest == effectiveSync.manifestDigest) {
                    store.markCatalogDone(effectiveSync)
                    onProjectionChanged()
                    return MiauboxdDrainStep.PROGRESS
                }
                store.resetCatalogBatch(effectiveSync, retryState.catalogRevision)
                return MiauboxdDrainStep.RETRY
            }
            if (beginReply.status.isRetryable()) return MiauboxdDrainStep.RETRY
            val begun = MiauboxdMonitorRpc.decodeCatalogBegin(beginReply.status, beginReply.body, effectiveSync.batchId)
                ?: return MiauboxdDrainStep.DONE
            if (begun.finalizedRevision != null) {
                store.markCatalogDone(effectiveSync)
                onProjectionChanged()
                return MiauboxdDrainStep.PROGRESS
            }
            store.markCatalogBegun(effectiveSync)
            return MiauboxdDrainStep.PROGRESS
        }

        val page = store.nextCatalogPage(catalog)
        if (page != null) {
            val pageReply = post(
                MiauboxdMonitorRpc.CATALOG_PAGE_RPC,
                MiauboxdMonitorRpc.catalogPageBody(page),
            )
            return when {
                pageReply.status == 200 && pageReply.body.trim() == "true" -> {
                    store.acknowledgeCatalogPage(page)
                    MiauboxdDrainStep.PROGRESS
                }
                pageReply.status == 409 -> {
                    // Check if link was retired or if another session superseded the batch.
                    val stateReply = post(
                        MiauboxdMonitorRpc.CATALOG_STATE_RPC,
                        MiauboxdMonitorRpc.catalogStateBody(catalog.linkId),
                    )
                    if (stateReply.status == 409) {
                        store.suspendCatalogLink(catalog)
                        onProjectionChanged()
                        MiauboxdDrainStep.PROGRESS
                    } else if (stateReply.status.isRetryable()) {
                        MiauboxdDrainStep.RETRY
                    } else {
                        val state = MiauboxdMonitorRpc.decodeCatalogState(stateReply.status, stateReply.body)
                            ?: return MiauboxdDrainStep.DONE
                        if (state.manifestDigest == catalog.manifestDigest) {
                            store.markCatalogDone(catalog)
                            onProjectionChanged()
                            MiauboxdDrainStep.PROGRESS
                        } else {
                            store.resetCatalogBatch(catalog, state.catalogRevision)
                            MiauboxdDrainStep.RETRY
                        }
                    }
                }
                pageReply.status.isRetryable() -> MiauboxdDrainStep.RETRY
                else -> MiauboxdDrainStep.DONE
            }
        }

        val finalizeReply = post(
            MiauboxdMonitorRpc.CATALOG_FINALIZE_RPC,
            MiauboxdMonitorRpc.catalogFinalizeBody(catalog),
        )
        return when {
            MiauboxdMonitorRpc.decodeCatalogFinalize(finalizeReply.status, finalizeReply.body, catalog.totalChapters) -> {
                store.markCatalogDone(catalog)
                onProjectionChanged()
                MiauboxdDrainStep.PROGRESS
            }
            finalizeReply.status == 409 -> {
                val stateReply = post(
                    MiauboxdMonitorRpc.CATALOG_STATE_RPC,
                    MiauboxdMonitorRpc.catalogStateBody(catalog.linkId),
                )
                if (stateReply.status == 409) {
                    store.suspendCatalogLink(catalog)
                    onProjectionChanged()
                    MiauboxdDrainStep.PROGRESS
                } else if (stateReply.status.isRetryable()) {
                    MiauboxdDrainStep.RETRY
                } else {
                    val state = MiauboxdMonitorRpc.decodeCatalogState(stateReply.status, stateReply.body)
                        ?: return MiauboxdDrainStep.DONE
                    if (state.manifestDigest == catalog.manifestDigest) {
                        store.markCatalogDone(catalog)
                        onProjectionChanged()
                        MiauboxdDrainStep.PROGRESS
                    } else {
                        store.resetCatalogBatch(catalog, state.catalogRevision)
                        MiauboxdDrainStep.RETRY
                    }
                }
            }
            finalizeReply.status.isRetryable() -> MiauboxdDrainStep.RETRY
            else -> MiauboxdDrainStep.DONE
        }
    }

    private fun Int.isRetryable(): Boolean = this == 408 || this == 429 || this in 500..599
}

class MiauboxdMonitorJob(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!MiauboxdMonitorGate.enabled || runAttemptCount > 3) return Result.success()
        val account = MiauAccount.get(context)
        val store = MiauboxdMonitorStore(Injekt.get<DatabaseHandler>())
        try {
            val session = account.session() ?: return Result.success()
            val drainer = MiauboxdMonitorDrainer(
                store = store,
                post = { name, payload -> MiauboxdMonitorRpc.post(session, name, payload) },
                onProjectionChanged = { projectionChanges.update { it + 1 } },
            )
            repeat(32) {
                val step = account.withCurrentRestoreSession(session) {
                    drainer.drainOne(session.ownerId)
                }
                when (step) {
                    MiauboxdDrainStep.DONE -> return Result.success()
                    MiauboxdDrainStep.RETRY -> return Result.retry()
                    MiauboxdDrainStep.PROGRESS -> Unit
                }
            }
            val continuationCount = inputData.getInt(KEY_CONTINUATION_COUNT, 0)
            if (continuationCount < MAX_CONTINUATIONS) {
                scheduleContinuation(context, continuationCount + 1)
            }
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: java.io.IOException) {
            return Result.retry()
        } catch (_: Exception) {
            return Result.success()
        }
    }

    companion object {
        private const val TAG = "MiauboxdMonitorDelivery"
        private const val KEY_CONTINUATION_COUNT = "continuation_count"
        private const val MAX_CONTINUATIONS = 64
        internal val projectionChanges = MutableStateFlow(0L)

        /**
         * Capture the already-confirmed local link before the source writes.
         * The returned action rechecks the same owner/session/link after a
         * successful sync, without refreshing a token or enumerating works.
         */
        internal suspend fun prepareCatalogRefresh(context: Context, manga: Manga): suspend () -> Unit {
            if (!MiauboxdMonitorGate.enabled || !manga.favorite) return {}
            val store = MiauboxdMonitorStore(Injekt.get<DatabaseHandler>())
            if (!store.hasActiveLocalLink(manga.id, manga.source, manga.url)) return {}
            val account = MiauAccount.get(context)
            var scope: Triple<String, Long, String>? = null
            account.withMonitorCapture { owner ->
                if (owner != null) {
                    val linkId = store.link(manga.id, owner, manga.source, manga.url)
                    if (linkId != null) scope = Triple(owner, account.miauboxdSessionChanges.value, linkId)
                }
            }
            val (owner, epoch, linkId) = scope ?: return {}
            return {
                var queued = false
                account.withMonitorCapture { currentOwner ->
                    if (currentOwner == owner && account.miauboxdSessionChanges.value == epoch) {
                        queued = store.refreshCatalog(manga.id, owner, manga.source, manga.url, linkId)
                    }
                }
                if (queued) {
                    projectionChanges.update { it + 1 }
                    schedule(context)
                }
            }
        }

        internal fun schedule(context: Context) {
            enqueue(context, continuationCount = 0)
        }

        private fun scheduleContinuation(context: Context, continuationCount: Int) {
            enqueue(context, continuationCount = continuationCount)
        }

        private fun enqueue(context: Context, continuationCount: Int) {
            if (!MiauboxdMonitorGate.enabled) return
            val request = OneTimeWorkRequestBuilder<MiauboxdMonitorJob>()
                .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_CONTINUATION_COUNT to continuationCount))
                .addTag(TAG)
                .build()
            // A completion arriving as a worker finishes must not be lost.
            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
// KMK <--
