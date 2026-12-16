<script lang="ts">
  import Plus from 'lucide-svelte/icons/plus';
  import { fly } from 'svelte/transition';
  import { cubicOut } from 'svelte/easing';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import { createFocusTrap } from '$lib/shared/utils/focusTrap';
  import { i18n } from '$lib/shared/i18n';
  import ReaderDrawerHeader from './ReaderDrawerHeader.svelte';
  import RibbonGlyph from './RibbonGlyph.svelte';
  import { READER_DRAWER, READER_DRAWER_FLY_X, READER_DRAWER_SCRIM } from './readerDrawer';
  import type { BookmarksPanel } from './useBookmarksPanel.svelte';
  import type { createBookmarkHere } from './useBookmarkHere.svelte';
  import type { BookmarkItem } from './bookmarksState.svelte';
  import {
    bookmarkPdfPage,
    bookmarkPercent,
    bookmarkTitle,
    savedAgo,
    type ReaderFormat,
  } from './bookmarkSpots';
  import type { MessageKey } from '$lib/shared/i18n';
  import { getFormatCapabilities } from '$lib/shared/books/bookFormat';

  type Props = {
    bookmarksPanel: BookmarksPanel;
    here: ReturnType<typeof createBookmarkHere>;
    format: ReaderFormat | null;
    open: boolean;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { bookmarksPanel, here, format, open, t }: Props = $props();

  const localeStore = i18n.locale;
  const store = $derived(bookmarksPanel.bookmarksState);
  const count = $derived(here.ordered.length);
  const pageIsBookmarked = $derived(here.pageBookmark !== null);

  let reducedMotion = $state(false);
  $effect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
    reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  });

  function close(): void {
    bookmarksPanel.showBookmarks = false;
  }

  const pagedPosition = $derived(getFormatCapabilities(format)?.positionScheme === 'page');

  function rowTitle(bookmark: BookmarkItem): string {
    const own = bookmarkTitle(bookmark);
    if (own) return own;
    return pagedPosition
      ? t('reader.bookmarkPdfPage', { page: bookmarkPdfPage(bookmark) })
      : t('reader.bookmark');
  }

  function rowMeta(bookmark: BookmarkItem): string {
    const percent = bookmarkPercent(bookmark);
    const where = pagedPosition
      ? bookmarkTitle(bookmark)
        ? t('reader.bookmarkPdfPage', { page: bookmarkPdfPage(bookmark) })
        : null
      : percent !== null
        ? t('reader.bookmarkBookPosition', { percent })
        : null;
    const when =
      savedAgo(bookmark.updatedAt ?? bookmark.createdAt, $localeStore) ??
      t('reader.bookmarkJustNow');
    return where ? `${where} · ${when}` : when;
  }

  $effect(() => {
    if (open && bookmarksPanel.bookmarksPanelEl) {
      const trap = createFocusTrap(bookmarksPanel.bookmarksPanelEl as HTMLElement);
      trap.activate();
      return () => trap.deactivate();
    }
  });
</script>

{#if open}
  <div
    class="fixed inset-0 z-40"
    onclick={(e) => {
      if (e.target === e.currentTarget) close();
    }}
    onkeydown={(e) => e.key === 'Escape' && close()}
    role="presentation"
  >
    <div class={READER_DRAWER_SCRIM}></div>
    <div
      bind:this={bookmarksPanel.bookmarksPanelEl}
      class={READER_DRAWER}
      transition:fly={{
        x: reducedMotion ? 0 : READER_DRAWER_FLY_X,
        opacity: 0,
        duration: reducedMotion ? 0 : 250,
        easing: cubicOut,
      }}
      onkeydown={(e) => e.key === 'Escape' && close()}
      role="dialog"
      aria-label={t('reader.bookmarksTitle')}
      tabindex="0"
    >
      <ReaderDrawerHeader
        title={t('reader.bookmarksTitle')}
        closeLabel={t('settings.close')}
        onClose={close}
      />

      <!-- The one action that matters on this page: mark it, or unmark it. -->
      <div class="flex flex-col gap-3 border-b border-(--color-edge) px-5 pt-4 pb-5">
        {#if count > 0}
          <p class="m-0 text-xs text-(--color-text-muted)" data-testid="bookmarks-count">
            {count === 1 ? t('reader.bookmarksCountOne') : t('reader.bookmarks_count', { count })}
          </p>
        {/if}
        <button
          type="button"
          onclick={here.toggleHere}
          data-testid="bookmark-here"
          aria-pressed={pageIsBookmarked}
          class="flex min-h-13 w-full cursor-pointer items-center gap-3 rounded-2xl px-4.5 py-3.5 text-left text-sm transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) {pageIsBookmarked
            ? 'border border-(--color-edge) text-(--color-primary) hover:bg-(--color-surface-hover)'
            : 'bg-(--color-brand) font-semibold text-(--color-brand-on) hover:brightness-105'}"
        >
          {#if pageIsBookmarked}
            <RibbonGlyph />
            {t('reader.bookmarkRemoveHere')}
          {:else}
            <Plus size={20} strokeWidth={2.25} aria-hidden="true" />
            {t('reader.bookmarkAddHere')}
          {/if}
        </button>
      </div>

      <div class="flex-1 px-3 py-2">
        {#if store.bookmarksLoading && count === 0}
          <p class="py-10 text-center text-sm text-(--color-text-muted)">
            {t('settings.loadingBookmarks')}
          </p>
        {:else if count === 0}
          <div class="flex flex-col items-center px-6 py-9 text-center">
            <span
              class="flex size-16 items-center justify-center rounded-full bg-(--color-surface-hover)"
            >
              <RibbonGlyph size="lg" />
            </span>
            <p class="mt-4 mb-1.5 text-sm font-semibold text-(--color-primary)">
              {t('reader.bookmarksEmpty')}
            </p>
            <p class="m-0 text-xs text-(--color-text-muted)">{t('reader.bookmarksEmptyHint')}</p>
          </div>
        {:else}
          <ul class="flex flex-col gap-0.5">
            {#each here.ordered as bookmark (bookmark.id)}
              {@const isThisPage = bookmark.id === here.pageBookmark?.id}
              <li
                class="group flex items-center gap-1 rounded-[14px] transition-colors {isThisPage
                  ? 'bg-(--color-brand)/10'
                  : 'hover:bg-(--color-surface-hover)'}"
              >
                <button
                  type="button"
                  class="flex min-w-0 flex-1 cursor-pointer items-center gap-3.5 py-2.5 pl-3.5 text-left"
                  onclick={() => here.goTo(bookmark)}
                >
                  <RibbonGlyph />
                  <span class="flex min-w-0 flex-col gap-0.5">
                    <span
                      class="line-clamp-2 text-sm text-(--color-primary) {isThisPage
                        ? 'font-semibold'
                        : ''}">{rowTitle(bookmark)}</span
                    >
                    <span class="flex min-w-0 items-center gap-2">
                      <span class="truncate text-xs text-(--color-text-muted)"
                        >{rowMeta(bookmark)}</span
                      >
                      {#if isThisPage}
                        <span
                          class="shrink-0 rounded-full bg-(--color-brand)/14 px-2 py-0.5 text-[0.6875rem] font-semibold text-(--color-brand-text)"
                          >{t('reader.bookmarkThisPage')}</span
                        >
                      {/if}
                    </span>
                  </span>
                </button>
                <button
                  type="button"
                  onclick={() => here.remove(bookmark)}
                  class="mr-1 flex size-9 shrink-0 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) opacity-60 transition group-hover:opacity-100 hover:bg-(--color-danger)/12 hover:text-(--color-danger) focus-visible:opacity-100"
                  title={t('settings.deleteBookmark')}
                  aria-label={t('settings.deleteBookmark')}
                >
                  <Trash2 size={16} strokeWidth={2} aria-hidden="true" />
                </button>
              </li>
            {/each}
          </ul>
        {/if}
      </div>
    </div>
  </div>
{/if}
