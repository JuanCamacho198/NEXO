package com.nexo.presentation.screen.cbz

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.request.transformations
import com.nexo.data.cbz.CbzPageRequest
import com.nexo.feature.reader.R
import com.nexo.presentation.viewmodel.reader.cbz.CbzAutoCropTransformation
import com.nexo.presentation.viewmodel.reader.cbz.CbzPageHalf
import com.nexo.presentation.viewmodel.reader.cbz.CbzPageHalfTransformation
import com.nexo.ui.icons.NexoIcons
import kotlin.math.abs

private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 4f
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val ZOOM_EPSILON = 1.02f
private const val MAX_DECODE_DIMENSION_PX = 2048
private val CBZ_CANVAS_BG = Color(0xFF0A0D14)
private val CBZ_ACCENT = Color(0xFFADC6FF)

/**
 * Pinch-to-zoom, double-tap zoom, and bounded-pan container for CBZ pages and spreads.
 *
 * At 1x zoom (`scale <= 1.02f`), single-finger horizontal drags are NOT consumed so
 * `HorizontalPager` and `LazyColumn` keep smooth native swiping/scrolling.
 */
@Composable
fun CbzZoomableContainer(
    resetKey: Any,
    onTapNormalizedX: (Float) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    var scale by remember(resetKey) { mutableFloatStateOf(MIN_ZOOM) }
    var offset by remember(resetKey) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    fun clampOffset(
        candidate: Offset,
        currentScale: Float,
    ): Offset {
        if (currentScale <= MIN_ZOOM || containerSize.width <= 0 || containerSize.height <= 0) {
            return Offset.Zero
        }
        val maxX = (containerSize.width * (currentScale - 1f)) / 2f
        val maxY = (containerSize.height * (currentScale - 1f)) / 2f
        return Offset(
            x = candidate.x.coerceIn(-maxX, maxX),
            y = candidate.y.coerceIn(-maxY, maxY),
        )
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(CBZ_CANVAS_BG)
                .onSizeChanged { containerSize = it }
                .pointerInput(resetKey) {
                    detectTapGestures(
                        onDoubleTap = { tapOffset ->
                            if (scale > ZOOM_EPSILON) {
                                scale = MIN_ZOOM
                                offset = Offset.Zero
                            } else {
                                val targetScale = DOUBLE_TAP_ZOOM
                                val centerX = size.width / 2f
                                val centerY = size.height / 2f
                                val desired =
                                    Offset(
                                        x = (centerX - tapOffset.x) * (targetScale - 1f),
                                        y = (centerY - tapOffset.y) * (targetScale - 1f),
                                    )
                                scale = targetScale
                                offset = clampOffset(desired, targetScale)
                            }
                        },
                        onTap = { tapOffset ->
                            val normalizedX =
                                if (size.width > 0) {
                                    (tapOffset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0.5f
                                }
                            onTapNormalizedX(normalizedX)
                        },
                    )
                }.pointerInput(resetKey) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2) {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroidSize = event.calculateCentroidSize(useCurrent = false)
                                if (centroidSize > 0f || zoomChange != 1f) {
                                    val newScale = (scale * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
                                    val newOffset =
                                        if (newScale <= ZOOM_EPSILON) {
                                            Offset.Zero
                                        } else {
                                            clampOffset(offset + panChange, newScale)
                                        }
                                    scale = newScale
                                    offset = newOffset
                                    event.changes.forEach { change ->
                                        if (change.positionChanged()) change.consume()
                                    }
                                }
                            } else if (pressedCount == 1 && scale > ZOOM_EPSILON) {
                                val panChange = event.calculatePan()
                                if (panChange != Offset.Zero) {
                                    val candidate = offset + panChange
                                    val clamped = clampOffset(candidate, scale)
                                    val consumedHorizontally = abs(clamped.x - offset.x) > 0.5f
                                    val consumedVertically = abs(clamped.y - offset.y) > 0.5f
                                    offset = clamped
                                    if (consumedHorizontally || consumedVertically) {
                                        event.changes.forEach { change ->
                                            if (change.positionChanged()) change.consume()
                                        }
                                    }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        if (scale <= ZOOM_EPSILON) {
                            scale = MIN_ZOOM
                            offset = Offset.Zero
                        }
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

/**
 * Renders a single comic page (or one split half of a wide double-page spread) directly from
 * [filePath] via Coil 3's [CbzPageFetcher] with optional [CbzPageHalfTransformation],
 * [CbzAutoCropTransformation], and Compose [ColorFilter].
 */
@Composable
fun CbzPageImage(
    filePath: String,
    pageIndex: Int,
    fileModifiedMs: Long,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    half: CbzPageHalf = CbzPageHalf.FULL,
    autoCrop: Boolean = false,
    colorFilter: ColorFilter? = null,
) {
    val context = LocalContext.current
    val request =
        remember(filePath, pageIndex, fileModifiedMs, half, autoCrop) {
            val transforms =
                buildList {
                    if (half != CbzPageHalf.FULL) {
                        add(CbzPageHalfTransformation(half))
                    }
                    if (autoCrop) {
                        add(CbzAutoCropTransformation())
                    }
                }
            ImageRequest
                .Builder(context)
                .data(
                    CbzPageRequest(
                        filePath = filePath,
                        pageIndex = pageIndex,
                        fileModifiedMs = fileModifiedMs,
                    ),
                ).size(MAX_DECODE_DIMENSION_PX)
                .crossfade(false)
                .apply {
                    if (transforms.isNotEmpty()) {
                        allowHardware(false)
                        transformations(transforms)
                    }
                }.build()
        }

    SubcomposeAsyncImage(
        model = request,
        contentDescription = stringResource(R.string.cbz_page_content_description, pageIndex + 1),
        contentScale = contentScale,
        colorFilter = colorFilter,
        modifier = modifier,
        loading = {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    color = CBZ_ACCENT,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(28.dp),
                )
            }
        },
        error = {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = NexoIcons.CloudOff,
                    contentDescription = stringResource(R.string.cbz_page_load_error),
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(32.dp),
                )
            }
        },
    )
}

/** Convenience composable for a single zoomable CBZ page (or split half). */
@Composable
fun CbzZoomablePage(
    filePath: String,
    pageIndex: Int,
    fileModifiedMs: Long,
    onTapNormalizedX: (Float) -> Unit,
    modifier: Modifier = Modifier,
    half: CbzPageHalf = CbzPageHalf.FULL,
    autoCrop: Boolean = false,
    colorFilter: ColorFilter? = null,
) {
    CbzZoomableContainer(
        resetKey = "$filePath:$pageIndex:$half",
        onTapNormalizedX = onTapNormalizedX,
        modifier = modifier,
    ) {
        CbzPageImage(
            filePath = filePath,
            pageIndex = pageIndex,
            fileModifiedMs = fileModifiedMs,
            contentScale = ContentScale.Fit,
            half = half,
            autoCrop = autoCrop,
            colorFilter = colorFilter,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
