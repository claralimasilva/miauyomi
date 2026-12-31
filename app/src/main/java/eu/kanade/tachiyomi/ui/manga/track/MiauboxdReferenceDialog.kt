package eu.kanade.tachiyomi.ui.manga.track

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauboxdLinkProjection
import eu.kanade.tachiyomi.data.miau.MiauboxdLocalReference
import eu.kanade.tachiyomi.data.miau.MiauboxdLocalSelection
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorGate
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorJob
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorRpc
import eu.kanade.tachiyomi.data.miau.MiauboxdReceiptWire
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.chapter.MiauboxdLocalProgress
import tachiyomi.data.chapter.MiauboxdMonitorStore
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.UUID

// KMK -->
@Composable
internal fun MiauboxdReferenceDialog(
    mangaId: Long,
    onDismiss: () -> Unit,
    onSearch: () -> Unit,
    projection: MiauboxdLinkProjection? = null,
) {
    val context = LocalContext.current
    val account = remember(context) { MiauAccount.get(context) }
    val sessionEpoch by account.miauboxdSessionChanges.collectAsState()
    key(mangaId, account, sessionEpoch) {
        MiauboxdReferenceDialogContent(mangaId, account, onDismiss, onSearch, projection)
    }
}

@Composable
private fun MiauboxdReferenceDialogContent(
    mangaId: Long,
    account: MiauAccount,
    onDismiss: () -> Unit,
    onSearch: () -> Unit,
    projection: MiauboxdLinkProjection?,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val result by produceState<Result<MiauboxdReferenceOptions?>?>(null, mangaId, account) {
        value = try {
            Result.success(
                withIOContext {
                    val manga = Injekt.get<GetManga>().await(mangaId)
                        ?.takeIf { it.favorite } ?: error("Library work unavailable")
                    val selection = account.readMiauboxdReference(manga.source, manga.url) ?: return@withIOContext null
                    val tracks = Injekt.get<GetTracks>().await(mangaId)
                    val monitor = MiauboxdMonitorStore(Injekt.get<DatabaseHandler>())
                    MiauboxdReferenceOptions(
                        manga = manga,
                        source = Injekt.get<SourceManager>().getOrStub(manga.source).name,
                        selection = selection,
                        activeLink = monitor.link(mangaId, selection.ownerId, manga.source, manga.url),
                        canConfirm = monitor.canConfirm(mangaId, manga.source, manga.url),
                        candidates = MiauboxdLocalReference.candidates(tracks, manga.title),
                        suggestion = if (selection.reference == null) {
                            MiauboxdLocalReference.suggestedCandidate(tracks, manga.ogTitle)
                        } else {
                            null
                        },
                    )
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    val options = result?.getOrNull()
    var chosen by remember(mangaId) { mutableStateOf<MiauboxdLocalReference?>(null) }
    var saving by remember(mangaId) { mutableStateOf(false) }
    var failedSave by remember(mangaId) { mutableStateOf(false) }
    var failedOpen by remember(mangaId) { mutableStateOf(false) }

    val verifiedTitle = projection?.title?.takeIf { options?.activeLink != null && chosen == null }
    val handoffId = if (verifiedTitle != null) MiauboxdLocalReference.LOOKUP_ID else (chosen ?: options?.selection?.reference)?.handoffId() ?: MiauboxdLocalReference.LOOKUP_ID

    fun openInMiauboxd(workId: String, title: String? = null) {
        val current = options ?: return
        if (saving) return
        failedOpen = !openMiauboxdHandoff(context, title ?: current.manga.title, workId)
    }

    fun save(reference: MiauboxdLocalReference?) {
        val current = options ?: return
        if (saving) return
        saving = true
        failedSave = false
        scope.launch {
            try {
                withIOContext {
                    val work = requireNotNull(Injekt.get<GetManga>().await(mangaId))
                    check(work.favorite && work.source == current.manga.source && work.url == current.manga.url)
                }
                account.writeMiauboxdReference(
                    current.manga.source,
                    current.manga.url,
                    current.selection,
                    reference,
                )
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failedSave = true
            } finally {
                saving = false
            }
        }
    }

    fun stopMonitoring() {
        val current = options ?: return
        val link = current.activeLink ?: return
        if (saving) return
        saving = true
        failedSave = false
        scope.launch {
            try {
                account.withCurrentMonitorSelection(current.selection, current.manga.source, current.manga.url) {
                    val monitor = MiauboxdMonitorStore(Injekt.get<DatabaseHandler>())
                    check(monitor.stop(mangaId, current.selection.ownerId, current.manga.source, current.manga.url, link))
                }
                MiauboxdMonitorJob.projectionChanges.update { it + 1 }
                runCatching { MiauboxdMonitorJob.schedule(context) }
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failedSave = true
            } finally {
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(KMR.strings.miauboxd_monitor)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(KMR.strings.miauboxd_reference_pending))
                when {
                    result == null -> CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                    result?.isFailure == true -> Text(stringResource(KMR.strings.miauboxd_reference_error))
                    options == null -> Text(
                        stringResource(
                            if (account.isConfigured) {
                                KMR.strings.miauboxd_reference_sign_in
                            } else {
                                KMR.strings.miauyomi_cloud_unavailable
                            },
                        ),
                    )
                    else -> {
                        Text(options.manga.title, style = MaterialTheme.typography.titleSmall)
                        Text(listOfNotNull(options.manga.author?.takeIf { it.isNotBlank() }, options.source).joinToString(" · "))
                        options.selection.reference?.let { saved ->
                            Text(
                                stringResource(
                                    KMR.strings.miauboxd_reference_saved,
                                    saved.title,
                                    saved.catalogLabel(),
                                ),
                            )
                            TextButton(onClick = { save(null) }, enabled = !saving) {
                                Text(stringResource(KMR.strings.miauboxd_reference_remove))
                            }
                        }
                        if (options.candidates.isEmpty()) {
                            Text(stringResource(KMR.strings.miauboxd_reference_empty))
                        } else {
                            Text(stringResource(KMR.strings.miauboxd_reference_candidates))
                            Column(Modifier.selectableGroup()) {
                                options.candidates.forEach { candidate ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth()
                                            .selectable(chosen == candidate, enabled = !saving, role = Role.RadioButton) {
                                                chosen = candidate
                                            }
                                            .padding(vertical = 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(selected = chosen == candidate, onClick = null, enabled = !saving)
                                        Column {
                                            Text(candidate.title, style = MaterialTheme.typography.bodyLarge)
                                            Text(candidate.catalogLabel())
                                            if (candidate == options.suggestion) {
                                                Text(
                                                    stringResource(KMR.strings.miauboxd_reference_suggested),
                                                    color = MaterialTheme.colorScheme.primary,
                                                    style = MaterialTheme.typography.labelMedium,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (options.activeLink != null) {
                            var confirmStop by remember(options.activeLink) { mutableStateOf(false) }
                            Text(stringResource(KMR.strings.miauboxd_monitor_stop_help))
                            TextButton(
                                onClick = {
                                    if (confirmStop) {
                                        stopMonitoring()
                                    } else {
                                        confirmStop = true
                                    }
                                },
                                enabled = !saving,
                            ) {
                                Text(
                                    stringResource(
                                        if (confirmStop) {
                                            KMR.strings.miauboxd_monitor_stop_confirm
                                        } else {
                                            KMR.strings.miauboxd_monitor_stop
                                        },
                                    ),
                                )
                            }
                        } else if (!options.canConfirm) {
                            Text(stringResource(KMR.strings.miauboxd_monitor_relink_unavailable))
                        } else {
                            TextButton(onClick = onSearch, enabled = !saving) {
                                Text(stringResource(KMR.strings.miauboxd_remote_search_open))
                            }
                        }
                        TextButton(onClick = { openInMiauboxd(handoffId, verifiedTitle) }, enabled = !saving) {
                            Text(stringResource(if (verifiedTitle != null) KMR.strings.miauboxd_reference_open else KMR.strings.miauboxd_remote_search_fallback))
                        }
                        if (handoffId != MiauboxdLocalReference.LOOKUP_ID) {
                            TextButton(onClick = { openInMiauboxd(MiauboxdLocalReference.LOOKUP_ID) }, enabled = !saving) {
                                Text(stringResource(KMR.strings.miauboxd_reference_search_manually))
                            }
                        }
                        Text(stringResource(KMR.strings.miauboxd_reference_open_help))
                        if (failedOpen) {
                            Text(
                                stringResource(KMR.strings.miauboxd_reference_open_error),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (saving) {
                            CircularProgressIndicator()
                        }
                        if (failedSave) {
                            Text(stringResource(KMR.strings.miauboxd_reference_error), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!options?.candidates.isNullOrEmpty()) {
                TextButton(
                    onClick = { chosen?.let { save(it) } },
                    enabled = !saving && chosen != null && chosen != options?.selection?.reference,
                ) {
                    Text(stringResource(KMR.strings.miauboxd_reference_save))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(stringResource(MR.strings.action_close))
            }
        },
    )
}

/** Reads only the encrypted local reference, observing explicit mutations and account changes. */
@Composable
internal fun rememberMiauboxdLocalSelection(
    sourceId: Long,
    sourceUrl: String,
    enabled: Boolean,
): MiauboxdLocalSelection? {
    val context = LocalContext.current
    val account = remember(context) { MiauAccount.get(context) }
    val epoch by account.miauboxdSessionChanges.collectAsState()
    val revision by account.miauboxdReferenceChanges.collectAsState()
    return key(account, sourceId, sourceUrl, enabled, epoch, revision) {
        val result by produceState<MiauboxdLocalSelection?>(null) {
            if (enabled && sourceUrl.isNotBlank()) {
                value = try {
                    account.readMiauboxdReference(sourceId, sourceUrl)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
        }
        result
    }
}

/** Library header count: only a confirmed active local link, never a saved reference. */
@Composable
internal fun rememberMiauboxdConfirmedLink(
    mangaId: Long,
    sourceId: Long,
    sourceUrl: String,
    enabled: Boolean,
): Boolean {
    val context = LocalContext.current
    val account = remember(context) { MiauAccount.get(context) }
    val epoch by account.miauboxdSessionChanges.collectAsState()
    val revision by account.miauboxdReferenceChanges.collectAsState()
    return key(account, mangaId, sourceId, sourceUrl, enabled, epoch, revision) {
        val linked by produceState(false) {
            val capturedEpoch = epoch
            val capturedRevision = revision

            suspend fun publish(confirmed: Boolean) {
                currentCoroutineContext().ensureActive()
                if (account.miauboxdSessionChanges.value == capturedEpoch &&
                    account.miauboxdReferenceChanges.value == capturedRevision
                ) {
                    value = confirmed
                }
            }

            if (enabled && MiauboxdMonitorGate.enabled && sourceUrl.isNotBlank()) {
                try {
                    val selection = account.readMiauboxdReference(sourceId, sourceUrl)
                    if (selection != null && selection.sessionEpoch == capturedEpoch) {
                        val owner = selection.ownerId
                        val store = MiauboxdMonitorStore(Injekt.get<DatabaseHandler>())
                        // The DB query is reactive to bind, retire, revoke and work changes.
                        // No token refresh, remote search or progress upload for a badge.
                        store.observeLink(mangaId, owner, sourceId, sourceUrl).collectLatest { link ->
                            val confirmed = link != null && account.withCurrentMonitorSelection(
                                selection,
                                sourceId,
                                sourceUrl,
                            ) {
                                store.link(mangaId, owner, sourceId, sourceUrl) == link
                            }
                            publish(confirmed)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    publish(false)
                }
            }
        }
        linked
    }
}

/** Only an eligible, never-enrolled library work gets the native add-tracking entry. */
@Composable
internal fun rememberMiauboxdSearchAvailable(
    mangaId: Long,
    sourceId: Long,
    sourceUrl: String,
    enabled: Boolean,
): Boolean {
    val context = LocalContext.current
    val account = remember(context) { MiauAccount.get(context) }
    val epoch by account.miauboxdSessionChanges.collectAsState()
    val revision by account.miauboxdReferenceChanges.collectAsState()
    val change by MiauboxdMonitorJob.projectionChanges.collectAsState()
    return key(account, mangaId, sourceId, sourceUrl, enabled, epoch, revision, change) {
        val available by produceState(false) {
            if (enabled && MiauboxdMonitorGate.enabled && sourceUrl.isNotBlank()) {
                value = try {
                    val selection = account.readMiauboxdReference(sourceId, sourceUrl)
                    selection != null && account.withCurrentMonitorSelection(selection, sourceId, sourceUrl) {
                        MiauboxdMonitorStore(Injekt.get<DatabaseHandler>()).canConfirm(mangaId, sourceId, sourceUrl)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
        }
        available
    }
}

/** Read-only state for a confirmed link. Local read evidence is not a remote receipt. */
internal data class MiauboxdMonitorPresentation(
    val remote: MiauboxdLinkProjection?,
    val localProgress: MiauboxdLocalProgress,
    val refreshing: Boolean = false,
)

/** Fresh read of only this already-confirmed link and its current local progress. */
@Composable
internal fun rememberMiauboxdMonitorPresentation(
    mangaId: Long,
    sourceId: Long,
    sourceUrl: String,
    enabled: Boolean,
): MiauboxdMonitorPresentation? {
    val context = LocalContext.current
    val account = remember(context) { MiauAccount.get(context) }
    val epoch by account.miauboxdSessionChanges.collectAsState()
    val revision by account.miauboxdReferenceChanges.collectAsState()
    val change by MiauboxdMonitorJob.projectionChanges.collectAsState()
    return key(account, mangaId, sourceId, sourceUrl, enabled, epoch, revision, change) {
        val presentation by produceState<MiauboxdMonitorPresentation?>(null) {
            val capturedEpoch = epoch
            val capturedRevision = revision
            val capturedChange = change

            suspend fun publish(next: MiauboxdMonitorPresentation?): Boolean {
                currentCoroutineContext().ensureActive()
                if (account.miauboxdSessionChanges.value == capturedEpoch &&
                    account.miauboxdReferenceChanges.value == capturedRevision &&
                    MiauboxdMonitorJob.projectionChanges.value == capturedChange
                ) {
                    value = next
                    return true
                }
                return false
            }

            if (enabled && MiauboxdMonitorGate.enabled && sourceUrl.isNotBlank()) {
                try {
                    val local = account.readMiauboxdReference(sourceId, sourceUrl)
                    if (local != null && local.sessionEpoch == capturedEpoch) {
                        val store = MiauboxdMonitorStore(Injekt.get<DatabaseHandler>())
                        val link = store.link(mangaId, local.ownerId, sourceId, sourceUrl)
                        if (link != null) {
                            // Keep confirmed local progress available even while the
                            // token refresh or the remote projection is unavailable.
                            val localPresentation = account.withCurrentMonitorSelection(local, sourceId, sourceUrl) {
                                val localProgress = store.localProgress(
                                    mangaId,
                                    local.ownerId,
                                    sourceId,
                                    sourceUrl,
                                    link,
                                ) ?: return@withCurrentMonitorSelection null
                                MiauboxdMonitorPresentation(null, localProgress, refreshing = true)
                            }
                            val current = publish(localPresentation)
                            if (current && localPresentation != null) {
                                val session = optionalMiauboxdSession { account.session() }
                                val refreshedPresentation = account.withCurrentMonitorSelection(local, sourceId, sourceUrl) {
                                    if (store.link(mangaId, local.ownerId, sourceId, sourceUrl) != link) {
                                        return@withCurrentMonitorSelection null
                                    }
                                    val remote = if (session != null &&
                                        session.ownerId == local.ownerId &&
                                        session.localGeneration == capturedEpoch
                                    ) {
                                        try {
                                            val reply = MiauboxdMonitorRpc.post(
                                                session,
                                                MiauboxdReceiptWire.READ_RPC,
                                                MiauboxdReceiptWire.readBody(UUID.fromString(link)),
                                            )
                                            MiauboxdReceiptWire.decodeProjection(reply.status, reply.body)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            null
                                        }
                                    } else {
                                        null
                                    }
                                    // Re-read after the optional network request. A
                                    // retired/replaced link cannot publish old progress.
                                    val localProgress = store.localProgress(
                                        mangaId,
                                        local.ownerId,
                                        sourceId,
                                        sourceUrl,
                                        link,
                                    ) ?: return@withCurrentMonitorSelection null
                                    MiauboxdMonitorPresentation(remote, localProgress)
                                }
                                val localProgress = refreshedPresentation?.localProgress
                                val hasPendingWork = localProgress != null && (
                                    localProgress.hasPendingEvents ||
                                        localProgress.catalogState == "pending" ||
                                        localProgress.catalogState == "begun"
                                    )
                                if (publish(refreshedPresentation) && hasPendingWork) {
                                    runCatching { MiauboxdMonitorJob.schedule(context) }
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    publish(null)
                }
            }
        }
        presentation
    }
}

/** Session refresh is optional for an already-verified local monitor identity. */
internal suspend fun <T> optionalMiauboxdSession(refresh: suspend () -> T?): T? = try {
    refresh()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** Preserve the projection-only API for callers that don't show local progress. */
@Composable
internal fun rememberMiauboxdRemoteProjection(
    mangaId: Long,
    sourceId: Long,
    sourceUrl: String,
    enabled: Boolean,
): MiauboxdLinkProjection? = rememberMiauboxdMonitorPresentation(mangaId, sourceId, sourceUrl, enabled)?.remote

/** A locally verified saved Conta Miau identity, not a remote Miauboxd login. */
@Composable
internal fun rememberMiauboxdLocalAccount(): Boolean? {
    val context = LocalContext.current
    val account = remember(context) { MiauAccount.get(context) }
    val epoch by account.miauboxdSessionChanges.collectAsState()
    return key(account, epoch) {
        val result by produceState<Boolean?>(null) {
            value = try {
                account.hasMiauboxdLocalAccount()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
        result
    }
}

private fun MiauboxdLocalReference.catalogLabel() = "${provider.label} · ID $id"

private data class MiauboxdReferenceOptions(
    val manga: Manga,
    val source: String,
    val selection: MiauboxdLocalSelection,
    val activeLink: String?,
    val canConfirm: Boolean,
    val candidates: List<MiauboxdLocalReference>,
    val suggestion: MiauboxdLocalReference?,
)
/** Existing #235 explicit Android search/open handoff, shared with the search screen. */
internal fun openMiauboxdHandoff(context: Context, rawTitle: String, workId: String): Boolean {
    val title = rawTitle.trim()
    if (title.isEmpty() || title.any { it.isISOControl() }) return false
    val boundedTitle = title.substring(0, title.offsetByCodePoints(0, minOf(160, title.codePointCount(0, title.length))))
    val uri = Uri.Builder()
        .scheme("miauboxd")
        .authority("work")
        .appendQueryParameter("w", workId)
        .appendQueryParameter("k", "book")
        .appendQueryParameter("t", boundedTitle)
        .build()
    // Launch Miauboxd in its own task so Android never pushes it onto Miauyomi's
    // task stack; otherwise a return search sees a foreign topActivity and
    // MiauboxdSearchTaskRouter rejects it. SINGLE_TOP reuses a live instance.
    val intent = Intent(Intent.ACTION_VIEW, uri)
        .setPackage("com.clara.miauboxd")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
// KMK <--
