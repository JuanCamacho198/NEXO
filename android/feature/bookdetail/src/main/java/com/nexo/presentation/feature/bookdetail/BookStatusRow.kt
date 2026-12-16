package com.nexo.presentation.feature.bookdetail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.domain.model.ReadingStatus
import com.nexo.feature.bookdetail.R
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors

private val SegmentHeight = 40.dp

@Composable
internal fun BookStatusRow(
    manualStatus: ReadingStatus?,
    progressPercentage: Float,
    isFavorite: Boolean,
    onStatusChanged: (ReadingStatus?) -> Unit,
    onFavoriteChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    val state = statusSegmentState(manualStatus, progressPercentage)
    val shape = RoundedCornerShape(12.dp)
    val automaticLabel = stringResource(R.string.book_detail_status_automatic)
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .height(SegmentHeight)
                    .border(1.dp, colors.borderSubtle, shape),
        ) {
            StatusSegmentOrder.forEach { status ->
                val isSelected = status == state.selected
                val filled = isSelected && !state.automatic
                val outlined = isSelected && state.automatic
                Surface(
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(SegmentHeight)
                            .semantics {
                                role = Role.RadioButton
                                selected = isSelected
                                if (outlined) stateDescription = automaticLabel
                            }.clickable { onStatusChanged(statusAfterTap(manualStatus, status)) },
                    shape = shape,
                    color = if (filled) colors.accentOrange else Color.Transparent,
                    contentColor =
                        when {
                            filled -> colors.onAccentOrange
                            outlined -> colors.accentOrange
                            else -> colors.textSecondary
                        },
                    border = if (outlined) BorderStroke(1.5.dp, colors.accentOrange) else null,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = stringResource(status.labelRes()),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        IconButton(onClick = { onFavoriteChanged(!isFavorite) }, modifier = Modifier.size(SegmentHeight + 4.dp).width(SegmentHeight + 4.dp)) {
            Icon(
                imageVector = if (isFavorite) NexoIcons.Favorite else NexoIcons.FavoriteBorder,
                contentDescription =
                    stringResource(
                        if (isFavorite) R.string.book_detail_favorite_remove else R.string.book_detail_favorite_add,
                    ),
                tint = if (isFavorite) colors.accentOrange else colors.textSecondary,
            )
        }
    }
}

private fun ReadingStatus.labelRes(): Int =
    when (this) {
        ReadingStatus.TO_READ -> R.string.book_detail_status_to_read
        ReadingStatus.READING -> R.string.book_detail_status_reading
        ReadingStatus.COMPLETED -> R.string.book_detail_status_finished
    }
