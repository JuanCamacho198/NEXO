import {
  DICTIONARY_MARK_BASE_CSS,
  DICTIONARY_MARK_BOX_CSS,
  DICTIONARY_MARK_UNDERLINE_CSS,
} from '$lib/shared/dictionary/dictionaryMarkStyle';
import { MAX_DICTIONARY_MARKS } from '$lib/shared/dictionary/dictionaryWordMatcher';

/**
 * Plain-JS string inlined into the EPUB iframe's `srcdoc`. Mounts
 * `window.__epubDictionaryMarks.render({ source, flags, mode })`, which paints
 * one absolutely positioned, pointer-transparent box per line fragment of every
 * saved word in the chapter. The chapter DOM text is never touched and the layer
 * has zero size, so pagination and CFI capture are unaffected.
 */
export const IFRAME_DICTIONARY_MARKS_SCRIPT = `
(function() {
  if (window.__epubDictionaryMarks) return;

  var LAYER_ID = '__nexo-dictionary-marks';
  var MAX_MARKS = ${MAX_DICTIONARY_MARKS};
  var BASE_CSS = ${JSON.stringify(DICTIONARY_MARK_BASE_CSS)};
  var MODE_CSS = {
    box: ${JSON.stringify(DICTIONARY_MARK_BOX_CSS)},
    underline: ${JSON.stringify(DICTIONARY_MARK_UNDERLINE_CSS)}
  };
  var SKIP_TAGS = { SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, TEXTAREA: 1 };

  var current = null;
  var frame = 0;

  function clear() {
    var layer = document.getElementById(LAYER_ID);
    if (layer) layer.remove();
  }

  function paint() {
    frame = 0;
    clear();
    if (!current || !current.source || !MODE_CSS[current.mode] || !document.body) return;
    var regex;
    try {
      regex = new RegExp(current.source, current.flags || 'giu');
    } catch (e) {
      return;
    }

    var offsetX = window.pageXOffset || 0;
    var offsetY = window.pageYOffset || 0;
    var inflate = current.mode === 'box' ? 1 : 0;
    var layer = document.createElement('div');
    layer.id = LAYER_ID;
    layer.setAttribute('aria-hidden', 'true');
    layer.style.cssText = 'position:absolute;top:0;left:0;width:0;height:0;pointer-events:none;';
    var count = 0;

    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
    var node;
    while (count < MAX_MARKS && (node = walker.nextNode())) {
      var parent = node.parentElement;
      if (!parent || SKIP_TAGS[parent.tagName]) continue;
      var text = node.nodeValue;
      if (!text) continue;
      regex.lastIndex = 0;
      var match;
      while (count < MAX_MARKS && (match = regex.exec(text)) !== null) {
        if (match[0].length === 0) { regex.lastIndex++; continue; }
        var range = document.createRange();
        range.setStart(node, match.index);
        range.setEnd(node, match.index + match[0].length);
        var rects = range.getClientRects();
        for (var i = 0; i < rects.length; i++) {
          var r = rects[i];
          if (r.width <= 0 || r.height <= 0) continue;
          var mark = document.createElement('div');
          mark.style.cssText = BASE_CSS + MODE_CSS[current.mode] +
            'left:' + (r.left + offsetX - inflate) + 'px;' +
            'top:' + (r.top + offsetY) + 'px;' +
            'width:' + (r.width + inflate * 2) + 'px;' +
            'height:' + r.height + 'px;';
          layer.appendChild(mark);
        }
        count++;
      }
    }
    if (layer.firstChild) document.documentElement.appendChild(layer);
  }

  function schedule() {
    if (frame) return;
    frame = window.requestAnimationFrame(paint);
  }

  window.__epubDictionaryMarks = {
    render: function(next) {
      current = next || null;
      schedule();
    }
  };

  window.addEventListener('resize', schedule);
  if (typeof ResizeObserver !== 'undefined' && document.body) {
    new ResizeObserver(schedule).observe(document.body);
  }
  if (document.fonts && document.fonts.ready) document.fonts.ready.then(schedule);
})();
`;
