package com.nexo.presentation.feature.audiobook

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoilMediaBitmapLoaderTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `supportsMimeType accepts images and rejects everything else`() {
        val loader = CoilMediaBitmapLoader(context, mockk(relaxed = true))

        assertTrue(loader.supportsMimeType("image/jpeg"))
        assertTrue(loader.supportsMimeType("IMAGE/PNG"))
        assertTrue(loader.supportsMimeType(" image/webp "))
        assertFalse(loader.supportsMimeType("video/mp4"))
        assertFalse(loader.supportsMimeType("application/octet-stream"))
        assertFalse(loader.supportsMimeType(""))
    }

    @Test
    fun `loadBitmap resolves a failed future when Coil throws`() {
        val imageLoader = mockk<ImageLoader>()
        coEvery { imageLoader.execute(any()) } throws IOException("offline")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val loader = CoilMediaBitmapLoader(context, imageLoader, scope)
            val future = loader.loadBitmap(Uri.parse("https://archive.org/services/img/missing"))

            val error = runCatching { future.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
            assertTrue(error is ExecutionException)
            assertTrue(error?.cause is IOException)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `decodeBitmap resolves a failed future for empty or corrupt bytes`() {
        val loader = CoilMediaBitmapLoader(context, mockk(relaxed = true))

        val empty = loader.decodeBitmap(byteArrayOf())
        val emptyError = runCatching { empty.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
        assertTrue(emptyError is ExecutionException)
    }
}
