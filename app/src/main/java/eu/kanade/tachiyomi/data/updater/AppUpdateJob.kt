// Modified in Miauyomi, an independent fork of Komikku (Apache-2.0).

package eu.kanade.tachiyomi.data.updater

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import exh.log.xLogE
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class AppUpdateJob(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            MiauyomiUpdateNotifications.check(context)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            xLogE("Transient error checking official Miauyomi update", e)
            Result.retry()
        } catch (e: Exception) {
            xLogE("Unable to check official Miauyomi update", e)
            Result.success()
        }
    }

    companion object {
        private const val TAG = "AppUpdateChecker"

        fun setupTask(context: Context) {
            if (!MiauyomiPrivateUpdates.enabled) {
                cancelTask(context)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<AppUpdateJob>(
                24,
                TimeUnit.HOURS,
                4,
                TimeUnit.HOURS,
            )
                .addTag(TAG)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(TAG, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun cancelTask(context: Context) {
            // cancel and remove job
            WorkManager.getInstance(context).cancelAllWorkByTag(TAG)
        }
    }
}
