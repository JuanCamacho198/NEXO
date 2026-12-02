package com.nexo.presentation.feature.streak

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nexo.R
import com.nexo.domain.streak.ReadingStreak
import com.nexo.domain.streak.StreakStatus
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.nexoColors
import java.time.LocalDate
import java.time.format.TextStyle

/**
 * What the flame opens: the run, what today still asks for, the last seven
 * days, the best run and the goal a day must reach. Statistics is one tap away
 * instead of the flame jumping straight there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreakSheet(
    streak: ReadingStreak,
    onOpenStatistics: () -> Unit,
    onDismiss: () -> Unit,
    today: LocalDate = LocalDate.now(),
) {
    val colors = nexoColors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val done = streak.status == StreakStatus.DONE_TODAY
            Text(
                text = stringResource(R.string.streak_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textSecondary,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Icon(
                imageVector = NexoIcons.Flame,
                contentDescription = null,
                tint = if (done) colors.streak else colors.textSecondary,
                modifier = Modifier.size(56.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = pluralStringResource(R.plurals.streak_sheet_days, streak.days, streak.days),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = colors.textPrimary,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text =
                    when (streak.status) {
                        StreakStatus.DONE_TODAY -> stringResource(R.string.streak_sheet_done)
                        StreakStatus.AT_RISK -> stringResource(R.string.streak_sheet_at_risk, streak.minutesLeftToday)
                        StreakStatus.NONE -> stringResource(R.string.streak_sheet_none, streak.minutesLeftToday)
                    },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(24.dp))
            RecentDays(recentDays = streak.recentDays, today = today)
            Spacer(modifier = Modifier.height(24.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCell(
                    label = stringResource(R.string.streak_sheet_best),
                    value = pluralStringResource(R.plurals.streak_sheet_days, streak.best, streak.best),
                    modifier = Modifier.weight(1f),
                )
                StatCell(
                    label = stringResource(R.string.streak_sheet_goal),
                    value = stringResource(R.string.streak_sheet_minutes, streak.goalMinutes),
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(24.dp))
            NexoButton(
                text = stringResource(R.string.streak_sheet_open_statistics),
                onClick = onOpenStatistics,
                variant = NexoButtonVariant.TONAL,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun RecentDays(
    recentDays: List<Boolean>,
    today: LocalDate,
) {
    val colors = nexoColors
    // Observable, so the day names follow a change of system language.
    val locale = LocalConfiguration.current.locales[0]
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.streak_sheet_week),
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            recentDays.forEachIndexed { index, met ->
                val day = today.minusDays((recentDays.size - 1 - index).toLong())
                val name = day.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
                val label =
                    if (met) {
                        stringResource(R.string.streak_sheet_day_met, name)
                    } else {
                        stringResource(R.string.streak_sheet_day_missed, name)
                    }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = label },
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(32.dp)
                                .background(if (met) colors.streak else colors.surfaceVariant, CircleShape)
                                .then(if (day == today && !met) Modifier.border(1.5.dp, colors.streak, CircleShape) else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (met) {
                            Icon(
                                imageVector = NexoIcons.Flame,
                                contentDescription = null,
                                tint = colors.surface,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = day.dayOfWeek.getDisplayName(TextStyle.NARROW, locale),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (day == today) colors.textPrimary else colors.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = nexoColors
    Column(
        modifier =
            modifier
                .background(colors.surfaceVariant, RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = colors.textPrimary)
    }
}
