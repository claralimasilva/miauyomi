package eu.kanade.presentation.track

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.miau.MiauboxdLinkProjection
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorGate
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
@Composable
internal fun MiauboxdLogoIcon() {
    Image(
        painter = painterResource(R.drawable.miauboxd_monitor),
        contentDescription = stringResource(KMR.strings.miauboxd_monitor),
        modifier = Modifier.size(48.dp),
        contentScale = ContentScale.Fit,
    )
}

/** A native add-tracking entry or a managed reference/link, like TrackInfoItem. */
@Composable
internal fun MiauboxdMonitorCard(
    title: String,
    localLinked: Boolean,
    onManage: () -> Unit,
    remote: MiauboxdLinkProjection? = null,
    onSearch: (() -> Unit)? = null,
    onOpenDirect: (() -> Unit)? = null,
    onStop: (() -> Unit)? = null,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    @Composable
    fun MenuButton() {
        IconButton(onClick = { menuExpanded = true }) {
            Icon(Icons.Filled.MoreVert, stringResource(KMR.strings.miauboxd_reference_manage))
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            if (onOpenDirect != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(KMR.strings.miauboxd_reference_open)) },
                    onClick = {
                        menuExpanded = false
                        onOpenDirect()
                    },
                )
            }
            if (onSearch != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(KMR.strings.miauboxd_remote_search_open)) },
                    onClick = {
                        menuExpanded = false
                        onSearch()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(KMR.strings.miauboxd_reference_manage)) },
                onClick = {
                    menuExpanded = false
                    onManage()
                },
            )
            if (onStop != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(KMR.strings.miauboxd_monitor_stop)) },
                    onClick = {
                        menuExpanded = false
                        onStop()
                    },
                )
            }
        }
    }

    // An unlinked work has the same compact add row as the other trackers.
    // Search eligibility is read asynchronously; do not replace it with a tall
    // details card while that check is pending. Management remains the fallback.
    if (remote == null && !localLinked) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiauboxdLogoIcon()
            TextButton(
                onClick = onSearch ?: onManage,
                modifier = Modifier
                    .padding(start = 16.dp)
                    .weight(1f),
            ) {
                Text(text = stringResource(MR.strings.add_tracking))
            }
        }
        return
    }
    if (onSearch != null && remote == null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MiauboxdLogoIcon()
            TextButton(
                onClick = onSearch,
                modifier = Modifier.padding(start = 16.dp).weight(1f),
            ) {
                Text(stringResource(MR.strings.add_tracking))
            }
            VerticalDivider(modifier = Modifier.height(48.dp))
            MenuButton()
        }
        return
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MiauboxdLogoIcon()
            Column(
                modifier = Modifier.weight(1f)
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onOpenDirect ?: onManage)
                    .padding(start = 16.dp),
            ) {
                Text(
                    text = remote?.title ?: title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(KMR.strings.miauboxd_monitor),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            VerticalDivider(modifier = Modifier.height(48.dp))
            MenuButton()
        }
        Column(
            modifier = Modifier
                .padding(top = 12.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .padding(8.dp),
        ) {
            Text(
                text = stringResource(
                    when {
                        remote != null -> KMR.strings.miauboxd_remote_link_confirmed
                        localLinked -> KMR.strings.miauboxd_reference_linked
                        else -> KMR.strings.miauboxd_reference_unlinked
                    },
                ),
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            if (remote == null) {
                Text(
                    text = stringResource(if (MiauboxdMonitorGate.enabled) KMR.strings.miauboxd_remote_search_unavailable else KMR.strings.miauboxd_reference_remote_pending),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            }
            HorizontalDivider()
            Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                RemoteUnavailableField(
                    stringResource(KMR.strings.miauboxd_remote_chapters_received),
                    Modifier.weight(1f),
                    remote?.linkedChapterReads?.toString(),
                )
                VerticalDivider()
                RemoteUnavailableField(
                    stringResource(MR.strings.last_read_chapter),
                    Modifier.weight(1f),
                    remote?.maxChapterNumber?.toString()?.removeSuffix(".0"),
                )
                VerticalDivider()
                RemoteUnavailableField(stringResource(MR.strings.score), Modifier.weight(1f), remote?.rating5?.toString())
            }
            HorizontalDivider()
            Row(modifier = Modifier.height(IntrinsicSize.Min)) {
                RemoteUnavailableField(stringResource(MR.strings.track_started_reading_date), Modifier.weight(1f))
                VerticalDivider()
                RemoteUnavailableField(stringResource(MR.strings.track_finished_reading_date), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun RemoteUnavailableField(label: String, modifier: Modifier = Modifier, value: String? = null) {
    Column(
        modifier = modifier.fillMaxHeight().padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        Text(
            value ?: stringResource(KMR.strings.miauboxd_reference_field_unavailable),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}
// KMK <--
