@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package com.nexo.presentation.screen.readium

import android.os.Parcel
import android.os.Parcelable
import com.nexo.domain.model.DictionaryMarkStyle
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.html.HtmlDecorationTemplate
import org.readium.r2.navigator.html.HtmlDecorationTemplates
import org.readium.r2.shared.publication.Locator

const val DICTIONARY_DECORATION_GROUP = "com.nexo.dictionary-words"
const val DICTIONARY_MARK_CAP = 300
private const val CONTEXT_CHARS = 30

class DictionaryMarkDecorationStyle(
    val underline: Boolean,
) : Decoration.Style {
    override fun describeContents(): Int = 0

    override fun writeToParcel(
        parcel: Parcel,
        flags: Int,
    ) {
        parcel.writeInt(if (underline) 1 else 0)
    }

    override fun equals(other: Any?): Boolean = other is DictionaryMarkDecorationStyle && other.underline == underline

    override fun hashCode(): Int = underline.hashCode()

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<DictionaryMarkDecorationStyle> =
            object : Parcelable.Creator<DictionaryMarkDecorationStyle> {
                override fun createFromParcel(parcel: Parcel) = DictionaryMarkDecorationStyle(parcel.readInt() == 1)

                override fun newArray(size: Int): Array<DictionaryMarkDecorationStyle?> = arrayOfNulls(size)
            }
    }
}

internal const val DICTIONARY_MARK_BOX_CLASS = "nexo-dict-box"
internal const val DICTIONARY_MARK_UNDERLINE_CLASS = "nexo-dict-underline"

private const val DICTIONARY_MARK_STYLESHEET =
    ".$DICTIONARY_MARK_BOX_CLASS{box-sizing:content-box;pointer-events:none;margin-left:-1px;margin-top:-1px;" +
        "border-radius:4px;}" +
        ".$DICTIONARY_MARK_UNDERLINE_CLASS{box-sizing:content-box;pointer-events:none;margin-top:-2px;}"

// Colours go inline with !important: ReadiumCSS night mode forces
// `background-color: transparent` and `border-color: currentcolor` on every
// element with !important, which turned the amber box into a bare white outline.
// An inline !important declaration beats any stylesheet rule.
internal const val DICTIONARY_MARK_BOX_INLINE_STYLE =
    "background-color:rgba(224,168,74,0.18) !important;" +
        "border:1px solid rgba(224,168,74,0.75) !important;"
internal const val DICTIONARY_MARK_UNDERLINE_INLINE_STYLE =
    "background-color:transparent !important;border-bottom:2px dotted rgba(224,168,74,0.9) !important;"

fun dictionaryMarkTemplates(): HtmlDecorationTemplates =
    HtmlDecorationTemplates.defaultTemplates().apply {
        set(
            DictionaryMarkDecorationStyle::class,
            HtmlDecorationTemplate(
                layout = HtmlDecorationTemplate.Layout.BOXES,
                width = HtmlDecorationTemplate.Width.WRAP,
                element = { decoration ->
                    val underline = (decoration.style as? DictionaryMarkDecorationStyle)?.underline == true
                    val cssClass = if (underline) DICTIONARY_MARK_UNDERLINE_CLASS else DICTIONARY_MARK_BOX_CLASS
                    val style = if (underline) DICTIONARY_MARK_UNDERLINE_INLINE_STYLE else DICTIONARY_MARK_BOX_INLINE_STYLE
                    "<div class=\"$cssClass\" style=\"$style\"></div>"
                },
                stylesheet = DICTIONARY_MARK_STYLESHEET,
            ),
        )
    }

data class DictionaryMarkMatch(
    val before: String,
    val highlight: String,
    val after: String,
)

/**
 * Walks the resource text exactly as Readium resolves a text-quote locator
 * (`document.body.textContent`) and returns the matches as a JSON array.
 */
fun dictionaryMarkScript(
    words: List<String>,
    cap: Int = DICTIONARY_MARK_CAP,
): String {
    val wordsJson = JSONArray(words).toString()
    return """
        (function(words, cap, ctx) {
          if (!words.length || !document.body) return '[]';
          var uniq = Array.from(new Set(words)).sort(function(a, b) { return b.length - a.length; });
          var esc = function(t) { return t.replace(/[.*+?^\x24{}()|[\]\\\/]/g, function(c) { return '\\' + c; }); };
          var re = new RegExp('(?<![\\p{L}\\p{N}])(?:' + uniq.map(esc).join('|') + ')(?![\\p{L}\\p{N}])', 'giu');
          var text = document.body.textContent || '';
          var out = [];
          var m;
          while (out.length < cap && (m = re.exec(text)) !== null) {
            if (m[0].length === 0) { re.lastIndex++; continue; }
            var end = m.index + m[0].length;
            out.push({
              before: text.substring(Math.max(0, m.index - ctx), m.index),
              highlight: m[0],
              after: text.substring(end, end + ctx)
            });
          }
          return JSON.stringify(out);
        })($wordsJson, $cap, $CONTEXT_CHARS)
        """.trimIndent()
}

fun parseDictionaryMarkMatches(
    raw: String?,
    cap: Int = DICTIONARY_MARK_CAP,
): List<DictionaryMarkMatch> {
    if (raw.isNullOrBlank() || raw == "null") return emptyList()
    val array =
        try {
            JSONArray(decodeJsStringResult(raw))
        } catch (_: JSONException) {
            return emptyList()
        }
    val matches = ArrayList<DictionaryMarkMatch>()
    for (i in 0 until array.length()) {
        if (matches.size >= cap) break
        val item = array.optJSONObject(i) ?: continue
        val match = item.toMatchOrNull() ?: continue
        matches += match
    }
    return matches.distinct()
}

private fun JSONObject.toMatchOrNull(): DictionaryMarkMatch? {
    val highlight = optString("highlight")
    if (highlight.isEmpty()) return null
    return DictionaryMarkMatch(optString("before"), highlight, optString("after"))
}

fun dictionaryMarkDecorations(
    base: Locator,
    matches: List<DictionaryMarkMatch>,
    style: DictionaryMarkStyle,
): List<Decoration> {
    if (style == DictionaryMarkStyle.OFF) return emptyList()
    val decorationStyle = DictionaryMarkDecorationStyle(underline = style == DictionaryMarkStyle.UNDERLINE)
    return matches.mapIndexed { index, match ->
        Decoration(
            id = "dict-$index",
            locator =
                base.copy(
                    title = null,
                    locations = Locator.Locations(),
                    text = Locator.Text(before = match.before, highlight = match.highlight, after = match.after),
                ),
            style = decorationStyle,
        )
    }
}
