// Modified in Miauyomi, an independent fork of Komikku (Apache-2.0).

package eu.kanade.presentation.more

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.updater.MIAUYOMI_RELEASES_URL
import eu.kanade.tachiyomi.data.updater.MiauyomiChangelog
import eu.kanade.tachiyomi.data.updater.MiauyomiDownloadProgress
import eu.kanade.tachiyomi.data.updater.MiauyomiPrivateUpdates
import eu.kanade.tachiyomi.data.updater.MiauyomiVersionFeed
import eu.kanade.tachiyomi.util.system.copyToClipboard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun MiauyomiUpdateButton(openUpdateDialog: Boolean = false) {
    val context = LocalContext.current
    val client = remember(context.applicationContext) { MiauyomiPrivateUpdates(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<UpdateDialog?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    val requestGate = remember { MiauyomiUpdateRequestGate() }
    var latestRelease by remember { mutableStateOf<MiauyomiVersionFeed.Release?>(null) }
    var loading by remember { mutableStateOf(true) }
    // A destroyed screen cancels its transfer. Restore only the interruption
    // marker, or the path of an already verified APK, never a stale percentage.
    var transferInterrupted by rememberSaveable { mutableStateOf(false) }
    var readyApkPath by rememberSaveable { mutableStateOf<String?>(null) }

    suspend fun requireCurrent(token: Any) {
        currentCoroutineContext().ensureActive()
        if (!requestGate.isCurrent(token)) throw CancellationException("Stale update request")
    }

    fun runUpdate(block: suspend (Any) -> Unit) {
        // Invalidate synchronously before cancellation/launch. The previous job
        // may still be unwinding a network read while the new one starts.
        val token = requestGate.begin()
        request?.cancel()
        request = scope.launch {
            try {
                requireCurrent(token)
                block(token)
            } catch (e: CancellationException) {
                throw e
            } catch (_: MiauyomiPrivateUpdates.SignerMismatch) {
                requireCurrent(token)
                transferInterrupted = false
                dialog = UpdateDialog.Message(R.string.miauyomi_update_signer_mismatch)
            } catch (_: MiauyomiPrivateUpdates.PackageRejected) {
                requireCurrent(token)
                transferInterrupted = false
                dialog = UpdateDialog.Message(R.string.miauyomi_update_package_rejected)
            } catch (_: MiauyomiPrivateUpdates.MetadataBlocked) {
                requireCurrent(token)
                transferInterrupted = false
                dialog = UpdateDialog.Message(R.string.miauyomi_update_metadata_blocked, officialDownloads = true)
            } catch (_: MiauyomiPrivateUpdates.AccessRequired) {
                requireCurrent(token)
                transferInterrupted = false
                dialog = UpdateDialog.Message(R.string.miauyomi_update_no_access, officialDownloads = true)
            } catch (_: Exception) {
                requireCurrent(token)
                transferInterrupted = false
                dialog = UpdateDialog.Message(R.string.miauyomi_update_error)
            }
        }
    }

    suspend fun loadDownload(release: MiauyomiVersionFeed.Release, token: Any) {
        requireCurrent(token)
        dialog = UpdateDialog.Message(R.string.miauyomi_update_checking)
        val asset = client.assetFor(release)
        requireCurrent(token)
        dialog = UpdateDialog.Available(asset)
    }

    fun close() {
        val currentDialog = dialog
        requestGate.invalidate()
        request?.cancel()
        request = null
        loading = false
        transferInterrupted = false
        readyApkPath = null
        if (currentDialog is UpdateDialog.Ready) {
            scope.launch(Dispatchers.IO) {
                runCatching { currentDialog.file.delete() }
            }
        }
        dialog = if (currentDialog is UpdateDialog.Downloading) {
            UpdateDialog.Message(R.string.miauyomi_update_cancelled)
        } else {
            null
        }
    }

    fun checkNow() {
        loading = true
        dialog = UpdateDialog.Message(R.string.miauyomi_update_checking)
        runUpdate { token ->
            val release = try {
                MiauyomiVersionFeed.latest(forceRefresh = true).also {
                    requireCurrent(token)
                    latestRelease = it
                }
            } finally {
                if (currentCoroutineContext().isActive && requestGate.isCurrent(token)) loading = false
            }
            requireCurrent(token)
            when {
                release == null -> dialog = UpdateDialog.Message(R.string.miauyomi_update_error)
                release.isOlderThan(BuildConfig.VERSION_CODE) -> {
                    dialog = UpdateDialog.Message(R.string.miauyomi_version_pending)
                }
                !release.isNewerThan(BuildConfig.VERSION_CODE) -> {
                    dialog = UpdateDialog.Message(R.string.miauyomi_update_current)
                }
                !MiauyomiPrivateUpdates.enabled -> dialog = UpdateDialog.Message(R.string.miauyomi_update_error)
                else -> loadDownload(release, token)
            }
        }
    }

    LaunchedEffect(openUpdateDialog) {
        val savedReady = readyApkPath?.let(::File)?.takeIf { it.isFile && it.exists() }
        if (savedReady != null) {
            loading = false
            transferInterrupted = false
            dialog = UpdateDialog.Ready(savedReady)
        } else if (transferInterrupted && request == null) {
            readyApkPath = null
            transferInterrupted = false
            loading = false
            dialog = UpdateDialog.Message(R.string.miauyomi_update_cancelled)
        } else if (openUpdateDialog) {
            readyApkPath = null
            checkNow()
        } else {
            readyApkPath = null
            loading = true
            runUpdate { token ->
                try {
                    val release = MiauyomiVersionFeed.latest()
                    requireCurrent(token)
                    latestRelease = release
                } finally {
                    if (currentCoroutineContext().isActive && requestGate.isCurrent(token)) loading = false
                }
            }
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Button(
            enabled = !loading,
            onClick = { if (!loading && dialog == null) checkNow() },
        ) {
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                Text(stringResource(R.string.miauyomi_update))
            }
        }
        Text(
            stringResource(R.string.miauyomi_version_installed, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
        )
        val release = latestRelease
        val latest = when {
            release?.isOlderThan(BuildConfig.VERSION_CODE) == true ->
                stringResource(R.string.miauyomi_version_pending)
            release != null -> release.tag.removePrefix("v")
            loading -> stringResource(R.string.miauyomi_update_checking)
            else -> stringResource(R.string.miauyomi_version_unavailable)
        }
        Text(
            stringResource(R.string.miauyomi_version_latest, latest),
            style = MaterialTheme.typography.bodySmall,
        )
        if (release?.isNewerThan(BuildConfig.VERSION_CODE) == true) {
            Text(
                stringResource(R.string.miauyomi_update_available, release.tag.removePrefix("v")),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
    val state = dialog ?: return
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text(stringResource(R.string.miauyomi_update)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    when (state) {
                        is UpdateDialog.Available -> stringResource(R.string.miauyomi_update_available, state.asset.tag.removePrefix("v"))
                        is UpdateDialog.Ready -> stringResource(R.string.miauyomi_update_ready)
                        is UpdateDialog.Downloading -> when (val progress = state.progress) {
                            is MiauyomiDownloadProgress.Transfer -> {
                                val downloaded = Formatter.formatFileSize(context, progress.downloadedBytes)
                                val total = progress.totalBytes
                                val percent = progress.percent
                                if (total != null && percent != null) {
                                    stringResource(
                                        R.string.miauyomi_update_progress,
                                        percent,
                                        downloaded,
                                        Formatter.formatFileSize(context, total),
                                    )
                                } else {
                                    stringResource(R.string.miauyomi_update_progress_bytes, downloaded)
                                }
                            }
                            MiauyomiDownloadProgress.Verifying -> stringResource(R.string.miauyomi_update_verifying)
                        }
                        is UpdateDialog.Message -> stringResource(state.text)
                    },
                )
                if (state is UpdateDialog.Downloading) {
                    val percent = (state.progress as? MiauyomiDownloadProgress.Transfer)?.percent
                    if (percent == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                }
                if (state is UpdateDialog.Available) {
                    Text(stringResource(R.string.miauyomi_changelog_title), style = MaterialTheme.typography.titleSmall)
                    Text(
                        state.asset.releaseNotes ?: MiauyomiChangelog.forVersion(context, state.asset.tag)
                            ?: stringResource(R.string.miauyomi_changelog_unavailable),
                    )
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateDialog.Available -> TextButton(
                    onClick = {
                        // A second tap on the old Available button can arrive
                        // before Compose removes it. Claim the exact displayed state.
                        if (dialog !== state) return@TextButton
                        transferInterrupted = true
                        dialog = UpdateDialog.Downloading(MiauyomiDownloadProgress.Transfer(0, state.asset.length))
                        runUpdate { token ->
                            val file = client.download(state.asset) { progress ->
                                withContext(Dispatchers.Main.immediate) {
                                    requireCurrent(token)
                                    dialog = UpdateDialog.Downloading(progress)
                                }
                            }
                            try {
                                requireCurrent(token)
                                transferInterrupted = false
                                readyApkPath = file.absolutePath
                                dialog = UpdateDialog.Ready(file)
                            } catch (e: CancellationException) {
                                file.delete()
                                throw e
                            }
                        }
                    },
                ) { Text(stringResource(R.string.miauyomi_update_download)) }
                is UpdateDialog.Ready -> TextButton(
                    onClick = {
                        if (dialog !== state) return@TextButton
                        try {
                            if (context.packageManager.canRequestPackageInstalls()) {
                                context.startActivity(client.installer(state.file))
                            } else {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.fromParts("package", context.packageName, null),
                                    ),
                                )
                            }
                        } catch (_: Exception) {
                            readyApkPath = null
                            dialog = UpdateDialog.Message(R.string.miauyomi_update_error)
                        }
                    },
                ) { Text(stringResource(R.string.miauyomi_update_install)) }
                is UpdateDialog.Message -> {
                    if (state.officialDownloads) {
                        TextButton(onClick = {
                            if (dialog !== state) return@TextButton
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(MIAUYOMI_RELEASES_URL)))
                            } catch (_: Exception) {
                                context.copyToClipboard(MIAUYOMI_RELEASES_URL, MIAUYOMI_RELEASES_URL)
                            }
                        }) { Text(stringResource(R.string.miauyomi_update_open_official)) }
                    }
                }
                is UpdateDialog.Downloading -> Unit
            }
        },
        dismissButton = {
            TextButton(onClick = ::close) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

private sealed interface UpdateDialog {
    data class Available(val asset: MiauyomiPrivateUpdates.Asset) : UpdateDialog
    data class Ready(val file: File) : UpdateDialog
    data class Downloading(val progress: MiauyomiDownloadProgress) : UpdateDialog
    data class Message(@param:StringRes val text: Int, val officialDownloads: Boolean = false) : UpdateDialog
}

/** Identity-based epoch; confined to the UI dispatcher, never persisted. */
internal class MiauyomiUpdateRequestGate {
    private var current: Any? = null

    fun begin(): Any = Any().also { current = it }

    fun invalidate() {
        current = null
    }

    fun isCurrent(token: Any): Boolean = current === token
}
