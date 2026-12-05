@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class, kotlinx.coroutines.FlowPreview::class)

package com.nexo.presentation.screen.readium

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.nexo.domain.model.DictionaryMarkStyle
import com.nexo.presentation.viewmodel.DictionaryMarks
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChangedBy
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFragment

private const val RESOURCE_SETTLE_MS = 350L

@Composable
fun rememberDictionaryMarksBridge(
    navigatorFragment: EpubNavigatorFragment?,
    marks: DictionaryMarks,
) {
    LaunchedEffect(navigatorFragment, marks) {
        val frag = navigatorFragment ?: return@LaunchedEffect
        val decorable = frag as? DecorableNavigator ?: return@LaunchedEffect
        if (marks.style == DictionaryMarkStyle.OFF || marks.words.isEmpty()) {
            decorable.applyDecorations(emptyList(), DICTIONARY_DECORATION_GROUP)
            return@LaunchedEffect
        }
        val script = dictionaryMarkScript(marks.words)
        frag.currentLocator
            .distinctUntilChangedBy { it.href }
            .debounce(RESOURCE_SETTLE_MS)
            .collectLatest { base ->
                val raw = runCatching { frag.evaluateJavascript(script) }.getOrNull()
                val decorations = dictionaryMarkDecorations(base, parseDictionaryMarkMatches(raw), marks.style)
                decorable.applyDecorations(decorations, DICTIONARY_DECORATION_GROUP)
            }
    }
}
