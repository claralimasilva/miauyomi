@file:Suppress("PropertyName")

// Modified in Miauyomi, an independent fork of Komikku (Apache-2.0).

package eu.kanade.presentation.more.settings.screen.about

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.updater.MiauyomiChangelog
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun WhatsNewDialog(
    onDismissRequest: () -> Unit,
    onOpenWhatsNew: () -> Unit = {},
) {
    val context = LocalContext.current
    val notes = remember(context) { MiauyomiChangelog.forVersion(context, BuildConfig.VERSION_NAME) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(MR.strings.updated_version, BuildConfig.VERSION_NAME)) },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        // KMK -->
        dismissButton = {
            TextButton(onClick = onOpenWhatsNew) {
                Text(text = stringResource(MR.strings.whats_new))
            }
        },
        text = {
            val formattedNotes = remember(notes) {
                notes?.lines()?.joinToString("\n") { line ->
                    if (line.startsWith("- ")) "• " + line.removePrefix("- ") else line
                }
            }
            Text(
                text = formattedNotes ?: context.getString(R.string.miauyomi_changelog_unavailable),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        // KMK <--
    )
}

@Preview
@Composable
fun WhatsNewDialogPreview() {
    WhatsNewDialog({})
}
