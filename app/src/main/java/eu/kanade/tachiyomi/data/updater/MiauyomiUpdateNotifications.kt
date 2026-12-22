package eu.kanade.tachiyomi.data.updater

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.notification.Notifications
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object MiauyomiUpdateNotifications {
    const val OPEN_UPDATE = "app.clarals.mangaswipe.OPEN_MIAUYOMI_UPDATE"
    private val checkLock = Mutex()

    internal fun shouldNotify(installed: Int, lastNotified: Int, available: Int): Boolean =
        available > installed && available > lastNotified

    internal fun allowed(context: Context): Boolean {
        if (!MiauyomiPrivateUpdates.enabled || !NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return false
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = manager?.getNotificationChannel(Notifications.CHANNEL_APP_UPDATE) ?: return false
            if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        return true
    }

    suspend fun check(context: Context) = checkLock.withLock {
        val prefs = context.getSharedPreferences("miauyomi_update_notifications", Context.MODE_PRIVATE)
        val previous = prefs.getInt("last_notified_version", 0)
        if (previous in 1..BuildConfig.VERSION_CODE) {
            AppUpdateNotifier(context).cancel()
        }
        if (!allowed(context)) return@withLock
        val release = MiauyomiVersionFeed.latest() ?: return@withLock
        if (!shouldNotify(BuildConfig.VERSION_CODE, previous, release.versionCode)) return@withLock
        MiauyomiPrivateUpdates(context.applicationContext).assetFor(release)
        if (!allowed(context)) return@withLock
        AppUpdateNotifier(context).promptMiauyomiUpdate(release)
        if (allowed(context)) prefs.edit().putInt("last_notified_version", release.versionCode).commit()
        Unit
    }
}
