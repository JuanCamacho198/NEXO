@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class, kotlinx.coroutines.FlowPreview::class)

package com.nexo.presentation.screen.readium

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.nexo.domain.model.DictionaryMarkStyle
import com.nexo.presentation.viewmodel.DictionaryMarks
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import org.readium.r2.navigator.epub.EpubNavigatorFragment

private const val RESOURCE_SETTLE_MS = 350L

/**
 * Re-runs on every locator and settings change because switching reading mode
 * reloads the page without moving the locator; the script is a no-op when the
 * marks are already painted.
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
        merge(frag.currentLocator.map { }, frag.settings.map { })
            .debounce(RESOURCE_SETTLE_MS)
            .collectLatest { runCatching { frag.evaluateJavascript(script) } }
    }
}
