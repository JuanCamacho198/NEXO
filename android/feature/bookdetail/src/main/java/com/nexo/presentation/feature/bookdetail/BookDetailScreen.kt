package com.nexo.presentation.feature.bookdetail

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.domain.metadata.parseChipList
import com.nexo.domain.model.Book
import com.nexo.domain.model.BookCollection
import com.nexo.domain.model.BookFormat
import com.nexo.domain.model.ReadingStatus
import com.nexo.feature.bookdetail.R
import com.nexo.presentation.viewmodel.BookDetailCoverEvent
import com.nexo.presentation.viewmodel.BookDetailViewModel
import com.nexo.presentation.viewmodel.ProgressBlockState
import com.nexo.presentation.viewmodel.progressBlockState
import com.nexo.ui.components.BookSynopsis
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.molecules.AddToCollectionSheet
import com.nexo.ui.components.molecules.GenreChipsDisplay
import com.nexo.ui.components.molecules.TagChipsDisplay
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.rememberEntranceProgress
import com.nexo.ui.motion.staggeredEnter
import com.nexo.ui.theme.NexoTheme
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookDetailScreen(
    contentPadding: PaddingValues,
    viewModel: BookDetailViewModel,
    onNavigateBack: () -> Unit,
    onEditBook: () -> Unit,
    onContinueReading: (String, String?, String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coverUpdatedText = stringResource(R.string.book_detail_cover_updated)
    val coverNotFoundText = stringResource(R.string.book_detail_cover_not_found)
    val coverLookupFailedText = stringResource(R.string.book_detail_cover_lookup_failed)

    var showCollectionSheet by remember { mutableStateOf(false) }
    var showRemoveDialog by remember { mutableStateOf(false) }
    LaunchedEffect(state.removed) { if (state.removed) onNavigateBack() }
    LaunchedEffect(viewModel, coverUpdatedText, coverNotFoundText, coverLookupFailedText) {
        viewModel.coverEvents.collect { event ->
            val message =
                when (event) {
                    BookDetailCoverEvent.Updated -> coverUpdatedText
                    BookDetailCoverEvent.NotFound -> coverNotFoundText
                    BookDetailCoverEvent.Failed -> coverLookupFailedText
                }
            snackbarHostState.showSnackbar(message)
        }
    }
    // Transparent over the hero backdrop; fills with the page colour once the
    // content scrolls under it, so the actions never sit on top of text.
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                title = {},
                navigationIcon = {
                    NexoButton(
                        onClick = onNavigateBack,
                        variant = NexoButtonVariant.ICON,
                    ) {
                        Icon(
                            imageVector = NexoIcons.ArrowBack,
                            contentDescription = stringResource(R.string.reader_cancel),
                        )
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = MaterialTheme.colorScheme.background,
                        navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                        actionIconContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        // The top inset is NOT applied here: the hero runs under the transparent
        // bar and reserves that space itself, so its backdrop reaches the top.
        val topInset = innerPadding.calculateTopPadding()
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(bottom = innerPadding.calculateBottomPadding())
                    .padding(contentPadding),
        ) {
            val book = state.book
            when {
                state.isLoading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                book == null -> {
                    Text(
                        text = stringResource(R.string.book_detail_error_not_found),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                else -> {
                    BookDetailContent(
                        book = book,
                        progress = state.progressBlock,
                        collections = state.bookCollections,
                        onAddToCollection = { showCollectionSheet = true },
                        onShare = { shareBookFile(context, book) },
                        onEdit = onEditBook,
                        onRemove = { showRemoveDialog = true },
                        onRatingChanged = { viewModel.updateRating(it) },
                        onStatusChanged = { viewModel.updateStatus(it) },
                        onFavoriteChanged = { viewModel.updateFavorite(it) },
                        onContinueReading = onContinueReading,
                        isFindingCover = state.isFindingCover,
                        onFindCover = if (viewModel.canFindCover) viewModel::findCover else null,
                        topInset = topInset,
                    )
                    if (showCollectionSheet) {
                        AddToCollectionSheet(
                            collections = state.allCollections,
                            memberOf = state.memberOf,
                            onToggle = viewModel::toggleCollection,
                            onCreate = viewModel::createCollection,
                            onDismiss = { showCollectionSheet = false },
                        )
                    }
                    if (showRemoveDialog) {
                        RemoveBookDialog(
                            title = book.title,
                            onConfirm = {
                                showRemoveDialog = false
                                viewModel.removeFromLibrary()
                            },
                            onDismiss = { showRemoveDialog = false },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Launches the system share sheet for a book file, mirroring the
 * [androidx.core.content.FileProvider] flow used by the library context menu.
 * Missing files are ignored silently.
 */
private fun shareBookFile(
    context: Context,
    book: Book,
) {
    val mimeType = shareFormatOf(book.format)?.mimeType ?: "*/*"
    runCatching {
        val file = File(book.filePath)
        if (!file.exists()) return@runCatching
        val uri =
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        context.startActivity(
            Intent.createChooser(
                shareIntent,
                context.getString(R.string.library_share_chooser_title),
            ),
        )
    }
}

@Composable
internal fun BookDetailContent(
    book: Book,
    progress: ProgressBlockState,
    onRatingChanged: (Int?) -> Unit,
    onContinueReading: (String, String?, String) -> Unit,
    collections: List<BookCollection> = emptyList(),
    onAddToCollection: () -> Unit = {},
    onShare: () -> Unit = {},
    onEdit: () -> Unit = {},
    onRemove: () -> Unit = {},
    topInset: Dp = 0.dp,
    onStatusChanged: (ReadingStatus?) -> Unit = {},
    onFavoriteChanged: (Boolean) -> Unit = {},
    isFindingCover: Boolean = false,
    onFindCover: (() -> Unit)? = null,
) {
    val entrance = rememberEntranceProgress()
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
    ) {
        BookHeroSection(
            book = book,
            rating = book.userRating,
            onRatingChanged = onRatingChanged,
            onContinueReading = onContinueReading,
            topInset = topInset,
            isFindingCover = isFindingCover,
            onFindCover = onFindCover,
        )

        BookStatusRow(
            manualStatus = book.manualStatus,
            progressPercentage = (progress as? ProgressBlockState.Started)?.percent?.toFloat() ?: 0f,
            isFavorite = book.isFavorite,
            onStatusChanged = onStatusChanged,
            onFavoriteChanged = onFavoriteChanged,
            modifier = Modifier.padding(top = 8.dp),
        )

        Column(
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            Box(modifier = Modifier.staggeredEnter(entrance, 1)) { ReadingProgressSection(state = progress) }
            BookSynopsis(text = book.description)
            BookCollectionsSection(collections = collections, onAdd = onAddToCollection)
            Box(modifier = Modifier.staggeredEnter(entrance, 2)) { BookMetadataGrid(book = book) }
            val genres = parseChipList(book.genre)
            if (genres.isNotEmpty()) {
                DetailChipsSection(title = stringResource(R.string.book_detail_genres)) {
                    GenreChipsDisplay(
                        genres = genres,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            val tags = parseChipList(book.tags)
            if (tags.isNotEmpty()) {
                DetailChipsSection(title = stringResource(R.string.edit_metadata_tags)) {
                    TagChipsDisplay(
                        tags = tags,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            BookActionsSection(onEdit = onEdit, onShare = onShare, onRemove = onRemove)
            Spacer(modifier = Modifier.height(80.dp))
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun BookDetailScreenDarkPreview() {
    NexoTheme(darkTheme = true) {
        BookDetailScreenPreviewContent()
    }
}

@Preview(showBackground = true)
@Composable
private fun BookDetailScreenLightPreview() {
    NexoTheme(darkTheme = false) {
        BookDetailScreenPreviewContent()
    }
}

@Composable
private fun BookDetailScreenPreviewContent() {
    BookDetailContent(
        book = previewBook,
        progress = progressBlockState(previewBook, previewProgress, 135L),
        onRatingChanged = {},
        onContinueReading = { _, _, _ -> },
    )
}

/** Legacy imports stored some EPUBs with format `"zip"`; they still share as EPUB. */
private fun shareFormatOf(format: String): BookFormat? = if (format.equals("zip", ignoreCase = true)) BookFormat.EPUB else BookFormat.fromId(format)
