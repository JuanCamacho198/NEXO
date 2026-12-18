package com.nexo.presentation.feature.auth

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nexo.feature.auth.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

private val SideMargin = 24.dp
private val HeroTopGap = 8.dp
private val HeroBottomGap = 24.dp
private val SubtitleGap = 5.dp

/** Kept free under the content so the open book at the bottom never sits behind text. */
private val ForegroundBookReserve = 104.dp

/** Share of the screen height the logo is centred at while the content leaves room for it. */
private const val HeroCentreFraction = 0.355f

/** The same for screens that open with the keyboard up, so what follows the field stays above it. */
private const val TypingHeroCentreFraction = 0.17f
private const val BooksClockMs = 24_000

/**
 * Starts a loop where it would be had it run since boot, so each auth screen
 * picks the motion up where the one before it left off.
 */
internal fun sharedClockOffset(periodMs: Int): StartOffset = StartOffset((SystemClock.uptimeMillis() % periodMs).toInt(), StartOffsetType.FastForward)

/** Air above the logo and logo height, for a given [room] left by everything else. */
internal data class AuthHeroFit(
    val air: Float,
    val logoHeight: Float,
)

/** Growing content eats the free space below first, then the air above, and only then the logo size. */
internal fun fitAuthHero(
    room: Float,
    restingAir: Float,
    minLogoHeight: Float,
    maxLogoHeight: Float,
): AuthHeroFit {
    val logoHeight = room.coerceIn(minLogoHeight, maxLogoHeight)
    return AuthHeroFit(air = (room - logoHeight).coerceIn(0f, max(restingAir, 0f)), logoHeight = logoHeight)
}

/**
 * The scrolling part of the auth screens: hero, content, floating books and the
 * open book at the bottom.
 *
 * One layout places all of them in the same pass, so while the email form opens
 * or closes the books follow the logo frame by frame, with no recomposition.
 */
@Composable
internal fun AuthStage(
    screenHeight: Dp,
    logoWidths: ClosedFloatingPointRange<Float>,
    backButton: @Composable () -> Unit,
    logo: @Composable () -> Unit,
    title: @Composable () -> Unit,
    subtitle: @Composable () -> Unit,
    content: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    opensTyping: Boolean = false,
) {
    val animate = rememberSystemAnimationsEnabled()
    val clock =
        rememberInfiniteTransition(label = "authFloatingBooks").animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = remember { infiniteRepeatable(tween(BooksClockMs, easing = LinearEasing), RepeatMode.Restart, sharedClockOffset(BooksClockMs)) },
            label = "authFloatingBooksClock",
        )
    val statusBars = WindowInsets.statusBars
    val navigationBars = WindowInsets.navigationBars
    val logoRatio = NexoBrandLockup.Light.viewportHeight / NexoBrandLockup.Light.viewportWidth

    Layout(
        modifier = modifier,
        contents = listOf({ ForegroundBook() }, { FloatingBooks() }, backButton, logo, title, subtitle, content),
    ) { slots, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val textWidth = loose.copy(maxWidth = width - 2 * SideMargin.roundToPx())
        val sideBar = max(navigationBars.getLeft(this, layoutDirection), navigationBars.getRight(this, layoutDirection))

        val foregroundPlaceable = slots[0].first().measure(Constraints.fixedWidth(width))
        val backPlaceable = slots[2].firstOrNull()?.measure(loose)
        val titlePlaceable = slots[4].first().measure(textWidth)
        val subtitlePlaceable = slots[5].firstOrNull()?.measure(textWidth)
        val contentPlaceable = slots[6].first().measure(Constraints(minWidth = width - 2 * sideBar, maxWidth = width - 2 * sideBar))

        val skyTop = statusBars.getTop(this)
        // A centred small logo clears the back button, so both share the same row.
        val logoClearsBar = backPlaceable == null || (width - logoWidths.endInclusive.dp.toPx()) / 2 > backPlaceable.width
        val barHeight = if (logoClearsBar) 0 else backPlaceable.height
        val aroundLogo =
            skyTop + barHeight + HeroTopGap.roundToPx() + HeroBottomGap.roundToPx() + titlePlaceable.height +
                (subtitlePlaceable?.let { it.height + SubtitleGap.roundToPx() } ?: 0) +
                contentPlaceable.height + ForegroundBookReserve.roundToPx() + navigationBars.getBottom(this)
        val maxLogoHeight = logoWidths.endInclusive.dp.toPx() * logoRatio
        val logoBase = skyTop + barHeight + HeroTopGap.roundToPx()
        val fit =
            fitAuthHero(
                room = screenHeight.toPx() - aroundLogo,
                restingAir = screenHeight.toPx() * (if (opensTyping) TypingHeroCentreFraction else HeroCentreFraction) - maxLogoHeight / 2 - logoBase,
                minLogoHeight = logoWidths.start.dp.toPx() * logoRatio,
                maxLogoHeight = maxLogoHeight,
            )
        val logoPlaceable =
            slots[3].first().measure(
                Constraints.fixed((fit.logoHeight / logoRatio).roundToInt(), fit.logoHeight.roundToInt()),
            )
        val height = max((aroundLogo + fit.air + logoPlaceable.height).roundToInt(), screenHeight.roundToPx())

        val logoTop = logoBase + fit.air.roundToInt()
        val titleTop = logoTop + logoPlaceable.height + HeroBottomGap.roundToPx()
        val subtitleTop = titleTop + titlePlaceable.height + SubtitleGap.roundToPx()
        val contentTop = if (subtitlePlaceable != null) subtitleTop + subtitlePlaceable.height else titleTop + titlePlaceable.height

        fun dpRect(
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
        ) = Rect(left / density, top / density, right / density, bottom / density)

        fun centredRect(
            childWidth: Int,
            childHeight: Int,
            top: Int,
        ) = ((width - childWidth) / 2).let { dpRect(it, top, it + childWidth, top + childHeight) }

        val scene =
            AuthBookScene(
                width = width / density,
                skyTop = skyTop / density,
                logo = centredRect(logoPlaceable.width, logoPlaceable.height, logoTop),
                title = centredRect(titlePlaceable.width, titlePlaceable.height, titleTop),
                subtitle = subtitlePlaceable?.let { centredRect(it.width, it.height, subtitleTop) },
                content = dpRect(0, contentTop, width, contentTop + contentPlaceable.height),
                backButton = backPlaceable?.let { dpRect(0, skyTop, it.width, skyTop + it.height) },
            )
        val books =
            slots[1].mapIndexed { index, image ->
                image.measure(Constraints.fixedWidth((scene.bookUnit * AuthBooks[index].widthFraction * density).roundToInt()))
            }
        val placements = placeAuthBooks(AuthBooks, books.map { Size(it.width / density, it.height / density) }, scene)

        layout(width, height) {
            foregroundPlaceable.place(0, height - foregroundPlaceable.height)
            placements.forEachIndexed { index, placement ->
                if (placement.visibility == 0f) return@forEachIndexed
                val book = AuthBooks[index]
                books[index].placeWithLayer(
                    x = (placement.topLeft.x * density).roundToInt(),
                    y = (placement.topLeft.y * density).roundToInt(),
                ) {
                    alpha = placement.visibility
                    if (animate) {
                        val angle = clock.value * book.cycles + book.phase
                        translationY = sin(angle) * book.floatAmplitude.dp.toPx()
                        rotationZ = cos(angle) * book.tiltDegrees
                    }
                }
            }
            backPlaceable?.placeRelative(0, skyTop)
            logoPlaceable.place((width - logoPlaceable.width) / 2, logoTop)
            titlePlaceable.place((width - titlePlaceable.width) / 2, titleTop)
            subtitlePlaceable?.place((width - subtitlePlaceable.width) / 2, subtitleTop)
            contentPlaceable.place(sideBar, contentTop)
        }
    }
}

@Composable
private fun ForegroundBook() {
    Image(
        painter = painterResource(R.drawable.auth_bg_foreground_book),
        contentDescription = null,
        contentScale = ContentScale.FillWidth,
    )
}

@Composable
private fun FloatingBooks() {
    AuthBooks.forEach { book ->
        Image(
            painter = painterResource(book.drawableRes),
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
        )
    }
}
