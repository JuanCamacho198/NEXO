package com.nexo.ui.components.atoms

import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.network.HttpException
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.error
import coil3.request.fallback
import coil3.request.placeholder
import com.nexo.debug.DebugLog
import com.nexo.ui.theme.NexoTheme
import java.io.IOException
import com.nexo.ui.R as UiR

/**
 * Small cover thumbnail for the library grid. Loads from a local
 * file path or a remote URL via Coil with an explicit 80×120 px
 * decode size and reports the loader state through [onImageState].
 * Sibling of [NexoBookCover], tuned for the in-library list
 * view.
 *
 * @param coverPath Absolute path to the cover image file on local
 *   storage or a remote URL string. When `null` or blank, the
 *   request resolves to `fallback(UiR.drawable.cover_placeholder)`.
 * @param modifier Modifier applied to the `AsyncImage`. Use it to set
 *   the rendered size — the decode size is fixed at 80×120 px and is
 *   decoupled from the render size.
 * @param onImageState Optional observer invoked on every state change
 *   of the underlying `AsyncImagePainter` (`Loading`, `Success`,
 *   `Error`, `Empty`). Useful for shimmer/placeholder swap-in logic.
 *
 * **Visual**: `AsyncImage` with `ContentScale.Crop`, clipped to
 * `MaterialTheme.shapes.small`. `crossfade(true)` is enabled.
 * **Behavior**: pure rendering. The `ImageRequest` is `remember`-ed
 * keyed on `coverPath`/`(context, density, coverPath)` to avoid
 * rebuilding the request on unrelated recompositions. Both memory
 * and disk cache policies are enabled.
 * **Recomposition**: recomposes when `coverPath` or `modifier`
 * change; [onImageState] is invoked from `AsyncImage`'s internal
 * `State`, not composition.
 */
@Composable
fun CoverThumbnail(
    coverPath: String?,
    modifier: Modifier = Modifier,
    onImageState: ((AsyncImagePainter.State) -> Unit)? = null,
    contentDescription: String? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val surfaceColor = MaterialTheme.colorScheme.surfaceVariant
    val imageRequest =
        remember(context, density, coverPath, surfaceColor) {
            val surface = ColorDrawable(surfaceColor.toArgb())
            ImageRequest
                .Builder(context)
                .data(coverPath?.takeIf { it.isNotBlank() })
                .size(
                    width = with(density) { 80.dp.toPx().toInt() },
                    height = with(density) { 120.dp.toPx().toInt() },
                ).placeholder(surface)
                .error(UiR.drawable.cover_error)
                .fallback(surface)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .crossfade(true)
                .build()
        }

    AsyncImage(
        model = imageRequest,
        onState = { state ->
            if (state is AsyncImagePainter.State.Error) {
                reportCoverLoadFailure(coverPath, state.result.throwable)
            }
            onImageState?.invoke(state)
        },
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(MaterialTheme.shapes.small),
    )
}

private const val TAG = "CoverThumbnail"

/**
 * Reports a Coil load failure at the severity it actually deserves.
 *
 * A missing or unresolvable cover (null/blank path, 404/network failure, or
 * deleted/corrupt cache file) is gracefully handled by Coil's visual fallback
 * (`cover_error`), so it is logged at WARN (or expected for remote network
 * failures) — visible in Logcat and the in-app log, never flooding Sentry with
 * error events (NEXO-ANDROID-H, NEXO-ANDROID-1X).
 */
internal fun reportCoverLoadFailure(
    coverPath: String?,
    cause: Throwable? = null,
) {
    if (coverPath.isNullOrBlank()) {
        DebugLog.warn(
            TAG,
            "CoverThumbnail: no cover to load for null/blank path. " +
                "This is a book without a cover, not an error.",
        )
    } else if (isRemoteCover(coverPath) && cause.isExpectedNetworkFailure()) {
        DebugLog.expected(TAG, "CoverThumbnail: remote cover unavailable for $coverPath (${cause?.javaClass?.simpleName})")
    } else {
        DebugLog.warn(TAG, "CoverThumbnail: cover load failed for $coverPath (${cause?.javaClass?.simpleName ?: "unknown"})")
    }
}

private fun isRemoteCover(coverPath: String): Boolean = coverPath.startsWith("http://") || coverPath.startsWith("https://")

private fun Throwable?.isExpectedNetworkFailure(): Boolean = this is HttpException || this is IOException

@Preview(showBackground = true)
@Composable
private fun CoverThumbnailPlaceholderDarkPreview() {
    NexoTheme(darkTheme = true) {
        CoverThumbnail(
            coverPath = null,
            modifier = Modifier.size(80.dp, 120.dp),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun CoverThumbnailPlaceholderLightPreview() {
    NexoTheme(darkTheme = false) {
        CoverThumbnail(
            coverPath = null,
            modifier = Modifier.size(80.dp, 120.dp),
        )
    }
}
