<script lang="ts">
  import { onDestroy } from 'svelte';
  import ChevronLeft from 'lucide-svelte/icons/chevron-left';
  import ChevronRight from 'lucide-svelte/icons/chevron-right';
  import Bookmark from 'lucide-svelte/icons/bookmark';
  import X from 'lucide-svelte/icons/x';
  import FitControls from './FitControls.svelte';
  import PageInput from './PageInput.svelte';
  import ZoomDropdown from './ZoomDropdown.svelte';
  import type { FitMode } from './fitZoom';
  import { CHROME_DIVIDER, CHROME_PAGER_TRACK, chromeIconButton } from './chromeControl';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { ChapterPagesLeft, ViewerKind } from '../viewer-shared/Viewer';
  import { debugState } from '$lib/shared/debug/debugState.svelte';
  import { getFormatCapabilities } from '$lib/shared/books/bookFormat';

  type Props = {
    title: string;
    /** Current chapter title when known; the bar falls back to `title` otherwise. */
    chapterTitle?: string | null;
    /**
     * Pages left in the chapter when the page field counts the chapter's pages
     * (EPUB paginated mode), else null. It says what "1 / 31" counts, and how
     * far the chapter still goes.
     */
    chapterPagesLeft?: ChapterPagesLeft | null;
    bookProgress: number;
    currentPdfPage: number;
    totalPdfPages: number;
    viewerKind: ViewerKind | null;
    isFullscreen: boolean;
    visible: boolean;
    currentPage: number;
    totalPages: number;
    zoomPercent: number;
    bookmarkCount: number;
    bookmarksLoading: boolean;
    showBookmarks: boolean;
    /** The page on screen has a bookmark: the icon fills, like the ribbon on the page. */
    pageBookmarked?: boolean;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onPrev: () => void;
    onNext: () => void;
    onGoToPage: (page: number) => Promise<boolean>;
    /**
     * Whether a forward turn can do anything. Optional, and only meaningful for
     * a total that can GROW: the EPUB field's whole-book total is the sum of the
     * chapters measured so far, so "the position equals the total" describes the
     * edge of what has been measured, not the end of the book — gating Next on
     * it stopped a reader dead at the last page of every chapter. The viewer is
     * the only one that can answer, so the caller passes its answer.
     */
    canGoNext?: boolean;
    /**
     * Whether a backward turn can do anything. The mirror of `canGoNext`, and
     * for the same reason: in paginated mode the field's page 1 is the first
     * column of a chapter, not the book's first page.
     */
    canGoPrev?: boolean;
    onFit: (mode: FitMode) => void;
    onZoomSelect: (percent: number) => void;
    onToggleBookmarks: () => void;
  };

  let {
    title,
    chapterTitle = null,
    chapterPagesLeft = null,
    bookProgress,
    currentPdfPage,
    totalPdfPages,
    viewerKind,
    isFullscreen,
    visible,
    currentPage,
    totalPages,
    zoomPercent,
    bookmarkCount,
    bookmarksLoading,
    showBookmarks,
    pageBookmarked = false,
    t,
    onPrev,
    onNext,
    onGoToPage,
    canGoNext = undefined,
    canGoPrev = undefined,
    onFit,
    onZoomSelect,
    onToggleBookmarks,
  }: Props = $props();

  let prevButton: HTMLButtonElement | null = $state(null);
  let nextButton: HTMLButtonElement | null = $state(null);
  let focusedControl = $state<'prev' | 'next'>('prev');
  let bookmarkRibbonDrop = $state(false);
  let bookmarkCountPop = $state(false);
  let ribbonTimer: ReturnType<typeof setTimeout> | undefined;
  let countTimer: ReturnType<typeof setTimeout> | undefined;
  let prevPageBookmarked: boolean | null = null;
  let prevBookmarkCount: number | null = null;

  onDestroy(() => {
    clearTimeout(ribbonTimer);
    clearTimeout(countTimer);
  });

  $effect(() => {
    const current = pageBookmarked;
    if (prevPageBookmarked === false && current) {
      clearTimeout(ribbonTimer);
      bookmarkRibbonDrop = false;
      queueMicrotask(() => {
        bookmarkRibbonDrop = true;
        ribbonTimer = setTimeout(() => {
          bookmarkRibbonDrop = false;
        }, 220);
      });
    }
    prevPageBookmarked = current;
  });

  $effect(() => {
    const count = bookmarkCount;
    if (prevBookmarkCount !== null && count !== prevBookmarkCount && count > 0) {
      clearTimeout(countTimer);
      bookmarkCountPop = false;
      queueMicrotask(() => {
        bookmarkCountPop = true;
        countTimer = setTimeout(() => {
          bookmarkCountPop = false;
        }, 220);
      });
    }
    prevBookmarkCount = count;
  });

  const capabilities = $derived(getFormatCapabilities(viewerKind));
  const zoomsByScale = $derived(capabilities?.zoomKind === 'scale');
  const pagedPosition = $derived(capabilities?.positionScheme === 'page');
  // The bar names where the reader is, not what they already know: the chapter
  // when known, the book title otherwise. Never empty.
  const locationLabel = $derived(chapterTitle ?? title);
  const chapterProgressLabel = $derived.by((): string | null => {
    if (chapterPagesLeft === null) return null;
    const { count, exact } = chapterPagesLeft;
    if (!exact) {
      return count <= 1
        ? t('reader.chapterPagesLeftAtLeastOne')
        : t('reader.chapterPagesLeftAtLeast', { count });
    }
    if (count <= 0) return t('reader.chapterLastPage');
    if (count === 1) return t('reader.chapterPagesLeftOne');
    return t('reader.chapterPagesLeft', { count });
  });
  // Zero bookmarks is the default state, so a bare count there is noise. The
  // count only appears once the book is known to have any.
  const hasBookmarkCount = $derived(!bookmarksLoading && bookmarkCount > 0);
  // The number is the chip's compact text; the labelled form goes to the
  // bookmarks control's accessible name so screen readers hear a described
  // count rather than a floating digit.
  const bookmarkCountText = $derived(String(bookmarkCount));
  const bookmarkCountLabel = $derived(t('reader.bookmarks_count', { count: bookmarkCount }));
  const prevDisabled = $derived(canGoPrev === undefined ? currentPage <= 1 : !canGoPrev);
  const nextDisabled = $derived(canGoNext === undefined ? currentPage >= totalPages : !canGoNext);
  const BookmarksIcon = $derived(showBookmarks ? X : Bookmark);
  const bookmarkIconClass = $derived(
    pageBookmarked && !showBookmarks
      ? 'h-4 w-4 fill-(--color-brand) text-(--color-brand)'
      : 'h-4 w-4',
  );
  const bookmarkControlLabel = $derived(
    showBookmarks
      ? t('settings.close')
      : [
          t('reader.bookmark'),
          hasBookmarkCount ? bookmarkCountLabel : null,
          pageBookmarked ? t('reader.bookmarkOnPage') : null,
        ]
          .filter(Boolean)
          .join(' · '),
  );
  const barTransform = $derived(visible ? 'translate-y-0' : 'translate-y-full');

  // Roving tabindex across the paging buttons: exactly one enabled button
  // stays in the tab order; arrow keys move focus inside the toolbar.
  // The fullscreen edge chevrons stay OUTSIDE this ring: they are pointer-only
  // shortcuts sharing the handlers and disabled state, never focus state.
  const rovingTabindex = $derived.by((): { prev: number; next: number } => {
    if (!prevDisabled && (focusedControl === 'prev' || nextDisabled)) return { prev: 0, next: -1 };
    if (!nextDisabled) return { prev: -1, next: 0 };
    return { prev: -1, next: -1 };
  });

  function focusPaging(buttons: Array<HTMLButtonElement | null>, index: number): void {
    const enabled = buttons.filter((b): b is HTMLButtonElement => b !== null && !b.disabled);
    if (enabled.length === 0) return;
    const clamped = ((index % enabled.length) + enabled.length) % enabled.length;
    enabled[clamped]?.focus();
  }

  function handleToolbarKeydown(event: KeyboardEvent): void {
    if (
      event.key !== 'ArrowRight' &&
      event.key !== 'ArrowLeft' &&
      event.key !== 'Home' &&
      event.key !== 'End'
    )
      return;
    const buttons = [prevButton, nextButton];
    // Inputs (page number) and other controls keep their own keys.
    if (!buttons.includes(document.activeElement as HTMLButtonElement)) return;
    const enabled = buttons.filter((b): b is HTMLButtonElement => b !== null && !b.disabled);
    if (enabled.length === 0) return;
    event.preventDefault();
    const current = enabled.indexOf(document.activeElement as HTMLButtonElement);
    if (event.key === 'ArrowRight') focusPaging(buttons, current + 1);
    else if (event.key === 'ArrowLeft') focusPaging(buttons, current - 1);
    else if (event.key === 'Home') focusPaging(buttons, 0);
    else focusPaging(buttons, enabled.length - 1);
  }
</script>

<!-- The single bottom bar: paging, the page field, fit and zoom for both modes,
  the progress readout, and the bookmarks control. It is never hidden by
  fullscreen state — only the immersive chrome visibility drives `barTransform`. -->
<!-- `min-h-15`, not `h-15`: the bar's height must never be a formula the
  controls have to fit into. At a fixed 48px the page field — a bordered,
  padded input — was taller than the box and painted over the reading area
  above and below it. The minimum leaves the 50px pager track (44px targets in
  a bordered capsule) a little air, and still contains a taller control
  instead of clipping it. -->
<footer
  class="grid min-h-15 shrink-0 grid-cols-[minmax(0,1fr)_auto_minmax(0,1fr)] items-center gap-2 border-t border-(--color-edge) bg-(--color-reader-chrome) px-3 transition-transform duration-300 sm:px-5 {isFullscreen
    ? 'fixed inset-x-0 bottom-0 z-50'
    : ''} {barTransform}"
  class:shadow-md={isFullscreen}
>
  <!-- `w-full` is what makes `truncate` work: a grid item with
    `justify-self-start` is shrink-to-fit (max-content), so its box always
    matched its text and `text-overflow: ellipsis` never had a narrower box to
    ellipsize into — a long chapter title measured 912px wide inside a 444px
    track and ran under the paging controls. Filling the track keeps the title
    one ellipsized line and the bar its 48px. -->
  <span class="flex w-full min-w-0 flex-col justify-self-start">
    <span class="w-full font-inter text-sm font-medium text-(--color-secondary) min-w-0 truncate">
      {locationLabel}
    </span>
    {#if chapterProgressLabel}
      <span
        class="min-w-0 truncate text-xs text-(--color-text-muted) tabular-nums"
        data-testid="chapter-pages-left">{chapterProgressLabel}</span
      >
    {/if}
  </span>

  <!-- No vertical padding and no wrapping. The row used `py-2` on top of 44px
    controls, which made it 60px inside a 48px bar; and `flex-wrap` let the
    whole control row drop to a second line under any squeeze. Paging, the page
    field and the zoom control are one instrument — they stay on one line. -->
  <div
    class="justify-self-center flex flex-nowrap items-center gap-2 px-2 sm:gap-3 sm:px-4"
    role="toolbar"
    aria-label={t('reader.toolbar')}
    tabindex={-1}
    data-testid="bottom-bar-controls"
    onkeydown={handleToolbarKeydown}
  >
    <div class={CHROME_PAGER_TRACK} data-testid="bottom-bar-pager">
      <button
        type="button"
        bind:this={prevButton}
        onclick={onPrev}
        disabled={prevDisabled}
        tabindex={rovingTabindex.prev}
        onfocus={() => (focusedControl = 'prev')}
        class={chromeIconButton('action')}
        aria-label={t('reader.prev_page')}
      >
        <ChevronLeft size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
      </button>
      <PageInput
        {currentPage}
        {totalPages}
        {t}
        {onGoToPage}
        unitLabel={chapterPagesLeft !== null ? t('reader.chapterPageField') : undefined}
      />
      <button
        type="button"
        bind:this={nextButton}
        onclick={onNext}
        disabled={nextDisabled}
        tabindex={rovingTabindex.next}
        onfocus={() => (focusedControl = 'next')}
        class={chromeIconButton('action')}
        aria-label={t('reader.next_page')}
      >
        <ChevronRight size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
      </button>
      <span class="mx-1 {CHROME_DIVIDER}" aria-hidden="true"></span>
      {#if zoomsByScale}
        <FitControls {t} {onFit} />
        <ZoomDropdown value={zoomPercent} onSelect={onZoomSelect} labelKind="zoom" {t} />
      {:else}
        <ZoomDropdown value={zoomPercent} onSelect={onZoomSelect} labelKind="fontSize" {t} />
      {/if}
    </div>
    {#if pagedPosition && debugState.enabled}
      <span
        class="text-micro text-(--pdf-reader-text,var(--color-text-auxiliary)) opacity-60 font-mono"
        >p{currentPage}/{totalPages} | {zoomPercent}%</span
      >
    {/if}
  </div>

  <!-- The side tracks may shrink below their content (`minmax(0, 1fr)`): with a
    plain `1fr` a window narrower than the bar's natural width (~1200px, the
    default un-maximized window) pushed the whole page wider than the window and
    cut the bookmark badge off at the edge. This cluster sheds its least useful
    parts instead: the pages-left label below 1150px, the track below 1024px,
    and the track narrows in between. -->
  <div class="justify-self-end flex min-w-0 items-center gap-3">
    {#if pagedPosition && totalPdfPages > 0}
      <!-- The pages-left label and the bar+% read as one reading-progress
        cluster; the bar is the unit and its numbers sit immediately with it.
        The label keeps its own shrink-0 so a narrow column never squeezes it
        out of the row, which is what used to flatten it against the track. -->
      <span
        class="shrink-0 font-inter text-xs font-normal text-(--color-text-muted) max-[1150px]:hidden"
      >
        {totalPdfPages - currentPdfPage}
        {t('pdf.pagesLeft')}
      </span>
      <!-- Progress read as a single unit: the track and its percentage hug at
        gap-1.5 with tabular figures, so the eye reads one quantity and the
        number does not jitter as the percentage changes. -->
      <div class="flex items-center gap-2.5">
        <div
          class="h-1.5 w-24 overflow-hidden rounded-full bg-(--color-chrome-track) max-lg:hidden xl:w-32 2xl:w-40"
        >
          <div
            class="h-full rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-all duration-300"
            style="width: {Math.round((currentPdfPage / totalPdfPages) * 100)}%"
          ></div>
        </div>
        <span
          class="min-w-9 font-inter text-xs font-semibold tabular-nums text-(--color-secondary)"
        >
          {Math.round((currentPdfPage / totalPdfPages) * 100)}%
        </span>
      </div>
    {:else}
      <div class="flex items-center gap-2.5">
        <div
          class="h-1.5 w-24 overflow-hidden rounded-full bg-(--color-chrome-track) max-lg:hidden xl:w-32 2xl:w-40"
        >
          <div
            data-testid="footer-progress-bar"
            class="h-full rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-all duration-300"
            style="width: {bookProgress}%"
          ></div>
        </div>
        <span
          class="min-w-9 font-inter text-xs font-semibold tabular-nums text-(--color-secondary)"
        >
          {bookProgress}%
        </span>
      </div>
    {/if}
    <div class="relative shrink-0">
      <button
        type="button"
        onclick={onToggleBookmarks}
        class="{chromeIconButton('toggle', showBookmarks)} active:scale-[0.97]"
        aria-label={bookmarkControlLabel}
        title={bookmarkControlLabel}
        aria-pressed={showBookmarks}
        data-tour="reader-bookmark"
      >
        <span
          class="inline-flex items-center justify-center"
          class:bookmark-ribbon-drop={bookmarkRibbonDrop && !showBookmarks}
        >
          <BookmarksIcon size={16} strokeWidth={2} class={bookmarkIconClass} aria-hidden="true" />
        </span>
      </button>
      {#if hasBookmarkCount}
        <!-- The count is real information, not decoration: it renders as an
        ember badge on the bookmark control, and the button's accessible name
        above folds the same count in so assistive tech gets both the control
        and its tally from one stop. A plain wrapper keeps `bookmark-count`
        addressable as a stable hook for tests that predate the badge. -->
        <span
          data-testid="bookmark-count"
          aria-busy={bookmarksLoading}
          class="pointer-events-none absolute top-0.5 right-0.5 flex h-4.5 min-w-4.5 items-center justify-center rounded-full bg-(--color-brand) px-1 text-[0.625rem] font-bold tabular-nums text-(--color-brand-on) ring-2 ring-(--color-reader-chrome)"
          class:bookmark-count-pop={bookmarkCountPop}
        >
          {bookmarkCountText}
        </span>
      {:else}
        <!-- Zero is the default state, so nothing renders; the wrapper stays so
        loading is observable (aria-busy) and never ships a false zero. -->
        <span data-testid="bookmark-count" aria-busy={bookmarksLoading}></span>
      {/if}
    </div>
  </div>
</footer>

<style>
  .bookmark-ribbon-drop {
    animation: bookmark-drop 200ms var(--ease-bounce);
  }

  .bookmark-count-pop {
    animation: bookmark-badge-pop 200ms var(--ease-bounce);
  }

  @keyframes bookmark-drop {
    0% {
      transform: translateY(0) scale(1);
    }
    45% {
      transform: translateY(3px) scale(1.15);
    }
    100% {
      transform: translateY(0) scale(1);
    }
  }

  @keyframes bookmark-badge-pop {
    0% {
      transform: scale(1);
    }
    50% {
      transform: scale(1.22);
    }
    100% {
      transform: scale(1);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .bookmark-ribbon-drop,
    .bookmark-count-pop {
      animation: none;
    }
  }
</style>
