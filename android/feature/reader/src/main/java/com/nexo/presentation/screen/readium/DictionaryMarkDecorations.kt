package com.nexo.presentation.screen.readium

import org.json.JSONArray
import org.json.JSONObject

const val DICTIONARY_MARK_CAP = 2000
internal const val DICTIONARY_MARK_CONTAINER_ID = "nexo-dictionary-marks"

// Colours go inline with !important: ReadiumCSS night mode forces
// `background-color: transparent` and `border-color: currentcolor` on every
// element with !important, which turned the amber box into a bare white outline.
// An inline !important declaration beats any stylesheet rule.
internal const val DICTIONARY_MARK_BOX_STYLE =
    "box-sizing:content-box;pointer-events:none;margin-left:-1px;margin-top:-1px;border-radius:4px;" +
        "background-color:rgba(224,168,74,0.18) !important;" +
        "border:1px solid rgba(224,168,74,0.75) !important;"
internal const val DICTIONARY_MARK_UNDERLINE_STYLE =
    "box-sizing:content-box;pointer-events:none;margin-top:-2px;" +
        "background-color:transparent !important;border-bottom:2px dotted rgba(224,168,74,0.9) !important;"

/**
 * Paints the marks from inside the page instead of through Readium decorations:
 * Readium resolves every text-quote locator by searching the whole chapter, which
 * took seconds for a common word. Here one pass over the text nodes finds each
 * match, `Range.getClientRects()` places it, and the boxes live in a single
 * `pointer-events:none` container appended to the body, positioned in document
 * coordinates the same way Readium positions its own decoration elements.
 * Returns the number of matches marked.
 */
fun dictionaryMarkScript(
    words: List<String>,
    underline: Boolean,
    cap: Int = DICTIONARY_MARK_CAP,
): String {
    val wordsJson = JSONArray(words).toString()
    val css = JSONObject.quote(if (underline) DICTIONARY_MARK_UNDERLINE_STYLE else DICTIONARY_MARK_BOX_STYLE)
    val id = JSONObject.quote(DICTIONARY_MARK_CONTAINER_ID)
    return """
        (function(words, cap, css, id) {
          var sig = JSON.stringify([words, cap, css]);
          var prev = window.__nexoDictMarks;
          if (prev && prev.sig === sig && document.getElementById(id)) return prev.count;
          if (prev) prev.stop();
          var stale = document.getElementById(id);
          if (stale) stale.remove();
          if (!words.length || !document.body) return 0;
          var uniq = Array.from(new Set(words)).sort(function(a, b) { return b.length - a.length; });
          var esc = function(t) { return t.replace(/[.*+?^\x24{}()|[\]\\\/]/g, function(c) { return '\\' + c; }); };
          var re = new RegExp('(?<![\\p{L}\\p{N}])(?:' + uniq.map(esc).join('|') + ')(?![\\p{L}\\p{N}])', 'giu');
          var nodes = [], starts = [], parts = [], offset = 0;
          var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
          for (var n = walker.nextNode(); n; n = walker.nextNode()) {
            if (!n.nodeValue) continue;
            nodes.push(n); starts.push(offset); parts.push(n.nodeValue); offset += n.nodeValue.length;
          }
          var text = parts.join('');
          var nodeAt = function(pos) {
            var lo = 0, hi = starts.length - 1;
            while (lo < hi) { var mid = (lo + hi + 1) >> 1; if (starts[mid] <= pos) lo = mid; else hi = mid - 1; }
            return lo;
          };
          var ranges = [], m;
          while (ranges.length < cap && (m = re.exec(text)) !== null) {
            if (m[0].length === 0) { re.lastIndex++; continue; }
            var from = nodeAt(m.index), to = nodeAt(m.index + m[0].length - 1);
            var r = document.createRange();
            r.setStart(nodes[from], m.index - starts[from]);
            r.setEnd(nodes[to], m.index + m[0].length - starts[to]);
            ranges.push(r);
          }
          var container = document.createElement('div');
          container.id = id;
          container.setAttribute('aria-hidden', 'true');
          container.style.pointerEvents = 'none';
          document.body.append(container);
          var scroller = document.scrollingElement || document.documentElement;
          var paint = function() {
            var vertical = getComputedStyle(document.body).writingMode === 'vertical-rl';
            var sl = scroller.scrollLeft, st = scroller.scrollTop;
            var frag = document.createDocumentFragment();
            ranges.forEach(function(range) {
              var rects = range.getClientRects();
              for (var i = 0; i < rects.length; i++) {
                var rc = rects[i];
                if (rc.width < 1 || rc.height < 1) continue;
                var box = document.createElement('div');
                box.style.cssText = css + 'position:absolute;width:' + rc.width + 'px;height:' + rc.height +
                  'px;top:' + (rc.top + st) + 'px;' +
                  (vertical ? 'right:' + (-rc.right - sl + scroller.clientWidth) : 'left:' + (rc.left + sl)) + 'px;';
                frag.append(box);
              }
            });
            container.textContent = '';
            container.append(frag);
          };
          var timer = 0, raf = 0;
          var schedule = function() {
            if (timer) clearTimeout(timer);
            timer = setTimeout(function() {
              timer = 0;
              if (raf) cancelAnimationFrame(raf);
              raf = requestAnimationFrame(function() { raf = 0; paint(); });
            }, 100);
          };
          var ro = new ResizeObserver(schedule);
          ro.observe(document.documentElement);
          ro.observe(document.body);
          var mo = new MutationObserver(schedule);
          mo.observe(document.documentElement, { attributes: true, attributeFilter: ['style'] });
          window.addEventListener('resize', schedule);
          window.addEventListener('load', schedule);
          if (document.fonts && document.fonts.ready) document.fonts.ready.then(schedule);
          var state = {
            sig: sig,
            count: ranges.length,
            stop: function() {
              ro.disconnect(); mo.disconnect();
              window.removeEventListener('resize', schedule);
              window.removeEventListener('load', schedule);
              if (timer) clearTimeout(timer);
              if (raf) cancelAnimationFrame(raf);
              container.remove();
              window.__nexoDictMarks = null;
            }
          };
          window.__nexoDictMarks = state;
          schedule();
          return ranges.length;
        })($wordsJson, $cap, $css, $id)
        """.trimIndent()
}

fun dictionaryMarkClearScript(): String {
    val id = JSONObject.quote(DICTIONARY_MARK_CONTAINER_ID)
    return """
        (function(id) {
          var prev = window.__nexoDictMarks;
          if (prev) prev.stop();
          var stale = document.getElementById(id);
          if (stale) stale.remove();
          return 0;
        })($id)
        """.trimIndent()
}

fun parseDictionaryMarkCount(raw: String?): Int = raw?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
