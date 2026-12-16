<script lang="ts">
  import { dictionaryState } from '$lib/shared/stores/DictionaryState.svelte';
  import { dictionaryMarkSetting } from '$lib/shared/stores/dictionaryMarkSetting.svelte';
  import {
    MAX_DICTIONARY_MARKS,
    buildDictionaryWordRegex,
    findWordMatches,
  } from '$lib/shared/dictionary/dictionaryWordMatcher';
  import { dictionaryMarkStyle } from '$lib/shared/dictionary/dictionaryMarkStyle';

  type Props = {
    textLayer: HTMLElement | undefined;
    renderTick: number;
  };

  let { textLayer, renderTick }: Props = $props();

  let host: HTMLDivElement | undefined = $state();
  let styles = $state<string[]>([]);

  const regex = $derived(
    dictionaryMarkSetting.mode === 'off'
      ? null
      : buildDictionaryWordRegex(
          dictionaryState.words.filter((w) => !w.deletedAt).map((w) => w.word ?? ''),
        ),
  );

  $effect(() => {
    void renderTick;
    const mode = dictionaryMarkSetting.mode;
    if (!host || !textLayer || !regex) {
      styles = [];
      return;
    }
    const origin = host.getBoundingClientRect();
    const next: string[] = [];
    let marks = 0;
    const walker = document.createTreeWalker(textLayer, NodeFilter.SHOW_TEXT);
    let node: Node | null;
    while (marks < MAX_DICTIONARY_MARKS && (node = walker.nextNode())) {
      const text = node.nodeValue ?? '';
      for (const match of findWordMatches(text, regex, MAX_DICTIONARY_MARKS - marks)) {
        const range = document.createRange();
        range.setStart(node, match.start);
        range.setEnd(node, match.end);
        for (const r of range.getClientRects()) {
          if (r.width <= 0 || r.height <= 0) continue;
          const style = dictionaryMarkStyle(mode, {
            left: r.left - origin.left,
            top: r.top - origin.top,
            width: r.width,
            height: r.height,
          });
          if (style) next.push(style);
        }
        marks++;
      }
    }
    styles = next;
  });
</script>

<div bind:this={host} class="pointer-events-none absolute inset-0" aria-hidden="true">
  {#each styles as style, index (index)}
    <div {style}></div>
  {/each}
</div>
