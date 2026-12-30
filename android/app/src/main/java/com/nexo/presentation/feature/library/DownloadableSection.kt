package com.nexo.presentation.feature.library

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.UserBookRow
import com.nexo.presentation.viewmodel.DownloadState
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.BookSynopsis
import com.nexo.ui.components.atoms.CoverThumbnail
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoDialog
import com.nexo.ui.components.atoms.NexoDivider
import com.nexo.ui.components.atoms.NexoEmptyState
import com.nexo.ui.components.atoms.NexoProgressBar
import com.nexo.ui.components.molecules.NexoSettingsIcon
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.pressScaleClickable
import com.nexo.ui.motion.rememberEntranceProgress
import com.nexo.ui.motion.staggeredEnter
import com.nexo.ui.theme.nexoColors
import kotlin.math.roundToInt

@Composable
fun DownloadableBooksSection(
    books: List<UserBookRow>,
    downloadStateMap: Map<String, DownloadState>,
    isDriveAuthorized: Boolean,
    isLoading: Boolean,
    onConnectDrive: (UserBookRow) -> Unit,
    onConfirmDownload: (bookId: String) -> Unit,
    progressPercentByBook: Map<String, Float> = emptyMap(),
) {
    var pendingDownloadBook by remember { mutableStateOf<UserBookRow?>(null) }
    var detailBook by remember { mutableStateOf<UserBookRow?>(null) }
    var showAllSheet by remember { mutableStateOf(false) }
    val uiSoundPlayer = LocalUiSoundPlayer.current
    var previousDownloadStates by remember { mutableStateOf(downloadStateMap) }
    LaunchedEffect(downloadStateMap) {
        val completed =
            downloadStateMap.any { (id, state) ->
                state is DownloadState.Success && previousDownloadStates[id] is DownloadState.Downloading
            }
        if (completed) {
            uiSoundPlayer.play(UiSound.MILESTONE)
        }
        previousDownloadStates = downloadStateMap
    }
    if (isLoading && books.isEmpty()) {
        Column(
            modifier = Modifier.padding(top = 20.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DownloadableHeader(count = null, onSeeAll = null)
            DownloadableLoadingCard()
        }
        return
    }
    if (books.isEmpty()) return
    val entrance = rememberEntranceProgress()
    Column(
        modifier = Modifier.padding(top = 20.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DownloadableHeader(
            count = books.size,
            onSeeAll = if (books.size > 2) ({ showAllSheet = true }) else null,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(books, key = { _, row -> row.id }) { index, row ->
                DownloadableBookCard(
                    modifier = Modifier.animateItem().staggeredEnter(entrance, index),
                    book = row,
                    isDownloading = downloadStateMap[row.id] is DownloadState.Downloading,
                    onClick = { detailBook = row },
                    onDownload = { if (isDriveAuthorized) pendingDownloadBook = row else onConnectDrive(row) },
                )
            }
        }
    }
    if (showAllSheet) {
        DownloadableBooksSheet(
            books = books,
            downloadStateMap = downloadStateMap,
            onOpenDetail = { row -> detailBook = row },
            onDownloadBook = { row ->
                if (isDriveAuthorized) pendingDownloadBook = row else onConnectDrive(row)
            },
            onDismiss = { showAllSheet = false },
        )
    }
    detailBook?.let { selected ->
        val currentRow = books.firstOrNull { it.id == selected.id } ?: selected
        CloudBookDetailSheet(
            book = currentRow,
            downloadState = downloadStateMap[currentRow.id] ?: DownloadState.Idle,
            syncedProgressPercent = progressPercentByBook[currentRow.id],
            onDownload = {
                if (isDriveAuthorized) {
                    onConfirmDownload(currentRow.id)
                } else {
                    detailBook = null
                    onConnectDrive(currentRow)
                }
            },
            onDismiss = { detailBook = null },
        )
    }
    pendingDownloadBook?.let { book ->
        // `author` is declared in another module, so it cannot be smart-cast; bind it
        // to a local val once and branch on that.
        val author = book.author
        NexoDialog(title = stringResource(R.string.download_confirm_title), body = if (author.isNullOrBlank()) stringResource(R.string.download_confirm_body_no_author, book.title) else stringResource(R.string.download_confirm_body, book.title, author), confirmText = stringResource(R.string.book_download), dismissText = stringResource(R.string.action_cancel), onConfirm = {
            onConfirmDownload(book.id)
            pendingDownloadBook = null
        }, onDismiss = { pendingDownloadBook = null }, icon = NexoIcons.CloudDownload)
    }
}

/** Cloud tile + section title, with a tappable "See all" pill when there are many books. */
@Composable
private fun DownloadableHeader(
    count: Int?,
    onSeeAll: (() -> Unit)?,
) {
    val colors = nexoColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NexoSettingsIcon(icon = NexoIcons.CloudSync, accent = colors.accentOrange)
        Text(
            text = stringResource(R.string.book_available_from_other_device),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (count != null) {
            if (onSeeAll != null) {
                Row(
                    modifier =
                        Modifier
                            .pressScaleClickable(shape = CircleShape, onClick = onSeeAll)
                            .semantics { role = Role.Button }
                            .background(colors.accentOrange.copy(alpha = 0.14f))
                            .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.downloadable_see_all, count),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accentOrange,
                    )
                    Icon(
                        imageVector = NexoIcons.ChevronRight,
                        contentDescription = null,
                        tint = colors.accentOrange,
                        modifier = Modifier.size(16.dp),
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.library_count, count),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textSecondary,
                    modifier =
                        Modifier
                            .clip(CircleShape)
                            .background(colors.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadableBooksSheet(
    books: List<UserBookRow>,
    downloadStateMap: Map<String, DownloadState>,
    onOpenDetail: (UserBookRow) -> Unit,
    onDownloadBook: (UserBookRow) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val uiSoundPlayer = LocalUiSoundPlayer.current
    LaunchedEffect(Unit) {
        uiSoundPlayer.play(UiSound.SHEET)
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }
    val filteredBooks =
        remember(books, searchQuery) {
            val q = searchQuery.trim()
            if (q.isEmpty()) {
                books
            } else {
                books.filter { row ->
                    row.title.contains(q, ignoreCase = true) ||
                        (row.author?.contains(q, ignoreCase = true) == true)
                }
            }
        }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.88f)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DownloadableHeader(count = books.size, onSeeAll = null)

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.library_search_placeholder),
                        color = colors.textSecondary,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = NexoIcons.Search,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = NexoIcons.Close,
                                contentDescription = stringResource(R.string.reader_settings_close),
                                tint = colors.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors =
                    OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accentOrange,
                        unfocusedBorderColor = colors.borderSubtle,
                        focusedContainerColor = colors.surfaceVariant.copy(alpha = 0.45f),
                        unfocusedContainerColor = colors.surfaceVariant.copy(alpha = 0.35f),
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        cursorColor = colors.accentOrange,
                    ),
                modifier = Modifier.fillMaxWidth(),
            )

            if (filteredBooks.isEmpty()) {
                NexoEmptyState(
                    icon = NexoIcons.Search,
                    title = stringResource(R.string.library_search_no_results),
                    subtitle = stringResource(R.string.library_search_empty_subtitle),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f),
                ) {
                    items(filteredBooks, key = { it.id }) { row ->
                        DownloadableBookCard(
                            book = row,
                            isDownloading = downloadStateMap[row.id] is DownloadState.Downloading,
                            onClick = { onOpenDetail(row) },
                            onDownload = { onDownloadBook(row) },
                            fillWidth = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadableLoadingCard() {
    val colors = nexoColors
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface)
                .border(1.dp, colors.borderSubtle, shape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = colors.accentOrange)
        Text(
            text = stringResource(R.string.cloud_books_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary,
        )
    }
}

/**
 * Same anatomy as a shelf card (2:3 cover, two-line title, author) so remote books
 * read as "your books, elsewhere", with the file size on the cover and one compact
 * download pill underneath instead of a heavy tonal button.
 */
@Composable
private fun DownloadableBookCard(
    book: UserBookRow,
    isDownloading: Boolean,
    onClick: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = false,
) {
    val colors = nexoColors
    val coverShape = RoundedCornerShape(12.dp)
    Column(modifier = if (fillWidth) modifier.fillMaxWidth() else modifier.width(DownloadableCardWidth)) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .pressScaleClickable(shape = coverShape, onClick = onClick)
                    .semantics { role = Role.Button },
        ) {
            Box {
                CoverThumbnail(
                    coverPath = book.coverUrl,
                    contentDescription = stringResource(R.string.library_cover_content_description),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f / 3f)
                            .clip(coverShape)
                            .border(1.dp, colors.borderSubtle, coverShape),
                )
                book.fileSize?.takeIf { it > 0 }?.let { bytes ->
                    Text(
                        text = formatFileSize(bytes),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier =
                            Modifier
                                .align(Alignment.BottomStart)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black.copy(alpha = 0.55f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = book.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = book.author ?: stringResource(R.string.library_author_unknown),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        DownloadPill(isDownloading = isDownloading, onDownload = onDownload)
    }
}

/**
 * Remote/cloud book detail modal sheet opened from "Available from other
 * devices". Shows cover, title, author, format badge, synced progress (when
 * available), remote availability chip, and the single primary download CTA —
 * with no local-file-only actions.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun CloudBookDetailSheet(
    book: UserBookRow,
    downloadState: DownloadState,
    syncedProgressPercent: Float?,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val uiSoundPlayer = LocalUiSoundPlayer.current
    LaunchedEffect(book.id) {
        uiSoundPlayer.play(UiSound.SHEET)
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coverShape = RoundedCornerShape(12.dp)
    val formatLabel =
        book.format
            .trim()
            .uppercase()
            .ifEmpty { "EPUB" }
    val normalizedProgress = syncedProgressPercent?.coerceIn(0f, 100f)?.takeIf { it > 0f }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Top,
            ) {
                CoverThumbnail(
                    coverPath = book.coverUrl,
                    contentDescription = stringResource(R.string.library_cover_content_description),
                    modifier =
                        Modifier
                            .width(CloudDetailCoverWidth)
                            .aspectRatio(2f / 3f)
                            .clip(coverShape)
                            .border(1.dp, colors.borderSubtle, coverShape),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CloudAvailabilityChip()
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = book.author?.takeIf { it.isNotBlank() } ?: stringResource(R.string.library_author_unknown),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CloudMetadataPill(label = formatLabel)
                        book.fileSize?.takeIf { it > 0L }?.let { bytes ->
                            CloudMetadataPill(label = formatFileSize(bytes))
                        }
                        book.totalPages?.takeIf { it > 0 }?.let { pages ->
                            CloudMetadataPill(label = stringResource(R.string.cloud_book_pages, pages))
                        }
                        book.language?.trim()?.takeIf { it.isNotEmpty() }?.let { lang ->
                            CloudMetadataPill(label = lang.uppercase())
                        }
                    }
                }
            }

            if (normalizedProgress != null) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceVariant.copy(alpha = 0.45f))
                            .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.cloud_book_synced_progress),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.textSecondary,
                        )
                        Text(
                            text = stringResource(R.string.cloud_book_progress_percent, normalizedProgress.roundToInt()),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.accentOrange,
                        )
                    }
                    NexoProgressBar(
                        progress = (normalizedProgress / 100f).coerceIn(0f, 1f),
                        showPercentage = false,
                    )
                }
            }

            if (!book.description.isNullOrBlank()) {
                BookSynopsis(text = book.description, fadeColor = colors.surface)
            }

            NexoDivider()

            CloudDetailDownloadCta(
                downloadState = downloadState,
                onDownload = onDownload,
            )
        }
    }
}

@Composable
private fun CloudAvailabilityChip() {
    val colors = nexoColors
    Row(
        modifier =
            Modifier
                .clip(CircleShape)
                .background(colors.accentOrange.copy(alpha = 0.14f))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = NexoIcons.CloudSync,
            contentDescription = null,
            tint = colors.accentOrange,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = stringResource(R.string.cloud_book_available_chip),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.accentOrange,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CloudMetadataPill(label: String) {
    val colors = nexoColors
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Medium,
        color = colors.textSecondary,
        modifier =
            Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(colors.surfaceVariant)
                .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun CloudDetailDownloadCta(
    downloadState: DownloadState,
    onDownload: () -> Unit,
) {
    val colors = nexoColors
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (downloadState is DownloadState.Error) {
            Text(
                text = downloadState.message,
                style = MaterialTheme.typography.bodySmall,
                color = colors.errorSoft,
            )
        }
        when (downloadState) {
            DownloadState.Downloading -> {
                NexoButton(
                    onClick = {},
                    enabled = false,
                    variant = NexoButtonVariant.FILLED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.onAccentOrange,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.book_downloading),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            is DownloadState.Success -> {
                NexoButton(
                    onClick = {},
                    enabled = false,
                    variant = NexoButtonVariant.FILLED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = NexoIcons.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.cloud_book_downloaded),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            DownloadState.Idle, is DownloadState.Error -> {
                NexoButton(
                    onClick = onDownload,
                    variant = NexoButtonVariant.FILLED,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = NexoIcons.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.cloud_book_download_to_device),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

/** Tinted pill that crossfades into an inline spinner while the file comes down. */
@Composable
private fun DownloadPill(
    isDownloading: Boolean,
    onDownload: () -> Unit,
) {
    val colors = nexoColors
    val shape = RoundedCornerShape(12.dp)
    val container by animateColorAsState(
        targetValue = if (isDownloading) colors.surfaceVariant else colors.accentOrange.copy(alpha = 0.14f),
        animationSpec = tween(220),
        label = "downloadPill",
    )
    Box(
        modifier =
            Modifier
                .then(
                    if (isDownloading) {
                        Modifier.clip(shape)
                    } else {
                        Modifier.pressScaleClickable(shape = shape, onClick = onDownload).semantics { role = Role.Button }
                    },
                ).fillMaxWidth()
                .height(38.dp)
                .background(container),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = isDownloading,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
            label = "downloadPillContent",
        ) { downloading ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (downloading) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.accentOrange)
                    Text(
                        text = stringResource(R.string.book_downloading),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary,
                    )
                } else {
                    Icon(imageVector = NexoIcons.CloudDownload, contentDescription = null, tint = colors.accentOrange, modifier = Modifier.size(16.dp))
                    Text(
                        text = stringResource(R.string.book_download),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.accentOrange,
                    )
                }
            }
        }
    }
}

private val DownloadableCardWidth = 128.dp
private val CloudDetailCoverWidth = 92.dp

private const val BYTES_PER_MB = 1024.0 * 1024.0

fun formatFileSize(bytes: Long): String {
    val mb = bytes / BYTES_PER_MB
    return if (mb >= 100) "${mb.toInt()} MB" else String.format(java.util.Locale.US, "%.1f MB", mb)
}
