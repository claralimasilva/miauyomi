package eu.kanade.presentation.track

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.miau.MiauboxdLinkProjection
import tachiyomi.data.chapter.MiauboxdLocalProgress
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

/** Native add row and tracker details grid; only actions supported by Boxd are exposed. */
@Composable
internal fun MiauboxdMonitorCard(
    title: String,
    localLinked: Boolean,
    onManage: () -> Unit,
    remote: MiauboxdLinkProjection? = null,
    onSearch: (() -> Unit)? = null,
    onOpenDirect: (() -> Unit)? = null,
    onStop: (() -> Unit)? = null,
    localProgress: MiauboxdLocalProgress? = null,
    refreshing: Boolean = false,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    @Composable
    fun MenuButton() {
        Box(modifier = Modifier.wrapContentSize(Alignment.TopStart)) {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = stringResource(MR.strings.label_more),
                )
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
    }

    // No remote confirmation or active local link: preserve the native add row.
    // A saved reference alone never masquerades as a remote tracker.
    if (remote == null && localProgress == null && (!localLinked || onSearch != null)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MiauboxdLogoIcon()
            TextButton(
                onClick = onSearch ?: onManage,
                modifier = Modifier
                    .padding(start = 16.dp)
                    .weight(1f),
            ) {
                Text(
                    text = stringResource(MR.strings.add_tracking) + " [BETA]",
                    textAlign = TextAlign.Center,
                )
            }
            if (localLinked) {
                VerticalDivider()
                MenuButton()
            }
        }
        return
    }

    val fields = miauboxdMonitorFields(remote, localProgress, refreshing)
    val status = when (fields.status) {
        MiauboxdDisplayStatus.PLANNED -> stringResource(MR.strings.plan_to_read)
        MiauboxdDisplayStatus.READING -> stringResource(MR.strings.reading)
        MiauboxdDisplayStatus.COMPLETED -> stringResource(MR.strings.completed)
        MiauboxdDisplayStatus.PAUSED -> stringResource(MR.strings.on_hold)
        MiauboxdDisplayStatus.DROPPED -> stringResource(MR.strings.dropped)
        null -> null
    }
    val chapter = fields.chapter
    val open = onOpenDirect ?: onManage
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .height(48.dp)
                    .weight(1f)
                    .clickable(onClick = open),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiauboxdLogoIcon()
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = remote?.title ?: title,
                        modifier = Modifier.weight(1f, fill = false),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "[BETA]",
                        modifier = Modifier.padding(start = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (refreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .size(14.dp),
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }
            VerticalDivider()
            MenuButton()
        }
        TrackInfoDetailsGrid(
            status = status,
            chapters = chapter,
            score = fields.score,
            startDate = null,
            endDate = null,
            statusDescription = if (fields.statusFromLocal) stringResource(KMR.strings.miauboxd_local_reading_status) else null,
            chapterDescription = if (fields.chapterFromLocal && chapter != null) {
                stringResource(KMR.strings.miauboxd_local_chapter_description, chapter)
            } else {
                null
            },
        )
        val notice = when (fields.notice) {
            MiauboxdProgressNotice.PENDING -> KMR.strings.miauboxd_monitor_sync_pending
            MiauboxdProgressNotice.UNAVAILABLE -> KMR.strings.miauboxd_monitor_sync_unavailable
            MiauboxdProgressNotice.UNVERIFIED -> KMR.strings.miauboxd_monitor_sync_unverified
            MiauboxdProgressNotice.LOCAL -> KMR.strings.miauboxd_monitor_progress_local
            null -> null
        }
        if (notice != null) {
            Text(
                text = stringResource(notice),
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Preview(widthDp = 320, fontScale = 2f)
@Composable
private fun LinkedMiauboxdMonitorCardPreview() {
    TachiyomiPreviewTheme {
        Surface(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                MiauboxdMonitorCard(
                    title = "Synthetic long work title",
                    localLinked = true,
                    onManage = {},
                    remote = MiauboxdLinkProjection("Synthetic long work title", "active", null, 0),
                    onOpenDirect = {},
                    localProgress = MiauboxdLocalProgress(45.5, true, "done", false),
                )
            }
        }
    }
}
// KMK <--
