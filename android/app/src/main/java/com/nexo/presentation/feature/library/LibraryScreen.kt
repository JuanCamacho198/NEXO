package com.nexo.presentation.feature.library

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.BuildConfig
import com.nexo.R
import com.nexo.data.remote.drive.DriveAuthResult
import com.nexo.data.remote.drive.GoogleDriveAuthHelper
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookCollection
import com.nexo.domain.text.sanitizeCloudBookTitle
import com.nexo.presentation.navigation.rememberCollectionsViewModel
import com.nexo.presentation.screen.library.BookGridSection
import com.nexo.presentation.screen.library.FilterSheetContent
import com.nexo.presentation.screen.library.LibraryToolbar
import com.nexo.presentation.screen.library.RemoveBookDialog
import com.nexo.presentation.viewmodel.CollectionsUiState
import com.nexo.presentation.viewmodel.CollectionsViewModel
import com.nexo.presentation.viewmodel.DownloadState
import com.nexo.presentation.viewmodel.LibraryUiState
import com.nexo.presentation.viewmodel.LibraryViewModel
import com.nexo.ui.components.atoms.DelayedSkeleton
import com.nexo.ui.components.atoms.NexoDialog
import com.nexo.ui.components.atoms.NexoDownloadOverlay
import com.nexo.ui.components.molecules.AddToCollectionSheet
import com.nexo.ui.components.molecules.BookGridSkeleton
import com.nexo.ui.components.molecules.BookGridSkeletonHeight
import com.nexo.ui.components.molecules.BookListSkeleton
import com.nexo.ui.components.molecules.BookListSkeletonHeight
import com.nexo.ui.components.molecules.TopBarIdentity
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.layout.withoutBottom

/**
 * Content the Library shelf grid/list renders when there are no visible books.
 *
 * Pure and JVM-testable so the loading gate and the post-filter empty gate
 * (LS4-LS5) are verifiable without a device. The empty placeholder keys off the
 * **searched/filtered** list, never the unfiltered `books`.
 */
internal enum class LibraryEmptyRenderState { SKELETON, EMPTY, NONE }

/**
 * @return [LibraryEmptyRenderState.SKELETON] while [isLoading], [LibraryEmptyRenderState.EMPTY]
 *   when loading finished with no searched book, otherwise [LibraryEmptyRenderState.NONE].
 */
internal fun libraryEmptyRenderState(
    isLoading: Boolean,
    isSearchedEmpty: Boolean,
): LibraryEmptyRenderState =
    when {
        isLoading -> LibraryEmptyRenderState.SKELETON
        isSearchedEmpty -> LibraryEmptyRenderState.EMPTY
        else -> LibraryEmptyRenderState.NONE
    }

data class CollectionActions(
    val onOpen: (String) -> Unit = {},
    val onClose: () -> Unit = {},
    val onCreate: (String) -> Unit = {},
    val onRequestRename: (BookCollection) -> Unit = {},
    val onConfirmRename: (String) -> Unit = {},
    val onDismissRename: () -> Unit = {},
    val onRequestDelete: (BookCollection) -> Unit = {},
    val onConfirmDelete: () -> Unit = {},
    val onDismissDelete: () -> Unit = {},
    val onRequestAddBook: (Book) -> Unit = {},
    val onToggleMembership: (String, Boolean) -> Unit = { _, _ -> },
    val onDismissSheet: () -> Unit = {},
)

@Composable
fun LibraryScreen(
    contentPadding: PaddingValues,
    viewModel: LibraryViewModel,
    driveAuthHelper: GoogleDriveAuthHelper,
    identity: TopBarIdentity,
    onBookSelected: (String, String, String) -> Unit,
    onEditBook: (String) -> Unit,
    onImportBook: () -> Unit,
    syncChip: SyncChipState? = null,
    onSyncChipClick: () -> Unit = {},
    collectionsViewModel: CollectionsViewModel = rememberCollectionsViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val collectionsState by collectionsViewModel.uiState.collectAsStateWithLifecycle()
    val collectionActions =
        remember(collectionsViewModel) {
            CollectionActions(
                onOpen = collectionsViewModel::open,
                onClose = collectionsViewModel::closeCollection,
                onCreate = collectionsViewModel::create,
                onRequestRename = collectionsViewModel::requestRename,
                onConfirmRename = collectionsViewModel::confirmRename,
                onDismissRename = collectionsViewModel::dismissRename,
                onRequestDelete = collectionsViewModel::requestDelete,
                onConfirmDelete = collectionsViewModel::confirmDelete,
                onDismissDelete = collectionsViewModel::dismissDelete,
                onRequestAddBook = { collectionsViewModel.showAddSheet(it.id) },
                onToggleMembership = collectionsViewModel::setMembership,
                onDismissSheet = collectionsViewModel::dismissAddSheet,
            )
        }
    val searchedBooks by viewModel.searchedBooks.collectAsStateWithLifecycle()
    val firstDownloadError by viewModel.firstDownloadError.collectAsStateWithLifecycle()
    LibraryScreenContent(uiState = uiState, searchedBooks = searchedBooks, firstDownloadError = firstDownloadError, contentPadding = contentPadding, driveAuthHelper = driveAuthHelper, identity = identity, onBookSelected = onBookSelected, onEditBook = onEditBook, onRefresh = viewModel::onPullToRefresh, onSearchToggle = viewModel::onToggleSearch, onSearchQueryChange = viewModel::onSearchQueryChanged, onFilterToggle = viewModel::onToggleFilterSheet, onStatusFilterChanged = viewModel::onStatusFilterChanged, onSortByChanged = viewModel::onSortByChanged, onViewToggle = viewModel::onToggleView, onRequestDeleteBook = viewModel::requestDeleteBook, onMarkCompleted = viewModel::onMenuMarkCompleted, onMarkPlanToRead = viewModel::onMenuMarkPlanToRead, onShare = viewModel::onMenuShare, onDownload = viewModel::downloadBook, onDismissDownloadError = viewModel::dismissDownloadError, onDismissDelete = viewModel::dismissDeleteDialog, onConfirmDelete = viewModel::confirmDeleteBook, onConfirmLocalOnly = viewModel::confirmDeleteLocalOnly, onConfirmLocalAndDrive = viewModel::confirmDeleteLocalAndDrive, onFormatSelected = viewModel::onFilterFormatChanged, onImportBook = onImportBook, onSaveWebArticle = { viewModel.openSaveWebArticleDialog() }, syncChip = syncChip, onSyncChipClick = onSyncChipClick, collections = collectionsState, collectionActions = collectionActions)
}

@Composable
fun LibraryScreenContent(
    uiState: LibraryUiState,
    searchedBooks: List<Book>,
    firstDownloadError: DownloadState.Error?,
    contentPadding: PaddingValues,
    driveAuthHelper: GoogleDriveAuthHelper?,
    identity: TopBarIdentity,
    onBookSelected: (String, String, String) -> Unit,
    onEditBook: (String) -> Unit,
    onRefresh: () -> Unit,
    onSearchToggle: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onFilterToggle: () -> Unit,
    onStatusFilterChanged: (String) -> Unit,
    onSortByChanged: (String) -> Unit,
    onViewToggle: () -> Unit,
    onRequestDeleteBook: (Book) -> Unit,
    onMarkCompleted: (Book) -> Unit,
    onMarkPlanToRead: (Book) -> Unit,
    onShare: (Book) -> Unit,
    onDownload: (String) -> Unit,
    onDismissDownloadError: (String) -> Unit,
    onDismissDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
    onConfirmLocalOnly: () -> Unit,
    onConfirmLocalAndDrive: () -> Unit,
    onFormatSelected: (String) -> Unit,
    onImportBook: () -> Unit,
    onSaveWebArticle: () -> Unit = {},
    syncChip: SyncChipState? = null,
    onSyncChipClick: () -> Unit = {},
    collections: CollectionsUiState = CollectionsUiState(),
    collectionActions: CollectionActions = CollectionActions(),
) {
    val context = LocalContext.current
    var showDriveConnectDialog by remember { mutableStateOf(false) }
    var pendingDownloadId by remember { mutableStateOf<String?>(null) }
    var isAuthorizingDrive by remember { mutableStateOf(false) }
    val driveOauthErrorText = stringResource(R.string.settings_drive_error_oauth)
    val driveConfigErrorText = stringResource(R.string.settings_drive_error_config)
    val driveAuthLauncher = rememberLauncherForActivityResult(contract = ActivityResultContracts.StartActivityForResult()) { result -> if (result.resultCode != Activity.RESULT_OK) isAuthorizingDrive = false }
    LaunchedEffect(driveAuthHelper) {
        val helper = driveAuthHelper ?: return@LaunchedEffect
        helper.authResult.collect { result ->
            if (result != null) {
                isAuthorizingDrive = false
                when (result) {
                    is DriveAuthResult.Success -> {
                        val bookId = pendingDownloadId
                        pendingDownloadId = null
                        if (bookId != null) onDownload(bookId)
                    }
                    is DriveAuthResult.Failure -> Toast.makeText(context, driveOauthErrorText, Toast.LENGTH_SHORT).show()
                    DriveAuthResult.Canceled -> Unit
                }
                helper.consumeResult()
            }
        }
    }
    val shelfEmptyContent: (@Composable () -> Unit)? =
        when (libraryEmptyRenderState(uiState.isLoading, searchedBooks.isEmpty())) {
            LibraryEmptyRenderState.SKELETON -> {
                {
                    DelayedSkeleton(
                        placeholderHeight = if (uiState.isGridView) BookGridSkeletonHeight else BookListSkeletonHeight,
                        loadingDescription = stringResource(R.string.skeleton_loading_description),
                    ) { if (uiState.isGridView) BookGridSkeleton() else BookListSkeleton() }
                }
            }
            LibraryEmptyRenderState.EMPTY -> {
                { EmptyShelfPlaceholder(isImporting = uiState.isImporting, onImportClick = onImportBook) }
            }
            LibraryEmptyRenderState.NONE -> null
        }
    val shelfFooterContent: @Composable () -> Unit = {
        DownloadableBooksSection(
            books = uiState.downloadableBooks,
            downloadStateMap = uiState.downloadState,
            progressPercentByBook = uiState.progressPercentByBook,
            isLoading = uiState.isDownloadableLoading,
            isDriveAuthorized = driveAuthHelper == null || driveAuthHelper.isAuthorized(),
            onConnectDrive = { row ->
                pendingDownloadId = row.id
                showDriveConnectDialog = true
            },
            onConfirmDownload = onDownload,
        )
    }
    val bottomInset = contentPadding.calculateBottomPadding()
    val shelf: @Composable (List<Book>, (@Composable () -> Unit)?, (@Composable () -> Unit)?) -> Unit = { books, empty, footer ->
        BookGridSection(
            books = books,
            readingMinutesByBook = uiState.readingMinutesByBook,
            progressPercentByBook = uiState.progressPercentByBook,
            isGridView = uiState.isGridView,
            onBookSelected = onBookSelected,
            onDelete = onRequestDeleteBook,
            onImportClick = onImportBook,
            onEdit = { book -> onEditBook(book.id) },
            onMarkCompleted = onMarkCompleted,
            onMarkPlanToRead = onMarkPlanToRead,
            onShare = onShare,
            onAddToCollection = collectionActions.onRequestAddBook,
            emptyContent = empty,
            footerContent = footer,
            bottomInset = bottomInset,
        )
    }
    Box(modifier = Modifier.fillMaxSize()) {
        PullToRefreshBox(isRefreshing = uiState.isRefreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize().padding(contentPadding.withoutBottom())) {
                LibraryToolbar(showSearch = uiState.showSearch, onSearchToggle = onSearchToggle, searchQuery = uiState.searchQuery, onSearchQueryChange = onSearchQueryChange, onFilterToggle = onFilterToggle, statusFilter = uiState.statusFilter, onStatusFilterChanged = onStatusFilterChanged, sortBy = uiState.sortBy, onSortByChanged = onSortByChanged, isGridView = uiState.isGridView, onViewToggle = onViewToggle, identity = identity, syncError = uiState.syncError, isSyncing = uiState.isSyncing, syncChip = syncChip, onSyncChipClick = onSyncChipClick, onSaveWebArticle = onSaveWebArticle)
                if (uiState.statusFilter == COLLECTIONS_TAB_ID) {
                    CollectionsPane(
                        collections = collections.collections,
                        openCollection = collections.openCollection,
                        openBooks = searchedBooks.filter { it.id in collections.openBookIds },
                        onOpen = { collectionActions.onOpen(it.id) },
                        onClose = collectionActions.onClose,
                        onCreate = collectionActions.onCreate,
                        onRequestRename = collectionActions.onRequestRename,
                        onRequestDelete = collectionActions.onRequestDelete,
                        bottomInset = bottomInset,
                        booksContent = { books, empty -> shelf(books, if (books.isEmpty()) empty else null, null) },
                    )
                } else {
                    shelf(searchedBooks, shelfEmptyContent, shelfFooterContent)
                }
            }
        }
        collections.sheetBookId?.let {
            AddToCollectionSheet(
                collections = collections.collections,
                memberOf = collections.sheetMemberOf,
                onToggle = { collection, add -> collectionActions.onToggleMembership(collection.id, add) },
                onCreate = collectionActions.onCreate,
                onDismiss = collectionActions.onDismissSheet,
            )
        }
        collections.collectionToRename?.let { target ->
            CollectionNameDialog(
                title = stringResource(R.string.library_collection_rename_title),
                confirmText = stringResource(R.string.library_collection_rename_confirm),
                initialName = target.name,
                onConfirm = collectionActions.onConfirmRename,
                onDismiss = collectionActions.onDismissRename,
            )
        }
        collections.collectionToDelete?.let { target ->
            CollectionDeleteDialog(collection = target, onConfirm = collectionActions.onConfirmDelete, onDismiss = collectionActions.onDismissDelete)
        }
        RemoveBookDialog(bookToDelete = uiState.bookToDelete, onDismiss = onDismissDelete, onConfirmLocalOnly = onConfirmLocalOnly, onConfirmLocalAndDrive = onConfirmLocalAndDrive)
        val activeDownload = uiState.downloadState.entries.firstOrNull { (_, state) -> state is DownloadState.Downloading || state is DownloadState.Success }
        val activeDownloadBook = activeDownload?.let { (id, _) -> uiState.downloadableBooks.firstOrNull { it.id == id } }
        if (activeDownload != null) {
            NexoDownloadOverlay(
                bookTitle = sanitizeCloudBookTitle((activeDownload.value as? DownloadState.Success)?.title ?: activeDownloadBook?.title ?: ""),
                coverUrl = activeDownloadBook?.coverUrl,
                isCompleted = activeDownload.value is DownloadState.Success,
                visible = true,
            )
        }
        FilterSheetContent(showFilterSheet = uiState.showFilterSheet, filterFormat = uiState.filterFormat, onFormatSelected = onFormatSelected, onDismiss = onFilterToggle)
        if (showDriveConnectDialog) {
            NexoDialog(title = stringResource(R.string.drive_connect_prompt_title), body = stringResource(R.string.drive_connect_prompt_body), confirmText = stringResource(R.string.drive_connect_prompt_accept), dismissText = stringResource(R.string.drive_connect_prompt_decline), icon = NexoIcons.CloudDownload, onConfirm = {
                showDriveConnectDialog = false
                val helper = driveAuthHelper
                val clientId = BuildConfig.GOOGLE_OAUTH_ANDROID_CLIENT_ID
                if (helper == null || clientId.isBlank()) {
                    Toast.makeText(context, driveConfigErrorText, Toast.LENGTH_SHORT).show()
                    pendingDownloadId = null
                    return@NexoDialog
                }
                isAuthorizingDrive = true
                driveAuthLauncher.launch(helper.beginAuth())
            }, onDismiss = {
                showDriveConnectDialog = false
                pendingDownloadId = null
            })
        }
    }
}
