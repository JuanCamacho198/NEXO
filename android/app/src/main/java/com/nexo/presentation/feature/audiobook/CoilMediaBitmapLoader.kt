package com.nexo.presentation.feature.audiobook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Media3 cover-art loader backed by the app's Coil 3 [ImageLoader]: local
 * `file://` covers, redirected Archive.org artwork and regular `https://`
 * covers all go through the same OkHttp-powered pipeline used by the UI.
 * Every failure resolves to a failed future instead of throwing into the
 * playback service.
 */
@OptIn(UnstableApi::class)
class CoilMediaBitmapLoader(
    context: Context,
    private val imageLoader: ImageLoader = SingletonImageLoader.get(context),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : BitmapLoader {
    private val appContext = context.applicationContext

    override fun supportsMimeType(mimeType: String): Boolean = mimeType.trim().startsWith("image/", ignoreCase = true)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        try {
            val bitmap =
                if (data.isEmpty()) {
                    null
                } else {
                    BitmapFactory.decodeByteArray(data, 0, data.size)
                }
            if (bitmap != null) {
                future.set(bitmap)
            } else {
                future.setException(IOException("Unable to decode cover art bytes"))
            }
        } catch (err: Throwable) {
            future.setException(err)
        }
        return future
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        scope.launch {
            try {
                val request =
                    ImageRequest
                        .Builder(appContext)
                        .data(uri)
                        .size(COVER_ART_SIZE_PX, COVER_ART_SIZE_PX)
                        .allowHardware(false)
                        .build()
                val result = imageLoader.execute(request)
                val bitmap = (result as? SuccessResult)?.image?.toBitmap()
                if (bitmap != null) {
                    if (!future.isCancelled) future.set(bitmap)
                } else if (!future.isCancelled) {
                    future.setException(IOException("No cover bitmap for $uri"))
                }
            } catch (err: CancellationException) {
                if (!future.isCancelled) future.setException(err)
                throw err
            } catch (err: Throwable) {
                if (!future.isCancelled) future.setException(err)
            }
        }
        return future
    }

    private companion object {
        const val COVER_ART_SIZE_PX = 512
    }
}
