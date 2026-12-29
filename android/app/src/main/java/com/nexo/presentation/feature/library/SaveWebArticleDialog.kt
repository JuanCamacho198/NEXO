package com.nexo.presentation.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexo.R
import com.nexo.domain.webarticle.RssFeedEntry
import com.nexo.domain.webarticle.RssFeedErrorCode
import com.nexo.domain.webarticle.WebArticleErrorCode
import com.nexo.domain.webarticle.WebArticleUrlNormalizer
import com.nexo.presentation.viewmodel.LibraryViewModel
import com.nexo.presentation.viewmodel.library.RssFeedsUiState
import com.nexo.presentation.viewmodel.library.SaveWebArticleUiState
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

private enum class SaveArticleDialogTab {
    URL,
    RSS,
}

@Composable
fun SaveWebArticleDialogHost(libraryViewModel: LibraryViewModel) {
    val state by libraryViewModel.webArticleState.collectAsStateWithLifecycle()
    val rssState by libraryViewModel.rssFeedsHolder.state.collectAsStateWithLifecycle()
    if (state is SaveWebArticleUiState.Hidden) return

    SaveWebArticleDialog(
        state = state,
        rssState = rssState,
        onUrlChanged = libraryViewModel::onWebArticleUrlChanged,
        onIncludeImagesChanged = libraryViewModel::onWebArticleIncludeImagesChanged,
        onSave = libraryViewModel::submitSaveWebArticle,
        onFeedUrlChanged = libraryViewModel.rssFeedsHolder::onFeedUrlChanged,
        onSubscribeFeed = libraryViewModel.rssFeedsHolder::subscribe,
        onSelectFeed = libraryViewModel.rssFeedsHolder::selectFeed,
        onRefreshFeed = libraryViewModel.rssFeedsHolder::refreshSelectedFeed,
        onUnsubscribeFeed = libraryViewModel.rssFeedsHolder::unsubscribe,
        onSaveFeedEntry = { entryUrl, includeImages ->
            libraryViewModel.rssFeedsHolder.saveEntry(entryUrl, includeImages)
        },
        onOpenRssTab = libraryViewModel.rssFeedsHolder::ensureSelectedFeedLoaded,
        onDismiss = libraryViewModel::dismissSaveWebArticleDialog,
    )
}

@Suppress("LongParameterList")
@Composable
fun SaveWebArticleDialog(
    state: SaveWebArticleUiState,
    rssState: RssFeedsUiState = RssFeedsUiState(),
    onUrlChanged: (String) -> Unit,
    onIncludeImagesChanged: (Boolean) -> Unit,
    onSave: () -> Unit,
    onFeedUrlChanged: (String) -> Unit = {},
    onSubscribeFeed: () -> Unit = {},
    onSelectFeed: (String) -> Unit = {},
    onRefreshFeed: () -> Unit = {},
    onUnsubscribeFeed: (String) -> Unit = {},
    onSaveFeedEntry: (String, Boolean) -> Unit = { _, _ -> },
    onOpenRssTab: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    var activeTab by remember { mutableStateOf(SaveArticleDialogTab.URL) }
    val includeImages =
        when (state) {
            is SaveWebArticleUiState.Editing -> state.includeImages
            is SaveWebArticleUiState.Saving -> state.includeImages
            SaveWebArticleUiState.Hidden -> true
        }

    LaunchedEffect(activeTab) {
        if (activeTab == SaveArticleDialogTab.RSS) {
            onOpenRssTab()
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(DialogShape)
                    .background(colors.surface)
                    .border(1.dp, colors.borderSubtle, DialogShape)
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = NexoIcons.Language,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.web_article_dialog_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.web_article_dialog_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(14.dp))
            DialogModeSwitcher(
                activeTab = activeTab,
                onTabSelected = { activeTab = it },
            )
            Spacer(modifier = Modifier.height(16.dp))

            when (activeTab) {
                SaveArticleDialogTab.URL ->
                    SaveWebArticleUrlTab(
                        state = state,
                        includeImages = includeImages,
                        onUrlChanged = onUrlChanged,
                        onIncludeImagesChanged = onIncludeImagesChanged,
                        onSave = onSave,
                        onDismiss = onDismiss,
                    )
                SaveArticleDialogTab.RSS ->
                    SaveWebArticleRssTab(
                        rssState = rssState,
                        includeImages = includeImages,
                        onFeedUrlChanged = onFeedUrlChanged,
                        onSubscribeFeed = onSubscribeFeed,
                        onSelectFeed = onSelectFeed,
                        onRefreshFeed = onRefreshFeed,
                        onUnsubscribeFeed = onUnsubscribeFeed,
                        onSaveFeedEntry = { entryUrl -> onSaveFeedEntry(entryUrl, includeImages) },
                        onDismiss = onDismiss,
                    )
            }
        }
    }
}

@Composable
private fun DialogModeSwitcher(
    activeTab: SaveArticleDialogTab,
    onTabSelected: (SaveArticleDialogTab) -> Unit,
) {
    val colors = nexoColors
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.surfaceVariant)
                .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ModeTabButton(
            label = stringResource(R.string.web_article_tab_url),
            selected = activeTab == SaveArticleDialogTab.URL,
            onClick = { onTabSelected(SaveArticleDialogTab.URL) },
            modifier = Modifier.weight(1f),
        )
        ModeTabButton(
            label = stringResource(R.string.web_article_tab_rss),
            selected = activeTab == SaveArticleDialogTab.RSS,
            onClick = { onTabSelected(SaveArticleDialogTab.RSS) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ModeTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(10.dp))
                .background(if (selected) colors.surface else colors.surfaceVariant)
                .clickable(onClick = onClick)
                .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) colors.textPrimary else colors.textSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun SaveWebArticleUrlTab(
    state: SaveWebArticleUiState,
    includeImages: Boolean,
    onUrlChanged: (String) -> Unit,
    onIncludeImagesChanged: (Boolean) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val isSaving = state is SaveWebArticleUiState.Saving
    val url =
        when (state) {
            is SaveWebArticleUiState.Editing -> state.url
            is SaveWebArticleUiState.Saving -> state.url
            SaveWebArticleUiState.Hidden -> ""
        }
    val errorCode = (state as? SaveWebArticleUiState.Editing)?.errorCode
    val errorMessage = errorCode?.let { webArticleErrorMessage(it) }
    val canSubmit = !isSaving && url.isNotBlank() && WebArticleUrlNormalizer.isValidInput(url)

    NexoTextField(
        value = url,
        onValueChange = onUrlChanged,
        label = stringResource(R.string.web_article_url_label),
        placeholder = stringResource(R.string.web_article_url_placeholder),
        errorMessage = errorMessage,
        leadingIcon = NexoIcons.Language,
        singleLine = true,
        enabled = !isSaving,
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
        keyboardActions =
            KeyboardActions(
                onDone = {
                    if (canSubmit) onSave()
                },
            ),
    )
    Spacer(modifier = Modifier.height(14.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = stringResource(R.string.web_article_include_images_label),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            Text(
                text = stringResource(R.string.web_article_include_images_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
        }
        Switch(
            checked = includeImages,
            onCheckedChange = onIncludeImagesChanged,
            enabled = !isSaving,
        )
    }
    if (isSaving) {
        Spacer(modifier = Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.web_article_saving_status),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
        }
    }
    Spacer(modifier = Modifier.height(22.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = onDismiss,
            modifier = Modifier.weight(1f).height(DialogButtonHeight),
            shape = DialogButtonShape,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceVariant,
                    contentColor = colors.textPrimary,
                ),
            elevation = null,
        ) {
            Text(
                text = stringResource(R.string.action_cancel),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        Button(
            onClick = onSave,
            enabled = canSubmit,
            modifier = Modifier.weight(1f).height(DialogButtonHeight),
            shape = DialogButtonShape,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
        ) {
            Text(
                text = stringResource(R.string.web_article_save_action),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SaveWebArticleRssTab(
    rssState: RssFeedsUiState,
    includeImages: Boolean,
    onFeedUrlChanged: (String) -> Unit,
    onSubscribeFeed: () -> Unit,
    onSelectFeed: (String) -> Unit,
    onRefreshFeed: () -> Unit,
    onUnsubscribeFeed: (String) -> Unit,
    onSaveFeedEntry: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val feedError = rssState.feedErrorCode?.let { rssFeedErrorMessage(it) }
    val saveError = rssState.saveErrorCode?.let { webArticleErrorMessage(it) }
    val canSubscribe =
        !rssState.isSubscribing &&
            rssState.feedUrlInput.isNotBlank() &&
            WebArticleUrlNormalizer.isValidInput(rssState.feedUrlInput)

    NexoTextField(
        value = rssState.feedUrlInput,
        onValueChange = onFeedUrlChanged,
        label = stringResource(R.string.rss_feed_url_label),
        placeholder = stringResource(R.string.rss_feed_url_placeholder),
        errorMessage = feedError,
        leadingIcon = NexoIcons.Language,
        singleLine = true,
        enabled = !rssState.isSubscribing,
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
        keyboardActions =
            KeyboardActions(
                onDone = {
                    if (canSubscribe) onSubscribeFeed()
                },
            ),
    )
    Spacer(modifier = Modifier.height(10.dp))
    Button(
        onClick = onSubscribeFeed,
        enabled = canSubscribe,
        modifier = Modifier.fillMaxWidth().height(42.dp),
        shape = DialogButtonShape,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
    ) {
        if (rssState.isSubscribing) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = stringResource(R.string.rss_feed_subscribe_action),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }

    if (saveError != null) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = saveError,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    Spacer(modifier = Modifier.height(12.dp))
    if (rssState.subscriptions.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(R.string.rss_feed_empty_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.rss_feed_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rssState.subscriptions.forEach { sub ->
                    val selected = sub.feedUrl == rssState.selectedFeedUrl
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectFeed(sub.feedUrl) },
                        label = {
                            Text(
                                text = sub.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        colors =
                            FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accentOrange,
                                selectedLabelColor = colors.onAccentOrange,
                            ),
                    )
                }
            }
            val selectedUrl = rssState.selectedFeedUrl
            if (selectedUrl != null) {
                IconButton(onClick = onRefreshFeed, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = NexoIcons.Sync,
                        contentDescription = stringResource(R.string.rss_feed_refresh_content_description),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = { onUnsubscribeFeed(selectedUrl) }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = NexoIcons.Trash,
                        contentDescription = stringResource(R.string.rss_feed_unsubscribe_content_description),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        HorizontalDivider(color = colors.borderSubtle, modifier = Modifier.padding(vertical = 8.dp))
        RssEntriesSection(
            rssState = rssState,
            includeImages = includeImages,
            onSaveFeedEntry = onSaveFeedEntry,
        )
    }

    Spacer(modifier = Modifier.height(14.dp))
    Button(
        onClick = onDismiss,
        modifier = Modifier.fillMaxWidth().height(DialogButtonHeight),
        shape = DialogButtonShape,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = colors.surfaceVariant,
                contentColor = colors.textPrimary,
            ),
        elevation = null,
    ) {
        Text(
            text = stringResource(R.string.action_cancel),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun RssEntriesSection(
    rssState: RssFeedsUiState,
    includeImages: Boolean,
    onSaveFeedEntry: (String) -> Unit,
) {
    val colors = nexoColors
    when {
        rssState.isLoadingEntries -> {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.rss_feed_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        }
        rssState.entries.isEmpty() -> {
            Text(
                text = stringResource(R.string.rss_feed_no_entries),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
            )
        }
        else -> {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rssState.entries, key = { it.url }) { entry ->
                    RssEntryRow(
                        entry = entry,
                        isSavingThis = rssState.savingEntryUrl == entry.url,
                        isAnySaving = rssState.savingEntryUrl != null,
                        onSave = {
                            if (includeImages || !includeImages) {
                                onSaveFeedEntry(entry.url)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RssEntryRow(
    entry: RssFeedEntry,
    isSavingThis: Boolean,
    isAnySaving: Boolean,
    onSave: () -> Unit,
) {
    val colors = nexoColors
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceVariant.copy(alpha = 0.55f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta =
                listOfNotNull(
                    entry.author?.takeIf { it.isNotBlank() },
                    entry.publishedAt?.takeIf { it.isNotBlank() }?.take(16),
                ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            entry.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isSavingThis) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
            )
        } else {
            TextButton(
                onClick = onSave,
                enabled = !isAnySaving,
            ) {
                Text(
                    text = stringResource(R.string.web_article_save_action),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun webArticleErrorMessage(code: WebArticleErrorCode): String =
    stringResource(
        when (code) {
            WebArticleErrorCode.INVALID_URL -> R.string.web_article_error_invalid_url
            WebArticleErrorCode.BLOCKED_ADDRESS -> R.string.web_article_error_blocked_address
            WebArticleErrorCode.NETWORK -> R.string.web_article_error_network
            WebArticleErrorCode.NOT_HTML -> R.string.web_article_error_not_html
            WebArticleErrorCode.TOO_LARGE -> R.string.web_article_error_too_large
            WebArticleErrorCode.NO_READABLE_CONTENT -> R.string.web_article_error_no_content
            WebArticleErrorCode.ALREADY_SAVED -> R.string.web_article_error_already_saved
            WebArticleErrorCode.IMPORT_FAILED -> R.string.web_article_error_import_failed
            WebArticleErrorCode.ANONYMOUS_USER -> R.string.web_article_error_sign_in_required
        },
    )

@Composable
internal fun rssFeedErrorMessage(code: RssFeedErrorCode): String =
    stringResource(
        when (code) {
            RssFeedErrorCode.INVALID_URL -> R.string.rss_feed_error_invalid_url
            RssFeedErrorCode.BLOCKED_ADDRESS -> R.string.rss_feed_error_blocked_address
            RssFeedErrorCode.TOO_LARGE -> R.string.rss_feed_error_too_large
            RssFeedErrorCode.PARSE_ERROR -> R.string.rss_feed_error_parse
            RssFeedErrorCode.NETWORK -> R.string.rss_feed_error_network
        },
    )

private val DialogShape = RoundedCornerShape(28.dp)
private val DialogButtonShape = RoundedCornerShape(14.dp)
private val DialogButtonHeight = 48.dp
