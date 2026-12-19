package eu.kanade.presentation.more

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.updater.MIAUYOMI_RELEASES_URL
import eu.kanade.tachiyomi.data.updater.MiauyomiPrivateUpdates
import eu.kanade.tachiyomi.data.updater.MiauyomiVersionFeed
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.openInBrowser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun MiauyomiUpdateButton() {
    val context = LocalContext.current
    val client = remember(context.applicationContext) { MiauyomiPrivateUpdates(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<UpdateDialog?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    var latestRelease by remember { mutableStateOf<MiauyomiVersionFeed.Release?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        latestRelease = MiauyomiVersionFeed.latest()
        loading = false
    }

    fun runUpdate(block: suspend () -> Unit) {
        request = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: MiauyomiPrivateUpdates.AccessRequired) {
                dialog = UpdateDialog.Message(R.string.miauyomi_update_no_access)
            } catch (_: Exception) {
                dialog = UpdateDialog.Message(R.string.miauyomi_update_error)
            }
        }
    }

    suspend fun loadDownload(release: MiauyomiVersionFeed.Release) {
        dialog = UpdateDialog.Message(R.string.miauyomi_update_checking)
        dialog = UpdateDialog.Available(client.assetFor(release))
    }

    fun close() {
        request?.cancel()
        dialog = null
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Button(
            enabled = !loading,
            onClick = {
                loading = true
                runUpdate {
                    val release = try {
                        MiauyomiVersionFeed.latest(forceRefresh = true).also { latestRelease = it }
                    } finally {
                        loading = false
                    }
                    when {
                        release == null -> context.openInBrowser(MIAUYOMI_RELEASES_URL)
                        release.isOlderThan(BuildConfig.VERSION_CODE) -> {
                            dialog = UpdateDialog.Message(R.string.miauyomi_version_pending)
                        }
                        !release.isNewerThan(BuildConfig.VERSION_CODE) -> {
                            dialog = UpdateDialog.Message(R.string.miauyomi_update_current)
                        }
                        !MiauyomiPrivateUpdates.enabled -> context.openInBrowser(MIAUYOMI_RELEASES_URL)
                        client.hasAuthorization -> loadDownload(release)
                        else -> dialog = UpdateDialog.Connect(release)
                    }
                }
            },
        ) {
            Text(stringResource(R.string.miauyomi_update))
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
            Text(
                when (state) {
                    is UpdateDialog.Connect -> stringResource(R.string.miauyomi_update_connect_detail)
                    is UpdateDialog.Authorize -> stringResource(R.string.miauyomi_update_code, state.code)
                    is UpdateDialog.Available -> stringResource(R.string.miauyomi_update_available, state.asset.tag)
                    is UpdateDialog.Ready -> stringResource(R.string.miauyomi_update_ready)
                    is UpdateDialog.Message -> stringResource(state.text)
                },
            )
        },
        confirmButton = {
            when (state) {
                is UpdateDialog.Connect -> TextButton(
                    onClick = {
                        runUpdate {
                            dialog = UpdateDialog.Message(R.string.miauyomi_update_checking)
                            val code = client.startAuthorization()
                            dialog = UpdateDialog.Authorize(code.userCode)
                            client.waitForAuthorization(code)
                            loadDownload(state.release)
                        }
                    },
                ) { Text(stringResource(R.string.miauyomi_update_connect)) }
                is UpdateDialog.Authorize -> TextButton(
                    onClick = {
                        context.copyToClipboard("Miauyomi GitHub", state.code)
                        context.openInBrowser("https://github.com/login/device")
                    },
                ) { Text(stringResource(R.string.miauyomi_update_authorize)) }
                is UpdateDialog.Available -> TextButton(
                    onClick = {
                        dialog = UpdateDialog.Message(R.string.miauyomi_update_downloading)
                        runUpdate { dialog = UpdateDialog.Ready(client.download(state.asset)) }
                    },
                ) { Text(stringResource(R.string.miauyomi_update_download)) }
                is UpdateDialog.Ready -> TextButton(
                    onClick = {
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
                            dialog = UpdateDialog.Message(R.string.miauyomi_update_error)
                        }
                    },
                ) { Text(stringResource(R.string.miauyomi_update_install)) }
                is UpdateDialog.Message -> Unit
            }
        },
        dismissButton = {
            TextButton(onClick = ::close) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

private sealed interface UpdateDialog {
    data class Connect(val release: MiauyomiVersionFeed.Release) : UpdateDialog
    data class Authorize(val code: String) : UpdateDialog
    data class Available(val asset: MiauyomiPrivateUpdates.Asset) : UpdateDialog
    data class Ready(val file: File) : UpdateDialog
    data class Message(@param:StringRes val text: Int) : UpdateDialog
}
