package eu.kanade.tachiyomi.ui.miauboxd

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * A user-initiated, already validated local search. No other task or activity
 * is accepted. A cold search gets its own affinity, so a later normal launcher
 * can still create MainActivity as the root of the ordinary task.
 */
internal object MiauboxdSearchTaskRouter {
    const val EXPECTED_TASK = "miauboxd.search.expected_task"

    @Suppress("DEPRECATION")
    private fun activeId(info: ActivityManager.RecentTaskInfo): Int? {
        val id = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (!info.isRunning) return null
            info.taskId
        } else {
            info.id
        }
        return id.takeIf { it >= 0 }
    }

    fun launch(
        activity: Activity,
        action: String,
        uri: Uri,
        main: ComponentName,
        reader: ComponentName,
        search: ComponentName,
    ): Boolean {
        if (listOf(main, reader, search).any { it.packageName != activity.packageName }) return false
        if (setOf(main, reader, search).size != 3) return false
        val manager = activity.getSystemService(ActivityManager::class.java) ?: return false
        return try {
            val active = manager.appTasks.mapNotNull { task ->
                val info = task.taskInfo
                activeId(info)?.let { Triple(task, info, it) }
            }
            val mainTasks = active.filter { (_, info, _) -> info.baseActivity == main }
            val request = Intent(action, uri).setComponent(search)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            when {
                mainTasks.size > 1 -> false
                mainTasks.size == 1 -> {
                    val (task, info, id) = mainTasks.single()
                    // A task merely related to the package is not enough.
                    // Only our real root and known foreground activities qualify.
                    val fresh = task.taskInfo
                    if (info.baseIntent.component != main ||
                        info.topActivity !in setOf(main, reader, search) ||
                        activeId(fresh) != id ||
                        fresh.baseActivity != main ||
                        fresh.baseIntent.component != main ||
                        fresh.topActivity !in setOf(main, reader, search)
                    ) {
                        false
                    } else {
                        request.putExtra(EXPECTED_TASK, id)
                        // No NEW_TASK in this branch: public AppTask API adds the
                        // private Activity atop exactly this active app task.
                        task.startActivity(activity, request, null)
                        true
                    }
                }
                else -> {
                    // Never mistake a separate active reader task for a cold
                    // launch, nor replace content in an unrelated app task.
                    if (active.any { (_, info, _) ->
                            info.baseActivity == reader || info.topActivity == reader
                        }
                    ) {
                        return false
                    }
                    val searches = active.filter { (_, info, _) -> info.baseActivity == search }
                    if (searches.size > 1 || searches.any { (_, info, _) ->
                            info.baseIntent.component != search || info.topActivity != search
                        }
                    ) {
                        return false
                    }
                    activity.startActivity(request.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }
            }
        } catch (_: RuntimeException) {
            // A task can disappear between inspection and start. No destructive
            // fallback or repeated launch. The private Activity also rechecks
            // expected task identity before exposing any content.
            false
        }
    }

    fun matchesTask(activity: Activity, intent: Intent): Boolean {
        val expected = intent.getIntExtra(EXPECTED_TASK, -1)
        return if (expected < 0) {
            activity.isTaskRoot
        } else {
            activity.taskId == expected && !activity.isTaskRoot
        }
    }
}
