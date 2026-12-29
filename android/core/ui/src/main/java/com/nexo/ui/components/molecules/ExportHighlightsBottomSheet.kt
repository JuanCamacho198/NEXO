package com.nexo.ui.components.molecules

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nexo.domain.model.ExportableBookHighlights
import com.nexo.domain.model.HighlightColor
import com.nexo.domain.model.HighlightExportFormat
import com.nexo.domain.model.HighlightExportLabels
import com.nexo.domain.model.HighlightExportOptions
import com.nexo.domain.model.HighlightExporter
import com.nexo.ui.R
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

@Immutable
data class ExportBookChoice(
    val id: String,
    val title: String,
    val highlightCount: Int,
)

@Immutable
data class ExportSheetColors(
    val container: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val outline: Color,
    val accent: Color,
    val chipSelectedContainer: Color,
    val useCustomButtonAccent: Boolean = false,
) {
    companion object {
        @Composable
        fun default(): ExportSheetColors {
            val colors = nexoColors
            return ExportSheetColors(
                container = colors.surface,
                textPrimary = colors.textPrimary,
                textSecondary = colors.textSecondary,
                outline = colors.borderSubtle,
                accent = colors.primary,
                chipSelectedContainer = colors.primary.copy(alpha = 0.14f),
                useCustomButtonAccent = false,
            )
        }
    }
}

/**
 * Resolves localized display names for [HighlightColor] from `:core:ui` strings.
 */
@Composable
fun rememberExportColorLabels(): Map<HighlightColor, String> {
    val yellow = stringResource(R.string.export_highlights_color_yellow)
    val green = stringResource(R.string.export_highlights_color_green)
    val blue = stringResource(R.string.export_highlights_color_blue)
    val orange = stringResource(R.string.export_highlights_color_orange)
    val red = stringResource(R.string.export_highlights_color_red)
    return remember(yellow, green, blue, orange, red) {
        mapOf(
            HighlightColor.YELLOW to yellow,
            HighlightColor.GREEN to green,
            HighlightColor.BLUE to blue,
            HighlightColor.ORANGE to orange,
            HighlightColor.RED to red,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportHighlightsBottomSheet(
    books: List<ExportableBookHighlights>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    colors: ExportSheetColors = ExportSheetColors.default(),
    sheetShape: Shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    dragHandle: (@Composable () -> Unit)? = null,
    bookChoices: List<ExportBookChoice> = emptyList(),
    selectedBookId: String? = null,
    onSelectedBookIdChange: ((String?) -> Unit)? = null,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var options by remember { mutableStateOf(HighlightExportOptions()) }

    val nonEmptyBooks = remember(books) { books.filter { it.highlights.isNotEmpty() } }
    val totalHighlights = remember(nonEmptyBooks) { nonEmptyBooks.sumOf { it.highlights.size } }

    // Resolve all strings in composition so click/result callbacks never call context.getString.
    val exportTitle = stringResource(R.string.export_highlights_default_title)
    val noteLabel = stringResource(R.string.export_highlights_note_label)
    val sourceLabel = stringResource(R.string.export_highlights_source_label)
    val defaultFileName = stringResource(R.string.export_highlights_default_filename)
    val copiedMessage = stringResource(R.string.export_highlights_copied)
    val savedMessage = stringResource(R.string.export_highlights_saved)
    val errorMessage = stringResource(R.string.export_highlights_error)
    val emptyMessage = stringResource(R.string.export_highlights_empty)

    val highlightCountText =
        pluralStringResource(R.plurals.export_highlights_count, totalHighlights, totalHighlights)
    val bookCountText =
        pluralStringResource(R.plurals.export_highlights_book_count, nonEmptyBooks.size, nonEmptyBooks.size)

    val summarySubtitle =
        when {
            totalHighlights == 0 -> emptyMessage
            nonEmptyBooks.size == 1 -> "${nonEmptyBooks.first().bookTitle} · $highlightCountText"
            else -> "$highlightCountText · $bookCountText"
        }

    val oneHighlightLabel = pluralStringResource(R.plurals.export_highlights_count, 1, 1)
    val oneBookLabel = pluralStringResource(R.plurals.export_highlights_book_count, 1, 1)
    val highlightPluralTemplate = pluralStringResource(R.plurals.export_highlights_count, 2, 2)
    val bookPluralTemplate = pluralStringResource(R.plurals.export_highlights_book_count, 2, 2)

    val labels =
        remember(
            exportTitle,
            noteLabel,
            sourceLabel,
            oneHighlightLabel,
            oneBookLabel,
            highlightPluralTemplate,
            bookPluralTemplate,
        ) {
            HighlightExportLabels(
                exportTitle = exportTitle,
                noteLabel = noteLabel,
                sourceLabel = sourceLabel,
                highlightCountLabel = { count ->
                    if (count == 1) oneHighlightLabel else highlightPluralTemplate.replaceFirst("2", count.toString())
                },
                bookCountLabel = { count ->
                    if (count == 1) oneBookLabel else bookPluralTemplate.replaceFirst("2", count.toString())
                },
            )
        }

    val formattedContent =
        remember(nonEmptyBooks, options, labels) {
            HighlightExporter.format(
                books = nonEmptyBooks,
                options = options,
                labels = labels,
            )
        }

    val suggestedName =
        remember(nonEmptyBooks, options.format, defaultFileName) {
            HighlightExporter.suggestedFileName(
                books = nonEmptyBooks,
                format = options.format,
                defaultBaseName = defaultFileName,
            )
        }

    val saveMarkdownLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument(HighlightExportFormat.MARKDOWN.mimeType),
        ) { uri ->
            if (uri != null) {
                val ok = HighlightExportHelper.writeToUri(context, uri, formattedContent)
                Toast.makeText(context, if (ok) savedMessage else errorMessage, Toast.LENGTH_SHORT).show()
                if (ok) onDismiss()
            }
        }

    val savePlainTextLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument(HighlightExportFormat.PLAIN_TEXT.mimeType),
        ) { uri ->
            if (uri != null) {
                val ok = HighlightExportHelper.writeToUri(context, uri, formattedContent)
                Toast.makeText(context, if (ok) savedMessage else errorMessage, Toast.LENGTH_SHORT).show()
                if (ok) onDismiss()
            }
        }

    val containerColor = colors.container
    val textPrimary = colors.textPrimary
    val textSecondary = colors.textSecondary
    val outlineColor = colors.outline
    val accentColor = colors.accent
    val chipContainerSelected = colors.chipSelectedContainer

    val canExport = formattedContent.isNotBlank()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = containerColor,
        shape = sheetShape,
        dragHandle = dragHandle,
    ) {
        Column(
            modifier =
                modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.export_highlights_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary,
                )
                Text(
                    text = summarySubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (bookChoices.isNotEmpty() && onSelectedBookIdChange != null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.export_highlights_book_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = textSecondary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = selectedBookId == null,
                            onClick = { onSelectedBookIdChange(null) },
                            label = {
                                Text(
                                    text = stringResource(R.string.export_highlights_all_books),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            colors =
                                FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = chipContainerSelected,
                                    selectedLabelColor = accentColor,
                                    labelColor = textPrimary,
                                ),
                        )
                        bookChoices.forEach { choice ->
                            FilterChip(
                                selected = selectedBookId == choice.id,
                                onClick = { onSelectedBookIdChange(choice.id) },
                                label = {
                                    Text(
                                        text = "${choice.title} (${choice.highlightCount})",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                colors =
                                    FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = chipContainerSelected,
                                        selectedLabelColor = accentColor,
                                        labelColor = textPrimary,
                                    ),
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.export_highlights_format_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FormatChip(
                        label = stringResource(R.string.export_highlights_format_markdown),
                        selected = options.format == HighlightExportFormat.MARKDOWN,
                        onClick = { options = options.copy(format = HighlightExportFormat.MARKDOWN) },
                        selectedContainerColor = chipContainerSelected,
                        accentColor = accentColor,
                        textPrimary = textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    FormatChip(
                        label = stringResource(R.string.export_highlights_format_plain_text),
                        selected = options.format == HighlightExportFormat.PLAIN_TEXT,
                        onClick = { options = options.copy(format = HighlightExportFormat.PLAIN_TEXT) },
                        selectedContainerColor = chipContainerSelected,
                        accentColor = accentColor,
                        textPrimary = textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            HorizontalDivider(color = outlineColor)

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ExportToggleRow(
                    label = stringResource(R.string.export_highlights_include_notes),
                    checked = options.includeNotes,
                    onCheckedChange = { options = options.copy(includeNotes = it) },
                    textPrimary = textPrimary,
                )
                ExportToggleRow(
                    label = stringResource(R.string.export_highlights_include_colors),
                    checked = options.includeColors,
                    onCheckedChange = { options = options.copy(includeColors = it) },
                    textPrimary = textPrimary,
                )
                ExportToggleRow(
                    label = stringResource(R.string.export_highlights_include_tags),
                    checked = options.includeTags,
                    onCheckedChange = { options = options.copy(includeTags = it) },
                    textPrimary = textPrimary,
                )
            }

            HorizontalDivider(color = outlineColor)

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        val ok =
                            HighlightExportHelper.shareExport(
                                context = context,
                                content = formattedContent,
                                fileName = suggestedName,
                                format = options.format,
                            )
                        if (!ok) {
                            Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show()
                        } else {
                            onDismiss()
                        }
                    },
                    enabled = canExport,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors =
                        if (colors.useCustomButtonAccent) {
                            ButtonDefaults.buttonColors(containerColor = accentColor)
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                ) {
                    Icon(
                        imageVector = NexoIcons.Share,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp).size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.export_highlights_action_share),
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            when (options.format) {
                                HighlightExportFormat.MARKDOWN -> saveMarkdownLauncher.launch(suggestedName)
                                HighlightExportFormat.PLAIN_TEXT -> savePlainTextLauncher.launch(suggestedName)
                            }
                        },
                        enabled = canExport,
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(
                            imageVector = NexoIcons.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp).size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.export_highlights_action_save),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    OutlinedButton(
                        onClick = {
                            val ok =
                                HighlightExportHelper.copyToClipboard(
                                    context = context,
                                    label = exportTitle,
                                    content = formattedContent,
                                )
                            Toast.makeText(context, if (ok) copiedMessage else errorMessage, Toast.LENGTH_SHORT).show()
                            if (ok) onDismiss()
                        },
                        enabled = canExport,
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(
                            imageVector = NexoIcons.Copy,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp).size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.export_highlights_action_copy),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun FormatChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    selectedContainerColor: Color,
    accentColor: Color,
    textPrimary: Color,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier,
        colors =
            FilterChipDefaults.filterChipColors(
                selectedContainerColor = selectedContainerColor,
                selectedLabelColor = accentColor,
                labelColor = textPrimary,
            ),
    )
}

@Composable
private fun ExportToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    textPrimary: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = textPrimary,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}
