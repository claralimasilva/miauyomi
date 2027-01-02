package eu.kanade.presentation.manga

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastAny
import cafe.adriel.voyager.navigator.LocalNavigator
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownAnnotatorConfig
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.browse.RelatedMangaTitle
import eu.kanade.presentation.components.DownloadDropdownMenu
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.presentation.manga.components.ChapterDownloadAction
import eu.kanade.presentation.manga.components.ChapterHeader
import eu.kanade.presentation.manga.components.DISALLOWED_MARKDOWN_TYPES
import eu.kanade.presentation.manga.components.MARKDOWN_INLINE_IMAGE_TAG
import eu.kanade.presentation.manga.components.MangaInfoButtons
import eu.kanade.presentation.manga.components.MangaNotesSection
import eu.kanade.presentation.manga.components.MangaToolbar
import eu.kanade.presentation.manga.components.MarkdownRender
import eu.kanade.presentation.manga.components.NamespaceTags
import eu.kanade.presentation.manga.components.OutlinedButtonWithArrow
import eu.kanade.presentation.manga.components.PagePreviewItems
import eu.kanade.presentation.manga.components.PagePreviews
import eu.kanade.presentation.manga.components.RelatedMangasRow
import eu.kanade.presentation.manga.components.SearchMetadataChips
import eu.kanade.presentation.manga.components.TagsChip
import eu.kanade.presentation.manga.components.getMarkdownLinkStyle
import eu.kanade.presentation.manga.components.trackingCountWithMiauboxd
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import eu.kanade.tachiyomi.source.isIncognitoModeEnabled
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.feed.SourceFeedScreen
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreenModel
import eu.kanade.tachiyomi.ui.manga.PagePreviewState
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import exh.source.MERGED_SOURCE_ID
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.findChildOfType
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.missingChaptersCount
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.TwoPanelBox
import tachiyomi.presentation.core.components.VerticalFastScroller
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.TextButton
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.active
import tachiyomi.presentation.core.util.clickableNoIndication
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.core.util.secondaryItemAlpha
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant
import java.time.temporal.ChronoUnit
import androidx.compose.ui.res.stringResource as androidStringResource

// KMK -->
private enum class HeroDetailTab {
    CHAPTERS,
    ABOUT,
    SIMILAR,
}

private val HeroStarColor = Color(0xFFF5C542)
private val HeroStatusOngoingColor = Color(0xFF6E85FF)
private val HeroStatusCompletedColor = Color(0xFF34C759)
private val HeroStatusHiatusColor = Color(0xFFFFB020)
private val HeroStatusCancelledColor = Color(0xFFFF5A5F)
private val HeroStatusLicensedColor = Color(0xFF38BDF8)
private val HeroLibraryCompletedPillColor = Color(0xFF2E6B3E)
private val HeroLibraryReadingPillColor = Color(0xFF3E4E88)
private val HeroCoverHeight = 368.dp
private val HeroBottomBarSpace = 84.dp

@Composable
internal fun MangaHeroScreenSmallImpl(
    state: MangaScreenModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,
    onFilterClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,
    onCoverClicked: () -> Unit,
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onEditNotesClicked: () -> Unit,
    onMetadataViewerClicked: () -> Unit,
    onEditInfoClicked: () -> Unit,
    onRecommendClicked: () -> Unit,
    onMergedSettingsClicked: () -> Unit,
    onMergeClicked: () -> Unit,
    onMergeWithAnotherClicked: () -> Unit,
    onOpenPagePreview: (Int) -> Unit,
    onMorePreviewsClicked: () -> Unit,
    previewsRowCount: Int,
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onChapterMoved: (Long, Long) -> Unit,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    getMangaState: @Composable ((Manga) -> State<Manga>),
    onClickSourceSettingsClicked: (() -> Unit)?,
    onClearManga: () -> Unit,
    onOpenMangaFolder: (() -> Unit)?,
    onRelatedMangasScreenClick: () -> Unit,
    onRelatedMangaClick: (Manga) -> Unit,
    onRelatedMangaLongClick: (Manga) -> Unit,
    librarySearch: (query: String) -> Unit,
    missingExtensionName: String?,
    onSourceClick: () -> Unit,
    onCoverLoaded: (MangaCover) -> Unit,
    coverRatio: MutableFloatState,
    onPaletteScreenClick: () -> Unit,
    hazeState: HazeState,
    onDownloadRangeChapterClicked: ((ChapterList.Item) -> Unit)?,
    miauboxdMonitorLinked: Boolean,
    onMarkNextChapterRead: () -> Unit,
    onMarkLastReadChapterUnread: () -> Unit,
) {
    val chapterListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(chapterListState) { from, to ->
        val fromId = from.key.toString().removePrefix("chapter-").toLongOrNull()
        val toId = to.key.toString().removePrefix("chapter-").toLongOrNull()
        if (fromId != null && toId != null) onChapterMoved(fromId, toId)
    }

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }

    val metadataDescription = metadataDescription(state.source)
    var maxWidth by remember { mutableStateOf(Dp.Hairline) }

    val uiPreferences = Injekt.get<UiPreferences>()
    val relatedMangasEnabled by Injekt.get<SourcePreferences>().relatedMangas().collectAsState()
    val expandRelatedMangas by uiPreferences.expandRelatedMangas().collectAsState()
    val showRelatedMangasInOverflow by uiPreferences.relatedMangasInOverflow().collectAsState()
    val pureDarkMode by uiPreferences.themeDarkAmoled().collectAsState()

    val showRelatedSection = state.source !is StubSource &&
        relatedMangasEnabled &&
        state.manga.source != MERGED_SOURCE_ID
    val showSimilarTab = showRelatedSection || !state.showRecommendationsInOverflow

    var selectedTab by rememberSaveable { mutableStateOf(HeroDetailTab.CHAPTERS) }
    val activeTab = if (selectedTab == HeroDetailTab.SIMILAR && !showSimilarTab) {
        HeroDetailTab.CHAPTERS
    } else {
        selectedTab
    }

    val sourceName = missingExtensionName ?: remember(state.source, state.mergedData?.sources) {
        state.source.getNameForMangaInfo(state.mergedData?.sources)
    }
    val isSourceIncognito = remember(state.source) { state.source.isIncognitoModeEnabled() }
    val isStubSource = state.source is StubSource
    val readCount = remember(state.chapters) { state.chapters.count { it.chapter.read } }
    val totalCount = state.chapters.size
    val hasUnread = remember(state.chapters) { state.chapters.fastAny { !it.chapter.read } }

    BackHandler(enabled = isAnySelected || state.isSelectingDownloadRange) {
        onAllChapterSelected(false)
    }

    val isActionMode = isAnySelected || state.isSelectingDownloadRange

    Scaffold(
        topBar = {
            val selectedChapterCount = remember(chapters) {
                chapters.count { it.selected }
            }
            val isHeroScrolledAway by remember {
                derivedStateOf {
                    chapterListState.firstVisibleItemIndex > 0 ||
                        chapterListState.firstVisibleItemScrollOffset > 360
                }
            }
            if (isActionMode) {
                MangaToolbar(
                    title = state.manga.title,
                    hasFilters = state.filterActive,
                    navigateUp = navigateUp,
                    onClickFilter = onFilterClicked,
                    onClickShare = onShareClicked,
                    onClickDownload = onDownloadActionClicked,
                    onClickEditCategory = onEditCategoryClicked,
                    onClickRefresh = onRefresh,
                    onClickMigrate = onMigrateClicked,
                    onClickEditNotes = onEditNotesClicked,
                    onClickEditInfo = onEditInfoClicked.takeIf { state.manga.favorite },
                    onClickSourceSettings = onClickSourceSettingsClicked,
                    onClearManga = onClearManga,
                    onOpenMangaFolder = onOpenMangaFolder,
                    onClickRelatedMangas = onRelatedMangasScreenClick.takeIf {
                        !expandRelatedMangas &&
                            showRelatedMangasInOverflow &&
                            state.manga.source != MERGED_SOURCE_ID
                    },
                    onClickRecommend = onRecommendClicked.takeIf { state.showRecommendationsInOverflow },
                    onClickMergedSettings = onMergedSettingsClicked.takeIf { state.manga.source == MERGED_SOURCE_ID },
                    onClickMerge = onMergeClicked.takeIf { state.showMergeInOverflow },
                    actionModeCounter = selectedChapterCount,
                    onCancelActionMode = { onAllChapterSelected(false) },
                    onSelectAll = { onAllChapterSelected(true) },
                    onInvertSelection = onInvertSelection,
                    actionModeTitle = if (state.isSelectingDownloadRange) {
                        stringResource(
                            if (state.downloadRangeStartId == null) {
                                KMR.strings.select_starting_chapter
                            } else {
                                KMR.strings.select_ending_chapter
                            },
                        )
                    } else {
                        null
                    },
                    titleAlphaProvider = { 1f },
                    backgroundAlphaProvider = { 1f },
                    onPaletteScreenClick = onPaletteScreenClick,
                )
            } else {
                HeroFloatingTopBar(
                    title = state.manga.title,
                    scrolled = isHeroScrolledAway,
                    navigateUp = navigateUp,
                    onClickDownload = onDownloadActionClicked,
                    onClickShare = onShareClicked,
                    onClickRefresh = onRefresh,
                    onClickEditCategory = onEditCategoryClicked,
                    onClickMigrate = onMigrateClicked,
                    onClickEditNotes = onEditNotesClicked,
                    onClickEditInfo = onEditInfoClicked.takeIf { state.manga.favorite },
                    onClickRelatedMangas = onRelatedMangasScreenClick.takeIf {
                        !expandRelatedMangas &&
                            showRelatedMangasInOverflow &&
                            state.manga.source != MERGED_SOURCE_ID
                    },
                    onClickRecommend = onRecommendClicked.takeIf { state.showRecommendationsInOverflow },
                    onClickMergedSettings = onMergedSettingsClicked.takeIf { state.manga.source == MERGED_SOURCE_ID },
                    onClickMerge = onMergeClicked.takeIf { state.showMergeInOverflow },
                    onClickSourceSettings = onClickSourceSettingsClicked,
                    onClearManga = onClearManga,
                    onOpenMangaFolder = onOpenMangaFolder,
                    onPaletteScreenClick = onPaletteScreenClick,
                )
            }
        },
        bottomBar = {
            val selectedChapters = remember(chapters) {
                chapters.filter { it.selected }
            }
            if (selectedChapters.isNotEmpty() && !state.isSelectingDownloadRange) {
                SharedMangaBottomActionMenu(
                    selected = selectedChapters,
                    onMultiBookmarkClicked = onMultiBookmarkClicked,
                    onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                    onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                    onDownloadChapter = onDownloadChapter,
                    onMultiDeleteClicked = onMultiDeleteClicked,
                    fillFraction = 1f,
                )
            } else if (!state.isSelectingDownloadRange) {
                HeroStickyBottomBar(
                    favorite = state.manga.favorite,
                    readCount = readCount,
                    totalCount = totalCount,
                    hasUnread = hasUnread,
                    hasFilters = state.filterActive,
                    onAddToLibraryClicked = onAddToLibraryClicked,
                    onEditCategoryClicked = onEditCategoryClicked,
                    onContinueReading = onContinueReading,
                    onMarkNextChapterRead = onMarkNextChapterRead,
                    onMarkLastReadChapterUnread = onMarkLastReadChapterUnread,
                    onFilterClicked = onFilterClicked,
                )
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        modifier = Modifier.hazeSource(state = hazeState),
    ) { contentPadding ->
        val topPadding = contentPadding.calculateTopPadding()
        val layoutDirection = LocalLayoutDirection.current

        PullRefresh(
            refreshing = state.isRefreshingData,
            onRefresh = onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(top = topPadding),
        ) {
            VerticalFastScroller(
                listState = chapterListState,
                topContentPadding = topPadding,
                endContentPadding = contentPadding.calculateEndPadding(layoutDirection),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxHeight(),
                    state = chapterListState,
                    contentPadding = PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                        bottom = contentPadding.calculateBottomPadding() + 16.dp,
                    ),
                ) {
                    item(
                        key = "hero-header",
                        contentType = "hero-header",
                    ) {
                        HeroCoverAndMetadata(
                            manga = state.manga,
                            sourceName = sourceName,
                            isStubSource = isStubSource,
                            isSourceIncognito = isSourceIncognito,
                            chapterCount = totalCount,
                            primaryTrackScore = state.primaryTrackScore,
                            nextUpdate = nextUpdate,
                            onCoverClick = onCoverClicked,
                            onCoverLoaded = onCoverLoaded,
                            coverRatio = coverRatio,
                            doSearch = onSearch,
                            librarySearch = librarySearch,
                            onSourceClick = onSourceClick,
                            onEditIntervalClicked = onEditIntervalClicked,
                        )
                    }

                    item(
                        key = "hero-synopsis-preview",
                        contentType = "hero-synopsis-preview",
                    ) {
                        HeroSynopsisPreview(
                            description = state.manga.description,
                            onClick = { selectedTab = HeroDetailTab.ABOUT },
                        )
                    }

                    item(
                        key = "hero-action-cards",
                        contentType = "hero-action-cards",
                    ) {
                        HeroQuickActionCardsRow(
                            manga = state.manga,
                            trackingCount = state.trackingCount,
                            miauboxdMonitorLinked = miauboxdMonitorLinked,
                            primaryTrackScore = state.primaryTrackScore,
                            nextUpdate = nextUpdate,
                            onTrackingClicked = onTrackingClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditNotesClicked = onEditNotesClicked,
                        )
                    }

                    item(
                        key = "hero-tabs",
                        contentType = "hero-tabs",
                    ) {
                        HeroDetailTabBar(
                            selectedTab = activeTab,
                            chapterCount = chapters.size,
                            showSimilarTab = showSimilarTab,
                            onSelectTab = { selectedTab = it },
                        )
                    }

                    when (activeTab) {
                        HeroDetailTab.CHAPTERS -> {
                            item(
                                key = MangaScreenItem.CHAPTER_HEADER,
                                contentType = MangaScreenItem.CHAPTER_HEADER,
                            ) {
                                val missingChapterCount = remember(chapters) {
                                    chapters.map { it.chapter.chapterNumber }.missingChaptersCount()
                                }
                                ChapterHeader(
                                    enabled = !isAnySelected,
                                    chapterCount = chapters.size,
                                    missingChapterCount = missingChapterCount,
                                    onClick = onFilterClicked,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }

                            sharedChapterItems(
                                manga = state.manga,
                                mergedData = state.mergedData,
                                chapters = listItem,
                                isAnyChapterSelected = chapters.fastAny { it.selected },
                                chapterSwipeStartAction = chapterSwipeStartAction,
                                chapterSwipeEndAction = chapterSwipeEndAction,
                                alwaysShowReadingProgress = state.alwaysShowReadingProgress,
                                onChapterClicked = onChapterClicked,
                                onDownloadChapter = onDownloadChapter,
                                onChapterSelected = onChapterSelected,
                                onChapterSwipe = onChapterSwipe,
                                onDownloadRangeChapterClicked = onDownloadRangeChapterClicked.takeIf {
                                    state.isSelectingDownloadRange
                                },
                                reorderableState = reorderableState,
                            )
                        }

                        HeroDetailTab.ABOUT -> {
                            item(
                                key = "hero-about-content",
                                contentType = "hero-about-content",
                            ) {
                                HeroAboutTabContent(
                                    state = state,
                                    pureDarkMode = pureDarkMode,
                                    metadataDescription = metadataDescription,
                                    onMetadataViewerClicked = onMetadataViewerClicked,
                                    onTagSearch = onTagSearch,
                                    onCopyTagToClipboard = onCopyTagToClipboard,
                                    onSearch = onSearch,
                                    onEditNotesClicked = onEditNotesClicked,
                                    onRecommendClicked = onRecommendClicked,
                                    onMergeWithAnotherClicked = onMergeWithAnotherClicked,
                                    showRecommendsButton = !showSimilarTab && !state.showRecommendationsInOverflow,
                                )
                            }

                            if (state.pagePreviewsState !is PagePreviewState.Unused && previewsRowCount > 0) {
                                PagePreviewItems(
                                    pagePreviewState = state.pagePreviewsState,
                                    onOpenPage = onOpenPagePreview,
                                    onMorePreviewsClicked = onMorePreviewsClicked,
                                    maxWidth = maxWidth,
                                    setMaxWidth = { maxWidth = it },
                                    rowCount = previewsRowCount,
                                )
                            }
                        }

                        HeroDetailTab.SIMILAR -> {
                            item(
                                key = "hero-similar-content",
                                contentType = "hero-similar-content",
                            ) {
                                HeroSimilarTabContent(
                                    state = state,
                                    showRelatedSection = showRelatedSection,
                                    expandRelatedMangas = expandRelatedMangas,
                                    showRelatedMangasInOverflow = showRelatedMangasInOverflow,
                                    getMangaState = getMangaState,
                                    onRelatedMangasScreenClick = onRelatedMangasScreenClick,
                                    onRelatedMangaClick = onRelatedMangaClick,
                                    onRelatedMangaLongClick = onRelatedMangaLongClick,
                                    onRecommendClicked = onRecommendClicked,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MangaHeroScreenLargeImpl(
    state: MangaScreenModel.State.Success,
    snackbarHostState: SnackbarHostState,
    nextUpdate: Instant?,
    chapterSwipeStartAction: LibraryPreferences.ChapterSwipeAction,
    chapterSwipeEndAction: LibraryPreferences.ChapterSwipeAction,
    navigateUp: () -> Unit,
    onChapterClicked: (Chapter) -> Unit,
    onDownloadChapter: ((List<ChapterList.Item>, ChapterDownloadAction) -> Unit)?,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,
    onFilterButtonClicked: () -> Unit,
    onRefresh: () -> Unit,
    onContinueReading: () -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,
    onCoverClicked: () -> Unit,
    onShareClicked: (() -> Unit)?,
    onDownloadActionClicked: ((DownloadAction) -> Unit)?,
    onEditCategoryClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onMigrateClicked: (() -> Unit)?,
    onEditNotesClicked: () -> Unit,
    onMetadataViewerClicked: () -> Unit,
    onEditInfoClicked: () -> Unit,
    onRecommendClicked: () -> Unit,
    onMergedSettingsClicked: () -> Unit,
    onMergeClicked: () -> Unit,
    onMergeWithAnotherClicked: () -> Unit,
    onOpenPagePreview: (Int) -> Unit,
    onMorePreviewsClicked: () -> Unit,
    previewsRowCount: Int,
    onMultiBookmarkClicked: (List<Chapter>, bookmarked: Boolean) -> Unit,
    onMultiMarkAsReadClicked: (List<Chapter>, markAsRead: Boolean) -> Unit,
    onMarkPreviousAsReadClicked: (Chapter) -> Unit,
    onMultiDeleteClicked: (List<Chapter>) -> Unit,
    onChapterSwipe: (ChapterList.Item, LibraryPreferences.ChapterSwipeAction) -> Unit,
    onChapterMoved: (Long, Long) -> Unit,
    onChapterSelected: (ChapterList.Item, Boolean, Boolean) -> Unit,
    onAllChapterSelected: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    getMangaState: @Composable ((Manga) -> State<Manga>),
    onClickSourceSettingsClicked: (() -> Unit)?,
    onClearManga: () -> Unit,
    onOpenMangaFolder: (() -> Unit)?,
    onRelatedMangasScreenClick: () -> Unit,
    onRelatedMangaClick: (Manga) -> Unit,
    onRelatedMangaLongClick: (Manga) -> Unit,
    librarySearch: (query: String) -> Unit,
    missingExtensionName: String?,
    onSourceClick: () -> Unit,
    onCoverLoaded: (MangaCover) -> Unit,
    coverRatio: MutableFloatState,
    onPaletteScreenClick: () -> Unit,
    hazeState: HazeState,
    onDownloadRangeChapterClicked: ((ChapterList.Item) -> Unit)?,
    miauboxdMonitorLinked: Boolean,
    onMarkNextChapterRead: () -> Unit,
    onMarkLastReadChapterUnread: () -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    val density = LocalDensity.current

    val (chapters, listItem, isAnySelected) = remember(state) {
        Triple(
            first = state.processedChapters,
            second = state.chapterListItems,
            third = state.isAnySelected,
        )
    }

    val metadataDescription = metadataDescription(state.source)
    val uiPreferences = Injekt.get<UiPreferences>()
    val relatedMangasEnabled by Injekt.get<SourcePreferences>().relatedMangas().collectAsState()
    val expandRelatedMangas by uiPreferences.expandRelatedMangas().collectAsState()
    val showRelatedMangasInOverflow by uiPreferences.relatedMangasInOverflow().collectAsState()
    val pureDarkMode by uiPreferences.themeDarkAmoled().collectAsState()

    val insetPadding = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal).asPaddingValues()
    var topBarHeight by remember { mutableIntStateOf(0) }

    val chapterListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(chapterListState) { from, to ->
        val fromId = from.key.toString().removePrefix("chapter-").toLongOrNull()
        val toId = to.key.toString().removePrefix("chapter-").toLongOrNull()
        if (fromId != null && toId != null) onChapterMoved(fromId, toId)
    }

    val sourceName = missingExtensionName ?: remember(state.source, state.mergedData?.sources) {
        state.source.getNameForMangaInfo(state.mergedData?.sources)
    }
    val isSourceIncognito = remember(state.source) { state.source.isIncognitoModeEnabled() }
    val isStubSource = state.source is StubSource
    val readCount = remember(state.chapters) { state.chapters.count { it.chapter.read } }
    val totalCount = state.chapters.size
    val hasUnread = remember(state.chapters) { state.chapters.fastAny { !it.chapter.read } }

    BackHandler(enabled = isAnySelected || state.isSelectingDownloadRange) {
        onAllChapterSelected(false)
    }

    Scaffold(
        topBar = {
            val selectedChapterCount = remember(chapters) {
                chapters.count { it.selected }
            }
            MangaToolbar(
                modifier = Modifier.onSizeChanged { topBarHeight = it.height },
                title = state.manga.title,
                hasFilters = state.filterActive,
                navigateUp = navigateUp,
                onClickFilter = onFilterButtonClicked,
                onClickShare = onShareClicked,
                onClickDownload = onDownloadActionClicked,
                onClickEditCategory = onEditCategoryClicked,
                onClickRefresh = onRefresh,
                onClickMigrate = onMigrateClicked,
                onClickEditNotes = onEditNotesClicked,
                onCancelActionMode = { onAllChapterSelected(false) },
                onClickEditInfo = onEditInfoClicked.takeIf { state.manga.favorite },
                onClickSourceSettings = onClickSourceSettingsClicked,
                onClearManga = onClearManga,
                onOpenMangaFolder = onOpenMangaFolder,
                onClickRelatedMangas = onRelatedMangasScreenClick.takeIf {
                    !expandRelatedMangas &&
                        showRelatedMangasInOverflow &&
                        state.manga.source != MERGED_SOURCE_ID
                },
                onClickRecommend = onRecommendClicked.takeIf { state.showRecommendationsInOverflow },
                onClickMergedSettings = onMergedSettingsClicked.takeIf { state.manga.source == MERGED_SOURCE_ID },
                onClickMerge = onMergeClicked.takeIf { state.showMergeInOverflow },
                actionModeCounter = selectedChapterCount,
                onSelectAll = { onAllChapterSelected(true) },
                onInvertSelection = onInvertSelection,
                actionModeTitle = if (state.isSelectingDownloadRange) {
                    stringResource(
                        if (state.downloadRangeStartId == null) {
                            KMR.strings.select_starting_chapter
                        } else {
                            KMR.strings.select_ending_chapter
                        },
                    )
                } else {
                    null
                },
                titleAlphaProvider = { 1f },
                backgroundAlphaProvider = { 1f },
                onPaletteScreenClick = onPaletteScreenClick,
            )
        },
        bottomBar = {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.BottomEnd,
            ) {
                val selectedChapters = remember(chapters) {
                    chapters.filter { it.selected }
                }
                if (selectedChapters.isNotEmpty() && !state.isSelectingDownloadRange) {
                    SharedMangaBottomActionMenu(
                        selected = selectedChapters,
                        onMultiBookmarkClicked = onMultiBookmarkClicked,
                        onMultiMarkAsReadClicked = onMultiMarkAsReadClicked,
                        onMarkPreviousAsReadClicked = onMarkPreviousAsReadClicked,
                        onDownloadChapter = onDownloadChapter,
                        onMultiDeleteClicked = onMultiDeleteClicked,
                        fillFraction = 0.5f,
                    )
                } else if (!state.isSelectingDownloadRange) {
                    HeroStickyBottomBar(
                        favorite = state.manga.favorite,
                        readCount = readCount,
                        totalCount = totalCount,
                        hasUnread = hasUnread,
                        hasFilters = state.filterActive,
                        onAddToLibraryClicked = onAddToLibraryClicked,
                        onEditCategoryClicked = onEditCategoryClicked,
                        onContinueReading = onContinueReading,
                        onMarkNextChapterRead = onMarkNextChapterRead,
                        onMarkLastReadChapterUnread = onMarkLastReadChapterUnread,
                        onFilterClicked = onFilterButtonClicked,
                        modifier = Modifier.fillMaxWidth(0.5f),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        modifier = Modifier.hazeSource(state = hazeState),
    ) { contentPadding ->
        PullRefresh(
            refreshing = state.isRefreshingData,
            onRefresh = onRefresh,
            enabled = !isAnySelected,
            indicatorPadding = PaddingValues(
                start = insetPadding.calculateStartPadding(layoutDirection),
                top = with(density) { topBarHeight.toDp() },
                end = insetPadding.calculateEndPadding(layoutDirection),
            ),
        ) {
            TwoPanelBox(
                modifier = Modifier.padding(
                    start = contentPadding.calculateStartPadding(layoutDirection),
                    end = contentPadding.calculateEndPadding(layoutDirection),
                ),
                startContent = {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding() + 16.dp,
                            ),
                    ) {
                        HeroCoverAndMetadata(
                            manga = state.manga,
                            sourceName = sourceName,
                            isStubSource = isStubSource,
                            isSourceIncognito = isSourceIncognito,
                            chapterCount = totalCount,
                            primaryTrackScore = state.primaryTrackScore,
                            nextUpdate = nextUpdate,
                            onCoverClick = onCoverClicked,
                            onCoverLoaded = onCoverLoaded,
                            coverRatio = coverRatio,
                            doSearch = onSearch,
                            librarySearch = librarySearch,
                            onSourceClick = onSourceClick,
                            onEditIntervalClicked = onEditIntervalClicked,
                            coverHeight = 320.dp,
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        HeroQuickActionCardsRow(
                            manga = state.manga,
                            trackingCount = state.trackingCount,
                            miauboxdMonitorLinked = miauboxdMonitorLinked,
                            primaryTrackScore = state.primaryTrackScore,
                            nextUpdate = nextUpdate,
                            onTrackingClicked = onTrackingClicked,
                            onWebViewClicked = onWebViewClicked,
                            onWebViewLongClicked = onWebViewLongClicked,
                            onEditIntervalClicked = onEditIntervalClicked,
                            onEditNotesClicked = onEditNotesClicked,
                        )
                        HeroAboutTabContent(
                            state = state,
                            pureDarkMode = pureDarkMode,
                            metadataDescription = metadataDescription,
                            onMetadataViewerClicked = onMetadataViewerClicked,
                            onTagSearch = onTagSearch,
                            onCopyTagToClipboard = onCopyTagToClipboard,
                            onSearch = onSearch,
                            onEditNotesClicked = onEditNotesClicked,
                            onRecommendClicked = onRecommendClicked,
                            onMergeWithAnotherClicked = onMergeWithAnotherClicked,
                            showRecommendsButton = !state.showRecommendationsInOverflow,
                        )
                        if (state.pagePreviewsState !is PagePreviewState.Unused && previewsRowCount > 0) {
                            PagePreviews(
                                pagePreviewState = state.pagePreviewsState,
                                onOpenPage = onOpenPagePreview,
                                onMorePreviewsClicked = onMorePreviewsClicked,
                                rowCount = previewsRowCount,
                            )
                        }
                    }
                },
                endContent = {
                    VerticalFastScroller(
                        listState = chapterListState,
                        topContentPadding = contentPadding.calculateTopPadding(),
                    ) {
                        LazyColumn(
                            modifier = Modifier.fillMaxHeight(),
                            state = chapterListState,
                            contentPadding = PaddingValues(
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding() + HeroBottomBarSpace,
                            ),
                        ) {
                            if (state.source !is StubSource &&
                                relatedMangasEnabled &&
                                state.manga.source != MERGED_SOURCE_ID
                            ) {
                                if (expandRelatedMangas) {
                                    if (state.relatedMangasSorted?.isNotEmpty() != false) {
                                        item(
                                            key = MangaScreenItem.RELATED_MANGAS,
                                            contentType = MangaScreenItem.RELATED_MANGAS,
                                        ) {
                                            Column {
                                                RelatedMangaTitle(
                                                    title = stringResource(KMR.strings.pref_source_related_mangas)
                                                        .uppercase(),
                                                    subtitle = null,
                                                    onClick = onRelatedMangasScreenClick,
                                                    onLongClick = null,
                                                    modifier = Modifier
                                                        .padding(horizontal = MaterialTheme.padding.medium),
                                                )
                                                RelatedMangasRow(
                                                    relatedMangas = state.relatedMangasSorted,
                                                    getMangaState = getMangaState,
                                                    onMangaClick = onRelatedMangaClick,
                                                    onMangaLongClick = onRelatedMangaLongClick,
                                                )
                                            }
                                        }
                                        item { HorizontalDivider() }
                                    }
                                } else if (!showRelatedMangasInOverflow) {
                                    item(
                                        key = MangaScreenItem.RELATED_MANGAS,
                                        contentType = MangaScreenItem.RELATED_MANGAS,
                                    ) {
                                        OutlinedButtonWithArrow(
                                            text = stringResource(KMR.strings.pref_source_related_mangas),
                                            onClick = onRelatedMangasScreenClick,
                                        )
                                    }
                                }
                            }

                            item(
                                key = MangaScreenItem.CHAPTER_HEADER,
                                contentType = MangaScreenItem.CHAPTER_HEADER,
                            ) {
                                val missingChapterCount = remember(chapters) {
                                    chapters.map { it.chapter.chapterNumber }.missingChaptersCount()
                                }
                                ChapterHeader(
                                    enabled = !isAnySelected,
                                    chapterCount = chapters.size,
                                    missingChapterCount = missingChapterCount,
                                    onClick = onFilterButtonClicked,
                                )
                            }

                            sharedChapterItems(
                                manga = state.manga,
                                mergedData = state.mergedData,
                                chapters = listItem,
                                isAnyChapterSelected = chapters.fastAny { it.selected },
                                chapterSwipeStartAction = chapterSwipeStartAction,
                                chapterSwipeEndAction = chapterSwipeEndAction,
                                alwaysShowReadingProgress = state.alwaysShowReadingProgress,
                                onChapterClicked = onChapterClicked,
                                onDownloadChapter = onDownloadChapter,
                                onChapterSelected = onChapterSelected,
                                onChapterSwipe = onChapterSwipe,
                                onDownloadRangeChapterClicked = onDownloadRangeChapterClicked.takeIf {
                                    state.isSelectingDownloadRange
                                },
                                reorderableState = reorderableState,
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun HeroFloatingTopBar(
    title: String,
    scrolled: Boolean,
    navigateUp: () -> Unit,
    onClickDownload: ((DownloadAction) -> Unit)?,
    onClickShare: (() -> Unit)?,
    onClickRefresh: () -> Unit,
    onClickEditCategory: (() -> Unit)?,
    onClickMigrate: (() -> Unit)?,
    onClickEditNotes: () -> Unit,
    onClickEditInfo: (() -> Unit)?,
    onClickRelatedMangas: (() -> Unit)?,
    onClickRecommend: (() -> Unit)?,
    onClickMergedSettings: (() -> Unit)?,
    onClickMerge: (() -> Unit)?,
    onClickSourceSettings: (() -> Unit)?,
    onClearManga: () -> Unit,
    onOpenMangaFolder: (() -> Unit)?,
    onPaletteScreenClick: () -> Unit,
) {
    val navigator = LocalNavigator.current
    val isHomeEnabled = remember { Injekt.get<UiPreferences>().showHomeOnRelatedMangas().get() }
    val showGoHome = isHomeEnabled &&
        navigator != null &&
        (
            navigator.size >= 5 ||
                (navigator.size >= 2 && navigator.items[navigator.size - 2] is MangaScreen)
            )

    val barBackgroundAlpha by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        label = "HeroTopBarBackground",
    )
    val titleAlpha by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        label = "HeroTopBarTitle",
    )
    val barColor = MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp).copy(alpha = barBackgroundAlpha)

    var downloadExpanded by remember { mutableStateOf(false) }
    var overflowExpanded by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(barColor)
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HeroCircularTopButton(
                icon = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = stringResource(MR.strings.action_bar_up_description),
                scrolled = scrolled,
                onClick = navigateUp,
            )

            if (showGoHome) {
                HeroCircularTopButton(
                    icon = Icons.Outlined.Home,
                    contentDescription = stringResource(MR.strings.label_library),
                    scrolled = scrolled,
                    onClick = {
                        navigator?.popUntil { screen ->
                            screen is SourceFeedScreen || screen is BrowseSourceScreen
                        }
                    },
                )
            }

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = titleAlpha),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
            )

            if (onClickDownload != null) {
                Box {
                    HeroCircularTopButton(
                        icon = Icons.Outlined.Download,
                        contentDescription = stringResource(MR.strings.manga_download),
                        scrolled = scrolled,
                        onClick = { downloadExpanded = true },
                    )
                    DownloadDropdownMenu(
                        expanded = downloadExpanded,
                        onDismissRequest = { downloadExpanded = false },
                        onDownloadClicked = onClickDownload,
                        showCustomRange = true,
                    )
                }
            }

            if (onClickShare != null) {
                HeroCircularTopButton(
                    icon = Icons.Outlined.Share,
                    contentDescription = stringResource(MR.strings.action_share),
                    scrolled = scrolled,
                    onClick = onClickShare,
                )
            }

            Box {
                HeroCircularTopButton(
                    icon = Icons.Outlined.MoreHoriz,
                    contentDescription = stringResource(MR.strings.label_more),
                    scrolled = scrolled,
                    onClick = { overflowExpanded = true },
                )
                DropdownMenu(
                    expanded = overflowExpanded,
                    onDismissRequest = { overflowExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_webview_refresh)) },
                        onClick = {
                            overflowExpanded = false
                            onClickRefresh()
                        },
                    )
                    if (onClickEditCategory != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_edit_categories)) },
                            onClick = {
                                overflowExpanded = false
                                onClickEditCategory()
                            },
                        )
                    }
                    if (onClickMigrate != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_migrate)) },
                            onClick = {
                                overflowExpanded = false
                                onClickMigrate()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_notes)) },
                        onClick = {
                            overflowExpanded = false
                            onClickEditNotes()
                        },
                    )
                    if (onClickMerge != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(SYMR.strings.merge)) },
                            onClick = {
                                overflowExpanded = false
                                onClickMerge()
                            },
                        )
                    }
                    if (onClickEditInfo != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(SYMR.strings.action_edit_info)) },
                            onClick = {
                                overflowExpanded = false
                                onClickEditInfo()
                            },
                        )
                    }
                    if (onClickRelatedMangas != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(KMR.strings.pref_source_related_mangas)) },
                            onClick = {
                                overflowExpanded = false
                                onClickRelatedMangas()
                            },
                        )
                    }
                    if (onClickRecommend != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(SYMR.strings.az_recommends)) },
                            onClick = {
                                overflowExpanded = false
                                onClickRecommend()
                            },
                        )
                    }
                    if (onClickMergedSettings != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(SYMR.strings.merge_settings)) },
                            onClick = {
                                overflowExpanded = false
                                onClickMergedSettings()
                            },
                        )
                    }
                    if (onOpenMangaFolder != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(KMR.strings.action_open_folder)) },
                            onClick = {
                                overflowExpanded = false
                                onOpenMangaFolder()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(KMR.strings.action_clear_manga)) },
                        onClick = {
                            overflowExpanded = false
                            onClearManga()
                        },
                    )
                    if (onClickSourceSettings != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.source_settings)) },
                            onClick = {
                                overflowExpanded = false
                                onClickSourceSettings()
                            },
                        )
                    }
                    if (isDebugBuildType) {
                        DropdownMenuItem(
                            text = { Text("Colors Palette") },
                            onClick = {
                                overflowExpanded = false
                                onPaletteScreenClick()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroCircularTopButton(
    icon: ImageVector,
    contentDescription: String,
    scrolled: Boolean,
    onClick: () -> Unit,
) {
    val containerColor by animateColorAsState(
        targetValue = if (scrolled) {
            Color.Transparent
        } else {
            Color.Black.copy(alpha = 0.44f)
        },
        label = "HeroTopButtonBg",
    )
    val contentColor by animateColorAsState(
        targetValue = if (scrolled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            Color.White
        },
        label = "HeroTopButtonFg",
    )
    val border = if (scrolled) {
        null
    } else {
        BorderStroke(0.5.dp, Color.White.copy(alpha = 0.16f))
    }

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroCoverAndMetadata(
    manga: Manga,
    sourceName: String,
    isStubSource: Boolean,
    isSourceIncognito: Boolean,
    chapterCount: Int,
    primaryTrackScore: String?,
    nextUpdate: Instant?,
    onCoverClick: () -> Unit,
    onCoverLoaded: (MangaCover) -> Unit,
    coverRatio: MutableFloatState,
    doSearch: (query: String, global: Boolean) -> Unit,
    librarySearch: (query: String) -> Unit,
    onSourceClick: () -> Unit,
    onEditIntervalClicked: (() -> Unit)?,
    coverHeight: Dp = HeroCoverHeight,
) {
    val context = LocalContext.current
    val backgroundColor = MaterialTheme.colorScheme.background
    val onBackground = MaterialTheme.colorScheme.onBackground
    val isDark = backgroundColor.luminance() < 0.5f

    var showMenu by remember { mutableStateOf(false) }
    var tagSelected by remember { mutableStateOf("") }

    val nextUpdateLabel = rememberNextUpdateLabel(
        nextUpdate = nextUpdate,
        status = manga.status,
        interval = manga.fetchInterval,
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        // Full-bleed crisp hero cover with top + bottom gradient scrims
        AsyncImage(
            model = ImageRequest.Builder(context)
                .data(manga)
                .crossfade(true)
                .build(),
            contentDescription = stringResource(MR.strings.manga_cover),
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
            onSuccess = { result ->
                val image = result.result.image
                coverRatio.floatValue = image.height.toFloat() / image.width
                onCoverLoaded(manga.asMangaCover())
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(coverHeight)
                .clickable(onClick = onCoverClick)
                .drawWithContent {
                    drawContent()
                    // Subtle top scrim for floating circular controls
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.45f),
                            0.26f to Color.Transparent,
                            startY = 0f,
                            endY = size.height,
                        ),
                    )
                    // Seamless bottom gradient fading into screen background
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.36f to Color.Transparent,
                            0.60f to backgroundColor.copy(alpha = if (isDark) 0.45f else 0.58f),
                            0.78f to backgroundColor.copy(alpha = if (isDark) 0.88f else 0.94f),
                            0.92f to backgroundColor,
                            1.0f to backgroundColor,
                            startY = 0f,
                            endY = size.height,
                        ),
                    )
                },
        )

        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false },
        ) {
            DropdownMenuItem(
                text = { Text(text = stringResource(KMR.strings.action_library_search)) },
                onClick = {
                    librarySearch(tagSelected)
                    showMenu = false
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.action_global_search)) },
                onClick = {
                    doSearch(tagSelected, true)
                    showMenu = false
                },
            )
            DropdownMenuItem(
                text = { Text(text = stringResource(MR.strings.action_copy_to_clipboard)) },
                onClick = {
                    context.copyToClipboard(tagSelected, tagSelected)
                    showMenu = false
                },
            )
        }

        // Metadata overlaid cleanly at the lower edge of the hero banner
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = coverHeight - 138.dp)
                .padding(horizontal = 16.dp),
        ) {
            // Pill badge (Source) + optional Star Rating
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = backgroundColor.copy(alpha = if (isDark) 0.55f else 0.78f),
                    border = BorderStroke(0.9.dp, onBackground.copy(alpha = 0.34f)),
                    modifier = Modifier.clickableNoIndication(
                        onClick = onSourceClick,
                        onLongClick = {
                            if (!isStubSource && sourceName.isNotBlank()) {
                                tagSelected = sourceName
                                showMenu = true
                            }
                        },
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (isSourceIncognito) {
                            Icon(
                                painter = rememberVectorPainter(
                                    ImageVector.vectorResource(R.drawable.ic_glasses_with_hat_24dp),
                                ),
                                contentDescription = stringResource(MR.strings.pref_incognito_mode),
                                modifier = Modifier.size(13.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = sourceName.uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.7.sp,
                            ),
                            color = onBackground.copy(alpha = 0.90f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (primaryTrackScore != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = HeroStarColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = primaryTrackScore,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = onBackground,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Large bold title
            Text(
                text = manga.title.ifBlank { stringResource(MR.strings.unknown_title) },
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 27.sp,
                    lineHeight = 31.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.4).sp,
                ),
                color = onBackground,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickableNoIndication(
                    onClick = { if (manga.title.isNotBlank()) doSearch(manga.title, true) },
                    onLongClick = {
                        if (manga.title.isNotBlank()) {
                            tagSelected = manga.title
                            showMenu = true
                        }
                    },
                ),
            )

            Spacer(modifier = Modifier.height(6.dp))

            // Author / Artist row (matches "By Author" or "Author [pen]  Artist [palette]")
            val author = manga.author?.takeIf { it.isNotBlank() }
            val artist = manga.artist?.takeIf { it.isNotBlank() }
            if (artist != null && author != null && artist != author) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.clickableNoIndication(
                            onClick = { doSearch(author, true) },
                            onLongClick = {
                                tagSelected = author
                                showMenu = true
                            },
                        ),
                    ) {
                        Text(
                            text = author,
                            style = MaterialTheme.typography.bodyMedium,
                            color = onBackground.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = null,
                            tint = onBackground.copy(alpha = 0.52f),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.clickableNoIndication(
                            onClick = { doSearch(artist, true) },
                            onLongClick = {
                                tagSelected = artist
                                showMenu = true
                            },
                        ),
                    ) {
                        Text(
                            text = artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = onBackground.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = Icons.Outlined.Palette,
                            contentDescription = null,
                            tint = onBackground.copy(alpha = 0.52f),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            } else {
                val displayAuthor = author ?: artist ?: stringResource(MR.strings.unknown_author)
                Text(
                    text = stringResource(KMR.strings.manga_hero_by_author, displayAuthor),
                    style = MaterialTheme.typography.bodyMedium,
                    color = onBackground.copy(alpha = 0.74f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickableNoIndication(
                        onClick = {
                            val query = author ?: artist
                            if (!query.isNullOrBlank()) doSearch(query, true)
                        },
                        onLongClick = {
                            val query = author ?: artist
                            if (!query.isNullOrBlank()) {
                                tagSelected = query
                                showMenu = true
                            }
                        },
                    ),
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Status / Chapter count / Next update row with "/" separators
            val statusColor = when (manga.status) {
                SManga.ONGOING.toLong() -> HeroStatusOngoingColor
                SManga.COMPLETED.toLong(),
                SManga.PUBLISHING_FINISHED.toLong(),
                -> HeroStatusCompletedColor
                SManga.ON_HIATUS.toLong() -> HeroStatusHiatusColor
                SManga.CANCELLED.toLong() -> HeroStatusCancelledColor
                SManga.LICENSED.toLong() -> HeroStatusLicensedColor
                else -> onBackground.copy(alpha = 0.72f)
            }
            val statusText = when (manga.status) {
                SManga.ONGOING.toLong() -> stringResource(MR.strings.ongoing)
                SManga.COMPLETED.toLong() -> stringResource(MR.strings.completed)
                SManga.LICENSED.toLong() -> stringResource(MR.strings.licensed)
                SManga.PUBLISHING_FINISHED.toLong() -> stringResource(MR.strings.publishing_finished)
                SManga.CANCELLED.toLong() -> stringResource(MR.strings.cancelled)
                SManga.ON_HIATUS.toLong() -> stringResource(MR.strings.on_hiatus)
                else -> stringResource(MR.strings.unknown)
            }

            FlowRow(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = statusColor,
                )
                Text(
                    text = "/",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = onBackground.copy(alpha = 0.30f),
                )
                Text(
                    text = pluralStringResource(MR.plurals.manga_num_chapters, count = chapterCount, chapterCount),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = onBackground.copy(alpha = 0.76f),
                )
                if (nextUpdateLabel != null) {
                    Text(
                        text = "/",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = onBackground.copy(alpha = 0.30f),
                    )
                    Text(
                        text = nextUpdateLabel,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = onBackground.copy(alpha = 0.64f),
                        modifier = if (onEditIntervalClicked != null) {
                            Modifier.clickable(onClick = onEditIntervalClicked)
                        } else {
                            Modifier
                        },
                    )
                }
            }

            if (isStubSource) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        text = androidStringResource(R.string.miauyomi_missing_extension_label, sourceName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onSourceClick) {
                        Text(androidStringResource(R.string.miauyomi_missing_extension_install))
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroSynopsisPreview(
    description: String?,
    onClick: () -> Unit,
) {
    val onBackground = MaterialTheme.colorScheme.onBackground
    val previewText = remember(description) {
        description
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    } ?: stringResource(MR.strings.description_placeholder)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = previewText,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 14.sp,
                lineHeight = 20.sp,
            ),
            color = onBackground.copy(alpha = 0.80f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = stringResource(KMR.strings.manga_hero_tab_about),
            tint = onBackground.copy(alpha = 0.42f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun HeroQuickActionCardsRow(
    manga: Manga,
    trackingCount: Int,
    miauboxdMonitorLinked: Boolean,
    primaryTrackScore: String?,
    nextUpdate: Instant?,
    onTrackingClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onEditIntervalClicked: (() -> Unit)?,
    onEditNotesClicked: () -> Unit,
) {
    val linkedCount = trackingCountWithMiauboxd(trackingCount, miauboxdMonitorLinked)
    val nextUpdateLabel = rememberNextUpdateLabel(
        nextUpdate = nextUpdate,
        status = manga.status,
        interval = manga.fetchInterval,
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Card 1: Your rating / Tracking
        val hasTrackData = primaryTrackScore != null || linkedCount > 0
        val trackCardLabel = if (primaryTrackScore != null) {
            stringResource(KMR.strings.manga_hero_your_rating)
        } else {
            stringResource(KMR.strings.manga_hero_tracking)
        }
        val trackCardValue = when {
            primaryTrackScore != null -> primaryTrackScore
            linkedCount == 1 -> stringResource(KMR.strings.manga_hero_track_active_single)
            linkedCount > 1 -> stringResource(KMR.strings.manga_hero_track_active, linkedCount)
            else -> "+ ${stringResource(KMR.strings.manga_hero_track_add)}"
        }
        HeroActionCard(
            label = trackCardLabel,
            value = trackCardValue,
            filled = hasTrackData,
            leadingIcon = if (primaryTrackScore != null) Icons.Rounded.Star else null,
            leadingIconTint = HeroStarColor,
            onClick = onTrackingClicked,
            modifier = Modifier.weight(1f),
        )

        // Card 2: WebView (or Update interval fallback for local/non-HTTP entries)
        if (onWebViewClicked != null) {
            HeroActionCard(
                label = stringResource(MR.strings.action_web_view),
                value = stringResource(KMR.strings.manga_hero_webview_open),
                filled = true,
                leadingIcon = Icons.Outlined.Public,
                leadingIconTint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.80f),
                onClick = onWebViewClicked,
                onLongClick = onWebViewLongClicked,
                modifier = Modifier.weight(1f),
            )
        } else {
            val isCustomInterval = manga.fetchInterval < 0
            HeroActionCard(
                label = stringResource(KMR.strings.manga_hero_update_interval),
                value = nextUpdateLabel ?: stringResource(MR.strings.not_applicable),
                filled = isCustomInterval,
                onClick = { onEditIntervalClicked?.invoke() },
                modifier = Modifier.weight(1f),
            )
        }

        // Card 3: Private note
        val hasNotes = manga.notes.isNotBlank()
        val notePreview = remember(manga.notes) {
            manga.notes
                .lineSequence()
                .map { it.trim().trimStart('#', '-', '*', ' ') }
                .firstOrNull { it.isNotEmpty() }
        }
        HeroActionCard(
            label = stringResource(KMR.strings.manga_hero_private_note),
            value = if (hasNotes) {
                notePreview ?: stringResource(KMR.strings.manga_hero_note_saved)
            } else {
                "+ ${stringResource(KMR.strings.manga_hero_note_add)}"
            },
            filled = hasNotes,
            onClick = onEditNotesClicked,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun HeroActionCard(
    label: String,
    value: String,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    leadingIcon: ImageVector? = null,
    leadingIconTint: Color = MaterialTheme.colorScheme.onSurface,
) {
    val shape = RoundedCornerShape(14.dp)
    val onBackground = MaterialTheme.colorScheme.onBackground
    val filledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val dashedBorderColor = onBackground.copy(alpha = 0.22f)
    val solidBorderColor = onBackground.copy(alpha = 0.08f)

    Box(
        modifier = modifier
            .height(68.dp)
            .clip(shape)
            .background(if (filled) filledContainerColor else Color.Transparent)
            .drawBehind {
                val cornerPx = 14.dp.toPx()
                val strokePx = 1.dp.toPx()
                val halfStroke = strokePx / 2f
                drawRoundRect(
                    color = if (filled) solidBorderColor else dashedBorderColor,
                    topLeft = Offset(halfStroke, halfStroke),
                    size = Size(size.width - strokePx, size.height - strokePx),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                    style = if (filled) {
                        Stroke(width = strokePx)
                    } else {
                        Stroke(
                            width = strokePx,
                            pathEffect = PathEffect.dashPathEffect(
                                floatArrayOf(5.dp.toPx(), 4.dp.toPx()),
                                0f,
                            ),
                        )
                    },
                )
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                color = onBackground.copy(alpha = 0.56f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (leadingIcon != null) {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        tint = leadingIconTint,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HeroDetailTabBar(
    selectedTab: HeroDetailTab,
    chapterCount: Int,
    showSimilarTab: Boolean,
    onSelectTab: (HeroDetailTab) -> Unit,
) {
    val onBackground = MaterialTheme.colorScheme.onBackground
    val tabs = remember(showSimilarTab) {
        buildList {
            add(HeroDetailTab.CHAPTERS)
            add(HeroDetailTab.ABOUT)
            if (showSimilarTab) add(HeroDetailTab.SIMILAR)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            tabs.forEach { tab ->
                val isSelected = tab == selectedTab
                val title = when (tab) {
                    HeroDetailTab.CHAPTERS -> stringResource(KMR.strings.manga_hero_tab_chapters)
                    HeroDetailTab.ABOUT -> stringResource(KMR.strings.manga_hero_tab_about)
                    HeroDetailTab.SIMILAR -> stringResource(KMR.strings.manga_hero_tab_similar)
                }
                val badgeCount = if (tab == HeroDetailTab.CHAPTERS && chapterCount > 0) chapterCount else null

                Column(
                    modifier = Modifier
                        .width(IntrinsicSize.Max)
                        .clickableNoIndication { onSelectTab(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(vertical = 10.dp),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 15.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            ),
                            color = onBackground.copy(alpha = if (isSelected) 1f else 0.56f),
                        )
                        if (badgeCount != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            ) {
                                Text(
                                    text = badgeCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    color = onBackground.copy(alpha = 0.72f),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .height(2.dp)
                            .fillMaxWidth()
                            .background(
                                color = if (isSelected) onBackground else Color.Transparent,
                                shape = RoundedCornerShape(1.dp),
                            ),
                    )
                }
            }
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = onBackground.copy(alpha = 0.12f),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroAboutTabContent(
    state: MangaScreenModel.State.Success,
    pureDarkMode: Boolean,
    metadataDescription: MetadataDescriptionComposable?,
    onMetadataViewerClicked: () -> Unit,
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,
    onSearch: (query: String, global: Boolean) -> Unit,
    onEditNotesClicked: () -> Unit,
    onRecommendClicked: () -> Unit,
    onMergeWithAnotherClicked: () -> Unit,
    showRecommendsButton: Boolean,
) {
    val onBackground = MaterialTheme.colorScheme.onBackground
    val preferences = remember { Injekt.get<UiPreferences>() }
    val loadImages = remember { preferences.imagesInDescription().get() }
    val description = state.manga.description
        ?.takeIf { it.isNotBlank() }
        ?: stringResource(MR.strings.description_placeholder)

    val searchMetadataChips = remember(state.meta, state.source.id, state.manga.genre) {
        SearchMetadataChips(state.meta, state.source.id, state.manga.genre)
    }
    val tags = state.manga.genre

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 16.dp),
    ) {
        // STORY heading matching the reference screenshots
        Text(
            text = stringResource(KMR.strings.manga_hero_story_header),
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.2.sp,
            ),
            color = onBackground.copy(alpha = 0.50f),
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(modifier = Modifier.height(10.dp))

        SelectionContainer(
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            MarkdownRender(
                content = description,
                modifier = Modifier.secondaryItemAlpha(),
                annotator = heroDescriptionAnnotator(
                    loadImages = loadImages,
                    linkStyle = getMarkdownLinkStyle().toSpanStyle(),
                ),
                loadImages = loadImages,
            )
        }

        if (state.manga.notes.isNotBlank()) {
            Spacer(modifier = Modifier.height(16.dp))
            MangaNotesSection(
                content = state.manga.notes,
                expanded = true,
                onEditNotes = onEditNotesClicked,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        if (metadataDescription != null) {
            Spacer(modifier = Modifier.height(8.dp))
            metadataDescription(
                state,
                onMetadataViewerClicked,
            ) {
                onSearch(it, false)
            }
        }

        if (!tags.isNullOrEmpty()) {
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = stringResource(KMR.strings.manga_hero_genres_header),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.2.sp,
                ),
                color = onBackground.copy(alpha = 0.50f),
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))

            var showMenu by remember { mutableStateOf(false) }
            var tagSelected by remember { mutableStateOf("") }
            Box(modifier = Modifier.fillMaxWidth()) {
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_search)) },
                        onClick = {
                            onTagSearch(tagSelected)
                            showMenu = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_global_search)) },
                        onClick = {
                            onSearch(tagSelected, true)
                            showMenu = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(text = stringResource(MR.strings.action_copy_to_clipboard)) },
                        onClick = {
                            onCopyTagToClipboard(tagSelected)
                            showMenu = false
                        },
                    )
                }

                if (searchMetadataChips != null) {
                    NamespaceTags(
                        tags = searchMetadataChips,
                        onClick = {
                            tagSelected = it
                            showMenu = true
                        },
                        pureDarkMode = pureDarkMode,
                    )
                } else {
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                    ) {
                        tags.forEach { tag ->
                            TagsChip(
                                modifier = Modifier.padding(vertical = 4.dp),
                                text = tag,
                                onClick = {
                                    tagSelected = tag
                                    showMenu = true
                                },
                                pureDarkMode = pureDarkMode,
                            )
                        }
                    }
                }
            }
        }

        if (showRecommendsButton || state.showMergeWithAnother) {
            Spacer(modifier = Modifier.height(12.dp))
            MangaInfoButtons(
                showRecommendsButton = showRecommendsButton,
                showMergeWithAnotherButton = state.showMergeWithAnother,
                onRecommendClicked = onRecommendClicked,
                onMergeWithAnotherClicked = onMergeWithAnotherClicked,
            )
        }
    }
}

@Composable
private fun HeroSimilarTabContent(
    state: MangaScreenModel.State.Success,
    showRelatedSection: Boolean,
    expandRelatedMangas: Boolean,
    showRelatedMangasInOverflow: Boolean,
    getMangaState: @Composable ((Manga) -> State<Manga>),
    onRelatedMangasScreenClick: () -> Unit,
    onRelatedMangaClick: (Manga) -> Unit,
    onRelatedMangaLongClick: (Manga) -> Unit,
    onRecommendClicked: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showRelatedSection) {
            if (expandRelatedMangas && state.relatedMangasSorted?.isNotEmpty() != false) {
                RelatedMangaTitle(
                    title = stringResource(KMR.strings.pref_source_related_mangas),
                    subtitle = null,
                    onClick = onRelatedMangasScreenClick,
                    onLongClick = null,
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                )
                RelatedMangasRow(
                    relatedMangas = state.relatedMangasSorted,
                    getMangaState = getMangaState,
                    onMangaClick = onRelatedMangaClick,
                    onMangaLongClick = onRelatedMangaLongClick,
                )
            } else if (!showRelatedMangasInOverflow) {
                OutlinedButtonWithArrow(
                    text = stringResource(KMR.strings.pref_source_related_mangas).uppercase(),
                    onClick = onRelatedMangasScreenClick,
                )
            }
        }

        if (!state.showRecommendationsInOverflow) {
            MangaInfoButtons(
                showRecommendsButton = true,
                showMergeWithAnotherButton = false,
                onRecommendClicked = onRecommendClicked,
                onMergeWithAnotherClicked = {},
            )
        }
    }
}

@Composable
private fun HeroStickyBottomBar(
    favorite: Boolean,
    readCount: Int,
    totalCount: Int,
    hasUnread: Boolean,
    hasFilters: Boolean,
    onAddToLibraryClicked: () -> Unit,
    onEditCategoryClicked: (() -> Unit)?,
    onContinueReading: () -> Unit,
    onMarkNextChapterRead: () -> Unit,
    onMarkLastReadChapterUnread: () -> Unit,
    onFilterClicked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val backgroundColor = MaterialTheme.colorScheme.background
    val onBackground = MaterialTheme.colorScheme.onBackground
    val allRead = totalCount > 0 && !hasUnread

    val progressFraction by animateFloatAsState(
        targetValue = if (totalCount > 0) {
            (readCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        },
        label = "HeroProgressLine",
    )

    val libraryPillColor by animateColorAsState(
        targetValue = when {
            !favorite -> MaterialTheme.colorScheme.surfaceContainerHigh
            allRead -> HeroLibraryCompletedPillColor
            else -> HeroLibraryReadingPillColor
        },
        label = "HeroLibraryPillBg",
    )
    val libraryPillContentColor by animateColorAsState(
        targetValue = if (favorite) Color.White else onBackground,
        label = "HeroLibraryPillFg",
    )
    val progressLineColor = if (allRead) HeroStatusCompletedColor else HeroStatusOngoingColor

    var libraryMenuExpanded by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.35f to backgroundColor.copy(alpha = 0.88f),
                    1.0f to backgroundColor,
                ),
            )
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Left pill: Library status & category switcher
            Box {
                Surface(
                    shape = CircleShape,
                    color = libraryPillColor,
                    contentColor = libraryPillContentColor,
                    border = if (!favorite) {
                        BorderStroke(0.8.dp, onBackground.copy(alpha = 0.16f))
                    } else {
                        null
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = {
                                if (favorite && onEditCategoryClicked != null) {
                                    libraryMenuExpanded = true
                                } else {
                                    onAddToLibraryClicked()
                                }
                            },
                            onLongClick = {
                                onAddToLibraryClicked()
                            },
                        ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (favorite) {
                                stringResource(MR.strings.in_library)
                            } else {
                                stringResource(MR.strings.add_to_library)
                            },
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (favorite && onEditCategoryClicked != null) {
                            Icon(
                                imageVector = Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }

                DropdownMenu(
                    expanded = libraryMenuExpanded,
                    onDismissRequest = { libraryMenuExpanded = false },
                ) {
                    if (onEditCategoryClicked != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_edit_categories)) },
                            onClick = {
                                libraryMenuExpanded = false
                                onEditCategoryClicked()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.strings.action_remove)) },
                        onClick = {
                            libraryMenuExpanded = false
                            onAddToLibraryClicked()
                        },
                    )
                }
            }

            // Center pill: -  Ch. X of Y  +  with animated bottom progress line
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(0.6.dp, onBackground.copy(alpha = 0.12f)),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onMarkLastReadChapterUnread()
                            },
                            enabled = readCount > 0,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Remove,
                                contentDescription = stringResource(KMR.strings.manga_hero_mark_prev_unread),
                                tint = onBackground.copy(alpha = if (readCount > 0) 0.85f else 0.28f),
                                modifier = Modifier.size(18.dp),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable(
                                    enabled = hasUnread,
                                    onClick = onContinueReading,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            val progressLabel = if (totalCount > 0) {
                                val fullText = stringResource(
                                    KMR.strings.manga_hero_chapter_progress,
                                    readCount,
                                    totalCount,
                                )
                                val splitIdx = fullText.indexOf(" $readCount ").let { idx ->
                                    if (idx >= 0) idx + " $readCount".length else -1
                                }
                                buildAnnotatedString {
                                    if (splitIdx in 1 until fullText.length) {
                                        withStyle(
                                            SpanStyle(
                                                fontWeight = FontWeight.Bold,
                                                color = onBackground,
                                            ),
                                        ) {
                                            append(fullText.substring(0, splitIdx))
                                        }
                                        withStyle(
                                            SpanStyle(
                                                fontWeight = FontWeight.Normal,
                                                color = onBackground.copy(alpha = 0.56f),
                                            ),
                                        ) {
                                            append(fullText.substring(splitIdx))
                                        }
                                    } else {
                                        withStyle(
                                            SpanStyle(
                                                fontWeight = FontWeight.Bold,
                                                color = onBackground,
                                            ),
                                        ) {
                                            append(fullText)
                                        }
                                    }
                                }
                            } else {
                                buildAnnotatedString {
                                    withStyle(
                                        SpanStyle(
                                            fontWeight = FontWeight.Bold,
                                            color = onBackground,
                                        ),
                                    ) {
                                        append(stringResource(KMR.strings.manga_hero_chapter_zero))
                                    }
                                }
                            }

                            AnimatedContent(
                                targetState = progressLabel,
                                label = "HeroChapterProgressText",
                            ) { labelText ->
                                Text(
                                    text = labelText,
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onMarkNextChapterRead()
                            },
                            enabled = hasUnread,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = stringResource(KMR.strings.manga_hero_mark_next_read),
                                tint = onBackground.copy(alpha = if (hasUnread) 0.85f else 0.28f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    // Thin bottom progress line along the pill base
                    if (progressFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .height(2.5.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(progressFraction)
                                    .background(
                                        color = progressLineColor,
                                        shape = RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp),
                                    ),
                            )
                        }
                    }
                }
            }

            // Right circular button: Filter & Sort sheet
            Surface(
                onClick = onFilterClicked,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(
                    width = 0.6.dp,
                    color = if (hasFilters) {
                        MaterialTheme.colorScheme.active.copy(alpha = 0.6f)
                    } else {
                        onBackground.copy(alpha = 0.12f)
                    },
                ),
                modifier = Modifier.size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.GridView,
                        contentDescription = stringResource(MR.strings.action_filter),
                        tint = if (hasFilters) MaterialTheme.colorScheme.active else onBackground,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberNextUpdateLabel(
    nextUpdate: Instant?,
    status: Long,
    interval: Int,
): String? {
    val libraryPreferences: LibraryPreferences = Injekt.get()
    val restrictions = remember { libraryPreferences.autoUpdateMangaRestrictions().get() }
    val notSkipCompleted = MANGA_NON_COMPLETED !in restrictions || status != SManga.COMPLETED.toLong()
    val selectedInterval = if (interval < 0) -interval else 0

    val nextUpdateDays = remember(nextUpdate, selectedInterval, notSkipCompleted) {
        if (nextUpdate != null && notSkipCompleted) {
            val now = Instant.now()
            now.until(nextUpdate, ChronoUnit.DAYS).toInt().coerceAtLeast(0)
                .takeIf { selectedInterval != FetchInterval.MANUAL_DISABLE }
                ?: FetchInterval.MANUAL_DISABLE
        } else {
            null
        }
    }

    return when (nextUpdateDays) {
        null -> null
        0 -> stringResource(MR.strings.manga_interval_expected_update_soon)
        FetchInterval.MANUAL_DISABLE -> stringResource(MR.strings.disabled)
        else -> pluralStringResource(MR.plurals.day, count = nextUpdateDays, nextUpdateDays)
    }
}

@Composable
private fun heroDescriptionAnnotator(loadImages: Boolean, linkStyle: SpanStyle) = remember(loadImages, linkStyle) {
    markdownAnnotator(
        annotate = { content, child ->
            if (!loadImages && child.type == MarkdownElementTypes.IMAGE) {
                val inlineLink = child.findChildOfType(MarkdownElementTypes.INLINE_LINK)

                val url = inlineLink?.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
                    ?.getUnescapedTextInNode(content)
                    ?: inlineLink?.findChildOfType(MarkdownElementTypes.AUTOLINK)
                        ?.findChildOfType(MarkdownTokenTypes.AUTOLINK)
                        ?.getUnescapedTextInNode(content)
                    ?: return@markdownAnnotator false

                val textNode = inlineLink?.findChildOfType(MarkdownElementTypes.LINK_TITLE)
                    ?: inlineLink?.findChildOfType(MarkdownElementTypes.LINK_TEXT)
                val altText = textNode?.findChildOfType(MarkdownTokenTypes.TEXT)
                    ?.getUnescapedTextInNode(content).orEmpty()

                withLink(LinkAnnotation.Url(url = url)) {
                    pushStyle(linkStyle)
                    appendInlineContent(MARKDOWN_INLINE_IMAGE_TAG)
                    append(altText)
                    pop()
                }

                return@markdownAnnotator true
            }

            if (child.type in DISALLOWED_MARKDOWN_TYPES) {
                append(content.substring(child.startOffset, child.endOffset))
                return@markdownAnnotator true
            }

            false
        },
        config = markdownAnnotatorConfig(
            eolAsNewLine = true,
        ),
    )
}
// KMK <--
