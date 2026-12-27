package com.nexo.ui.components.atoms

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.error
import coil3.request.fallback
import coil3.request.placeholder
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.theme.NexoTheme
import com.nexo.ui.R as UiR

/**
 * Book cover image atom with three render branches: loading spinner,
 * remote `AsyncImage` (Coil) with explicit decode size, or a fallback
 * `Book` icon. Always clipped to a rounded 8dp shape with a
 * `surfaceVariant` background so the placeholder area looks like a
 * card even when the image is missing.
 *
 * @param coverUrl Remote cover URL. When `null` or blank, the fallback
 *   icon branch is rendered (unless [isLoading] is `true`).
 * @param title Book title, used as the `contentDescription` for the
 *   remote image and fallback icon. When `null`, falls back to
 *   [contentDescription].
 * @param modifier Modifier applied to the outer `Box`. The size must
 *   be set by the caller (e.g. `Modifier.size(width = 96.dp, height = 136.dp)`).
 * @param isLoading When `true`, the loading branch is forced (overrides
 *   [coverUrl]). Renders a 32dp `CircularProgressIndicator` centered
 *   inside the box. Pass `false` once the surrounding data is ready.
 * @param contentDescription Accessibility label used when [title] is `null`.
 *   Resolved by the caller: this module owns no string resources, so the
 *   localized "Book cover" copy is passed in from the host.
 *
 * **Visual**: rounded 8dp `Box` filled with `colorScheme.surfaceVariant`.
 * On loading: 32dp `CircularProgressIndicator` in `colorScheme.primary`.
 * On image: `AsyncImage` with `ContentScale.Crop`, decoded at
 * 128×180 px (matches the rendered size on typical phone DPIs) with
 * placeholder/error/fallback drawables, `crossfade(true)`, and both
 * memory and disk cache policies enabled.
 * On fallback: 40dp outlined `Book` icon in `colorScheme.onSurfaceVariant`.
 * **Behavior**: pure rendering. The `ImageRequest` is `remember`-ed
 * keyed on `(context, density, coverUrl)` so it's only rebuilt when
 * the URL changes.
 * **Recomposition**: recomposes when `coverUrl`, `title`, or
 * `isLoading` change.
 */
@Composable
fun NexoBookCover(
    coverUrl: String? = null,
    title: String? = null,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    contentDescription: String = "",
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val resolvedContentDescription = title ?: contentDescription

    Box(
        modifier =
            modifier
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        when {
            isLoading -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(32.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            !coverUrl.isNullOrBlank() -> {
                var coverLoaded by remember(coverUrl) { mutableStateOf(false) }
                val imageRequest =
                    remember(context, density, coverUrl) {
                        ImageRequest
                            .Builder(context)
                            .data(coverUrl)
                            .size(
                                width = with(density) { 128.dp.toPx().toInt() },
                                height = with(density) { 180.dp.toPx().toInt() },
                            ).memoryCachePolicy(CachePolicy.ENABLED)
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .placeholder(UiR.drawable.cover_placeholder)
                            .error(UiR.drawable.cover_error)
                            .fallback(UiR.drawable.cover_placeholder)
                            .crossfade(true)
                            .build()
                    }
                AsyncImage(
                    model = imageRequest,
                    contentDescription = resolvedContentDescription,
                    onSuccess = { coverLoaded = true },
                    onError = { coverLoaded = false },
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .then(if (coverLoaded) Modifier.background(COVER_PAPER_BACKGROUND) else Modifier),
                    contentScale = ContentScale.Crop,
                )
            }
            else -> {
                Icon(
                    imageVector = NexoIcons.Book,
                    contentDescription = resolvedContentDescription,
                    modifier = Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Warm paper-white backdrop behind loaded covers so transparent PNG illustrations stay legible in dark mode. */
private val COVER_PAPER_BACKGROUND = Color(0xFFF7F5F0)

@Preview(showBackground = true)
@Composable
private fun BookCoverDarkPreview() {
    NexoTheme(darkTheme = true) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            NexoBookCover(
                coverUrl = null,
                title = "Sample Title",
                modifier = Modifier.size(width = 96.dp, height = 136.dp),
            )
            NexoBookCover(
                coverUrl = "https://example.com/cover.jpg",
                title = "Sample Title",
                modifier = Modifier.size(width = 96.dp, height = 136.dp),
            )
            NexoBookCover(
                coverUrl = null,
                title = "Sample Title",
                modifier = Modifier.size(width = 96.dp, height = 136.dp),
                isLoading = true,
            )
        }
    }
}

/** Warm paper-white backdrop behind loaded covers so transparent PNG illustrations stay legible in dark mode. */
private val COVER_PAPER_BACKGROUND = Color(0xFFF7F5F0)

@Preview(showBackground = true)
@Composable
private fun BookCoverLightPreview() {
    NexoTheme(darkTheme = false) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            NexoBookCover(
                coverUrl = null,
                title = "Sample Title",
                modifier = Modifier.size(width = 96.dp, height = 136.dp),
            )
            NexoBookCover(
                coverUrl = "https://example.com/cover.jpg",
                title = "Sample Title",
                modifier = Modifier.size(width = 96.dp, height = 136.dp),
            )
            NexoBookCover(
                coverUrl = null,
                title = "Sample Title",
                modifier = Modifier.size(width = 96.dp, height = 136.dp),
                isLoading = true,
            )
        }
    }
}
