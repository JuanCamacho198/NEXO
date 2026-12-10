<script lang="ts">
  import { formatChapterProgress, formatMinutes, formatRelativeDate } from '../shelfDetailFormat';
  import type { LibraryBookDto } from '$lib/shared/types';
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = {
    book: LibraryBookDto;
    percent: number;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };
  let { book, percent, t }: Props = $props();
  const chapterLabel = $derived(formatChapterProgress(book, t));
</script>

<section class="space-y-2" aria-label={t('shelf.progress' as MessageKey)}>
  {#if percent <= 0}
    <p class="text-xs text-(--color-text-muted)">{t('shelf.notStartedYet' as MessageKey)}</p>
  {:else}
    <div class="flex items-center gap-3">
      <div
        class="h-1.5 flex-1 rounded-full bg-(--color-edge)"
        role="progressbar"
        aria-valuenow={percent}
        aria-valuemin={0}
        aria-valuemax={100}
      >
        <div
          class="h-1.5 rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-all"
          style="width: {percent}%"
        ></div>
      </div>
      <span class="text-xs font-medium text-(--color-primary)">{percent}%</span>
    </div>
    <ul class="flex flex-wrap gap-x-4 gap-y-1 text-xs text-(--color-text-muted)">
      {#if chapterLabel}
        <li>{chapterLabel}</li>
      {/if}
      {#if book.totalPages > 0}
        <li>
          {t('shelf.pageOf' as MessageKey, { current: book.currentPage, total: book.totalPages })}
        </li>
      {/if}
      {#if book.minutesRead > 0}
        <li>
          {t('shelf.minutesRead' as MessageKey, { minutes: formatMinutes(book.minutesRead, t) })}
        </li>
      {/if}
      {#if book.progressUpdatedAt}
        <li>
          {t('shelf.lastRead' as MessageKey)}
          {formatRelativeDate(book.progressUpdatedAt, new Date(), t)}
        </li>
      {/if}
    </ul>
  {/if}
</section>
