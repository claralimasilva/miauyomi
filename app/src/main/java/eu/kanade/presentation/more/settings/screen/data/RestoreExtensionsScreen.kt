package eu.kanade.presentation.more.settings.screen.data

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.backup.restore.missingExtensionLabel
import eu.kanade.tachiyomi.data.backup.restore.readBackupExtensionReference
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.presentation.core.components.material.Scaffold
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RestoreExtensionsScreen : Screen() {
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val library = remember { Injekt.get<GetLibraryManga>() }
        val sources = remember { Injekt.get<SourceManager>() }
        val extensions = remember { Injekt.get<ExtensionManager>() }
        val initialized by sources.isInitialized.collectAsState()
        val active by sources.sources.collectAsState(initial = emptyList())
        val available by extensions.availableExtensionsFlow.collectAsState(initial = emptyList())
        var works by remember { mutableStateOf<List<RestoreLibraryWork>?>(null) }
        var failed by remember { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        var expanded by rememberSaveable { mutableStateOf<String?>(null) }

        LaunchedEffect(library, retry) {
            works = null
            failed = false
            try {
                library.subscribe().collect { rows ->
                    works = rows.map { row ->
                        RestoreLibraryWork(row.manga.id, row.manga.source, row.manga.title)
                    }
                }
                failed = true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            }
        }
        val groups by produceState<List<RestoreExtensionGroup>?>(
            initialValue = null,
            key1 = Triple(works, active, available),
            key2 = initialized,
        ) {
            value = if (!initialized || works == null) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    val entries = works.orEmpty()
                    val activeIds = active.map { it.id }.toSet()
                    val missing = entries.asSequence()
                        .map { it.sourceId }
                        .filter { it != 0L && it !in activeIds }
                        .toSet()
                    val matches = mutableMapOf<Long, MutableList<Extension.Available>>()
                    for (extension in available) {
                        for (source in extension.sources) {
                            if (source.id in missing) {
                                matches.getOrPut(source.id) { mutableListOf() }.add(extension)
                            }
                        }
                    }
                    val hints = missing.associateWith { id ->
                        val saved = readBackupExtensionReference(context, id)
                        val candidates = matches[id].orEmpty()
                        RestoreSourceHint(
                            label = missingExtensionLabel(id, candidates.map { it.name }, saved.name, sources.getOrStub(id).name),
                            verifiedPackage = candidates.map { it.pkgName }.distinct().singleOrNull(),
                        )
                    }
                    restoreExtensionGroups(entries, activeIds, hints)
                }
            }
        }

        Scaffold(
            topBar = {
                AppBar(
                    title = stringResource(R.string.miauyomi_restore_extensions),
                    navigateUp = navigator::pop,
                    scrollBehavior = it,
                )
            },
        ) { padding ->
            LazyColumn(contentPadding = padding) {
                item {
                    Text(
                        text = stringResource(R.string.miauyomi_restore_extensions_help),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                when {
                    failed -> item {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.miauyomi_restore_extensions_error))
                            TextButton(onClick = { retry++ }) {
                                Text(stringResource(R.string.miauyomi_restore_extensions_retry))
                            }
                        }
                    }
                    !initialized || works == null || groups == null -> item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = tachiyomi.presentation.core.i18n.stringResource(tachiyomi.i18n.MR.strings.loading),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    groups.isNullOrEmpty() -> item {
                        ListItem(headlineContent = { Text(stringResource(R.string.miauyomi_restore_extensions_ready)) })
                    }
                    else -> {
                        for (group in groups.orEmpty()) {
                            item(key = group.key) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = group.label ?: stringResource(R.string.miauyomi_unknown_extension),
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    TextButton(onClick = { expanded = if (expanded == group.key) null else group.key }) {
                                        Text(
                                            pluralStringResource(
                                                if (expanded == group.key) {
                                                    R.plurals.miauyomi_restore_hide_works
                                                } else {
                                                    R.plurals.miauyomi_restore_show_works
                                                },
                                                group.works.size,
                                                group.works.size,
                                            ),
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { navigator.push(ExtensionsScreen(missingSourceId = group.sourceId)) },
                                    ) {
                                        Text(stringResource(R.string.miauyomi_restore_extensions_find))
                                    }
                                }
                            }
                            if (expanded == group.key) {
                                items(group.works, key = { "work:${it.id}" }) { work ->
                                    ListItem(headlineContent = { Text(work.title) })
                                }
                            }
                        }
                        item(key = "all-extensions") {
                            TextButton(
                                onClick = { navigator.push(ExtensionsScreen()) },
                                modifier = Modifier.padding(horizontal = 16.dp),
                            ) {
                                Text(stringResource(R.string.miauyomi_restore_all_extensions))
                            }
                        }
                    }
                }
            }
        }
    }
}
