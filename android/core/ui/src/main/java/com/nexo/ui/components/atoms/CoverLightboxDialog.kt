package com.nexo.ui.components.atoms

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nexo.ui.R

private const val LIGHTBOX_BACKDROP_ALPHA = 0.88f
private const val CLOSE_BUTTON_BG_ALPHA = 0.5f
private const val MIN_ZOOM_SCALE = 1f
private const val MAX_ZOOM_SCALE = 4f
private const val DOUBLE_TAP_ZOOM_SCALE = 2.2f

/**
 * Fullscreen translucent lightbox for inspecting a book or audiobook cover
 * without cropping, with basic pinch-to-zoom, double-tap zoom, and tap-outside
 * or close-button dismissal.
 */
@Composable
fun CoverLightboxDialog(
    coverPath: String?,
    title: String? = null,
    onDismiss: () -> Unit,
) {
    if (coverPath.isNullOrBlank()) return
    val context = LocalContext.current
    val imageRequest =
        remember(context, coverPath) {
            ImageRequest
                .Builder(context)
                .data(coverPath)
                .crossfade(true)
                .build()
        }
    var scale by remember(coverPath) { mutableFloatStateOf(MIN_ZOOM_SCALE) }
    var offset by remember(coverPath) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    val backdropInteraction = remember { MutableInteractionSource() }

    Dialog(
        onDismissRequest = onDismiss,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = LIGHTBOX_BACKDROP_ALPHA))
                    .clickable(
                        interactionSource = backdropInteraction,
                        indication = null,
                        onClick = onDismiss,
                    ).onSizeChanged { viewportSize = it },
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 72.dp)
                        .pointerInput(coverPath) {
                            detectTapGestures(
                                onTap = {
                                    if (scale <= MIN_ZOOM_SCALE + 0.01f) {
                                        onDismiss()
                                    }
                                },
                                onDoubleTap = {
                                    if (scale > MIN_ZOOM_SCALE + 0.05f) {
                                        scale = MIN_ZOOM_SCALE
                                        offset = Offset.Zero
                                    } else {
                                        scale = DOUBLE_TAP_ZOOM_SCALE
                                    }
                                },
                            )
                        }.pointerInput(coverPath) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val nextScale = (scale * zoom).coerceIn(MIN_ZOOM_SCALE, MAX_ZOOM_SCALE)
                                if (nextScale <= MIN_ZOOM_SCALE + 0.01f) {
                                    scale = MIN_ZOOM_SCALE
                                    offset = Offset.Zero
                                } else {
                                    val maxX = (viewportSize.width * (nextScale - 1f)) / 2f
                                    val maxY = (viewportSize.height * (nextScale - 1f)) / 2f
                                    scale = nextScale
                                    offset =
                                        Offset(
                                            x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                                            y = (offset.y + pan.y).coerceIn(-maxY, maxY),
                                        )
                                }
                            }
                        },
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = title ?: stringResource(R.string.cover_lightbox_image_description),
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                )
            }

            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        .padding(16.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = CLOSE_BUTTON_BG_ALPHA)),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cover_lightbox_close),
                    tint = Color.White,
                )
            }

            title?.takeIf { it.isNotBlank() }?.let { caption ->
                Text(
                    text = caption,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White.copy(alpha = 0.9f),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                )
            }
        }
    }
}
