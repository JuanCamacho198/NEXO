package com.nexo.presentation.screen.reader.quote

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QuoteCardRendererTest {
    private fun cover(): Bitmap = createBitmap(120, 180).apply { eraseColor(Color.rgb(160, 60, 40)) }

    private fun input(
        format: QuoteFormat = QuoteFormat.POST,
        paper: QuotePaper = QuotePaper.IVORY,
        text: String = "El gen egoísta es una metáfora.",
        cover: Bitmap? = cover(),
    ) = QuoteCardInput(text, "El gen egoísta", "Richard Dawkins", cover, paper, format)

    private fun hash(bitmap: Bitmap): String {
        val buffer = ByteBuffer.allocate(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(buffer)
        return MessageDigest.getInstance("SHA-256").digest(buffer.array()).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun render_outputSizeMatchesFormat() {
        QuoteFormat.entries.forEach { format ->
            val bitmap = QuoteCardRenderer.render(input(format = format))
            assertEquals(format.width, bitmap.width)
            assertEquals(format.height, bitmap.height)
        }
        assertEquals(1350, QuoteCardRenderer.render(input(format = QuoteFormat.POST)).height)
        assertEquals(1920, QuoteCardRenderer.render(input(format = QuoteFormat.STORY)).height)
    }

    @Test
    fun render_sameInputTwiceIsPixelIdentical() {
        QuotePaper.entries.forEach { paper ->
            assertEquals(hash(QuoteCardRenderer.render(input(paper = paper))), hash(QuoteCardRenderer.render(input(paper = paper))))
        }
    }

    @Test
    fun render_differentPapersDiffer() {
        assertTrue(hash(QuoteCardRenderer.render(input(paper = QuotePaper.IVORY))) != hash(QuoteCardRenderer.render(input(paper = QuotePaper.NIGHT))))
    }

    @Test
    fun render_withoutCoverStillRenders() {
        val bitmap = QuoteCardRenderer.render(input(cover = null))
        assertEquals(QuoteFormat.POST.width, bitmap.width)
    }
}
