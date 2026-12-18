<script lang="ts">
  import { untrack } from 'svelte';
  import { dictionaryState } from '$lib/shared/stores/DictionaryState.svelte';
  import { dictionaryMarkSetting } from '$lib/shared/stores/dictionaryMarkSetting.svelte';
  import {
    MAX_DICTIONARY_MARKS,
    buildDictionaryWordRegex,
    findWordMatches,
  } from '$lib/shared/dictionary/dictionaryWordMatcher';
  import { dictionaryMarkStyle, type MarkRect } from '$lib/shared/dictionary/dictionaryMarkStyle';

  type Props = {
    textLayer: HTMLElement | undefined;
    renderTick: number;
    scale?: number;
  };

  let { textLayer, renderTick, scale = 1 }: Props = $props();

  let host: HTMLDivElement | undefined = $state();
  // Stored in scale-1 page coordinates so zoom changes scale rects purely via
  // math without re-running TreeWalker + range.getClientRects().
  let baseRects = $state<MarkRect[]>([]);

  const regex = $derived(
    dictionaryMarkSetting.mode === 'off'
      ? null
      : buildDictionaryWordRegex(
          dictionaryState.words.filter((w) => !w.deletedAt).map((w) => w.word ?? ''),
        ),
  );

  const styles = $derived.by(() => {
    const mode = dictionaryMarkSetting.mode;
    if (mode === 'off' || baseRects.length === 0) return [];
    const next: string[] = [];
    for (const r of baseRects) {
      const style = dictionaryMarkStyle(mode, {
        left: r.left * scale,
        top: r.top * scale,
        width: r.width * scale,
        height: r.height * scale,
      });
      if (style) next.push(style);
    }
    return next;
  });

  function scheduleIdle(fn: () => void): () => void {
    if (typeof window !== 'undefined' && typeof window.requestIdleCallback === 'function') {
      const handle = window.requestIdleCallback(fn, { timeout: 250 });
      return () => window.cancelIdleCallback(handle);
    }
    const handle = setTimeout(fn, 0);
    return () => clearTimeout(handle);
  }

  $effect(() => {
    void renderTick;
    const currentHost = host;
    const currentTextLayer = textLayer;
    const currentRegex = regex;

    baseRects = [];
    if (!currentHost || !currentTextLayer || !currentRegex) {
      return;
    }

    let cancelled = false;
    const cancelScheduled = scheduleIdle(() => {
      if (cancelled) return;
      const measureScale = untrack(() => scale) || 1;
      const origin = currentHost.getBoundingClientRect();
      const next: MarkRect[] = [];
      let marks = 0;
      const walker = document.createTreeWalker(currentTextLayer, NodeFilter.SHOW_TEXT);
      let node: Node | null;
      while (marks < MAX_DICTIONARY_MARKS && (node = walker.nextNode())) {
        const text = node.nodeValue ?? '';
        for (const match of findWordMatches(text, currentRegex, MAX_DICTIONARY_MARKS - marks)) {
          const range = document.createRange();
          range.setStart(node, match.start);
          range.setEnd(node, match.end);
          for (const r of range.getClientRects()) {
            if (r.width <= 0 || r.height <= 0) continue;
            next.push({
              left: (r.left - origin.left) / measureScale,
              top: (r.top - origin.top) / measureScale,
              width: r.width / measureScale,
              height: r.height / measureScale,
            });
          }
          marks++;
        }
      }
      if (!cancelled) {
        baseRects = next;
      }
    });

    return () => {
      cancelled = true;
      cancelScheduled();
    };
  });
</script>

<div bind:this={host} class="pointer-events-none absolute inset-0" aria-hidden="true">
  {#each styles as style, index (index)}
    <div {style}></div>
  {/each}
</div>
