package com.nexo.presentation.screen.reader.quote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.res.ResourcesCompat
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.nexo.R
import com.nexo.domain.model.Book
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SWATCH_DP = 40
private const val COVER_DECODE_WIDTH = 540
private const val COVER_DECODE_HEIGHT = 810

private fun loadFonts(context: Context): QuoteFonts {
    fun font(id: Int): Typeface = ResourcesCompat.getFont(context, id) ?: Typeface.SANS_SERIF
    val regular = font(R.font.inter_regular)
    return QuoteFonts(
        serif = Typeface.SERIF,
        sansSemibold = font(R.font.inter_semibold),
        sansItalic = Typeface.create(regular, Typeface.ITALIC),
        sansBold = font(R.font.inter_bold),
    )
}

private suspend fun loadCover(
    context: Context,
    path: String?,
): Bitmap? {
    val source = path?.takeIf { it.isNotBlank() } ?: return null
    val request =
        ImageRequest
            .Builder(context)
            .data(source)
            .size(COVER_DECODE_WIDTH, COVER_DECODE_HEIGHT)
            .allowHardware(false)
            .build()
    val result = SingletonImageLoader.get(context).execute(request)
    return (result as? SuccessResult)?.image?.toBitmap()
}

private fun QuotePaper.label(context: Context): String =
    context.getString(
        when (this) {
            QuotePaper.IVORY -> R.string.quote_card_paper_ivory
            QuotePaper.WHITE -> R.string.quote_card_paper_white
            QuotePaper.KRAFT -> R.string.quote_card_paper_kraft
            QuotePaper.PARCHMENT -> R.string.quote_card_paper_parchment
            QuotePaper.LINED -> R.string.quote_card_paper_lined
            QuotePaper.NIGHT -> R.string.quote_card_paper_night
        },
    )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuoteCardEditor(
    text: String,
    loadBook: suspend () -> Book?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefsStore = remember { QuoteCardPrefs(context) }
    val fonts = remember { loadFonts(context) }
    var prefs by remember { mutableStateOf(prefsStore.load()) }
    var coverBackground by remember { mutableStateOf(true) }
    var book by remember { mutableStateOf<Book?>(null) }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var bookReady by remember { mutableStateOf(false) }
    var rendered by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(Unit) {
        val loaded = loadBook()
        book = loaded
        cover = loadCover(context, loaded?.coverPath)
        bookReady = true
    }
    LaunchedEffect(bookReady, prefs, coverBackground) {
        if (!bookReady) return@LaunchedEffect
        val input =
            QuoteCardInput(
                text = text,
                title = book?.title.orEmpty(),
                author = book?.author.orEmpty(),
                cover = cover,
                paper = prefs.paper,
                format = prefs.format,
                coverBackground = coverBackground,
            )
        rendered = withContext(Dispatchers.Default) { QuoteCardRenderer.render(input, fonts) }
    }

    fun withBitmap(action: suspend (Bitmap) -> Unit) {
        val bitmap = rendered ?: return
        scope.launch { action(bitmap) }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.quote_card_close))
                    }
                    Text(stringResource(R.string.quote_card_title), style = MaterialTheme.typography.titleMedium)
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                    rendered?.let { bitmap ->
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.quote_card_preview_description),
                            modifier =
                                Modifier
                                    .aspectRatio(bitmap.width / bitmap.height.toFloat())
                                    .clip(RoundedCornerShape(12.dp)),
                        )
                    }
                }
                EditorControls(
                    prefs = prefs,
                    coverBackground = coverBackground,
                    hasCover = cover != null,
                    exportEnabled = rendered != null,
                    onPrefs = {
                        prefs = it
                        prefsStore.save(it)
                    },
                    onCoverBackground = { coverBackground = it },
                    onShare = {
                        withBitmap { bitmap ->
                            val file = withContext(Dispatchers.IO) { runCatching { QuoteCardExport.cacheFile(context, bitmap) }.getOrNull() }
                            if (file == null) {
                                Toast.makeText(context, R.string.quote_card_share_failed, Toast.LENGTH_SHORT).show()
                            } else {
                                context.startActivity(QuoteCardExport.shareIntent(context, file))
                            }
                        }
                    },
                    onSave = {
                        withBitmap { bitmap ->
                            val ok =
                                withContext(Dispatchers.IO) {
                                    QuoteCardExport.saveToGallery(context, bitmap, "nexo-cita-${System.currentTimeMillis()}")
                                }
                            Toast.makeText(context, if (ok) R.string.quote_card_saved else R.string.quote_card_save_failed, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorControls(
    prefs: QuotePrefs,
    coverBackground: Boolean,
    hasCover: Boolean,
    exportEnabled: Boolean,
    onPrefs: (QuotePrefs) -> Unit,
    onCoverBackground: (Boolean) -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            QuotePaper.entries.forEach { paper ->
                val selected = paper == prefs.paper
                Box(
                    modifier =
                        Modifier
                            .size(SWATCH_DP.dp)
                            .clip(CircleShape)
                            .background(Color(paper.base))
                            .border(
                                BorderStroke(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
                                CircleShape,
                            ).semantics { contentDescription = paper.label(context) }
                            .clickable { onPrefs(prefs.copy(paper = paper)) },
                )
            }
        }
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            QuoteFormat.entries.forEachIndexed { index, format ->
                SegmentedButton(
                    selected = format == prefs.format,
                    onClick = { onPrefs(prefs.copy(format = format)) },
                    shape = SegmentedButtonDefaults.itemShape(index, QuoteFormat.entries.size),
                ) {
                    Text(stringResource(if (format == QuoteFormat.POST) R.string.quote_card_format_post else R.string.quote_card_format_story))
                }
            }
        }
        if (hasCover) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.quote_card_cover_background), modifier = Modifier.weight(1f))
                Switch(checked = coverBackground, onCheckedChange = onCoverBackground)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onSave, enabled = exportEnabled, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.quote_card_save))
            }
            Button(onClick = onShare, enabled = exportEnabled, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.quote_card_share))
            }
        }
    }
}
