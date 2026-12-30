<script lang="ts">
  import type { Snippet } from 'svelte';
  import { headingMarker } from '$lib/shared/ui/emberStyles';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import SearchBar from '$lib/shared/ui/navigation/SearchBar.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    t,
    sourceCount,
    isOnline,
    onSearchSubmit,
    mediaTabs,
    searchActions,
  }: {
    t: Translate;
    sourceCount: number;
    isOnline: boolean;
    onSearchSubmit: (query: string) => void;
    /** Primary content-type segmented tabs rendered beside the online indicator. */
    mediaTabs?: Snippet;
    /** Compact action rendered at the right of the search field (e.g. collapsible Filters toggle). */
    searchActions?: Snippet;
  } = $props();

  let searchInput = $state('');

  function submit(event: Event): void {
    event.preventDefault();
    onSearchSubmit(searchInput);
  }
</script>

<div class="flex flex-col gap-3">
  <div class="flex flex-wrap items-center justify-between gap-x-4 gap-y-2.5">
    <div class="flex min-w-0 flex-col gap-0.5">
      <div class="flex items-center gap-3">
        <div class="h-7 {headingMarker}" aria-hidden="true"></div>
        <h1
          id="discover-heading"
          class="m-0 text-[1.65rem] leading-tight font-bold tracking-[-0.02em] text-(--color-primary)"
        >
          {t('discover.heroTitle')}
        </h1>
      </div>
      <p class="m-0 text-sm text-(--color-text-muted)">{t('discover.heroSubtitle')}</p>
    </div>

    <div class="flex flex-wrap items-center gap-2.5">
      {@render mediaTabs?.()}
      {#if isOnline}
        <span
          role="status"
          class="inline-flex shrink-0 items-center gap-2 rounded-full border border-(--color-edge) bg-(--color-home-card) px-3 py-1.5 text-xs font-medium text-(--color-secondary)"
        >
          <span class="size-1.5 rounded-full bg-(--color-success)" aria-hidden="true"></span>
          {t('discover.onlineSources', { count: sourceCount })}
        </span>
      {:else}
        <span
          role="status"
          class="inline-flex shrink-0 items-center gap-2 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-1.5 text-xs font-medium text-(--color-text-muted)"
        >
          {t('discover.offlineLabel')}
        </span>
      {/if}
    </div>
  </div>

  <!-- Enter (or the implicit form submit) is the only submit trigger. A second
       submit button read as a duplicate control and broke the field's silhouette. -->
  <div class="flex w-full items-center gap-2.5">
    <form class="min-w-0 flex-1" onsubmit={submit}>
      <SearchBar
        bind:value={searchInput}
        class="w-full"
        placeholder={t('discover.searchPlaceholder')}
        ariaLabel={t('discover.searchAriaLabel')}
        shortcutKey="/"
        shortcutLabel={t('discover.searchShortcut')}
        shortcutAriaLabel={t('discover.searchShortcutAria')}
        onsubmit={onSearchSubmit}
      />
    </form>
    {@render searchActions?.()}
  </div>
</div>
