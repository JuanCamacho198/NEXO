@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class, kotlinx.coroutines.FlowPreview::class)

package com.nexo.presentation.screen.readium

import android.content.res.AssetManager
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.nexo.domain.model.ReaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import java.util.concurrent.ConcurrentHashMap

private const val FONT_INJECT_DEBOUNCE_MS = 150L
private val bundledFontScriptCache = ConcurrentHashMap<String, String>()

private data class BundledFontInjectKey(
    val hrefWithoutFragment: String,
    val fontFamilyName: String?,
    val scrollMode: Boolean,
)

private data class BundledFontFaceSpec(
    val assetPath: String,
    val style: String,
    val weight: String,
)

private val BUNDLED_FONT_SPECS: Map<String, List<BundledFontFaceSpec>> =
    mapOf(
        ReaderSettings.FONT_LITERATA to
            listOf(
                BundledFontFaceSpec("fonts/literata-latin-wght-normal.woff2", "normal", "200 900"),
                BundledFontFaceSpec("fonts/literata-latin-wght-italic.woff2", "italic", "200 900"),
            ),
        ReaderSettings.FONT_ATKINSON to
            listOf(
                BundledFontFaceSpec("fonts/atkinson-hyperlegible-latin-400-normal.woff2", "normal", "400"),
                BundledFontFaceSpec("fonts/atkinson-hyperlegible-latin-400-italic.woff2", "italic", "400"),
                BundledFontFaceSpec("fonts/atkinson-hyperlegible-latin-700-normal.woff2", "normal", "700"),
                BundledFontFaceSpec("fonts/atkinson-hyperlegible-latin-700-italic.woff2", "italic", "700"),
            ),
        ReaderSettings.FONT_OPENDYSLEXIC to
            listOf(
                BundledFontFaceSpec("fonts/opendyslexic-latin-400-normal.woff2", "normal", "400"),
                BundledFontFaceSpec("fonts/opendyslexic-latin-400-italic.woff2", "italic", "400"),
                BundledFontFaceSpec("fonts/opendyslexic-latin-700-normal.woff2", "normal", "700"),
                BundledFontFaceSpec("fonts/opendyslexic-latin-700-italic.woff2", "italic", "700"),
            ),
    )

/**
 * Injects `@font-face` rules backed by `data:font/woff2;base64,...` URIs for whichever bundled
 * font is currently active in [navigatorFragment].
 *
 * Readium 3.2.0 serves `https://readium_assets/...` without `Access-Control-Allow-Origin`, so
 * Chromium blocks cross-origin `@font-face` fetches from `https://readium_package/...` (fixed
 * upstream in Readium 3.3.0 / PR #797, which requires Kotlin 2.3 + AGP 9). Injecting only the
 * active bundled family as a data-URI `<style>` tag bypasses CORS and avoids inlining unused
 * fonts when the reader uses system or publisher typefaces.
 */
@Composable
fun rememberBundledFontsBridge(navigatorFragment: EpubNavigatorFragment?) {
    val assets = LocalContext.current.applicationContext.assets
    LaunchedEffect(navigatorFragment) {
        val frag = navigatorFragment ?: return@LaunchedEffect
        combine(frag.currentLocator, frag.settings) { locator, settings ->
            BundledFontInjectKey(
                hrefWithoutFragment = locator.href.toString().substringBefore('#'),
                fontFamilyName = settings.fontFamily?.name,
                scrollMode = settings.scroll,
            )
        }.distinctUntilChanged()
            .debounce(FONT_INJECT_DEBOUNCE_MS)
            .collectLatest { key ->
                val familyName = key.fontFamilyName ?: return@collectLatest
                if (familyName !in BUNDLED_FONT_SPECS) return@collectLatest
                val script =
                    withContext(Dispatchers.IO) {
                        loadBundledFontInjectScript(assets, familyName)
                    } ?: return@collectLatest
                runCatching { frag.evaluateJavascript(script) }
            }
    }
}

private fun loadBundledFontInjectScript(
    assets: AssetManager,
    familyName: String,
): String? {
    val specs = BUNDLED_FONT_SPECS[familyName] ?: return null
    return bundledFontScriptCache.computeIfAbsent(familyName) {
        val css =
            specs.joinToString("\n") { spec ->
                val bytes = assets.open(spec.assetPath).use { it.readBytes() }
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                "@font-face{font-family:\"$familyName\";" +
                    "src:url(\"data:font/woff2;base64,$b64\") format(\"woff2\");" +
                    "font-style:${spec.style};font-weight:${spec.weight};font-display:swap;}"
            }
        val styleId = "nexo-bundled-font-${familyName.lowercase().replace(' ', '-')}"
        val quotedId = JSONObject.quote(styleId)
        val quotedCss = JSONObject.quote(css)
        "(function(){if(document.getElementById($quotedId))return;" +
            "var s=document.createElement('style');s.id=$quotedId;" +
            "s.textContent=$quotedCss;" +
            "(document.head||document.documentElement).appendChild(s);})();"
    }
}
