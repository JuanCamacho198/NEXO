@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class, kotlinx.coroutines.FlowPreview::class)

package com.nexo.presentation.screen.readium

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.nexo.domain.model.DictionaryMarkStyle
import com.nexo.presentation.viewmodel.DictionaryMarks
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import org.readium.r2.navigator.epub.EpubNavigatorFragment

private const val RESOURCE_SETTLE_MS = 350L

private data class DictionaryMarksInjectKey(
    val hrefWithoutFragment: String,
    val scrollMode: Boolean,
)

/**
 * Re-runs only when the chapter document (href without fragment) or scroll mode
 * changes, avoiding redundant JS evaluation on every page turn within the same
 * chapter. The script itself is also a no-op when the marks are already painted.
 */
@Composable
fun rememberDictionaryMarksBridge(
    navigatorFragment: EpubNavigatorFragment?,
    marks: DictionaryMarks,
) {
    LaunchedEffect(navigatorFragment, marks) {
        val frag = navigatorFragment ?: return@LaunchedEffect
        val script =
            if (marks.style == DictionaryMarkStyle.OFF || marks.words.isEmpty()) {
                dictionaryMarkClearScript()
            } else {
                dictionaryMarkScript(marks.words, underline = marks.style == DictionaryMarkStyle.UNDERLINE)
            }
        combine(frag.currentLocator, frag.settings) { locator, settings ->
            DictionaryMarksInjectKey(
                hrefWithoutFragment = locator.href.toString().substringBefore('#'),
                scrollMode = settings.scroll,
            )
        }.distinctUntilChanged()
            .debounce(RESOURCE_SETTLE_MS)
            .collectLatest { runCatching { frag.evaluateJavascript(script) } }
    }
}
