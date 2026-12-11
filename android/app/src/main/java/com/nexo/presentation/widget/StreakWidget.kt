package com.nexo.presentation.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.work.ExistingWorkPolicy
import com.nexo.MainActivity
import com.nexo.R
import com.nexo.presentation.navigation.OpenBookRequests

class StreakWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StreakWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        StreakWidgetRefresh.scheduleNext(context, ExistingWorkPolicy.REPLACE)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        StreakWidgetRefresh.cancel(context)
    }
}

/** Duolingo-style streak widget: a mascot that reacts to the reader's day. */
class StreakWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(SMALL, MEDIUM, MEDIUM_TALL))

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val snapshot = StreakWidgetData.load(context)
        provideContent { StreakWidgetContent(snapshot) }
    }

    companion object {
        val SMALL = DpSize(110.dp, 110.dp)
        val MEDIUM = DpSize(250.dp, 110.dp)
        val MEDIUM_TALL = DpSize(250.dp, 170.dp)
    }
}

private object WidgetColors {
    private val Cream = Color(0xFFFFF6EC)
    private val Dark = Color(0xFF1A1512)
    val Accent = Color(0xFFF7781A)

    val background: ColorProvider = ColorProvider(day = Cream, night = Dark)
    val text: ColorProvider = ColorProvider(day = Dark, night = Cream)
    val muted: ColorProvider = ColorProvider(day = Color(0xFF7A5A44), night = Color(0xFFC9B5A6))
    val track: ColorProvider = ColorProvider(day = Color(0xFFFFE3C7), night = Color(0xFF3A2A20))
    val accent: ColorProvider = ColorProvider(day = Accent, night = Accent)
    val onAccent: ColorProvider = ColorProvider(day = Color.White, night = Color.White)
}

@Composable
private fun StreakWidgetContent(snapshot: StreakWidgetSnapshot) {
    val size = LocalSize.current
    val showsBook = size.width >= StreakWidget.MEDIUM.width
    // On a device, taps on the book row's cover or title opened the app, i.e.
    // landed on this root handler, so with a book on screen the root opens it too.
    val open = if (showsBook) openAction(snapshot.book) else actionStartActivity<MainActivity>()
    Box(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .background(WidgetColors.background)
                .cornerRadius(24.dp)
                .clickable(open),
    ) {
        if (!showsBook) {
            SmallLayout(snapshot)
        } else {
            MediumLayout(snapshot, tall = size.height >= StreakWidget.MEDIUM_TALL.height)
        }
    }
}

@Composable
private fun SmallLayout(snapshot: StreakWidgetSnapshot) {
    Column(
        modifier = GlanceModifier.fillMaxSize().padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Mascot(snapshot.state.mood, GlanceModifier.defaultWeight().fillMaxWidth())
        Spacer(GlanceModifier.height(4.dp))
        StreakBadge(snapshot.streakDays)
    }
}

@Composable
private fun MediumLayout(
    snapshot: StreakWidgetSnapshot,
    tall: Boolean,
) {
    Row(
        modifier = GlanceModifier.fillMaxSize().padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = GlanceModifier.width(if (tall) 120.dp else 80.dp).fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Mascot(snapshot.state.mood, GlanceModifier.defaultWeight().fillMaxWidth())
            Spacer(GlanceModifier.height(if (tall) 2.dp else 4.dp))
            StreakBadge(snapshot.streakDays)
        }
        Spacer(GlanceModifier.width(if (tall) 8.dp else 12.dp))
        // Weighted gaps share the spare height evenly instead of pooling it
        // above the book row.
        Column(modifier = GlanceModifier.defaultWeight().fillMaxHeight()) {
            Text(
                text = headline(snapshot.state.message),
                maxLines = if (tall) 2 else 1,
                style = TextStyle(color = WidgetColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold),
            )
            Spacer(GlanceModifier.defaultWeight())
            GoalProgress(snapshot)
            Spacer(GlanceModifier.defaultWeight())
            BookRow(snapshot.book, tall)
        }
    }
}

@Composable
private fun Mascot(
    mood: MascotMood,
    modifier: GlanceModifier,
) {
    Image(
        provider = ImageProvider(mood.drawable()),
        contentDescription = LocalContext.current.getString(R.string.widget_streak_mascot_description),
        contentScale = ContentScale.Fit,
        modifier = modifier,
    )
}

@Composable
private fun StreakBadge(days: Int) {
    Box(
        modifier =
            GlanceModifier
                .background(ImageProvider(R.drawable.widget_streak_pill))
                .padding(horizontal = 10.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = LocalContext.current.getString(R.string.widget_streak_badge, days),
            style = TextStyle(color = WidgetColors.onAccent, fontSize = 15.sp, fontWeight = FontWeight.Bold),
        )
    }
}

@Composable
private fun GoalProgress(snapshot: StreakWidgetSnapshot) {
    val goal = snapshot.goalMinutes ?: return
    val progress = (snapshot.minutesToday.toFloat() / goal).coerceIn(0f, 1f)
    LinearProgressIndicator(
        progress = progress,
        modifier = GlanceModifier.fillMaxWidth().height(8.dp).cornerRadius(4.dp),
        color = WidgetColors.accent,
        backgroundColor = WidgetColors.track,
    )
    Spacer(GlanceModifier.height(3.dp))
    Text(
        text = LocalContext.current.getString(R.string.widget_streak_today_progress, snapshot.minutesToday, goal),
        style = TextStyle(color = WidgetColors.muted, fontSize = 11.sp),
    )
}

@Composable
private fun BookRow(
    book: WidgetBook?,
    tall: Boolean,
) {
    val context = LocalContext.current
    val open = openAction(book)
    Row(
        modifier = GlanceModifier.fillMaxWidth().clickable(open),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (book != null) {
            book.cover?.let { cover ->
                Image(
                    provider = ImageProvider(cover),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier =
                        GlanceModifier
                            .size(if (tall) 30.dp else 24.dp, if (tall) 44.dp else 34.dp)
                            .cornerRadius(4.dp),
                )
                Spacer(GlanceModifier.width(8.dp))
            }
            Column(modifier = GlanceModifier.defaultWeight()) {
                Text(
                    text = book.title,
                    maxLines = 1,
                    style = TextStyle(color = WidgetColors.text, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                )
                Text(
                    text = context.getString(R.string.widget_streak_book_progress, book.progressPercent),
                    style = TextStyle(color = WidgetColors.muted, fontSize = 11.sp),
                )
            }
            Spacer(GlanceModifier.width(6.dp))
        } else {
            Spacer(GlanceModifier.defaultWeight())
        }
        Box(
            modifier =
                GlanceModifier
                    .background(ImageProvider(R.drawable.widget_streak_pill))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .clickable(open),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = context.getString(if (book != null) R.string.widget_streak_continue else R.string.widget_streak_open),
                maxLines = 1,
                style = TextStyle(color = WidgetColors.onAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold),
            )
        }
    }
}

private val BookIdKey = ActionParameters.Key<String>(OpenBookRequests.EXTRA_BOOK_ID)

private fun openAction(book: WidgetBook?): Action =
    if (book == null) {
        actionStartActivity<MainActivity>()
    } else {
        actionStartActivity<MainActivity>(actionParametersOf(BookIdKey to book.id))
    }

@Composable
private fun headline(message: StreakMessage): String {
    val resources = LocalContext.current.resources
    return when (message) {
        is StreakMessage.StreakKept ->
            resources.getQuantityString(R.plurals.widget_streak_kept, message.days, message.days)
        is StreakMessage.MinutesLeft ->
            resources.getQuantityString(R.plurals.widget_streak_minutes_left, message.minutes, message.minutes)
        StreakMessage.AtRisk -> resources.getString(R.string.widget_streak_at_risk)
        StreakMessage.StartToday -> resources.getString(R.string.widget_streak_start)
    }
}

private fun MascotMood.drawable(): Int =
    when (this) {
        MascotMood.NEUTRAL -> R.drawable.widget_mascot_neutral
        MascotMood.HAPPY -> R.drawable.widget_mascot_feliz
        MascotMood.SAD -> R.drawable.widget_mascot_triste
        MascotMood.SURPRISED -> R.drawable.widget_mascot_sorprendido
        MascotMood.SLEEPY -> R.drawable.widget_mascot_dormido
    }
