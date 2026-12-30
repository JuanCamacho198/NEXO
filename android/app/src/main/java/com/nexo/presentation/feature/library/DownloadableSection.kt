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
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImagePainter
import com.nexo.R
import com.nexo.domain.model.UserBookRow
import com.nexo.domain.text.extractCloudBookFormats
import com.nexo.domain.text.normalizeCloudBookFormat
import com.nexo.domain.text.sanitizeCloudBookTitle
import com.nexo.domain.text.warmCoverPaletteIndex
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
import com.nexo.ui.components.molecules.NexoChip
import com.nexo.ui.components.molecules.NexoSettingsIcon
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.pressScaleClickable
import com.nexo.ui.motion.rememberEntranceProgress
import com.nexo.ui.motion.staggeredEnter
import com.nexo.ui.theme.nexoColors
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.items as lazyRowItems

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
        val cleanTitle = sanitizeCloudBookTitle(book.title)
        NexoDialog(title = stringResource(R.string.download_confirm_title), body = if (author.isNullOrBlank()) stringResource(R.string.download_confirm_body_no_author, cleanTitle) else stringResource(R.string.download_confirm_body, cleanTitle, author), confirmText = stringResource(R.string.book_download), dismissText = stringResource(R.string.action_cancel), onConfirm = {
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
    val availableFormats = remember(books) { extractCloudBookFormats(books.map { it.format }) }
    var selectedFormat by remember { mutableStateOf<String?>(null) }
    val activeFormat = selectedFormat?.takeIf { it in availableFormats }
    val filteredBooks =
        remember(books, searchQuery, activeFormat) {
            val q = searchQuery.trim()
            books.filter { row ->
                val matchesFormat = activeFormat == null || normalizeCloudBookFormat(row.format) == activeFormat
                if (!matchesFormat) return@filter false
                if (q.isEmpty()) return@filter true
                val cleanTitle = sanitizeCloudBookTitle(row.title)
                cleanTitle.contains(q, ignoreCase = true) ||
                    row.title.contains(q, ignoreCase = true) ||
                    (row.author?.contains(q, ignoreCase = true) == true)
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
            DownloadableHeader(count = filteredBooks.size, onSeeAll = null)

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

            if (availableFormats.isNotEmpty()) {
                val allLabel = stringResource(R.string.library_filter_format_all)
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    item(key = "format_all") {
                        val isSelected = activeFormat == null
                        NexoChip(
                            label = allLabel,
                            selected = isSelected,
                            onClick = { selectedFormat = null },
                            contentDescription = stringResource(R.string.cloud_books_filter_format_cd, allLabel),
                            containerColor = if (isSelected) colors.accentOrange else colors.surfaceVariant,
                        )
                    }
                    lazyRowItems(availableFormats, key = { "format_$it" }) { format ->
                        val isSelected = activeFormat == format
                        NexoChip(
                            label = format,
                            selected = isSelected,
                            onClick = { selectedFormat = if (isSelected) null else format },
                            contentDescription = stringResource(R.string.cloud_books_filter_format_cd, format),
                            containerColor = if (isSelected) colors.accentOrange else colors.surfaceVariant,
                        )
                    }
                }
            }

            if (filteredBooks.isEmpty()) {
                NexoEmptyState(
                    icon = NexoIcons.Search,
                    title = stringResource(R.string.library_search_no_results),
                    subtitle =
                        stringResource(
                            if (activeFormat != null) {
                                R.string.cloud_books_filter_empty_subtitle
                            } else {
                                R.string.library_search_empty_subtitle
                            },
                        ),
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
    val displayTitle = remember(book.title) { sanitizeCloudBookTitle(book.title) }
    val formatLabel = remember(book.format) { normalizeCloudBookFormat(book.format) }
    Column(modifier = if (fillWidth) modifier.fillMaxWidth() else modifier.width(DownloadableCardWidth)) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .pressScaleClickable(shape = coverShape, onClick = onClick)
                    .semantics { role = Role.Button },
        ) {
            Box {
                RemoteBookCover(
                    coverUrl = book.coverUrl,
                    title = displayTitle,
                    author = book.author,
                    formatLabel = formatLabel,
                    compact = false,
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
                text = displayTitle,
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
        DownloadPill(isDownloading = isDownloading, onDownload = onDownload, onSheetSurface = fillWidth)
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
    val displayTitle = remember(book.title) { sanitizeCloudBookTitle(book.title) }
    val formatLabel = remember(book.format) { normalizeCloudBookFormat(book.format) }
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
                RemoteBookCover(
                    coverUrl = book.coverUrl,
                    title = displayTitle,
                    author = book.author,
                    formatLabel = formatLabel,
                    compact = true,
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
                        text = displayTitle,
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

/**
 * Renders the remote cover artwork when available, falling back to a warm
 * deterministic typographic mini-cover when the book has no cover or the
 * remote image fails to load.
 */
@Composable
private fun RemoteBookCover(
    coverUrl: String?,
    title: String,
    author: String?,
    formatLabel: String,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    var imageFailed by remember(coverUrl) { mutableStateOf(false) }
    Box(modifier = modifier) {
        WarmTypographicBookCover(
            title = title,
            author = author,
            formatLabel = formatLabel,
            compact = compact,
            modifier = Modifier.fillMaxSize(),
        )
        if (!coverUrl.isNullOrBlank() && !imageFailed) {
            CoverThumbnail(
                coverPath = coverUrl,
                contentDescription = stringResource(R.string.library_cover_content_description),
                onImageState = { state ->
                    if (state is AsyncImagePainter.State.Error) {
                        imageFailed = true
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private data class WarmCoverPalette(
    val top: Color,
    val bottom: Color,
    val accent: Color,
    val ink: Color,
)

private val WarmCoverPalettes =
    listOf(
        WarmCoverPalette(
            top = Color(0xFF5C2E24),
            bottom = Color(0xFF3E1D17),
            accent = Color(0xFFE8A87C),
            ink = Color(0xFFFDF6EE),
        ),
        WarmCoverPalette(
            top = Color(0xFF66451B),
            bottom = Color(0xFF422B0F),
            accent = Color(0xFFF5C469),
            ink = Color(0xFFFEF9EE),
        ),
        WarmCoverPalette(
            top = Color(0xFF29443A),
            bottom = Color(0xFF192C25),
            accent = Color(0xFFB8D4BE),
            ink = Color(0xFFF4F8F5),
        ),
        WarmCoverPalette(
            top = Color(0xFF572534),
            bottom = Color(0xFF381621),
            accent = Color(0xFFE6A8B8),
            ink = Color(0xFFFDF4F6),
        ),
        WarmCoverPalette(
            top = Color(0xFF4A3428),
            bottom = Color(0xFF2F2018),
            accent = Color(0xFFDEB895),
            ink = Color(0xFFFAF5EF),
        ),
        WarmCoverPalette(
            top = Color(0xFF2D3B4E),
            bottom = Color(0xFF1C2636),
            accent = Color(0xFFD9B68C),
            ink = Color(0xFFF5F7FA),
        ),
    )

/**
 * Deterministic warm clothbound mini-cover rendered when a cloud book has no
 * cover artwork, keyed by its sanitized title.
 */
@Composable
private fun WarmTypographicBookCover(
    title: String,
    author: String?,
    formatLabel: String,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette =
        remember(title) {
            WarmCoverPalettes[warmCoverPaletteIndex(title, WarmCoverPalettes.size)]
        }
    Box(
        modifier =
            modifier.background(
                Brush.verticalGradient(listOf(palette.top, palette.bottom)),
            ),
    ) {
        // Subtle clothbound spine edge on the start side.
        Box(
            modifier =
                Modifier
                    .fillMaxHeight()
                    .width(6.dp)
                    .background(Color.Black.copy(alpha = 0.2f)),
        )
        Box(
            modifier =
                Modifier
                    .fillMaxHeight()
                    .padding(start = 6.dp)
                    .width(1.dp)
                    .background(Color.White.copy(alpha = 0.14f)),
        )
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(
                        start = if (compact) 12.dp else 14.dp,
                        end = if (compact) 8.dp else 10.dp,
                        top = if (compact) 10.dp else 14.dp,
                        bottom = if (compact) 22.dp else 30.dp,
                    ),
            verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 7.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .width(if (compact) 16.dp else 20.dp)
                        .height(2.dp)
                        .clip(CircleShape)
                        .background(palette.accent.copy(alpha = 0.85f)),
            )
            Text(
                text = title,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.SemiBold,
                fontSize = if (compact) 11.sp else 13.sp,
                lineHeight = if (compact) 14.sp else 16.sp,
                color = palette.ink,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (!compact && !author.isNullOrBlank()) {
                Text(
                    text = author,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    color = palette.ink.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = formatLabel,
            style = MaterialTheme.typography.labelSmall,
            fontSize = if (compact) 8.sp else 9.sp,
            letterSpacing = 0.8.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.accent.copy(alpha = 0.85f),
            maxLines = 1,
            modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 8.dp, bottom = 8.dp),
        )
    }
}

/** Subtle bordered pill that crossfades into an inline spinner while the file comes down. */
@Composable
private fun DownloadPill(
    isDownloading: Boolean,
    onDownload: () -> Unit,
    onSheetSurface: Boolean = false,
) {
    val colors = nexoColors
    val shape = RoundedCornerShape(10.dp)
    val idleContainer = if (onSheetSurface) colors.surfaceVariant.copy(alpha = 0.5f) else colors.surface
    val container by animateColorAsState(
        targetValue = if (isDownloading) colors.surfaceVariant else idleContainer,
        animationSpec = tween(220),
        label = "downloadPill",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isDownloading) colors.accentOrange.copy(alpha = 0.4f) else colors.borderSubtle,
        animationSpec = tween(220),
        label = "downloadPillBorder",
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
                .height(36.dp)
                .background(container)
                .border(1.dp, borderColor, shape),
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
                    Icon(
                        imageVector = NexoIcons.CloudDownload,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = stringResource(R.string.book_download),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary,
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
