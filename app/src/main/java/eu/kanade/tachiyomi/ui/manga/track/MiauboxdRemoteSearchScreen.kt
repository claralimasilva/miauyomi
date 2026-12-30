package eu.kanade.tachiyomi.ui.manga.track

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.miau.AuthenticatedMiauboxdMonitorTransport
import eu.kanade.tachiyomi.data.miau.AuthenticatedMiauboxdNativeAddTransport
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauboxdCustomDraft
import eu.kanade.tachiyomi.data.miau.MiauboxdLocalReference
import eu.kanade.tachiyomi.data.miau.MiauboxdLookupQuery
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorGate
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorJob
import eu.kanade.tachiyomi.data.miau.MiauboxdNativeAddCoordinator
import eu.kanade.tachiyomi.data.miau.MiauboxdNativeAddWire
import eu.kanade.tachiyomi.data.miau.MiauboxdNativeCandidate
import eu.kanade.tachiyomi.data.miau.MiauboxdNativeCommitted
import eu.kanade.tachiyomi.data.miau.MiauboxdNativePrepared
import eu.kanade.tachiyomi.data.miau.MiauboxdNativeSelection
import eu.kanade.tachiyomi.data.miau.MiauboxdPublicCandidate
import eu.kanade.tachiyomi.data.miau.MiauboxdPublicCatalog
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchCoordinator
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchScope
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchState
import eu.kanade.tachiyomi.data.miau.UnavailableMiauboxdSearchTransport
import eu.kanade.tachiyomi.data.miau.preferredMiauboxdCatalogId
import eu.kanade.tachiyomi.data.track.TrackerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.chapter.MiauboxdMonitorStore
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.security.MessageDigest

// KMK -->
/** Native search screen; the private #221 DTO is not a legacy numeric TrackSearch. */
internal data class MiauboxdRemoteSearchScreen(private val mangaId: Long) : Screen() {
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val account = remember(context) { MiauAccount.get(context) }
        val epoch by account.miauboxdSessionChanges.collectAsState()
        val revision by account.miauboxdReferenceChanges.collectAsState()
        key(mangaId, account, epoch, revision) {
            val resolved by produceState<Result<BoundSearch?>?>(null) {
                value = try {
                    Result.success(bindSearch(account, mangaId))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    Result.failure(IllegalStateException())
                }
            }
            val binding = resolved?.getOrNull()
            SearchFrame(onBack = navigator::pop) {
                when {
                    resolved == null -> CircularProgressIndicator()
                    binding == null -> Text(stringResource(KMR.strings.miauboxd_reference_sign_in))
                    else -> {
                        val controller = remember(binding) {
                            val transport = if (MiauboxdMonitorGate.enabled) {
                                AuthenticatedMiauboxdMonitorTransport(
                                    account,
                                    MiauboxdMonitorStore(Injekt.get<DatabaseHandler>()),
                                    mangaId,
                                    binding.sourceId,
                                    binding.sourceUrl,
                                )
                            } else {
                                UnavailableMiauboxdSearchTransport
                            }
                            MiauboxdSearchCoordinator(binding.scope, transport) {
                                bindSearch(account, mangaId) == binding &&
                                    account.miauboxdSessionChanges.value == epoch &&
                                    account.miauboxdReferenceChanges.value == revision
                            }
                        }
                        val native = remember(binding) {
                            MiauboxdNativeAddCoordinator(
                                AuthenticatedMiauboxdNativeAddTransport(
                                    account,
                                    MiauboxdMonitorStore(Injekt.get<DatabaseHandler>()),
                                    binding.scope,
                                    mangaId,
                                    binding.sourceId,
                                    binding.sourceUrl,
                                ),
                            ) {
                                bindSearch(account, mangaId) == binding &&
                                    account.miauboxdSessionChanges.value == epoch &&
                                    account.miauboxdReferenceChanges.value == revision
                            }
                        }
                        DisposableEffect(controller, native) {
                            onDispose {
                                controller.close()
                                native.cancel()
                            }
                        }
                        val bindingKey = remember(binding.scope) {
                            listOf(
                                binding.scope.ownerId,
                                binding.scope.storageKey,
                                binding.scope.sessionEpoch.toString(),
                                binding.scope.referenceGeneration.orEmpty(),
                                binding.scope.workKey,
                            ).joinToString("|")
                        }
                        RemoteSearchContent(
                            bindingKey = bindingKey,
                            title = binding.title,
                            verifiedWorkId = binding.verifiedWorkId,
                            controller = controller,
                            native = native,
                            draft = binding.draft,
                            onLinked = {
                                runCatching { MiauboxdMonitorJob.schedule(context) }
                                navigator.pop()
                            },
                        )
                    }
                }
            }
        }
    }
}

private data class BoundSearch(
    val scope: MiauboxdSearchScope,
    val title: String,
    val sourceId: Long,
    val sourceUrl: String,
    val verifiedWorkId: String = MiauboxdLocalReference.LOOKUP_ID,
    val draft: MiauboxdCustomDraft? = null,
)

private suspend fun bindSearch(account: MiauAccount, mangaId: Long): BoundSearch? = withIOContext {
    val manga = Injekt.get<GetManga>().await(mangaId)?.takeIf { it.favorite } ?: return@withIOContext null
    val selection = account.readMiauboxdReference(manga.source, manga.url) ?: return@withIOContext null
    val trackIds = runCatching { Injekt.get<GetTracks>().await(mangaId) }
        .getOrDefault(emptyList())
        .mapNotNull { track ->
            val provider = when (track.trackerId) {
                TrackerManager.ANILIST -> "anilist"
                TrackerManager.MYANIMELIST -> "mal"
                TrackerManager.KITSU -> "kitsu"
                else -> return@mapNotNull null
            }
            if (track.remoteId in 1L..999_999_999L) "$provider:manga:${track.remoteId}" else null
        }
    val verifiedWorkId = preferredMiauboxdCatalogId(trackIds) ?: MiauboxdLocalReference.LOOKUP_ID
    // #238: SHA-256 of a UTF-8 JSON identity tuple, retained as an opaque
    // candidate key in this pilot; no source URL is sent over a network.
    val tuple = JsonArray(listOf(JsonPrimitive(manga.source.toString()), JsonPrimitive(manga.url)))
    val key = MessageDigest.getInstance("SHA-256").digest(tuple.toString().encodeToByteArray()).toHexString()
    BoundSearch(
        scope = MiauboxdSearchScope(selection.ownerId, selection.storageKey, selection.sessionEpoch, selection.generation, key),
        title = manga.title,
        sourceId = manga.source,
        sourceUrl = manga.url,
        verifiedWorkId = verifiedWorkId,
        draft = MiauboxdCustomDraft.from(manga.title, manga.author, manga.artist, manga.description, manga.genre),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchFrame(onBack: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(KMR.strings.miauboxd_monitor)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(MR.strings.action_close))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun RemoteSearchContent(
    bindingKey: String,
    title: String,
    verifiedWorkId: String,
    controller: MiauboxdSearchCoordinator,
    native: MiauboxdNativeAddCoordinator,
    draft: MiauboxdCustomDraft?,
    onLinked: () -> Unit,
) {
    val state by controller.state.collectAsState()
    var query by rememberSaveable(bindingKey) { mutableStateOf(title) }
    val coroutineScope = rememberCoroutineScope()
    val results = state as? MiauboxdSearchState.Results
    val confirming = results?.confirming == true
    val active = state != MiauboxdSearchState.Invalidated
    val catalog = remember(bindingKey) { MiauboxdPublicCatalog() }
    var publicItems by remember(bindingKey) { mutableStateOf(emptyList<MiauboxdPublicCandidate>()) }
    var publicQuery by remember(bindingKey) { mutableStateOf("") }
    var publicBusy by remember(bindingKey) { mutableStateOf(false) }
    var publicFailed by remember(bindingKey) { mutableStateOf(false) }
    var selectedPublic by remember(bindingKey) { mutableStateOf<MiauboxdPublicCandidate?>(null) }
    var nativeSelection by remember(bindingKey) { mutableStateOf<MiauboxdNativeSelection?>(null) }
    var customEditor by remember(bindingKey) { mutableStateOf(false) }
    var draftInput by remember(bindingKey) { mutableStateOf(draft?.let { NativeDraftInput.from(it) }) }
    val publicAllowed = state == MiauboxdSearchState.Empty || state == MiauboxdSearchState.Unavailable ||
        state == MiauboxdSearchState.Failed || state == MiauboxdSearchState.Refine || state == MiauboxdSearchState.ReceiptTimeUnavailable

    LaunchedEffect(controller, state, query) {
        publicItems = emptyList()
        selectedPublic = null
        publicQuery = query
        publicFailed = false
        publicBusy = false
        if (publicAllowed && MiauboxdLookupQuery.parse(query) is MiauboxdLookupQuery.Title) {
            publicBusy = true
            try {
                publicItems = catalog.search(query)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                publicFailed = true
            } finally {
                publicBusy = false
            }
        }
    }
    val canSearch = !confirming && active && MiauboxdLookupQuery.parse(query) != null

    fun search() {
        if (canSearch) {
            native.cancel()
            val captured = query
            coroutineScope.launch { controller.lookup(captured) }
        }
    }

    LaunchedEffect(controller, bindingKey) {
        controller.lookupInitial(verifiedWorkId.takeIf { MiauboxdLookupQuery.validId(it) } ?: title)
    }
    LaunchedEffect(state) {
        if (state == MiauboxdSearchState.Linked) onLinked()
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                native.cancel()
                controller.edit()
                selectedPublic = null
                query = it
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(KMR.strings.miauboxd_remote_search_query)) },
            singleLine = true,
            enabled = !confirming && active,
            trailingIcon = {
                IconButton(onClick = { search() }, enabled = canSearch) {
                    Icon(Icons.Outlined.Search, stringResource(MR.strings.action_search))
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
        )
        if (results != null) {
            LazyColumn(
                modifier = Modifier.weight(1f).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(results.items, key = { it.recordId }) { candidate ->
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = candidate == results.selected,
                            enabled = !confirming,
                            role = Role.RadioButton,
                            onClick = { controller.select(candidate) },
                        ).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = candidate == results.selected, onClick = null, enabled = !confirming)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(candidate.title, style = MaterialTheme.typography.titleMedium)
                            val details = listOfNotNull(candidate.author, candidate.source, candidate.publisher, candidate.language, candidate.releaseYear)
                                .filter { it.isNotBlank() }
                            if (details.isNotEmpty()) Text(details.joinToString(" · "))
                        }
                    }
                }
            }
            Button(
                onClick = { coroutineScope.launch { controller.confirm() } },
                enabled = results.selected != null && !confirming,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(MR.strings.action_track))
            }
        } else if (publicAllowed && publicBusy) {
            CircularProgressIndicator()
        } else if (publicAllowed && publicItems.isNotEmpty() && publicQuery == query) {
            LazyColumn(modifier = Modifier.weight(1f).selectableGroup()) {
                items(publicItems, key = { it.id }) { candidate ->
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = candidate == selectedPublic,
                            role = Role.RadioButton,
                            onClick = {
                                if (controller.state.value == state && publicQuery == query) {
                                    selectedPublic = candidate
                                }
                            },
                        ).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        MangaCover.Book(data = candidate.cover.orEmpty(), modifier = Modifier.height(64.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(candidate.title, style = MaterialTheme.typography.titleMedium)
                            Text(candidate.provider, style = MaterialTheme.typography.labelMedium)
                        }
                        RadioButton(selected = candidate == selectedPublic, onClick = null)
                    }
                }
            }
            Button(
                onClick = {
                    nativeSelection = selectedPublic?.id?.let { MiauboxdNativeSelection.catalog(it) }
                },
                enabled = selectedPublic != null &&
                    MiauboxdNativeSelection.catalog(selectedPublic?.id.orEmpty()) != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(MR.strings.action_track))
            }
        } else {
            when (state) {
                MiauboxdSearchState.Ready -> Text(stringResource(KMR.strings.miauboxd_remote_search_hint))
                MiauboxdSearchState.Loading -> CircularProgressIndicator()
                MiauboxdSearchState.Invalid -> Text(stringResource(KMR.strings.miauboxd_remote_search_invalid))
                MiauboxdSearchState.Empty -> Text(
                    stringResource(
                        if (publicFailed) KMR.strings.miauboxd_public_catalog_failed else KMR.strings.miauboxd_remote_search_empty,
                    ),
                )
                MiauboxdSearchState.Refine -> Text(stringResource(KMR.strings.miauboxd_remote_search_refine))
                MiauboxdSearchState.Unavailable -> Text(stringResource(KMR.strings.miauboxd_remote_search_unavailable))
                MiauboxdSearchState.ReceiptTimeUnavailable -> Text(stringResource(KMR.strings.miauboxd_remote_receipt_time_unavailable))
                MiauboxdSearchState.Failed -> Text(stringResource(KMR.strings.miauboxd_remote_search_failed))
                MiauboxdSearchState.Invalidated -> Text(stringResource(KMR.strings.miauboxd_remote_search_invalidated))
                MiauboxdSearchState.FixtureAcknowledged -> Text(stringResource(KMR.strings.miauboxd_remote_search_not_linked))
                MiauboxdSearchState.Linked -> CircularProgressIndicator()
                is MiauboxdSearchState.Results -> Unit
            }
            val exact = MiauboxdNativeSelection.catalog(query)
            if (publicAllowed && exact != null) {
                Button(onClick = { nativeSelection = exact }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(MR.strings.action_track))
                }
            }
        }
        if (active && !confirming && !publicBusy && state != MiauboxdSearchState.Loading && draft != null) {
            TextButton(onClick = { customEditor = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(KMR.strings.miauboxd_public_catalog_custom))
            }
        }
    }
    val input = draftInput
    if (customEditor && input != null) {
        NativeDraftDialog(
            input = input,
            onInput = { draftInput = it },
            onDismiss = { customEditor = false },
            onContinue = {
                customEditor = false
                nativeSelection = it
            },
        )
    }
    nativeSelection?.let { selection ->
        NativeAddDialog(
            selection = selection,
            coordinator = native,
            onDismiss = {
                native.cancel()
                nativeSelection = null
            },
            onLinked = {
                nativeSelection = null
                onLinked()
            },
        )
    }
}

private data class NativeDraftInput(
    val title: String,
    val author: String,
    val artist: String,
    val synopsis: String,
    val genres: String,
) {
    companion object {
        fun from(draft: MiauboxdCustomDraft) = NativeDraftInput(
            draft.title,
            draft.author.orEmpty(),
            draft.artist.orEmpty(),
            draft.synopsis.orEmpty(),
            draft.genres.joinToString(", "),
        )
    }
}

@Composable
private fun NativeDraftDialog(
    input: NativeDraftInput,
    onInput: (NativeDraftInput) -> Unit,
    onDismiss: () -> Unit,
    onContinue: (MiauboxdNativeSelection.Custom) -> Unit,
) {
    val cleaned = MiauboxdCustomDraft.from(input.title, input.author, input.artist, input.synopsis, input.genres.split(","))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(KMR.strings.miauboxd_public_catalog_custom)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(KMR.strings.miauboxd_native_draft_notice))
                OutlinedTextField(input.title, { onInput(input.copy(title = it.take(320))) }, label = { Text(stringResource(KMR.strings.miauboxd_native_title)) }, singleLine = true)
                OutlinedTextField(input.author, { onInput(input.copy(author = it.take(320))) }, label = { Text(stringResource(KMR.strings.miauboxd_native_author)) }, singleLine = true)
                OutlinedTextField(input.artist, { onInput(input.copy(artist = it.take(320))) }, label = { Text(stringResource(KMR.strings.miauboxd_native_artist)) }, singleLine = true)
                OutlinedTextField(input.synopsis, { onInput(input.copy(synopsis = it.take(4800))) }, label = { Text(stringResource(KMR.strings.miauboxd_native_synopsis)) }, minLines = 3)
                OutlinedTextField(input.genres, { onInput(input.copy(genres = it.take(1440))) }, label = { Text(stringResource(KMR.strings.miauboxd_native_genres)) })
            }
        },
        confirmButton = {
            TextButton(
                onClick = { cleaned?.let { onContinue(MiauboxdNativeSelection.Custom(it)) } },
                enabled = cleaned != null,
            ) { Text(stringResource(MR.strings.action_track)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(MR.strings.action_cancel)) } },
    )
}

@Composable
private fun NativeAddDialog(
    selection: MiauboxdNativeSelection,
    coordinator: MiauboxdNativeAddCoordinator,
    onDismiss: () -> Unit,
    onLinked: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(selection) { mutableStateOf(true) }
    var currentSelection by remember(selection) { mutableStateOf(selection) }
    var editionQualifier by remember(selection) { mutableStateOf("") }
    var accountConsent by remember(selection) { mutableStateOf(false) }
    var distinct by remember(selection) { mutableStateOf(false) }
    var prepared by remember(selection) { mutableStateOf<MiauboxdNativePrepared?>(null) }
    var chosen by remember(selection) { mutableStateOf<MiauboxdNativeCandidate?>(null) }
    var commitResult by remember(selection) { mutableStateOf<MiauboxdNativeCommitted?>(null) }

    suspend fun prepare() {
        busy = true
        chosen = null
        commitResult = null
        try {
            val result = coordinator.prepare(currentSelection, distinct, accountConsent)
            prepared = result
            chosen = (result as? MiauboxdNativePrepared.Choices)?.candidates?.singleOrNull()
        } finally {
            busy = false
        }
    }

    LaunchedEffect(selection) { prepare() }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(KMR.strings.miauboxd_native_confirm_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) {
                    CircularProgressIndicator()
                } else {
                    when (val result = prepared) {
                        MiauboxdNativePrepared.AccountConsentRequired -> Text(stringResource(KMR.strings.miauboxd_native_account_consent))
                        MiauboxdNativePrepared.Refine -> {
                            Text(stringResource(KMR.strings.miauboxd_native_refine))
                            OutlinedTextField(
                                editionQualifier,
                                { editionQualifier = it.take(160) },
                                label = { Text(stringResource(KMR.strings.miauboxd_native_edition)) },
                                singleLine = true,
                            )
                        }
                        MiauboxdNativePrepared.Unavailable, null -> Text(stringResource(KMR.strings.miauboxd_native_unavailable))
                        is MiauboxdNativePrepared.Choices -> {
                            Text(stringResource(KMR.strings.miauboxd_native_work_consent))
                            result.candidates.forEach { candidate ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().selectable(
                                        selected = chosen == candidate,
                                        enabled = commitResult == null,
                                        role = Role.RadioButton,
                                        onClick = { chosen = candidate },
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(chosen == candidate, onClick = null)
                                    Column {
                                        Text(candidate.title, style = MaterialTheme.typography.titleMedium)
                                        val details = listOfNotNull(candidate.author, candidate.edition)
                                        if (details.isNotEmpty()) Text(details.joinToString(" · "))
                                        Text(
                                            stringResource(
                                                if (candidate.existing) KMR.strings.miauboxd_native_existing else KMR.strings.miauboxd_native_new,
                                            ),
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    }
                                }
                            }
                            if (selection is MiauboxdNativeSelection.Custom && result.candidates.any { it.existing } &&
                                !distinct && commitResult == null
                            ) {
                                TextButton(onClick = {
                                    distinct = true
                                    busy = true
                                    scope.launch { prepare() }
                                }) { Text(stringResource(KMR.strings.miauboxd_native_distinct)) }
                            }
                            if (commitResult != null) {
                                Text(stringResource(KMR.strings.miauboxd_native_commit_unknown))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val needsAccount = prepared == MiauboxdNativePrepared.AccountConsentRequired && !accountConsent
            val refine = prepared == MiauboxdNativePrepared.Refine
            val qualifier = MiauboxdNativeAddWire.safeText(editionQualifier.trim(), 80)
            val canCommit = chosen != null && (commitResult == null || commitResult == MiauboxdNativeCommitted.Retryable)
            TextButton(
                enabled = !busy && (needsAccount || canCommit || (refine && qualifier != null)),
                onClick = {
                    if (needsAccount) {
                        accountConsent = true
                        busy = true
                        scope.launch { prepare() }
                    } else if (refine && qualifier != null) {
                        currentSelection = when (val previous = currentSelection) {
                            is MiauboxdNativeSelection.Catalog -> previous.copy(editionQualifier = qualifier)
                            is MiauboxdNativeSelection.Custom -> previous.copy(editionQualifier = qualifier)
                        }
                        busy = true
                        scope.launch { prepare() }
                    } else {
                        val candidate = chosen
                        if (candidate != null) {
                            busy = true
                            scope.launch {
                                try {
                                    val result = coordinator.commit(candidate)
                                    if (result is MiauboxdNativeCommitted.Linked) onLinked() else commitResult = result
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                },
            ) {
                Text(
                    stringResource(
                        when {
                            needsAccount -> KMR.strings.miauboxd_native_allow
                            refine -> KMR.strings.miauboxd_native_refine_action
                            else -> MR.strings.action_track
                        },
                    ),
                )
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(MR.strings.action_cancel)) } },
    )
}
// KMK <--
