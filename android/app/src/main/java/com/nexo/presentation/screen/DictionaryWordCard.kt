package com.nexo.presentation.screen

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.DictionaryWord
import com.nexo.ui.components.molecules.NexoCardSurface
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val CardShape = RoundedCornerShape(NexoDimens.cardCornerRadius)
private val BadgeShape = RoundedCornerShape(6.dp)
private val MetaIconSize = 14.dp
private val MenuIconSize = 20.dp

/**
 * Swipeable dictionary word card.
 *
 * Swiping end-to-start removes the word immediately and triggers the Undo snackbar via [onDelete].
 * The overflow menu exposes the same delete action (plus edit) for non-swipe and TalkBack users,
 * replacing the heavy per-row trash icon that invited accidental taps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DictionaryWordCard(
    word: DictionaryWord,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissState =
        rememberSwipeToDismissBoxState(
            confirmValueChange = { value ->
                if (value == SwipeToDismissBoxValue.EndToStart) {
                    onDelete()
                    true
                } else {
                    false
                }
            },
        )

    // `rememberSwipeToDismissBoxState` uses `rememberSaveable` keyed under `word.id` in LazyColumn:
    // when Undo restores the item, snap it back to Settled so it doesn't stay swiped off-screen.
    LaunchedEffect(word.id) {
        if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) {
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            val isSwiping = dismissState.targetValue == SwipeToDismissBoxValue.EndToStart
            val bgColor by animateColorAsState(
                targetValue =
                    if (isSwiping) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        Color.Transparent
                    },
                label = "dictionarySwipeBg",
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clip(CardShape)
                        .background(bgColor)
                        .padding(horizontal = NexoDimens.spacingMd),
                contentAlignment = Alignment.CenterEnd,
            ) {
                if (isSwiping || dismissState.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                    Icon(
                        imageVector = NexoIcons.Trash,
                        contentDescription = stringResource(R.string.dictionary_delete_confirm),
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(MenuIconSize),
                    )
                }
            }
        },
        content = {
            WordCardBody(
                word = word,
                onClick = onClick,
                onDelete = onDelete,
            )
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordCardBody(
    word: DictionaryWord,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = nexoColors
    var menuExpanded by remember { mutableStateOf(false) }

    NexoCardSurface(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick),
        contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(end = 4.dp),
            ) {
                WordHeadlineRow(word = word)

                Spacer(modifier = Modifier.height(6.dp))

                // Local val: `word.definition` lives in :core:model across a module boundary.
                val definitionText = word.definition
                if (!definitionText.isNullOrBlank()) {
                    Text(
                        text = definitionText.trim(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Surface(
                        shape = BadgeShape,
                        color = colors.surfaceVariant,
                    ) {
                        Text(
                            text = stringResource(R.string.dictionary_no_definition_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                WordMetadataRow(word = word)
            }

            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = NexoIcons.MoreVert,
                        contentDescription = stringResource(R.string.dictionary_word_options),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(MenuIconSize),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.dictionary_menu_edit)) },
                        leadingIcon = {
                            Icon(
                                imageVector = NexoIcons.Pencil,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onClick()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.dictionary_delete_confirm),
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = NexoIcons.Trash,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordHeadlineRow(word: DictionaryWord) {
    val colors = nexoColors
    val partOfSpeech = word.partOfSpeech?.trim().orEmpty()
    val phonetic = word.phonetic?.trim().orEmpty()

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = word.word,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (partOfSpeech.isNotEmpty()) {
            Surface(
                shape = BadgeShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = partOfSpeech,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        if (phonetic.isNotEmpty()) {
            Text(
                text = formatPhonetic(phonetic),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WordMetadataRow(word: DictionaryWord) {
    val colors = nexoColors
    val bookTitle = word.sourceBookTitle?.trim().orEmpty()
    val formattedDate = remember(word.addedAtEpochMillis) { formatWordDate(word.addedAtEpochMillis) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (bookTitle.isNotEmpty()) {
            Icon(
                imageVector = NexoIcons.Book,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(MetaIconSize),
            )
            Text(
                text = bookTitle,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = "·",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )
        }
        Text(
            text = formattedDate,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
            maxLines = 1,
        )
    }
}

internal fun formatPhonetic(raw: String): String {
    val trimmed = raw.trim()
    return if (trimmed.startsWith("/") && trimmed.endsWith("/") && trimmed.length > 1) {
        trimmed
    } else {
        "/$trimmed/"
    }
}

private fun formatWordDate(epochMillis: Long): String {
    val sdf = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
    return sdf.format(Date(epochMillis))
}
