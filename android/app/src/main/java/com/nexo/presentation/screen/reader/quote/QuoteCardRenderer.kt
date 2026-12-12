package com.nexo.presentation.screen.reader.quote

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

data class QuoteCardInput(
    val text: String,
    val title: String,
    val author: String,
    val cover: Bitmap?,
    val paper: QuotePaper,
    val format: QuoteFormat,
    val coverBackground: Boolean = true,
)

data class QuoteFonts(
    val serif: Typeface = Typeface.SERIF,
    val sansSemibold: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
    val sansItalic: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.ITALIC),
    val sansBold: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD),
)

private const val BLUR_RADIUS = 48
private const val BLUR_DOWNSCALE = 4
private const val BLUR_PASSES = 3
private const val FALLBACK_TOP = 0xFF1B2333.toInt()
private const val FALLBACK_BOTTOM = 0xFF0B0F17.toInt()
private const val GRADIENT_TOP_ALPHA = 0.30f
private const val GRADIENT_BOTTOM_ALPHA = 0.60f
private const val DARKEN_TOP = 0.40f
private const val DARKEN_BOTTOM = 0.70f
private const val SHADOW_BLUR = 60f
private const val SHADOW_DY = 24f
private const val SHADOW_ALPHA = 0.35f
private const val OPEN_QUOTE_SIZE = 160f
private const val OPEN_QUOTE_ALPHA = 0.18f
private const val OPEN_QUOTE_X = 40f
private const val OPEN_QUOTE_BASELINE = 150f
private const val BASELINE_FACTOR = 0.32f
private const val DIVIDER_WIDTH = 48f
private const val DIVIDER_ALPHA = 0.35f
private const val ATTRIBUTION_ALPHA = 0.7f
private const val THUMB_RADIUS = 6f
private const val THUMB_GAP = 20f
private const val AUTHOR_SIZE = 30f
private const val TITLE_SIZE = 26f
private const val AUTHOR_LINE = 36f
private const val TITLE_LINE = 32f
private const val AUTHOR_ASCENT = 28f
private const val TITLE_ASCENT = 25f
private const val FOOTER_SIZE = 26f
private const val FOOTER_SPACING = 4f
private const val FOOTER_ALPHA = 0.7f
private const val GRAIN_DENSITY = 0.015f
private const val GRAIN_ALPHA = 0.06f
private const val NIGHT_GRAIN_ALPHA = 0.05f
private const val FIBER_AREA = 90f
private const val FIBER_MIN = 6f
private const val FIBER_RANGE = 12f
private const val FIBER_ALPHA = 0.08f
private const val VIGNETTE_ALPHA = 0.14f
private const val VIGNETTE_INNER = 0.35f
private const val RULE_WIDTH = 2f
private const val MARGIN_X = 56f
private const val UNDERLINE_OFFSET = 0.12f
private const val AVERAGE_SAMPLE = 16
private const val FULL_ALPHA = 255
private const val LINE_COLOR = 0x9DB7D5
private const val LINE_ALPHA = 0.45f
private const val MARGIN_COLOR = 0xE08A8A
private const val MARGIN_ALPHA = 0.6f
private const val KRAFT_LIGHT = 0xFFF0D2
private const val ELLIPSIS = "…"

object QuoteCardRenderer {
    fun render(
        input: QuoteCardInput,
        fonts: QuoteFonts = QuoteFonts(),
    ): Bitmap {
        val format = input.format
        val bitmap = createBitmap(format.width, format.height)
        val canvas = Canvas(bitmap)
        val text = normalizeQuote(input.text)
        val hasCover = input.cover != null

        val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fonts.serif }
        val fit =
            fitQuote(text, cardTextWidth(format), maxQuoteHeight(format, hasCover)) { s, size ->
                measurePaint.textSize = size
                measurePaint.measureText(s)
            }
        val layout = computeLayout(format, hasCover, fit.height)
        val firstBaseline = layout.quoteTop + fit.lineHeight / 2f + fit.size * BASELINE_FACTOR

        paintBackground(canvas, layout, input)
        paintCard(canvas, layout, input.paper)
        paintTexture(canvas, input.paper, layout, fit.lineHeight, firstBaseline)
        paintQuote(canvas, input.paper, layout, fit, firstBaseline, fonts)
        paintAttribution(canvas, input, layout, fonts)
        paintFooter(canvas, layout, fonts)
        return bitmap
    }

    private fun paintBackground(
        canvas: Canvas,
        layout: QuoteCardLayout,
        input: QuoteCardInput,
    ) {
        val w = layout.width.toFloat()
        val h = layout.height.toFloat()
        val cover = input.cover
        val top: Int
        val bottom: Int
        if (cover != null && input.coverBackground) {
            canvas.drawColor(Color.BLACK)
            val blurred = blurredBackdrop(cover, layout.width, layout.height)
            canvas.drawBitmap(blurred, null, RectF(0f, 0f, w, h), Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG))
            blurred.recycle()
            top = Color.argb((GRADIENT_TOP_ALPHA * FULL_ALPHA).toInt(), 0, 0, 0)
            bottom = Color.argb((GRADIENT_BOTTOM_ALPHA * FULL_ALPHA).toInt(), 0, 0, 0)
        } else if (cover != null) {
            val average = averageColor(cover)
            top = darken(average, DARKEN_TOP)
            bottom = darken(average, DARKEN_BOTTOM)
        } else {
            top = FALLBACK_TOP
            bottom = FALLBACK_BOTTOM
        }
        val paint = Paint().apply { shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP) }
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    private fun blurredBackdrop(
        cover: Bitmap,
        width: Int,
        height: Int,
    ): Bitmap {
        val smallW = width / BLUR_DOWNSCALE
        val smallH = height / BLUR_DOWNSCALE
        val small = createBitmap(smallW, smallH)
        val scale = max(smallW / cover.width.toFloat(), smallH / cover.height.toFloat())
        val dw = cover.width * scale
        val dh = cover.height * scale
        Canvas(small).drawBitmap(
            cover,
            null,
            RectF((smallW - dw) / 2f, (smallH - dh) / 2f, (smallW + dw) / 2f, (smallH + dh) / 2f),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        val pixels = IntArray(smallW * smallH)
        small.getPixels(pixels, 0, smallW, 0, 0, smallW, smallH)
        val radius = BLUR_RADIUS / BLUR_DOWNSCALE / 2
        repeat(BLUR_PASSES) {
            boxBlur(pixels, smallW, smallH, radius, horizontal = true)
            boxBlur(pixels, smallW, smallH, radius, horizontal = false)
        }
        small.setPixels(pixels, 0, smallW, 0, 0, smallW, smallH)
        val half = small.scale(width / 2, height / 2, true)
        small.recycle()
        return half
    }

    private fun boxBlur(
        pixels: IntArray,
        width: Int,
        height: Int,
        radius: Int,
        horizontal: Boolean,
    ) {
        val lines = if (horizontal) height else width
        val length = if (horizontal) width else height
        val stride = if (horizontal) 1 else width
        val window = radius * 2 + 1
        val source = IntArray(length)
        for (line in 0 until lines) {
            val base = if (horizontal) line * width else line
            for (i in 0 until length) source[i] = pixels[base + i * stride]
            var r = 0
            var g = 0
            var b = 0
            for (k in -radius..radius) {
                val c = source[k.coerceIn(0, length - 1)]
                r += Color.red(c)
                g += Color.green(c)
                b += Color.blue(c)
            }
            for (i in 0 until length) {
                pixels[base + i * stride] = Color.rgb(r / window, g / window, b / window)
                val out = source[(i - radius).coerceIn(0, length - 1)]
                val inn = source[(i + radius + 1).coerceIn(0, length - 1)]
                r += Color.red(inn) - Color.red(out)
                g += Color.green(inn) - Color.green(out)
                b += Color.blue(inn) - Color.blue(out)
            }
        }
    }

    private fun averageColor(cover: Bitmap): Int {
        val sample = cover.scale(AVERAGE_SAMPLE, AVERAGE_SAMPLE, true)
        var r = 0L
        var g = 0L
        var b = 0L
        for (y in 0 until AVERAGE_SAMPLE) {
            for (x in 0 until AVERAGE_SAMPLE) {
                val c = sample.getPixel(x, y)
                r += Color.red(c)
                g += Color.green(c)
                b += Color.blue(c)
            }
        }
        val n = AVERAGE_SAMPLE * AVERAGE_SAMPLE
        if (sample !== cover) sample.recycle()
        return Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun darken(
        color: Int,
        amount: Float,
    ): Int {
        val k = 1f - amount
        return Color.rgb((Color.red(color) * k).toInt(), (Color.green(color) * k).toInt(), (Color.blue(color) * k).toInt())
    }

    private fun cardRect(layout: QuoteCardLayout) = RectF(layout.card.x, layout.card.y, layout.card.x + layout.card.w, layout.card.y + layout.card.h)

    private fun paintCard(
        canvas: Canvas,
        layout: QuoteCardLayout,
        paper: QuotePaper,
    ) {
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = paper.base
                setShadowLayer(SHADOW_BLUR, 0f, SHADOW_DY, withAlpha(Color.BLACK, SHADOW_ALPHA))
            }
        canvas.drawRoundRect(cardRect(layout), CARD_RADIUS, CARD_RADIUS, paint)
    }

    private fun paintTexture(
        canvas: Canvas,
        paper: QuotePaper,
        layout: QuoteCardLayout,
        lineHeight: Float,
        firstBaseline: Float,
    ) {
        val card = layout.card
        val rand = Random(seedFor(paper.name.lowercase()))
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(cardRect(layout), CARD_RADIUS, CARD_RADIUS, Path.Direction.CW) })
        when (paper) {
            QuotePaper.IVORY -> grain(canvas, card, rand, withAlpha(paper.ink, GRAIN_ALPHA))
            QuotePaper.NIGHT -> grain(canvas, card, rand, withAlpha(Color.WHITE, NIGHT_GRAIN_ALPHA))
            QuotePaper.KRAFT -> fibers(canvas, card, rand, paper)
            QuotePaper.PARCHMENT -> {
                grain(canvas, card, rand, withAlpha(paper.ink, GRAIN_ALPHA))
                vignette(canvas, card, paper)
            }
            QuotePaper.LINED -> ruledLines(canvas, layout, lineHeight, firstBaseline)
            QuotePaper.WHITE -> Unit
        }
        canvas.restore()
    }

    private fun grain(
        canvas: Canvas,
        card: QuoteRect,
        rand: Random,
        color: Int,
    ) {
        val paint = Paint().apply { this.color = color }
        val count = Math.round(card.w * card.h * GRAIN_DENSITY)
        repeat(count) {
            val x = floor(card.x + rand.nextFloat() * card.w)
            val y = floor(card.y + rand.nextFloat() * card.h)
            canvas.drawRect(x, y, x + 1f, y + 1f, paint)
        }
    }

    private fun fibers(
        canvas: Canvas,
        card: QuoteRect,
        rand: Random,
        paper: QuotePaper,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f }
        val dark = withAlpha(paper.ink, FIBER_ALPHA)
        val light = withAlpha(KRAFT_LIGHT or Color.BLACK, FIBER_ALPHA)
        repeat(Math.round(card.w * card.h / FIBER_AREA)) {
            val x = card.x + rand.nextFloat() * card.w
            val y = card.y + rand.nextFloat() * card.h
            val length = FIBER_MIN + rand.nextFloat() * FIBER_RANGE
            val angle = rand.nextFloat() * PI.toFloat() * 2f
            paint.color = if (rand.nextBoolean()) dark else light
            canvas.drawLine(x, y, x + cos(angle) * length, y + sin(angle) * length, paint)
        }
    }

    private fun vignette(
        canvas: Canvas,
        card: QuoteRect,
        paper: QuotePaper,
    ) {
        val cx = card.x + card.w / 2f
        val cy = card.y + card.h / 2f
        val outer = hypot(card.w, card.h) / 2f
        val inner = min(card.w, card.h) * VIGNETTE_INNER
        val paint =
            Paint().apply {
                shader =
                    RadialGradient(
                        cx,
                        cy,
                        outer,
                        intArrayOf(withAlpha(paper.ink, 0f), withAlpha(paper.ink, 0f), withAlpha(paper.ink, VIGNETTE_ALPHA)),
                        floatArrayOf(0f, inner / outer, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }
        canvas.drawRect(card.x, card.y, card.x + card.w, card.y + card.h, paint)
    }

    private fun ruledLines(
        canvas: Canvas,
        layout: QuoteCardLayout,
        lineHeight: Float,
        firstBaseline: Float,
    ) {
        val card = layout.card
        val paint = Paint().apply { strokeWidth = RULE_WIDTH }
        paint.color = withAlpha(LINE_COLOR or Color.BLACK, LINE_ALPHA)
        val underline = firstBaseline + lineHeight * UNDERLINE_OFFSET
        var y = underline - floor((underline - card.y) / lineHeight) * lineHeight
        while (y < layout.dividerY) {
            canvas.drawLine(card.x, y, card.x + card.w, y, paint)
            y += lineHeight
        }
        paint.color = withAlpha(MARGIN_COLOR or Color.BLACK, MARGIN_ALPHA)
        canvas.drawLine(card.x + MARGIN_X, card.y, card.x + MARGIN_X, card.y + card.h, paint)
    }

    private fun paintQuote(
        canvas: Canvas,
        paper: QuotePaper,
        layout: QuoteCardLayout,
        fit: QuoteFit,
        firstBaseline: Float,
        fonts: QuoteFonts,
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fonts.serif }
        paint.textSize = OPEN_QUOTE_SIZE
        paint.color = withAlpha(paper.ink, OPEN_QUOTE_ALPHA)
        canvas.drawText("“", layout.card.x + OPEN_QUOTE_X, layout.card.y + OPEN_QUOTE_BASELINE, paint)

        paint.textSize = fit.size
        paint.color = paper.ink
        fit.lines.forEachIndexed { i, line ->
            canvas.drawText(line, layout.textX, firstBaseline + i * fit.lineHeight, paint)
        }

        val rule = Paint().apply { color = withAlpha(paper.ink, DIVIDER_ALPHA) }
        canvas.drawRect(layout.textX, layout.dividerY, layout.textX + DIVIDER_WIDTH, layout.dividerY + DIVIDER_HEIGHT, rule)
    }

    private fun paintAttribution(
        canvas: Canvas,
        input: QuoteCardInput,
        layout: QuoteCardLayout,
        fonts: QuoteFonts,
    ) {
        val rowTop = layout.attributionTop
        var textLeft = layout.textX
        input.cover?.let { cover ->
            val dest = RectF(layout.textX, rowTop, layout.textX + THUMB_WIDTH, rowTop + THUMB_HEIGHT)
            val scale = max(THUMB_WIDTH / cover.width.toFloat(), THUMB_HEIGHT / cover.height.toFloat())
            val dw = cover.width * scale
            val dh = cover.height * scale
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(dest, THUMB_RADIUS, THUMB_RADIUS, Path.Direction.CW) })
            canvas.drawBitmap(
                cover,
                null,
                RectF(dest.centerX() - dw / 2f, dest.centerY() - dh / 2f, dest.centerX() + dw / 2f, dest.centerY() + dh / 2f),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
            )
            canvas.restore()
            textLeft += THUMB_WIDTH + THUMB_GAP
        }
        val maxWidth = layout.textX + layout.textWidth - textLeft
        val author = input.author.trim()
        val title = input.title.trim()
        val blockHeight = (if (author.isNotEmpty()) AUTHOR_LINE else 0f) + (if (title.isNotEmpty()) TITLE_LINE else 0f)
        var y = rowTop + (layout.attributionHeight - blockHeight) / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(input.paper.ink, ATTRIBUTION_ALPHA) }
        if (author.isNotEmpty()) {
            paint.typeface = fonts.sansSemibold
            paint.textSize = AUTHOR_SIZE
            canvas.drawText(ellipsize(paint, author, maxWidth), textLeft, y + AUTHOR_ASCENT, paint)
            y += AUTHOR_LINE
        }
        if (title.isNotEmpty()) {
            paint.typeface = fonts.sansItalic
            paint.textSize = TITLE_SIZE
            canvas.drawText(ellipsize(paint, title, maxWidth), textLeft, y + TITLE_ASCENT, paint)
        }
    }

    private fun paintFooter(
        canvas: Canvas,
        layout: QuoteCardLayout,
        fonts: QuoteFonts,
    ) {
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = fonts.sansBold
                textSize = FOOTER_SIZE
                letterSpacing = FOOTER_SPACING / FOOTER_SIZE
                color = withAlpha(Color.WHITE, FOOTER_ALPHA)
                textAlign = Paint.Align.CENTER
            }
        canvas.drawText("NEXO", layout.width / 2f + FOOTER_SPACING / 2f, layout.footerBaseline, paint)
    }

    private fun ellipsize(
        paint: Paint,
        text: String,
        maxWidth: Float,
    ): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end).trimEnd() + ELLIPSIS) > maxWidth) end -= 1
        return text.substring(0, end).trimEnd() + ELLIPSIS
    }

    private fun withAlpha(
        color: Int,
        alpha: Float,
    ): Int = Color.argb((alpha * FULL_ALPHA).toInt(), Color.red(color), Color.green(color), Color.blue(color))
}
