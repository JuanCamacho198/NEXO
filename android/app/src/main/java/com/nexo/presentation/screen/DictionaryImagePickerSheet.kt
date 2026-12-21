package com.nexo.presentation.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nexo.R
import com.nexo.domain.dictionary.DictionaryImageCandidate
import com.nexo.presentation.viewmodel.ImagePickerState
import com.nexo.presentation.viewmodel.LookupStatus
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.components.atoms.NexoTextField
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

private val MnemonicImageShape = RoundedCornerShape(12.dp)
private val ThumbnailShape = RoundedCornerShape(10.dp)

/**
 * Reusable rounded visual mnemonic image with optional Wikimedia attribution caption.
 */
@Composable
internal fun WordMnemonicImage(
    wordText: String,
    imageUrl: String,
    imageAttribution: String?,
    modifier: Modifier = Modifier,
    imageHeight: Dp = 140.dp,
) {
    val colors = nexoColors
    val attribution = imageAttribution?.trim().orEmpty()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            shape = MnemonicImageShape,
            color = colors.surfaceVariant,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(imageHeight),
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = stringResource(R.string.dictionary_image_content_description, wordText),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (attribution.isNotEmpty()) {
            Text(
                text = attribution,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Reusable 3-column thumbnail grid for Wikimedia image candidates (up to 6).
 */
@Composable
internal fun WikimediaThumbnailGrid(
    candidates: List<DictionaryImageCandidate>,
    selectedUrl: String?,
    enabled: Boolean,
    onSelect: (DictionaryImageCandidate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val rows = candidates.take(6).chunked(3)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { candidate ->
                    val isSelected = selectedUrl == candidate.url
                    Surface(
                        shape = ThumbnailShape,
                        color = colors.surfaceVariant,
                        border =
                            if (isSelected) {
                                BorderStroke(2.dp, colors.primary)
                            } else {
                                BorderStroke(1.dp, colors.borderSubtle)
                            },
                        modifier =
                            Modifier
                                .weight(1f)
                                .aspectRatio(1.25f)
                                .clip(ThumbnailShape)
                                .clickable(enabled = enabled) { onSelect(candidate) },
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            AsyncImage(
                                model = candidate.thumbnailUrl.ifBlank { candidate.url },
                                contentDescription = candidate.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (isSelected) {
                                Box(
                                    modifier =
                                        Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(6.dp)
                                            .size(22.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(colors.primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = NexoIcons.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                repeat(3 - rowItems.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Modal bottom sheet for picking a Wikimedia thumbnail, entering a custom HTTPS image URL,
 * or removing the current visual mnemonic from a dictionary word.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DictionaryImagePickerSheet(
    pickerState: ImagePickerState,
    onSelectCandidate: (DictionaryImageCandidate) -> Unit,
    onCustomUrlChange: (String) -> Unit,
    onApplyCustomUrl: () -> Unit,
    onRemoveImage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = nexoColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = { if (!pickerState.isSaving) onDismiss() },
        sheetState = sheetState,
        containerColor = colors.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding(),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.dictionary_image_picker_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = pickerState.word.word,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    enabled = !pickerState.isSaving,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = NexoIcons.Close,
                        contentDescription = stringResource(R.string.dictionary_close_editor),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            HorizontalDivider(color = colors.borderSubtle)

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (val status = pickerState.searchStatus) {
                    LookupStatus.Idle -> Unit
                    LookupStatus.Loading -> {
                        LookupLoadingRow(label = stringResource(R.string.dictionary_image_search_loading))
                    }
                    is LookupStatus.Error -> {
                        Text(
                            text = status.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    is LookupStatus.Success -> {
                        if (status.data.isEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.dictionary_image_search_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary,
                                )
                            }
                        } else {
                            WikimediaThumbnailGrid(
                                candidates = status.data,
                                selectedUrl = pickerState.word.imageUrl,
                                enabled = !pickerState.isSaving,
                                onSelect = onSelectCandidate,
                            )
                        }
                    }
                }

                HorizontalDivider(color = colors.borderSubtle)

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NexoTextField(
                        value = pickerState.customUrlInput,
                        onValueChange = onCustomUrlChange,
                        label = stringResource(R.string.dictionary_image_custom_url_label),
                        placeholder = stringResource(R.string.dictionary_image_custom_url_hint),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onApplyCustomUrl() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    pickerState.customUrlError?.let { errorMsg ->
                        Text(
                            text = errorMsg,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!pickerState.word.imageUrl.isNullOrBlank()) {
                            NexoButton(
                                onClick = onRemoveImage,
                                variant = NexoButtonVariant.OUTLINED,
                                enabled = !pickerState.isSaving,
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Icon(
                                    imageVector = NexoIcons.Trash,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.dictionary_image_remove))
                            }
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        NexoButton(
                            onClick = onApplyCustomUrl,
                            variant = NexoButtonVariant.FILLED,
                            enabled = pickerState.customUrlInput.isNotBlank() && !pickerState.isSaving,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        ) {
                            if (pickerState.isSaving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(
                                text = stringResource(R.string.dictionary_image_apply_url),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}
