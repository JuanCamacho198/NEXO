<script lang="ts">
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import Calendar from 'lucide-svelte/icons/calendar';
  import Clock from 'lucide-svelte/icons/clock';
  import Info from 'lucide-svelte/icons/info';
  import SquarePen from 'lucide-svelte/icons/square-pen';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import StarRating from '$lib/shared/ui/forms/StarRating.svelte';
  import Heart from 'lucide-svelte/icons/heart';
  import { bookUserState } from '$lib/shared/services/BookUserStateService.svelte';
  import { effectiveReadingStatus, type ReadingStatus } from '$lib/shared/books/readingStatus';
  import SafeCover from '$lib/features/library/components/SafeCover.svelte';
  import { getSafeProgressPercentage } from '$lib/shared/stores/HomeState';
  import { FAVORITES_COLLECTION_ID } from '$lib/features/library/utils';
  import {
    formatMinutes,
    getCollectionNames,
    formatRelativeDate,
    getLanguageName,
    formatPublicationDate,
  } from './shelfDetailFormat';
  import type { LibraryBookDto, CollectionDto } from '$lib/shared/types';
  import type { MessageKey } from '$lib/shared/i18n';
  import { parseBookFormat } from '$lib/shared/books/bookFormat';
  type Props = {
    open: boolean;
    book: LibraryBookDto | null;
    collections: CollectionDto[];
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onClose: () => void;
    onStartReading: (book: LibraryBookDto) => void | Promise<void>;
    /** Opens the shared metadata editor (EditMetadataModal) over this view. */
    onEdit: (book: LibraryBookDto) => void;
    onStatusChange: (book: LibraryBookDto, status: string) => void | Promise<void>;
    onToggleFavorite: (book: LibraryBookDto) => void | Promise<void>;
  };
  let {
    open = $bindable(),
    book,
    collections,
    t,
    onClose,
    onStartReading,
    onEdit,
    onStatusChange,
    onToggleFavorite,
  }: Props = $props();
  const progressPct = $derived(book ? Math.round(getSafeProgressPercentage(book)) : 0);
  const userState = $derived(book ? bookUserState.states[book.id] : undefined);
  const effective = $derived(
    effectiveReadingStatus(
      userState ? userState.readingStatus : (book?.readingStatus ?? null),
      progressPct,
    ),
  );
  const isFavorite = $derived(
    userState
      ? userState.isFavorite
      : Boolean(book?.collectionIds?.includes(FAVORITES_COLLECTION_ID)),
  );
  const rating = $derived(userState?.rating ?? null);
  const STATUS_OPTIONS: Array<{ value: ReadingStatus; key: MessageKey }> = [
    { value: 'to_read', key: 'shelf.statusToRead' },
    { value: 'reading', key: 'shelf.statusReading' },
    { value: 'completed', key: 'shelf.statusCompleted' },
  ];
  $effect(() => {
    if (open && book) void bookUserState.loadState(book.id);
  });
  function setRating(next: number | null): void {
    if (book) void bookUserState.setRating(book.id, next);
  }
  // Read-only view: editing (fields and cover) lives in the shared EditMetadataModal.
</script>

{#if book}
  {@const shelfDetail = book}
  <Modal bind:open title={shelfDetail.title} size="xl">
    {#snippet children()}
      <div class="flex flex-col gap-6 sm:flex-row">
        <div class="shrink-0 mx-auto sm:mx-0">
          {#if shelfDetail.coverPath}
            <div class="relative w-48">
              <SafeCover
                path={shelfDetail.coverPath}
                alt={shelfDetail.title}
                className="w-48 h-64 object-cover rounded-lg shadow-md border border-(--color-border)"
              >
                {#snippet fallback()}<div
                    class="w-48 h-64 rounded-lg bg-gradient-to-br from-(--color-primary)/8 to-(--color-primary)/3 flex items-center justify-center border border-(--color-border) shadow-md"
                  >
                    <span class="text-4xl font-bold text-(--color-primary)/30"
                      >{shelfDetail.title.trim()[0]?.toUpperCase() || '?'}</span
                    >
                  </div>{/snippet}
              </SafeCover>
            </div>
          {:else}
            <div class="relative w-48">
              <div
                class="w-48 h-64 rounded-lg bg-gradient-to-br from-(--color-primary)/8 to-(--color-primary)/3 flex items-center justify-center border border-(--color-border) shadow-md"
              >
                <span class="text-4xl font-bold text-(--color-primary)/30"
                  >{shelfDetail.title.trim()[0]?.toUpperCase() || '?'}</span
                >
              </div>
            </div>
          {/if}
        </div>
        <div class="flex-1 min-w-0 divide-y divide-(--color-border)">
          <section class="pb-4">
            <div class="pb-3">
              <StarRating
                value={rating}
                onChange={setRating}
                label={t('rating.label' as MessageKey)}
                valueText={(n) => t('rating.valueText' as MessageKey, { n })}
              />
            </div>
            <div class="grid grid-cols-2 gap-x-6 gap-y-2">
              <p class="text-xs text-(--color-text-muted)">
                <span class="mr-1 font-medium text-(--color-primary)"
                  >{t('shelf.authorLabel' as MessageKey)}</span
                >{#if shelfDetail.author}
                  {shelfDetail.author}{:else}
                  <span class="italic opacity-60">{t('shelf.noAuthor' as MessageKey)}</span>{/if}
              </p>
              <p class="flex items-center gap-2 text-xs text-(--color-text-muted)">
                <span class="font-medium text-(--color-primary) shrink-0"
                  >{t('shelf.formatLabel' as MessageKey)}</span
                ><span
                  class="inline-flex items-center rounded-full px-2 py-0.5 text-xs font-medium border uppercase {parseBookFormat(
                    shelfDetail.format,
                  ) === 'epub'
                    ? 'bg-(--color-primary)/8 text-(--color-primary) border-(--color-primary)/25'
                    : 'bg-(--color-warning)/8 text-(--color-warning) border-(--color-warning)/25'}"
                  >{shelfDetail.format}</span
                >
              </p>
              <p class="text-xs text-(--color-text-muted)">
                <span class="mr-1 font-medium text-(--color-primary)"
                  >{t('shelf.genreLabel' as MessageKey)}</span
                >{#if shelfDetail.genre}
                  {shelfDetail.genre}{:else}
                  <span class="italic opacity-60">{t('shelf.noGenre' as MessageKey)}</span>{/if}
              </p>
              <p class="text-xs text-(--color-text-muted)">
                <span class="mr-1 font-medium text-(--color-primary)"
                  >{t('shelf.languageLabel' as MessageKey)}</span
                >{#if shelfDetail.language}
                  {getLanguageName(shelfDetail.language, t)}{:else}
                  <span class="italic opacity-60">{t('shelf.noLanguage' as MessageKey)}</span>{/if}
              </p>
            </div>
            <div class="flex flex-wrap items-center gap-2 pt-3">
              <div
                role="radiogroup"
                aria-label={t('shelf.statusLabel' as MessageKey)}
                class="inline-flex rounded-full border border-(--color-border) bg-(--color-surface-subtle) p-0.5"
              >
                {#each STATUS_OPTIONS as option (option.value)}
                  {@const active = effective.status === option.value}
                  <button
                    type="button"
                    role="radio"
                    aria-checked={active}
                    title={active && effective.automatic
                      ? t('shelf.statusAutomatic' as MessageKey)
                      : undefined}
                    class="rounded-full px-3 py-0.5 text-xs font-medium transition-colors {active
                      ? effective.automatic
                        ? 'border border-dashed border-(--color-brand)/50 text-(--color-brand)'
                        : 'bg-(--color-brand) text-white'
                      : 'text-(--color-text-muted) hover:text-(--color-primary)'}"
                    onclick={() => {
                      if (!active || effective.automatic) {
                        void onStatusChange(shelfDetail, option.value);
                      }
                    }}>{t(option.key as MessageKey)}</button
                  >
                {/each}
              </div>
              <button
                type="button"
                class="inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-xs font-medium border transition-colors {isFavorite
                  ? 'bg-(--color-warning)/15 text-(--color-warning) border-(--color-warning)/25'
                  : 'bg-(--color-surface-subtle) text-(--color-text-muted) border-(--color-border) hover:border-(--color-warning)/25'}"
                aria-pressed={isFavorite}
                onclick={async () => {
                  await onToggleFavorite(shelfDetail);
                  await bookUserState.loadState(shelfDetail.id);
                }}
                aria-label={isFavorite
                  ? t('shelf.removeFavorite' as MessageKey)
                  : t('shelf.markFavorite' as MessageKey)}
                ><Heart
                  size={14}
                  strokeWidth={1.8}
                  fill={isFavorite ? 'currentColor' : 'none'}
                  aria-hidden="true"
                />{t('shelf.favorite' as MessageKey)}</button
              >
            </div>
          </section>
          <section class="space-y-3 py-4">
            <h3 class="text-sm font-semibold text-(--color-primary)">
              <Clock size={14} strokeWidth={1.8} class="inline -mt-0.5 mr-1" />{t(
                'shelf.readingLabel' as MessageKey,
              )}
            </h3>
            {#if progressPct > 0}<div class="space-y-1">
                <div class="flex items-center gap-1 text-micro text-(--color-text-muted)">
                  <span>{t('shelf.progress' as MessageKey)} {progressPct}%</span>
                </div>
                <div class="h-1.5 w-full rounded-full bg-(--color-edge)">
                  <div
                    class="h-1.5 rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-all"
                    style="width: {progressPct}%"
                  ></div>
                </div>
                {#if shelfDetail.totalPages > 0}<p class="text-micro text-(--color-text-muted)">
                    {t('shelf.pageOf' as MessageKey, {
                      current: shelfDetail.currentPage,
                      total: shelfDetail.totalPages,
                    })}
                  </p>{/if}
              </div>{/if}
            <dl class="flex flex-wrap gap-x-4 gap-y-1 text-xs text-(--color-text-muted)">
              {#if shelfDetail.minutesRead > 0}<dt class="sr-only">
                  {t('shelf.readingLabel' as MessageKey)}
                </dt>
                <dd class="font-medium text-(--color-primary)">
                  <Clock size={14} strokeWidth={1.8} class="inline -mt-0.5 mr-0.5" />{t(
                    'shelf.minutesRead' as MessageKey,
                    { minutes: formatMinutes(shelfDetail.minutesRead, t) },
                  )}
                </dd>{/if}{#if shelfDetail.updatedAt}<dt class="sr-only">
                  {t('shelf.details' as MessageKey)}
                </dt>
                <dd>{formatRelativeDate(shelfDetail.updatedAt, new Date(), t)}</dd>{/if}
            </dl>
            {#if shelfDetail.totalPages === 0 && shelfDetail.minutesRead === 0 && !shelfDetail.updatedAt}<p
                class="text-xs italic text-(--color-text-muted) opacity-60"
              >
                {t('shelf.noReadingData' as MessageKey)}
              </p>{/if}
          </section>
          <section class="space-y-3 pt-4">
            <h3 class="text-sm font-semibold text-(--color-primary)">
              <Info size={14} strokeWidth={1.8} class="inline -mt-0.5 mr-1" />{t(
                'shelf.details' as MessageKey,
              )}
            </h3>
            {#if shelfDetail.publicationDate}<p
                class="flex items-center gap-1.5 text-xs text-(--color-text-muted)"
              >
                <Calendar size={14} strokeWidth={1.8} class="shrink-0" />{t(
                  'shelf.published' as MessageKey,
                )}
                {formatPublicationDate(shelfDetail.publicationDate)}
              </p>{/if}{#if shelfDetail.createdAt}<p
                class="flex items-center gap-1.5 text-xs text-(--color-text-muted)"
              >
                <Calendar size={14} strokeWidth={1.8} class="shrink-0" />{t(
                  'shelf.added' as MessageKey,
                )}
                {formatRelativeDate(shelfDetail.createdAt, new Date(), t)}
              </p>{/if}{#if shelfDetail.collectionIds && shelfDetail.collectionIds.length > 0}{@const collNames =
                getCollectionNames(
                  shelfDetail.collectionIds,
                  collections,
                )}{#if collNames.length > 0}<div class="flex flex-wrap items-center gap-1.5">
                  <span class="text-xs text-(--color-text-muted)"
                    >{t('shelf.collections' as MessageKey)}</span
                  >{#each collNames as name}<span
                      class="inline-flex items-center rounded-md px-2 py-0.5 text-xs font-medium bg-(--color-primary)/8 text-(--color-primary) border border-(--color-primary)/15"
                      >{name}</span
                    >{/each}
                </div>{/if}{/if}
          </section>
        </div>
      </div>
    {/snippet}
    {#snippet footer()}
      <Button size="sm" variant="ghost" onclick={() => onEdit(shelfDetail)}
        ><SquarePen size={14} strokeWidth={1.8} /> {t('shelf.editMetadata' as MessageKey)}</Button
      ><Button size="sm" variant="ghost" onclick={onClose}>{t('common.close' as MessageKey)}</Button
      ><Button
        size="sm"
        variant="accent"
        onclick={() => {
          open = false;
          void onStartReading(shelfDetail);
        }}>{t('app.read' as MessageKey)}</Button
      >
    {/snippet}
  </Modal>
{/if}
