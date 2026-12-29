package eu.kanade.tachiyomi.ui.manga.track

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.miau.AuthenticatedMiauboxdMonitorTransport
import eu.kanade.tachiyomi.data.miau.MiauAccount
import eu.kanade.tachiyomi.data.miau.MiauboxdCustomDraft
import eu.kanade.tachiyomi.data.miau.MiauboxdHandoffTarget
import eu.kanade.tachiyomi.data.miau.MiauboxdLocalReference
import eu.kanade.tachiyomi.data.miau.MiauboxdLookupQuery
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorGate
import eu.kanade.tachiyomi.data.miau.MiauboxdMonitorJob
import eu.kanade.tachiyomi.data.miau.MiauboxdPublicCandidate
import eu.kanade.tachiyomi.data.miau.MiauboxdPublicCatalog
import eu.kanade.tachiyomi.data.miau.MiauboxdReturnLookup
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchCoordinator
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchScope
import eu.kanade.tachiyomi.data.miau.MiauboxdSearchState
import eu.kanade.tachiyomi.data.miau.UnavailableMiauboxdSearchTransport
import eu.kanade.tachiyomi.data.miau.handoffTarget
import eu.kanade.tachiyomi.data.miau.preferredMiauboxdCatalogId
import eu.kanade.tachiyomi.data.miau.shouldStartInitialLookup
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
                        DisposableEffect(controller) {
                            onDispose { controller.close() }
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
                            onLinked = {
                                runCatching { MiauboxdMonitorJob.schedule(context) }
                                navigator.pop()
                            },
                            customLookupTitle = binding.draft?.title,
                            onReturnLookup = { lookup, stillCurrent ->
                                if (bindSearch(account, mangaId) == binding &&
                                    account.miauboxdSessionChanges.value == epoch &&
                                    account.miauboxdReferenceChanges.value == revision && stillCurrent()
                                ) {
                                    controller.lookup(lookup)
                                }
                            },
                            onCreateCustom = { expectedState ->
                                val draft = binding.draft
                                if (draft == null || bindSearch(account, mangaId) != binding ||
                                    controller.state.value != expectedState ||
                                    account.miauboxdSessionChanges.value != epoch ||
                                    account.miauboxdReferenceChanges.value != revision
                                ) {
                                    false
                                } else {
                                    openMiauboxdCustomDraft(context, draft)
                                }
                            },
                            onFallback = { target, expectedState ->
                                if (bindSearch(account, mangaId) != binding ||
                                    controller.state.value != expectedState ||
                                    account.miauboxdSessionChanges.value != epoch ||
                                    account.miauboxdReferenceChanges.value != revision
                                ) {
                                    false
                                } else {
                                    openMiauboxdHandoff(context, target.title, target.workId)
                                }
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
    onFallback: suspend (MiauboxdHandoffTarget, MiauboxdSearchState) -> Boolean,
    customLookupTitle: String?,
    onReturnLookup: suspend (String, () -> Boolean) -> Unit,
    onCreateCustom: suspend (MiauboxdSearchState) -> Boolean,
    onLinked: () -> Unit,
) {
    val state by controller.state.collectAsState()
    var query by rememberSaveable(bindingKey) { mutableStateOf(title) }
    var initialLookupAttempted by rememberSaveable(bindingKey) { mutableStateOf(false) }
    var fallbackFailed by remember { mutableStateOf(false) }
    var fallbackBusy by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val results = state as? MiauboxdSearchState.Results
    val confirming = results?.confirming == true
    val active = state != MiauboxdSearchState.Invalidated
    val returnLookup = remember(controller, bindingKey) { MiauboxdReturnLookup() }
    var returnEpoch by remember(controller, bindingKey) { mutableStateOf(0L) }
    var suppressPublic by remember(controller, bindingKey) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestReturnLookup by rememberUpdatedState(onReturnLookup)
    DisposableEffect(lifecycle, controller, returnLookup) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> returnLookup.onPause()
                Lifecycle.Event.ON_RESUME -> returnLookup.onResume()?.let { lookup ->
                    val generation = returnEpoch
                    coroutineScope.launch { latestReturnLookup(lookup) { returnEpoch == generation } }
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            returnLookup.cancel()
        }
    }
    val catalog = remember(bindingKey) { MiauboxdPublicCatalog() }
    var publicItems by remember(bindingKey) { mutableStateOf(emptyList<MiauboxdPublicCandidate>()) }
    var publicQuery by remember(bindingKey) { mutableStateOf("") }
    var publicBusy by remember(bindingKey) { mutableStateOf(false) }
    var publicFailed by remember(bindingKey) { mutableStateOf(false) }
    var selectedPublic by remember(bindingKey) { mutableStateOf<MiauboxdPublicCandidate?>(null) }
    val publicSelection = selectedPublic
    val publicAllowed = state == MiauboxdSearchState.Empty || state == MiauboxdSearchState.Unavailable ||
        state == MiauboxdSearchState.Failed || state == MiauboxdSearchState.Refine || state == MiauboxdSearchState.ReceiptTimeUnavailable
    val handoff = if (publicSelection != null && results == null) {
        MiauboxdHandoffTarget(publicSelection.title, publicSelection.id)
    } else {
        state.handoffTarget(publicSelection?.id ?: query, title, verifiedWorkId)
    }

    LaunchedEffect(controller, state, query, publicSelection, suppressPublic) {
        publicItems = emptyList()
        publicQuery = query
        publicFailed = false
        publicBusy = false
        if (publicAllowed && publicSelection == null && !suppressPublic &&
            MiauboxdLookupQuery.parse(query) is MiauboxdLookupQuery.Title
        ) {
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
    val canSearch = !confirming && !fallbackBusy && active && MiauboxdLookupQuery.parse(query) != null

    fun search() {
        val captured = query
        if (!confirming && !fallbackBusy && active) {
            returnLookup.cancel()
            returnEpoch++
            suppressPublic = false
            val target = selectedPublic?.id ?: captured
            coroutineScope.launch { controller.lookup(target) }
        }
    }

    LaunchedEffect(controller, bindingKey) {
        if (shouldStartInitialLookup(initialLookupAttempted, confirming, fallbackBusy, state)) {
            initialLookupAttempted = true
            controller.lookupInitial(verifiedWorkId.takeIf { MiauboxdLookupQuery.validId(it) } ?: title)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                returnLookup.cancel()
                returnEpoch++
                suppressPublic = false
                controller.edit()
                selectedPublic = null
                query = it
            },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(KMR.strings.miauboxd_remote_search_query)) },
            singleLine = true,
            enabled = !confirming && !fallbackBusy && active,
            trailingIcon = {
                IconButton(onClick = { search() }, enabled = canSearch) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = stringResource(MR.strings.action_search),
                    )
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
                            enabled = !confirming && !fallbackBusy,
                            role = Role.RadioButton,
                            onClick = { controller.select(candidate) },
                        ).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = candidate == results.selected, onClick = null, enabled = !confirming && !fallbackBusy)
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
                enabled = results.selected != null && !confirming && !fallbackBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(MR.strings.action_track))
            }
        } else if (publicAllowed && publicBusy) {
            CircularProgressIndicator()
        } else if (publicAllowed && publicItems.isNotEmpty() && publicQuery == query && publicSelection == null) {
            Text(stringResource(KMR.strings.miauboxd_public_catalog_results), style = MaterialTheme.typography.labelLarge)
            if (state != MiauboxdSearchState.Empty) Text(stringResource(KMR.strings.miauboxd_public_catalog_private_unavailable))
            LazyColumn(modifier = Modifier.weight(1f)) {
                items(publicItems, key = { it.id }) { candidate ->
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = false,
                            enabled = !fallbackBusy,
                            role = Role.RadioButton,
                            onClick = {
                                if (controller.state.value == state && publicAllowed && publicQuery == query) {
                                    returnLookup.cancel()
                                    returnEpoch++
                                    selectedPublic = candidate
                                    coroutineScope.launch {
                                        if (selectedPublic == candidate && publicQuery == query) controller.lookup(candidate.id)
                                    }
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
                    }
                }
            }
        } else {
            when (state) {
                MiauboxdSearchState.Ready -> Text(stringResource(KMR.strings.miauboxd_remote_search_hint))
                MiauboxdSearchState.Loading -> CircularProgressIndicator()
                MiauboxdSearchState.Invalid -> Text(stringResource(KMR.strings.miauboxd_remote_search_invalid))
                MiauboxdSearchState.Empty -> Text(
                    when {
                        publicSelection != null -> stringResource(KMR.strings.miauboxd_public_catalog_selected)
                        publicFailed -> stringResource(KMR.strings.miauboxd_public_catalog_failed)
                        else -> stringResource(KMR.strings.miauboxd_remote_search_empty)
                    },
                )
                MiauboxdSearchState.Refine -> Text(stringResource(KMR.strings.miauboxd_remote_search_refine))
                MiauboxdSearchState.Unavailable -> Text(stringResource(KMR.strings.miauboxd_remote_search_unavailable))
                MiauboxdSearchState.ReceiptTimeUnavailable -> Text(stringResource(KMR.strings.miauboxd_remote_receipt_time_unavailable))
                MiauboxdSearchState.Failed -> Text(stringResource(KMR.strings.miauboxd_remote_search_failed))
                MiauboxdSearchState.Invalidated -> Text(stringResource(KMR.strings.miauboxd_remote_search_invalidated))
                MiauboxdSearchState.FixtureAcknowledged -> Text(stringResource(KMR.strings.miauboxd_remote_search_not_linked))
                MiauboxdSearchState.Linked -> Button(onClick = onLinked) { Text(stringResource(KMR.strings.miauboxd_remote_link_confirmed)) }
                is MiauboxdSearchState.Results -> Unit
            }
        }
        TextButton(
            onClick = {
                if (!fallbackBusy) {
                    coroutineScope.launch {
                        fallbackBusy = true
                        try {
                            val dispatched = onFallback(handoff, state)
                            fallbackFailed = !dispatched
                            if (dispatched && !handoff.found) {
                                returnEpoch++
                                suppressPublic = true
                                returnLookup.arm(handoff.workId.takeIf { MiauboxdLookupQuery.validId(it) } ?: handoff.title)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            fallbackFailed = true
                        } finally {
                            fallbackBusy = false
                        }
                    }
                }
            },
            enabled = !confirming && !fallbackBusy && active && state != MiauboxdSearchState.Loading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                stringResource(
                    when {
                        handoff.found -> KMR.strings.miauboxd_reference_open
                        publicSelection != null -> KMR.strings.miauboxd_public_catalog_add
                        else -> KMR.strings.miauboxd_remote_search_fallback
                    },
                ),
            )
        }
        if (publicAllowed && customLookupTitle != null && !publicBusy) {
            TextButton(
                onClick = {
                    if (!fallbackBusy) {
                        coroutineScope.launch {
                            fallbackBusy = true
                            try {
                                val dispatched = onCreateCustom(state)
                                fallbackFailed = !dispatched
                                if (dispatched) {
                                    returnEpoch++
                                    suppressPublic = true
                                    selectedPublic = null
                                    query = customLookupTitle
                                    returnLookup.arm(customLookupTitle)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                fallbackFailed = true
                            } finally {
                                fallbackBusy = false
                            }
                        }
                    }
                },
                enabled = !fallbackBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(KMR.strings.miauboxd_public_catalog_custom))
            }
        }
        if (fallbackFailed) Text(stringResource(KMR.strings.miauboxd_reference_open_error))
    }
}
// KMK <--
