package com.nexo.ui.components

import android.provider.Settings
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.nexo.domain.text.SynopsisBlock
import com.nexo.domain.text.synopsisToBlocks
import com.nexo.ui.R

private const val CollapsedLines = 6
private const val ExpandMs = 200
private val FadeHeight = 48.dp

@Composable
fun BookSynopsis(
    text: String?,
    modifier: Modifier = Modifier,
    fadeColor: Color = MaterialTheme.colorScheme.background,
) {
    val blocks = remember(text) { synopsisToBlocks(text) }
    if (blocks.isEmpty()) return

    val annotated = remember(blocks) { blocks.toAnnotatedString() }
    var expanded by remember(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    val animate = rememberSystemAnimationsEnabled()

    Column(
        modifier =
            modifier.then(
                if (animate) Modifier.animateContentSize(tween(ExpandMs)) else Modifier,
            ),
    ) {
        Text(
            text = stringResource(R.string.book_synopsis_label),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Box {
            Text(
                text = annotated,
                style =
                    MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = FontFamily.Serif,
                        lineHeight = 1.6.em,
                    ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else CollapsedLines,
                overflow = TextOverflow.Clip,
                onTextLayout = { if (!expanded && it.hasVisualOverflow) overflows = true },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (overflows && !expanded) {
                                Modifier.bottomFade(fadeColor)
                            } else {
                                Modifier
                            },
                        ),
            )
        }
        if (overflows) {
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.align(Alignment.Start),
            ) {
                Text(
                    text =
                        stringResource(
                            if (expanded) R.string.book_synopsis_read_less else R.string.book_synopsis_read_more,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

private fun Modifier.bottomFade(color: Color): Modifier =
    drawWithContent {
        drawContent()
        val fade = FadeHeight.toPx().coerceAtMost(size.height)
        drawRect(
            brush =
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, color),
                    startY = size.height - fade,
                    endY = size.height,
                ),
            topLeft =
                androidx.compose.ui.geometry
                    .Offset(0f, size.height - fade),
            size =
                androidx.compose.ui.geometry
                    .Size(size.width, fade),
        )
    }

private fun List<SynopsisBlock>.toAnnotatedString(): AnnotatedString =
    buildAnnotatedString {
        forEachIndexed { index, block ->
            if (index > 0) append("\n\n")
            block.forEach { span ->
                val style =
                    SpanStyle(
                        fontStyle = if (span.em) FontStyle.Italic else null,
                        fontWeight = if (span.strong) FontWeight.Bold else null,
                    )
                withStyle(style) { append(span.text) }
            }
        }
    }

@Composable
private fun rememberSystemAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
}
