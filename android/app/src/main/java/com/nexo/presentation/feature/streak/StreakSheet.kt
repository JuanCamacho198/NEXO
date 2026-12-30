package com.nexo.presentation.feature.streak

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import com.nexo.R
import com.nexo.data.session.StreakCelebrationPreferences
import com.nexo.domain.streak.ReadingStreak
import com.nexo.domain.streak.StreakStatus
import com.nexo.ui.audio.LocalUiSoundPlayer
import com.nexo.ui.audio.UiSound
import com.nexo.ui.components.atoms.NexoButton
import com.nexo.ui.components.atoms.NexoButtonVariant
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.areAnimationsEnabled
import com.nexo.ui.motion.pressScaleClickable
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.theme.nexoColors
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.TextStyle

private val RingSize = 112.dp
private val DayMarkerSize = 32.dp
private val MissedMarkerSize = 20.dp
private val ButtonMinHeight = 52.dp

/**
 * What the flame opens: today's progress, the run, the last seven days, the
 * best run and the goal, then a way to start reading. [currentBookTitle] null
 * means there is no book to resume, so the main action sends the reader to
 * the library.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreakSheet(
    streak: ReadingStreak,
    userId: String,
    currentBookTitle: String?,
    onOpenStatistics: () -> Unit,
    onOpenGoal: () -> Unit,
    onPrimaryAction: () -> Unit,
    onDismiss: () -> Unit,
    today: LocalDate = LocalDate.now(),
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val uiSoundPlayer = LocalUiSoundPlayer.current
    val preferences = remember(context) { StreakCelebrationPreferences(context) }
    val animationsEnabled = remember(context) { areAnimationsEnabled(context) }
    var celebrate by remember { mutableStateOf(false) }
    val eligible =
        animationsEnabled &&
            userId.isNotBlank() &&
            shouldCelebrate(streak.status, preferences.lastCelebratedDay(userId), today)
    LaunchedEffect(eligible) {
        if (shouldStartCelebration(eligible, alreadyStarted = celebrate)) {
            celebrate = true
            preferences.markCelebrated(userId, today.toString())
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            uiSoundPlayer.play(UiSound.MILESTONE)
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        StreakSheetContent(
            streak = streak,
            today = today,
            currentBookTitle = currentBookTitle,
            celebrate = celebrate,
            animationsEnabled = animationsEnabled,
            onOpenStatistics = onOpenStatistics,
            onOpenGoal = onOpenGoal,
            onPrimaryAction = onPrimaryAction,
        )
    }
}

@Composable
private fun StreakSheetContent(
    streak: ReadingStreak,
    today: LocalDate,
    currentBookTitle: String?,
    celebrate: Boolean,
    animationsEnabled: Boolean,
    onOpenStatistics: () -> Unit,
    onOpenGoal: () -> Unit,
    onPrimaryAction: () -> Unit,
) {
    val colors = nexoColors
    val fraction = ringFraction(streak.todayMinutes, streak.goalMinutes)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.streak_sheet_title),
            style = MaterialTheme.typography.titleMedium,
            color = colors.textSecondary,
        )
        Spacer(modifier = Modifier.height(16.dp))
        TodayRing(fraction = fraction, celebrate = celebrate, animationsEnabled = animationsEnabled)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text =
                if (showsGoalInProgress(streak.goalMinutes)) {
                    stringResource(R.string.streak_sheet_progress, streak.todayMinutes, streak.goalMinutes)
                } else {
                    stringResource(R.string.streak_sheet_progress_no_goal, streak.todayMinutes)
                },
            style = MaterialTheme.typography.labelLarge,
            color = colors.textSecondary,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text =
                if (streak.status == StreakStatus.NONE) {
                    stringResource(R.string.streak_sheet_headline_none)
                } else {
                    pluralStringResource(R.plurals.streak_sheet_days, streak.days, streak.days)
                },
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary,
            textAlign = TextAlign.Center,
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
        RecentDays(recentDays = streak.recentDays, today = today, todayFraction = fraction)
        Spacer(modifier = Modifier.height(24.dp))
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatCell(
                label = stringResource(R.string.streak_sheet_best),
                value = pluralStringResource(R.plurals.streak_sheet_days, streak.best, streak.best),
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            StatCell(
                label = stringResource(R.string.streak_sheet_goal),
                value = stringResource(R.string.streak_sheet_minutes, streak.goalMinutes),
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = onOpenGoal,
                actionDescription = stringResource(R.string.streak_sheet_goal_description, streak.goalMinutes),
            )
        }
        Spacer(modifier = Modifier.height(24.dp))
        ActionButtons(
            currentBookTitle = currentBookTitle,
            onOpenStatistics = onOpenStatistics,
            onPrimaryAction = onPrimaryAction,
        )
    }
}

@Composable
private fun TodayRing(
    fraction: Float,
    celebrate: Boolean,
    animationsEnabled: Boolean,
) {
    val colors = nexoColors
    val progress = remember { Animatable(if (animationsEnabled) 0f else fraction) }
    val enterScale = remember { Animatable(if (animationsEnabled) 0.94f else 1f) }
    val glowProgress = remember { Animatable(0f) }
    LaunchedEffect(fraction, animationsEnabled) {
        if (animationsEnabled) {
            launch { progress.animateTo(fraction, tween(durationMillis = 900, easing = FastOutSlowInEasing)) }
            launch { enterScale.animateTo(1f, tween(durationMillis = 260, easing = FastOutSlowInEasing)) }
        } else {
            progress.snapTo(fraction)
            enterScale.snapTo(1f)
        }
    }
    LaunchedEffect(celebrate, animationsEnabled) {
        if (celebrate && animationsEnabled) {
            glowProgress.snapTo(0.01f)
            glowProgress.animateTo(1f, tween(durationMillis = 450, easing = FastOutSlowInEasing))
            glowProgress.snapTo(0f)
        }
    }
    val track = colors.surfaceVariant
    val arc = colors.streak
    Box(
        modifier =
            Modifier
                .size(RingSize)
                .graphicsLayer {
                    scaleX = enterScale.value
                    scaleY = enterScale.value
                }.clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val glow = glowProgress.value
            if (glow > 0f && glow < 1f) {
                val radius = (size.minDimension * (0.45f + 0.45f * glow)).coerceAtLeast(1f)
                val alpha = (1f - glow) * 0.35f
                drawCircle(
                    brush =
                        Brush.radialGradient(
                            colors = listOf(arc.copy(alpha = alpha), Color.Transparent),
                            center = center,
                            radius = radius,
                        ),
                    radius = radius,
                )
            }
            val stroke = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round)
            val inset = stroke.width / 2
            val arcSize = Size(size.width - stroke.width, size.height - stroke.width)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = stroke)
            if (progress.value > 0f) {
                drawArc(arc, -90f, 360f * progress.value, false, Offset(inset, inset), arcSize, style = stroke)
            }
        }
        val staticFlame: @Composable () -> Unit = {
            Icon(
                imageVector = NexoIcons.Flame,
                contentDescription = null,
                tint = lerp(colors.textSecondary, colors.streak, progress.value),
                modifier = Modifier.size(48.dp),
            )
        }
        if (celebrate) CelebrationFlame(staticFlame) else staticFlame()
    }
}

@Composable
private fun CelebrationFlame(staticFlame: @Composable () -> Unit) {
    val result = rememberLottieComposition(LottieCompositionSpec.RawRes(R.raw.fire_streak))
    val composition = result.value
    val playback by animateLottieCompositionAsState(composition, iterations = 1)
    val playing = composition != null && !result.isFailure && playback < 1f
    Crossfade(targetState = playing, animationSpec = tween(durationMillis = 250), label = "streakFlame") { isPlaying ->
        if (isPlaying) {
            LottieAnimation(composition = composition, progress = { playback }, modifier = Modifier.size(64.dp))
        } else {
            staticFlame()
        }
    }
}

@Composable
private fun RecentDays(
    recentDays: List<Boolean>,
    today: LocalDate,
    todayFraction: Float,
) {
    val colors = nexoColors
    // Observable, so the day names follow a change of system language.
    val locale = LocalConfiguration.current.locales[0]
    val joins = connectsToNext(recentDays)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.streak_sheet_week),
            style = MaterialTheme.typography.labelMedium,
            color = colors.textSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            recentDays.forEachIndexed { index, met ->
                val isToday = index == recentDays.lastIndex
                val day = today.minusDays((recentDays.size - 1 - index).toLong())
                val name = day.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
                val description =
                    if (met) {
                        stringResource(R.string.streak_sheet_day_met, name)
                    } else {
                        stringResource(R.string.streak_sheet_day_missed, name)
                    }
                val missedPast = !met && !isToday
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f).clearAndSetSemantics { contentDescription = description },
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(DayMarkerSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (joins[index]) {
                            StreakConnector(Modifier.align(Alignment.CenterEnd))
                        }
                        if (index > 0 && joins[index - 1]) {
                            StreakConnector(Modifier.align(Alignment.CenterStart))
                        }
                        DayMarker(met = met, isToday = isToday, todayFraction = todayFraction)
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text =
                            if (isToday) {
                                stringResource(R.string.streak_sheet_today)
                            } else {
                                day.dayOfWeek.getDisplayName(TextStyle.NARROW, locale)
                            },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isToday) FontWeight.Bold else null,
                        color =
                            when {
                                isToday -> colors.textPrimary
                                missedPast -> colors.textSecondary.copy(alpha = 0.5f)
                                else -> colors.textSecondary
                            },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun StreakConnector(modifier: Modifier) {
    Box(
        modifier =
            modifier
                .fillMaxWidth(0.5f)
                .height(4.dp)
                .background(nexoColors.streak),
    )
}

@Composable
private fun DayMarker(
    met: Boolean,
    isToday: Boolean,
    todayFraction: Float,
) {
    val colors = nexoColors
    when {
        met ->
            Box(
                modifier = Modifier.size(DayMarkerSize).background(colors.streak, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = NexoIcons.Flame,
                    contentDescription = null,
                    tint = colors.surface,
                    modifier = Modifier.size(16.dp),
                )
            }
        isToday -> {
            val track: Color = colors.streak.copy(alpha = 0.3f)
            val arc: Color = colors.streak
            Canvas(modifier = Modifier.size(DayMarkerSize)) {
                val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                val inset = stroke.width / 2
                val arcSize = Size(size.width - stroke.width, size.height - stroke.width)
                drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = stroke)
                if (todayFraction > 0f) {
                    drawArc(arc, -90f, 360f * todayFraction, false, Offset(inset, inset), arcSize, style = stroke)
                }
            }
        }
        else ->
            Box(
                modifier = Modifier.size(MissedMarkerSize).background(colors.surfaceVariant.copy(alpha = 0.5f), CircleShape),
            )
    }
}

@Composable
private fun StatCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    actionDescription: String? = null,
) {
    val colors = nexoColors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier =
            modifier
                .then(
                    if (onClick != null) {
                        Modifier
                            .pressScaleClickable(shape = shape, role = Role.Button, onClick = onClick)
                            .semantics { actionDescription?.let { contentDescription = it } }
                    } else {
                        Modifier.clip(shape)
                    },
                ).background(colors.surfaceVariant, shape)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = colors.textPrimary)
        }
        if (onClick != null) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = NexoIcons.Pencil,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ActionButtons(
    currentBookTitle: String?,
    onOpenStatistics: () -> Unit,
    onPrimaryAction: () -> Unit,
) {
    val colors = nexoColors
    val padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    val primaryLabel =
        stringResource(if (currentBookTitle != null) R.string.streak_sheet_continue else R.string.streak_sheet_choose_book)
    val primaryDescription =
        if (currentBookTitle != null) {
            stringResource(R.string.streak_sheet_continue_description, currentBookTitle)
        } else {
            primaryLabel
        }
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NexoButton(
            onClick = onOpenStatistics,
            modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = ButtonMinHeight),
            variant = NexoButtonVariant.TONAL,
            contentPadding = padding,
        ) {
            Text(text = stringResource(R.string.streak_sheet_open_statistics), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        NexoButton(
            onClick = onPrimaryAction,
            modifier =
                Modifier
                    .weight(1.3f)
                    .fillMaxHeight()
                    .heightIn(min = ButtonMinHeight)
                    .semantics { contentDescription = primaryDescription },
            variant = NexoButtonVariant.FILLED,
            contentPadding = padding,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = colors.accentOrange,
                    contentColor = colors.onAccentOrange,
                ),
        ) {
            Icon(
                imageVector = if (currentBookTitle != null) NexoIcons.Play else NexoIcons.BookOpen,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(text = primaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun StreakSheetPreview(
    streak: ReadingStreak,
    dark: Boolean,
    bookTitle: String? = "Dune",
) {
    NexoTheme(darkTheme = dark) {
        Box(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
            StreakSheetContent(
                streak = streak,
                today = LocalDate.of(2026, 12, 19),
                currentBookTitle = bookTitle,
                celebrate = false,
                animationsEnabled = false,
                onOpenStatistics = {},
                onOpenGoal = {},
                onPrimaryAction = {},
            )
        }
    }
}

private val PreviewNone = ReadingStreak.NONE.copy(goalMinutes = 20)
private val PreviewAtRisk =
    ReadingStreak(
        days = 5,
        status = StreakStatus.AT_RISK,
        best = 12,
        todayMinutes = 8,
        goalMinutes = 20,
        recentDays = listOf(false, true, true, true, true, true, false),
    )
private val PreviewDone =
    ReadingStreak(
        days = 6,
        status = StreakStatus.DONE_TODAY,
        best = 12,
        todayMinutes = 25,
        goalMinutes = 20,
        recentDays = listOf(true, true, false, true, true, true, true),
    )

@Preview(name = "None dark", showBackground = true, widthDp = 360)
@Composable
private fun StreakSheetNoneDarkPreview() = StreakSheetPreview(PreviewNone, dark = true, bookTitle = null)

@Preview(name = "None light", showBackground = true, widthDp = 360)
@Composable
private fun StreakSheetNoneLightPreview() = StreakSheetPreview(PreviewNone, dark = false, bookTitle = null)

@Preview(name = "At risk dark", showBackground = true, widthDp = 360)
@Composable
private fun StreakSheetAtRiskDarkPreview() = StreakSheetPreview(PreviewAtRisk, dark = true)

@Preview(name = "At risk light", showBackground = true, widthDp = 360)
@Composable
private fun StreakSheetAtRiskLightPreview() = StreakSheetPreview(PreviewAtRisk, dark = false)

@Preview(name = "Done dark", showBackground = true, widthDp = 360)
@Composable
private fun StreakSheetDoneDarkPreview() = StreakSheetPreview(PreviewDone, dark = true)

@Preview(name = "Done light", showBackground = true, widthDp = 360)
@Composable
private fun StreakSheetDoneLightPreview() = StreakSheetPreview(PreviewDone, dark = false)
