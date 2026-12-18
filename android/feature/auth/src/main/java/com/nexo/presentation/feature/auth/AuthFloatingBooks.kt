package com.nexo.presentation.feature.auth

import androidx.annotation.DrawableRes
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.nexo.feature.auth.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal enum class AuthBookAnchor { SKY, RIGHT_OF_LOGO, LEFT_OF_LOGO }

/**
 * [xFraction] is a share of the screen width and [skyFraction] a share of the
 * height between the status bar and the logo; both apply to [AuthBookAnchor.SKY]
 * only. [cycles] is how many times the book bobs per shared clock turn, and has
 * to stay whole for the loop to be seamless.
 */
internal data class AuthBookSpec(
    @param:DrawableRes val drawableRes: Int,
    val widthFraction: Float,
    val floatAmplitude: Float,
    val tiltDegrees: Float,
    val cycles: Int,
    val phase: Float,
    val anchor: AuthBookAnchor = AuthBookAnchor.SKY,
    val xFraction: Float = 0f,
    val skyFraction: Float = 0f,
)

/** Painted in order, far to near: distant books are smaller, move less and bob slower. */
internal val AuthBooks =
    listOf(
        AuthBookSpec(R.drawable.auth_book_far_shelf, 0.095f, 2f, 0.8f, cycles = 1, phase = 2.6f, xFraction = 0.045f, skyFraction = 0.5f),
        AuthBookSpec(R.drawable.auth_book_far_sky, 0.07f, 1.8f, -0.9f, cycles = 1, phase = 4.4f, xFraction = 0.505f, skyFraction = 0.1f),
        AuthBookSpec(R.drawable.auth_book_far_center, 0.075f, 1.8f, 0.8f, cycles = 1, phase = 0.7f, xFraction = 0.3f, skyFraction = 0.7f),
        AuthBookSpec(R.drawable.auth_book_center_small, 0.14f, 3f, -1.4f, cycles = 1, phase = 1.9f, xFraction = 0.445f, skyFraction = 0.46f),
        AuthBookSpec(R.drawable.auth_book_top_left, 0.185f, 5f, 1.8f, cycles = 2, phase = 0f, xFraction = 0.195f, skyFraction = 0.11f),
        AuthBookSpec(R.drawable.auth_book_mid_left, 0.27f, 5f, -1.4f, cycles = 2, phase = 0.9f, anchor = AuthBookAnchor.LEFT_OF_LOGO),
        AuthBookSpec(R.drawable.auth_book_top_right, 0.31f, 6f, -2f, cycles = 2, phase = 3.5f, xFraction = 0.645f, skyFraction = 0f),
        AuthBookSpec(R.drawable.auth_book_mid_right, 0.3f, 5f, 1.3f, cycles = 2, phase = 5f, anchor = AuthBookAnchor.RIGHT_OF_LOGO),
    )

/** Everything the placement depends on, in dp. */
internal data class AuthBookScene(
    val width: Float,
    val skyTop: Float,
    val logo: Rect,
    val title: Rect?,
    val subtitle: Rect?,
    val content: Rect?,
    val backButton: Rect?,
) {
    /** Books stop growing with the screen here, so a tablet does not get giant ones. */
    val bookUnit = min(width, MaxBookUnit)
    val mark = logo.slice(left = 0.02f, top = 0.045f, right = 0.303f, bottom = 0.955f)
    val wordmark = logo.slice(left = 0.38f, top = 0.265f, right = 0.982f, bottom = 0.645f)
}

/** [visibility] is 0 when the book does not fit and ramps up with the room it has. */
internal data class AuthBookPlacement(
    val topLeft: Offset,
    val visibility: Float,
)

/** Closest a book may get to the logo, the text or the form, at any point of its float. */
internal const val HeroClearance = 12f

/** The logo bobs too, by this much each way. */
internal const val HeroFloatDistance = 3f

private const val MaxBookUnit = 480f
private const val FadeRange = 10f
private const val BookSpacing = 4f
private const val ExitTravelFraction = 0.5f
private const val RightBookVisibleFraction = 0.275f
private const val LeftBookVisibleFraction = 0.14f
private const val LeftBookMarkFraction = 0.85f

private class Obstacle(
    val bounds: Rect,
    val clearance: Offset,
)

private fun Rect.slice(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
) = Rect(this.left + width * left, this.top + height * top, this.left + width * right, this.top + height * bottom)

/** How far past its resting box the float and tilt can push a book, per axis. */
internal fun AuthBookSpec.reach(size: Size): Offset {
    val tilt = Math.toRadians(abs(tiltDegrees).toDouble())
    val swing = sin(tilt).toFloat()
    val shrink = 1 - cos(tilt).toFloat()
    return Offset(
        x = (size.height * swing - size.width * shrink) / 2,
        y = (size.width * swing - size.height * shrink) / 2 + floatAmplitude,
    )
}

/**
 * Rest position of every book. The two beside the logo hang from its measured
 * bounds; the rest spread over the sky above it. Nearer books claim their room
 * first, and whatever is left without any fades out rather than overlapping.
 */
internal fun placeAuthBooks(
    specs: List<AuthBookSpec>,
    sizes: List<Size>,
    scene: AuthBookScene,
): List<AuthBookPlacement> {
    val taken = mutableListOf<Rect>()
    val placements = arrayOfNulls<AuthBookPlacement>(specs.size)
    val nearestFirst = specs.indices.reversed().sortedBy { specs[it].anchor == AuthBookAnchor.SKY }
    for (index in nearestFirst) {
        val spec = specs[index]
        val reach = spec.reach(sizes[index])
        val clearance = Offset(HeroClearance + reach.x, HeroClearance + reach.y + HeroFloatDistance)
        val rest = restPosition(spec, sizes[index], scene, clearance)
        val bounds = Rect(rest, sizes[index])
        val obstacles =
            heroObstacles(spec.anchor, scene).map { Obstacle(it, clearance) } +
                listOfNotNull(scene.backButton).map { Obstacle(it, reach) } +
                taken.map { Obstacle(it, reach + Offset(BookSpacing, BookSpacing)) }
        val room = obstacles.minOfOrNull { bounds.separationFrom(it) } ?: FadeRange
        val belowStatusBar = bounds.top - scene.skyTop + FadeRange
        val visibility = (min(room, belowStatusBar) / FadeRange).coerceIn(0f, 1f)
        // Counted even once faded out, so the books behind it do not pop as it goes.
        taken += bounds
        placements[index] = AuthBookPlacement(rest + spec.exitOffset(visibility, sizes[index]), visibility)
    }
    return placements.map { checkNotNull(it) }
}

/** A fading book beside the logo also slips out through the edge it is cropped by. */
private fun AuthBookSpec.exitOffset(
    visibility: Float,
    size: Size,
): Offset {
    val travel = (1 - visibility) * size.width * ExitTravelFraction
    return when (anchor) {
        AuthBookAnchor.SKY -> Offset.Zero
        AuthBookAnchor.RIGHT_OF_LOGO -> Offset(travel, 0f)
        AuthBookAnchor.LEFT_OF_LOGO -> Offset(-travel, 0f)
    }
}

/** Anchored books rest exactly at the clearance of what they hang from, so that part is not checked again. */
private fun heroObstacles(
    anchor: AuthBookAnchor,
    scene: AuthBookScene,
): List<Rect> =
    when (anchor) {
        AuthBookAnchor.SKY -> listOfNotNull(scene.mark, scene.wordmark, scene.title, scene.subtitle, scene.content)
        AuthBookAnchor.RIGHT_OF_LOGO -> listOfNotNull(scene.mark, scene.title, scene.subtitle, scene.content)
        AuthBookAnchor.LEFT_OF_LOGO -> listOf(scene.wordmark)
    }

private fun restPosition(
    spec: AuthBookSpec,
    size: Size,
    scene: AuthBookScene,
    clearance: Offset,
): Offset =
    when (spec.anchor) {
        AuthBookAnchor.SKY ->
            Offset(
                x = scene.width * spec.xFraction,
                y = scene.skyTop + (scene.mark.top - scene.skyTop) * spec.skyFraction,
            )
        AuthBookAnchor.RIGHT_OF_LOGO ->
            Offset(
                x = scene.width - scene.bookUnit * RightBookVisibleFraction,
                y = scene.wordmark.top - clearance.y - size.height,
            )
        AuthBookAnchor.LEFT_OF_LOGO -> {
            val right = min(scene.bookUnit * LeftBookVisibleFraction, scene.mark.left - clearance.x)
            val lowestBottom =
                listOfNotNull(scene.title, scene.subtitle, scene.content)
                    .filter { it.left - clearance.x < right }
                    .minOfOrNull { it.top - clearance.y } ?: Float.MAX_VALUE
            val centreY = scene.mark.top + scene.mark.height * LeftBookMarkFraction
            Offset(x = right - size.width, y = min(centreY + size.height / 2, lowestBottom) - size.height)
        }
    }

/** Room left on the freer axis once the obstacle's clearance is honoured; negative when too close. */
private fun Rect.separationFrom(obstacle: Obstacle): Float {
    val other = obstacle.bounds
    val horizontal = max(other.left - right, left - other.right) - obstacle.clearance.x
    val vertical = max(other.top - bottom, top - other.bottom) - obstacle.clearance.y
    return max(horizontal, vertical)
}
