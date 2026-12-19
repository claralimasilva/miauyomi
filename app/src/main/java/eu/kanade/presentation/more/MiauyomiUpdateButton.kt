package eu.kanade.presentation.more

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.updater.MIAUYOMI_RELEASES_URL
import eu.kanade.tachiyomi.data.updater.MiauyomiPrivateUpdates
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.openInBrowser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun MiauyomiUpdateButton() {
    val context = LocalContext.current
    if (!MiauyomiPrivateUpdates.enabled) {
        Button(onClick = { context.openInBrowser(MIAUYOMI_RELEASES_URL) }) {
            Text(stringResource(R.string.miauyomi_update))
        }
        return
    }

    val client = remember(context.applicationContext) { MiauyomiPrivateUpdates(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<UpdateDialog?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }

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

    suspend fun checkForUpdate() {
        dialog = UpdateDialog.Message(R.string.miauyomi_update_checking)
        dialog = client.check()?.let { UpdateDialog.Available(it) }
            ?: UpdateDialog.Message(R.string.miauyomi_update_current)
    }

    fun close() {
        request?.cancel()
        dialog = null
    }

    Button(
        onClick = {
            if (client.hasAuthorization) {
                runUpdate { checkForUpdate() }
            } else {
                dialog = UpdateDialog.Connect
            }
        },
    ) {
        Text(stringResource(R.string.miauyomi_update))
    }
    val state = dialog ?: return
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text(stringResource(R.string.miauyomi_update)) },
        text = {
            Text(
                when (state) {
                    UpdateDialog.Connect -> stringResource(R.string.miauyomi_update_connect_detail)
                    is UpdateDialog.Authorize -> stringResource(R.string.miauyomi_update_code, state.code)
                    is UpdateDialog.Available -> stringResource(R.string.miauyomi_update_available, state.asset.tag)
                    is UpdateDialog.Ready -> stringResource(R.string.miauyomi_update_ready)
                    is UpdateDialog.Message -> stringResource(state.text)
                },
            )
        },
        confirmButton = {
            when (state) {
                UpdateDialog.Connect -> TextButton(
                    onClick = {
                        runUpdate {
                            dialog = UpdateDialog.Message(R.string.miauyomi_update_checking)
                            val code = client.startAuthorization()
                            dialog = UpdateDialog.Authorize(code.userCode)
                            client.waitForAuthorization(code)
                            checkForUpdate()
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
    data object Connect : UpdateDialog
    data class Authorize(val code: String) : UpdateDialog
    data class Available(val asset: MiauyomiPrivateUpdates.Asset) : UpdateDialog
    data class Ready(val file: File) : UpdateDialog
    data class Message(@param:StringRes val text: Int) : UpdateDialog
}
