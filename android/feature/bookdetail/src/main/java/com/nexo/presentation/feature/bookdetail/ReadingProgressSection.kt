package com.nexo.presentation.feature.bookdetail

import android.text.format.DateUtils
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexo.feature.bookdetail.R
import com.nexo.presentation.viewmodel.ProgressBlockState
import com.nexo.ui.components.atoms.NexoProgressBar
import com.nexo.ui.theme.NexoDimens
import com.nexo.ui.theme.nexoColors

private const val FillDurationMs = 900
private const val FillDelayMs = 250
private const val MinutesPerHour = 60L

@Composable
internal fun ReadingProgressSection(state: ProgressBlockState) {
    val colors = nexoColors
    when (state) {
        ProgressBlockState.NotStarted ->
            Text(
                text = stringResource(R.string.book_detail_not_started),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
            )
        is ProgressBlockState.Started -> StartedProgress(state)
    }
}

@Composable
private fun StartedProgress(state: ProgressBlockState.Started) {
    val colors = nexoColors
    var fillTarget by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state.percent) { fillTarget = (state.percent / 100f).coerceIn(0f, 1f) }
    val fill by animateFloatAsState(
        targetValue = fillTarget,
        animationSpec = tween(FillDurationMs, delayMillis = FillDelayMs, easing = FastOutSlowInEasing),
        label = "detailProgress",
    )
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.book_detail_progress_label),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.format_percent, (fill * 100).toInt()),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.accentOrange,
                    fontWeight = FontWeight.Bold,
                )
            }

            // NexoProgressBar, not M3's LinearProgressIndicator: the latter draws a
            // "stop" dot at the track's end, which read as a stray mark at 0-5%.
            NexoProgressBar(
                progress = fill,
                height = 8.dp,
                showPercentage = false,
                trackColor = colors.surfaceVariant,
                indicatorColor = colors.accentOrange,
                modifier = Modifier.fillMaxWidth(),
            )

            if (state.chapterCount != null) {
                ProgressLine(
                    if (state.chapter != null) {
                        stringResource(R.string.book_detail_chapter_x_of_y, state.chapter, state.chapterCount)
                    } else {
                        pluralStringResource(R.plurals.book_detail_chapters_total, state.chapterCount, state.chapterCount)
                    },
                )
            }
            if (state.page != null && state.totalPages != null) {
                ProgressLine(stringResource(R.string.book_detail_page_x_of_y, state.page, state.totalPages))
            }
            state.minutesRead?.let { ProgressLine(timeReadText(it)) }
            state.lastReadEpochMillis?.let { lastRead ->
                val relative =
                    remember(lastRead) {
                        DateUtils
                            .getRelativeTimeSpanString(lastRead, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                            .toString()
                    }
                ProgressLine(stringResource(R.string.book_detail_last_read, relative))
            }
        }
    }
}

@Composable
private fun timeReadText(minutes: Long): String =
    if (minutes < MinutesPerHour) {
        stringResource(R.string.book_detail_time_read_minutes, minutes.toInt())
    } else {
        stringResource(R.string.book_detail_time_read_hours, (minutes / MinutesPerHour).toInt(), (minutes % MinutesPerHour).toInt())
    }

@Composable
private fun ProgressLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = nexoColors.textSecondary,
    )
}
