package eu.kanade.tachiyomi.data.miau

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.chapter.MiauboxdMonitorStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

// KMK -->
class MiauboxdMonitorJob(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!MiauboxdMonitorGate.enabled || runAttemptCount > 3) return Result.success()
        val account = MiauAccount.get(context)
        val store = MiauboxdMonitorStore(Injekt.get<DatabaseHandler>())
        try {
            val session = account.session() ?: return Result.success()
            repeat(16) {
                val delivered = account.withCurrentRestoreSession(session) {
                    val event = store.next(session.ownerId) ?: return@withCurrentRestoreSession 0
                    val response = MiauboxdMonitorRpc.post(
                        session,
                        MiauboxdMonitorRpc.RECORD_RPC,
                        MiauboxdMonitorRpc.chapterBody(event),
                    )
                    when {
                        response.status == 200 && response.body.trim() == "true" -> {
                            store.acknowledge(event)
                            projectionChanges.update { it + 1 }
                            1
                        }
                        response.status == 409 -> {
                            // Keep history and queue; this UUID cannot be silently relinked.
                            store.suspendLink(event)
                            projectionChanges.update { it + 1 }
                            1
                        }
                        response.status == 408 || response.status == 429 || response.status in 500..599 -> -1
                        else -> 0 // Auth/consent or malformed response: keep pending and stop.
                    }
                }
                if (delivered == 0) return Result.success()
                if (delivered < 0) return Result.retry()
            }
            return Result.retry()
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
        internal val projectionChanges = MutableStateFlow(0L)

        internal fun schedule(context: Context) {
            if (!MiauboxdMonitorGate.enabled) return
            val request = OneTimeWorkRequestBuilder<MiauboxdMonitorJob>()
                .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .addTag(TAG)
                .build()
            // A completion arriving as a worker finishes must not be lost.
            context.workManager.enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
// KMK <--
