package com.nexo.presentation.feature.highlights

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.model.AudiobookHighlightRange
import com.nexo.domain.model.Highlight
import com.nexo.domain.model.formatAudiobookTimestamp
import com.nexo.presentation.feature.highlights.components.NexoHighlightCard
import com.nexo.ui.components.atoms.DelayedSkeleton
import com.nexo.ui.components.atoms.NexoEmptyState
import com.nexo.ui.components.atoms.NexoSkeletonBox
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.rememberEntranceProgress
import com.nexo.ui.motion.staggeredEnter

internal enum class HighlightsListBody { LOADING, EMPTY, LIST }

internal fun highlightsListBody(
    isLoading: Boolean,
    isFilteredEmpty: Boolean,
): HighlightsListBody =
    when {
        isFilteredEmpty && isLoading -> HighlightsListBody.LOADING
        isFilteredEmpty -> HighlightsListBody.EMPTY
        else -> HighlightsListBody.LIST
    }

private val HighlightsEmptyHeight = 240.dp

@Composable
fun HighlightsListSection(
    uiState: com.nexo.presentation.viewmodel.HighlightsUiState,
    onCopyHighlight: (Highlight) -> Unit,
    onEditHighlightNote: (Highlight) -> Unit,
    onChangeHighlightColor: (Highlight) -> Unit,
    onViewInBook: (Highlight) -> Unit,
    onAddHighlightTag: (Highlight) -> Unit,
    onDeleteHighlight: (Highlight) -> Unit,
    onTagFilterChanged: (String?) -> Unit,
) {
    val bookMap =
        remember(uiState.books) {
            uiState.books.associate { it.id to it.title }
        }

    val entrance = rememberEntranceProgress(start = uiState.filteredHighlights.isNotEmpty())
    val body = highlightsListBody(uiState.isLoading, uiState.filteredHighlights.isEmpty())
    if (body == HighlightsListBody.LOADING) {
        DelayedSkeleton(
            placeholderHeight = HighlightsEmptyHeight,
            loadingDescription = stringResource(R.string.skeleton_loading_description),
            modifier = Modifier.padding(horizontal = HighlightsHorizontalInset),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(2) { NexoSkeletonBox(modifier = Modifier.fillMaxWidth().height((HighlightsEmptyHeight - 12.dp) / 2), radius = 16.dp) }
            }
        }
    } else if (body == HighlightsListBody.EMPTY) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = HighlightsHorizontalInset)
                    .height(HighlightsEmptyHeight),
            contentAlignment = Alignment.Center,
        ) {
            NexoEmptyState(
                icon = NexoIcons.Quote,
                title = stringResource(R.string.highlights_empty),
                subtitle = stringResource(R.string.highlights_empty_subtitle),
            )
        }
    } else {
        uiState.filteredHighlights.forEachIndexed { index, highlight ->
            val audioRange = AudiobookHighlightRange.decode(highlight.cfiRange)
            val timestampChip =
                audioRange?.let { range ->
                    stringResource(
                        com.nexo.feature.highlights.R.string.highlights_audiobook_chip,
                        range.trackIndex + 1,
                        formatAudiobookTimestamp(range.startMs),
                    )
                }
            NexoHighlightCard(
                modifier = Modifier.padding(horizontal = HighlightsHorizontalInset).staggeredEnter(entrance, index),
                content =
                    stripSurroundingQuotes(
                        highlight.textContent.replace("\\n", " ").replace("\n", " "),
                    ),
                accentColor = parseHighlightListColor(highlight.color),
                locationChip = timestampChip,
                note = highlight.note,
                tag = highlight.tag,
                attribution = bookMap[highlight.bookId],
                onClick = if (audioRange != null) ({ onViewInBook(highlight) }) else null,
                onCopyText = { onCopyHighlight(highlight) },
                onEditNote = { onEditHighlightNote(highlight) },
                onChangeColor = { onChangeHighlightColor(highlight) },
                onViewInBook = { onViewInBook(highlight) },
                onAddTag = { onAddHighlightTag(highlight) },
                onDelete = { onDeleteHighlight(highlight) },
                onTagClick = { tag -> onTagFilterChanged(tag) },
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
    Spacer(modifier = Modifier.height(16.dp))
}

@Composable
private fun parseHighlightListColor(hex: String): Color = resolveHighlightColorHex(hex) ?: MaterialTheme.colorScheme.primary

internal fun stripSurroundingQuotes(text: String): String = text.removeSurrounding("\"").removeSurrounding("'")

internal fun resolveHighlightColorHex(hex: String): Color? {
    val s = hex.trim().removePrefix("#")
    return when (s.length) {
        6 -> runCatching { Color(("FF" + s).toLong(16)) }.getOrNull()
        8 -> runCatching { Color(s.toLong(16)) }.getOrNull()
        else -> null
    }.takeIf { it?.alpha != 0f }
}
