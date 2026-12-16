<script lang="ts">
  import { tick } from 'svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { LiveBookSearch } from '../viewer-epub/search/useEpubLiveSearch.svelte';
  import type { BookSearchHit } from '../viewer-epub/search/epubBookSearch';

  type Props = {
    live: LiveBookSearch;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { live, t }: Props = $props();

  let listEl: HTMLUListElement | undefined = $state();

  const count = $derived(live.results.length);
  const summary = $derived(
    `${t(count === 1 ? 'search.resultsOne' : 'search.resultsOther', { count })} ${t(
      live.chapterCount === 1 ? 'search.inChaptersOne' : 'search.inChaptersOther',
      { count: live.chapterCount },
    )}`,
  );

  function chapterName(hit: BookSearchHit): string {
    return hit.chapterTitle ?? t('search.chapterN', { n: hit.chapterNumber });
  }

  // Enter / Shift+Enter move the active hit; keep it in view in the list.
  $effect(() => {
    const index = live.activeIndex;
    if (index < 0 || !listEl) return;
    void tick().then(() => {
      const el = listEl?.querySelector<HTMLElement>(`[data-index="${index}"]`);
      el?.scrollIntoView?.({ block: 'nearest' });
    });
  });
</script>

<div class="flex flex-col gap-3" data-testid="search-live-results">
  <p class="m-0 text-xs text-(--color-text-muted)" role="status" aria-live="polite">
    {#if live.status === 'idle'}
      {t('search.liveHint')}
    {:else if live.status === 'tooShort'}
      {t('search.minChars')}
    {:else if live.status === 'searching'}
      <span data-testid="search-count">{count > 0 ? summary : ''}</span>
      {t('search.progress', { done: live.progress.done, total: live.progress.total })}
    {:else if count === 0}
      <span class="block text-sm font-medium text-(--color-secondary)">
        {t('search.noResultsFor', { query: live.searchedQuery })}
      </span>
      {t('search.noResultsTip')}
    {:else}
      <span data-testid="search-count">{summary}</span>
      {#if live.capped}
        · {t('search.capped', { count: live.cap })}
      {/if}
    {/if}
  </p>

  {#if count > 0}
    <ul bind:this={listEl} class="-mx-2 flex flex-col gap-0.5">
      {#each live.results as hit, index (hit.id)}
        <li>
          <button
            type="button"
            data-index={index}
            aria-current={index === live.activeIndex ? 'true' : undefined}
            class="w-full cursor-pointer rounded-(--radius-md) px-3 py-2.5 text-left transition-colors hover:bg-(--color-surface-hover) {index ===
            live.activeIndex
              ? 'bg-(--color-surface-hover)'
              : ''}"
            onclick={() => live.select(index)}
          >
            <p class="text-xs font-medium text-(--color-brand-text) truncate">
              {chapterName(hit)}
            </p>
            <p class="mt-1 text-sm leading-relaxed text-(--color-secondary)">
              {hit.before}<mark
                class="rounded-sm bg-(--color-brand-soft) px-0.5 font-semibold text-(--color-brand-text)"
                >{hit.match}</mark
              >{hit.after}
            </p>
          </button>
        </li>
      {/each}
    </ul>
  {/if}
</div>
