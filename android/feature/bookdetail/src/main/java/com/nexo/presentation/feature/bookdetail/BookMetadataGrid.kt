package com.nexo.presentation.feature.bookdetail

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nexo.domain.model.Book
import com.nexo.feature.bookdetail.R
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors
import com.nexo.ui.util.formatPublishedDate
import com.nexo.ui.util.formatSizeMb
import com.nexo.ui.util.getPagesDisplayText
import com.nexo.ui.util.languageDisplayName

private data class DetailRow(
    val label: String,
    val value: String,
)

@Composable
internal fun BookMetadataGrid(book: Book) {
    val labels =
        listOf(
            stringResource(R.string.book_detail_meta_format),
            stringResource(R.string.book_detail_meta_language),
            stringResource(R.string.book_detail_meta_pages),
            stringResource(R.string.book_detail_meta_size),
            stringResource(R.string.book_detail_meta_publisher),
            stringResource(R.string.book_detail_meta_published),
        )
    val rows =
        remember(book, labels) {
            val values =
                listOf(
                    book.format.uppercase(),
                    languageDisplayName(book.language, ""),
                    getPagesDisplayText(book, ""),
                    formatSizeMb(book.filePath, ""),
                    book.publisher.orEmpty().trim(),
                    formatPublishedDate(book.publishedDate).orEmpty(),
                )
            labels.zip(values) { label, value -> DetailRow(label, value) }.filter { it.value.isNotBlank() }
        }
    if (rows.isEmpty()) return

    val colors = nexoColors
    val shape = RoundedCornerShape(NexoDimens.cardCornerRadius + 4.dp)
    Surface(
        modifier = Modifier.fillMaxWidth().border(1.dp, colors.borderSubtle, shape),
        shape = shape,
        color = colors.surface,
        contentColor = colors.textSecondary,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = row.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = row.value,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
