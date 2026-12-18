package com.nexo.presentation.feature.auth

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class AuthBookPlacementTest {
    private val aspects = listOf(0.74f, 1.06f, 0.735f, 0.826f, 1.07f, 0.716f, 0.736f, 0.72f)

    private fun scene(
        width: Float = 411f,
        logoTop: Float = 270f,
        logoWidth: Float = 249f,
        titleWidth: Float = 181f,
        subtitleWidth: Float? = 325f,
        back: Boolean = false,
    ): AuthBookScene {
        val logo = Rect(Offset((width - logoWidth) / 2, logoTop), Size(logoWidth, logoWidth * 434f / 982f))
        val title = Rect(Offset((width - titleWidth) / 2, logo.bottom + 24f), Size(titleWidth, 39f))
        return AuthBookScene(
            width = width,
            skyTop = 52f,
            logo = logo,
            title = title,
            subtitle = subtitleWidth?.let { Rect(Offset((width - it) / 2, title.bottom + 5f), Size(it, 20f)) },
            content = Rect(0f, title.bottom + 25f, width, title.bottom + 600f),
            backButton = if (back) Rect(0f, 52f, 72f, 108f) else null,
        )
    }

    private fun sizes(scene: AuthBookScene) =
        AuthBooks.mapIndexed { index, book ->
            (scene.bookUnit * book.widthFraction).let { Size(it, it * aspects[index]) }
        }

    private fun gap(
        a: Rect,
        b: Rect,
    ) = hypot(
        max(0f, max(b.left - a.right, a.left - b.right)),
        max(0f, max(b.top - a.bottom, a.top - b.bottom)),
    )

    private fun closestApproach(scene: AuthBookScene): Float {
        val sizes = sizes(scene)
        val hero =
            listOf(scene.mark, scene.wordmark)
                .map { Rect(it.left, it.top - HeroFloatDistance, it.right, it.bottom + HeroFloatDistance) } +
                listOfNotNull(scene.title, scene.subtitle, scene.content)
        return placeAuthBooks(AuthBooks, sizes, scene)
            .withIndex()
            .filter { it.value.visibility > 0f }
            .minOfOrNull { (index, placement) ->
                val reach = AuthBooks[index].reach(sizes[index])
                val rest = Rect(placement.topLeft, sizes[index])
                val swept = Rect(rest.left - reach.x, rest.top - reach.y, rest.right + reach.x, rest.bottom + reach.y)
                hero.minOf { gap(swept, it) }
            } ?: Float.MAX_VALUE
    }

    @Test
    fun visibleBooksKeepTheirDistanceFromTheHeroOnEveryScreen() {
        for (width in listOf(320f, 360f, 411f, 480f, 800f, 1280f)) {
            for (logoTop in listOf(60f, 104f, 140f, 180f, 220f, 270f, 340f)) {
                for (logoWidth in listOf(132f, 156f, 249f)) {
                    for (titleWidth in listOf(120f, 181f, min(350f, width - 48f))) {
                        val scene = scene(width, logoTop, logoWidth, titleWidth, min(325f, width - 48f), back = logoWidth < 200f)
                        assertTrue("$scene", closestApproach(scene) >= HeroClearance - 0.01f)
                    }
                }
            }
        }
    }

    @Test
    fun theBookAtTheLeftEdgeStaysWellClearOfTheBookmark() {
        for (width in listOf(320f, 360f, 411f, 480f, 800f)) {
            for (logoTop in listOf(60f, 104f, 180f, 270f)) {
                for (logoWidth in listOf(132f, 156f, 196f, 249f)) {
                    val scene = scene(width, logoTop, logoWidth, subtitleWidth = width - 48f, back = logoWidth < 180f)
                    val sizes = sizes(scene)
                    val book = placeAuthBooks(AuthBooks, sizes, scene)[LEFT_BOOK]
                    if (book.visibility == 0f) continue
                    val right = book.topLeft.x + sizes[LEFT_BOOK].width + AuthBooks[LEFT_BOOK].reach(sizes[LEFT_BOOK]).x
                    assertTrue("$scene", scene.mark.left - right >= LeftBookMarkClearance - 0.01f)
                }
            }
        }
    }

    @Test
    fun booksFollowTheLogoWithoutJumpsWhileTheFormOpens() {
        val frames =
            (270 downTo 60).map { logoTop ->
                val scene = scene(logoTop = logoTop.toFloat())
                placeAuthBooks(AuthBooks, sizes(scene), scene)
            }
        frames.zipWithNext { before, after ->
            before.zip(after) { a, b ->
                assertTrue("fade jumped: $a -> $b", abs(a.visibility - b.visibility) <= 0.25f)
                if (min(a.visibility, b.visibility) > 0f) {
                    assertTrue("moved too far: $a -> $b", (a.topLeft - b.topLeft).getDistance() <= 20f)
                }
            }
        }
    }

    @Test
    fun growingContentSpendsTheAirBeforeTheLogoSize() {
        val roomy = fitAuthHero(room = 400f, restingAir = 150f, minLogoHeight = 84f, maxLogoHeight = 110f)
        val tight = fitAuthHero(room = 130f, restingAir = 150f, minLogoHeight = 84f, maxLogoHeight = 110f)
        val tighter = fitAuthHero(room = 95f, restingAir = 150f, minLogoHeight = 84f, maxLogoHeight = 110f)
        val scrolling = fitAuthHero(room = -50f, restingAir = 150f, minLogoHeight = 84f, maxLogoHeight = 110f)
        assertEquals(AuthHeroFit(150f, 110f), roomy)
        assertEquals(AuthHeroFit(20f, 110f), tight)
        assertEquals(AuthHeroFit(0f, 95f), tighter)
        assertEquals(AuthHeroFit(0f, 84f), scrolling)
    }

    @Test
    fun aTallPhoneShowsEveryBook() {
        val scene = scene()
        val partlyHidden = placeAuthBooks(AuthBooks, sizes(scene), scene).map { it.visibility }.filter { it < 1f }
        assertEquals(emptyList<Float>(), partlyHidden)
    }

    @Test
    fun theScreenEdgeCropsAThirdOfTheLeftBookAndNoOther() {
        for (width in listOf(360f, 411f, 480f)) {
            val scene = scene(width = width, logoWidth = width * 249f / 411f, subtitleWidth = width - 48f)
            val sizes = sizes(scene)
            placeAuthBooks(AuthBooks, sizes, scene).forEachIndexed { index, book ->
                if (index == LEFT_BOOK) {
                    assertEquals("$width dp", -sizes[index].width / 3, book.topLeft.x, 0.1f)
                } else {
                    assertTrue("$width dp, book $index", book.topLeft.x >= 0f && book.topLeft.x + sizes[index].width <= width)
                }
            }
        }
    }

    @Test
    fun theRegisterScreenKeepsBooksOnBothSidesOfItsSmallLogo() {
        for (titleWidth in listOf(216f, 290f)) {
            val scene = scene(logoTop = 60f, logoWidth = 132f, titleWidth = titleWidth, subtitleWidth = 354f, back = true)
            val visible = placeAuthBooks(AuthBooks, sizes(scene), scene).filter { it.visibility > 0.99f }
            assertTrue("left", visible.any { it.topLeft.x < scene.mark.left })
            assertTrue("right", visible.any { it.topLeft.x > scene.wordmark.right })
        }
    }

    @Test
    fun aShortSkyDropsBooksInsteadOfOverlapping() {
        val scene = scene(logoTop = 104f, logoWidth = 156f, subtitleWidth = null, back = true)
        val sizes = sizes(scene)
        val shown =
            placeAuthBooks(AuthBooks, sizes, scene)
                .mapIndexedNotNull { index, book -> if (book.visibility > 0f) Rect(book.topLeft, sizes[index]) else null }
        assertTrue(shown.size < AuthBooks.size)
        shown.forEachIndexed { index, a -> shown.drop(index + 1).forEach { b -> assertTrue(gap(a, b) > 0f) } }
    }

    private companion object {
        val LEFT_BOOK = AuthBooks.indexOfFirst { it.anchor == AuthBookAnchor.LEFT_OF_LOGO }
    }
}
