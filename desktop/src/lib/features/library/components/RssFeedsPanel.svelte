<script lang="ts">
  import Check from 'lucide-svelte/icons/check';
  import LoaderCircle from 'lucide-svelte/icons/loader-circle';
  import Plus from 'lucide-svelte/icons/plus';
  import RefreshCw from 'lucide-svelte/icons/refresh-cw';
  import Rss from 'lucide-svelte/icons/rss';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import { Button } from '$lib/shared/ui';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { BookDto } from '$lib/shared/types';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import {
    rssFeedsStore,
    type RssFeedDto,
    type RssFeedEntry,
    type RssFeedsStore,
    type SavedRssFeed,
  } from '$lib/shared/services/rss/RssFeedsStore';
  import {
    mapRssFeedError,
    mapWebArticleError,
    validateWebArticleUrl,
    validationReasonToMessage,
  } from '$lib/shared/validation/webArticleUrl';

  type Props = {
    onSaveArticle: (input: { url: string; includeImages: boolean }) => Promise<BookDto>;
    onImported?: (book: BookDto) => void | Promise<void>;
    onFetchFeed?: (url: string) => Promise<RssFeedDto>;
    store?: RssFeedsStore;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let {
    onSaveArticle,
    onImported,
    onFetchFeed = (url: string) => libraryState.fetchRssFeed(url),
    store = rssFeedsStore,
    t,
  }: Props = $props();

  const uid = $props.id();
  const feedUrlInputId = `${uid}-feed-url`;
  const feedUrlHintId = `${uid}-feed-hint`;
  const feedErrorId = `${uid}-feed-error`;

  let feedUrlInput = $state('');
  let feeds = $state<SavedRssFeed[]>([]);
  let selectedFeedUrl = $state<string | null>(null);
  let activeFeed = $state<RssFeedDto | null>(null);
  let isAddingFeed = $state(false);
  let isLoadingEntries = $state(false);
  let errorMessage = $state<string | null>(null);
  let savingEntryUrl = $state<string | null>(null);
  let savedEntryUrls = $state<Set<string>>(new Set());

  function formatEntryDate(raw: string | null): string | null {
    if (!raw) return null;
    const parsed = Date.parse(raw);
    if (!Number.isFinite(parsed)) return null;
    return new Date(parsed).toLocaleDateString();
  }

  async function loadFeedEntries(feedUrl: string): Promise<void> {
    selectedFeedUrl = feedUrl;
    isLoadingEntries = true;
    errorMessage = null;
    try {
      const dto = await onFetchFeed(feedUrl);
      activeFeed = dto;
      store.markFetched(feedUrl, {
        title: dto.title,
        siteUrl: dto.siteUrl,
      });
      feeds = store.listFeeds();
    } catch (error) {
      const mapped = mapRssFeedError(error);
      errorMessage = t(mapped.key, mapped.params);
      activeFeed = null;
    } finally {
      isLoadingEntries = false;
    }
  }

  $effect(() => {
    const initial = store.listFeeds();
    feeds = initial;
    if (initial.length > 0 && !selectedFeedUrl) {
      void loadFeedEntries(initial[0].url);
    }
  });

  async function handleAddFeed(event: SubmitEvent): Promise<void> {
    event.preventDefault();
    if (isAddingFeed) return;

    const validation = validateWebArticleUrl(feedUrlInput);
    if (!validation.ok) {
      const msg = validationReasonToMessage(validation.reason);
      errorMessage = t(msg.key, msg.params);
      return;
    }

    isAddingFeed = true;
    errorMessage = null;
    try {
      const dto = await onFetchFeed(validation.url);
      const saved = store.addFeed({
        url: dto.feedUrl || validation.url,
        title: dto.title,
        siteUrl: dto.siteUrl,
      });
      feeds = store.listFeeds();
      selectedFeedUrl = saved.url;
      activeFeed = dto;
      feedUrlInput = '';
    } catch (error) {
      const mapped = mapRssFeedError(error);
      errorMessage = t(mapped.key, mapped.params);
    } finally {
      isAddingFeed = false;
    }
  }

  function handleRemoveFeed(feed: SavedRssFeed): void {
    store.removeFeed(feed.url);
    const remaining = store.listFeeds();
    feeds = remaining;
    if (selectedFeedUrl === feed.url) {
      activeFeed = null;
      selectedFeedUrl = null;
      if (remaining.length > 0) {
        void loadFeedEntries(remaining[0].url);
      }
    }
  }

  async function handleSaveEntry(entry: RssFeedEntry): Promise<void> {
    if (savingEntryUrl !== null) return;
    savingEntryUrl = entry.url;
    errorMessage = null;
    try {
      const book = await onSaveArticle({ url: entry.url, includeImages: true });
      const nextSaved = new Set(savedEntryUrls);
      nextSaved.add(entry.url);
      savedEntryUrls = nextSaved;
      await onImported?.(book);
    } catch (error) {
      const mapped = mapWebArticleError(error);
      errorMessage = t(mapped.key, mapped.params);
    } finally {
      savingEntryUrl = null;
    }
  }
</script>

<div class="space-y-4" data-testid="rss-feeds-panel">
  <form class="space-y-1.5" onsubmit={(e) => void handleAddFeed(e)} novalidate>
    <label for={feedUrlInputId} class="block text-sm font-medium text-(--color-primary)">
      {t('library.webArticle.rss.urlLabel')}
    </label>
    <div class="flex gap-2">
      <input
        id={feedUrlInputId}
        type="url"
        inputmode="url"
        autocomplete="url"
        spellcheck="false"
        bind:value={feedUrlInput}
        oninput={() => {
          if (errorMessage) errorMessage = null;
        }}
        disabled={isAddingFeed}
        placeholder={t('library.webArticle.rss.urlPlaceholder')}
        aria-describedby={errorMessage ? `${feedUrlHintId} ${feedErrorId}` : feedUrlHintId}
        class="min-w-0 flex-1 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface) px-3.5 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) transition-colors hover:border-(--color-brand)/50 focus:outline-none focus:ring-2 focus:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-60"
      />
      <Button
        type="submit"
        variant="accent"
        size="sm"
        loading={isAddingFeed}
        loadingLabel={t('library.webArticle.rss.addingFeed')}
        data-testid="rss-add-feed-button"
      >
        {#snippet leadingIcon()}
          <Plus size={14} strokeWidth={2} aria-hidden="true" />
        {/snippet}
        {t('library.webArticle.rss.addFeed')}
      </Button>
    </div>
    <p id={feedUrlHintId} class="text-xs text-(--color-text-muted)">
      {t('library.webArticle.rss.urlHint')}
    </p>
  </form>

  {#if errorMessage}
    <div
      id={feedErrorId}
      role="alert"
      class="rounded-(--radius-md) border border-(--color-error)/40 bg-(--color-error-soft) px-3.5 py-2.5 text-sm text-(--color-error)"
    >
      {errorMessage}
    </div>
  {/if}

  {#if feeds.length === 0}
    <div
      class="flex flex-col items-center justify-center gap-2 rounded-(--radius-md) border border-dashed border-(--color-edge) bg-(--color-surface-subtle) px-4 py-8 text-center"
      data-testid="rss-empty-feeds"
    >
      <Rss size={20} strokeWidth={1.6} class="text-(--color-text-muted)" aria-hidden="true" />
      <p class="max-w-sm text-xs text-(--color-text-muted)">
        {t('library.webArticle.rss.emptyFeeds')}
      </p>
    </div>
  {:else}
    <div class="space-y-2">
      <p class="text-xs font-semibold uppercase tracking-wide text-(--color-text-muted)">
        {t('library.webArticle.rss.subscribedHeading')}
      </p>
      <div class="flex flex-wrap items-center gap-1.5" role="list">
        {#each feeds as feed (feed.url)}
          {@const selected = selectedFeedUrl === feed.url}
          <div
            role="listitem"
            class="inline-flex items-center overflow-hidden rounded-full border text-xs transition-colors {selected
              ? 'border-(--color-brand) bg-(--color-brand-soft) text-(--color-brand-text)'
              : 'border-(--color-edge) bg-(--color-surface-subtle) text-(--color-secondary)'}"
          >
            <button
              type="button"
              class="cursor-pointer px-3 py-1 font-medium hover:text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
              onclick={() => void loadFeedEntries(feed.url)}
            >
              {feed.title}
            </button>
            <button
              type="button"
              class="cursor-pointer px-1.5 py-1 text-(--color-text-muted) hover:text-(--color-primary) focus-visible:outline-none"
              aria-label={`${t('library.webArticle.rss.refreshFeed')}: ${feed.title}`}
              title={t('library.webArticle.rss.refreshFeed')}
              onclick={() => void loadFeedEntries(feed.url)}
            >
              <RefreshCw
                size={11}
                strokeWidth={2}
                class={selected && isLoadingEntries ? 'animate-spin' : ''}
                aria-hidden="true"
              />
            </button>
            <button
              type="button"
              class="cursor-pointer pr-2.5 pl-1 py-1 text-(--color-text-muted) hover:text-(--color-error) focus-visible:outline-none"
              aria-label={`${t('library.webArticle.rss.removeFeed')}: ${feed.title}`}
              title={t('library.webArticle.rss.removeFeed')}
              onclick={() => handleRemoveFeed(feed)}
            >
              <Trash2 size={11} strokeWidth={2} aria-hidden="true" />
            </button>
          </div>
        {/each}
      </div>
    </div>

    <div
      class="max-h-72 overflow-y-auto rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle)"
    >
      {#if isLoadingEntries}
        <div class="flex items-center justify-center gap-2 py-8 text-xs text-(--color-text-muted)">
          <LoaderCircle size={15} strokeWidth={2} class="animate-spin" aria-hidden="true" />
          <span>{t('library.webArticle.rss.loadingEntries')}</span>
        </div>
      {:else if !activeFeed || activeFeed.entries.length === 0}
        <p class="py-8 text-center text-xs text-(--color-text-muted)">
          {t('library.webArticle.rss.noEntries')}
        </p>
      {:else}
        <ul class="m-0 divide-y divide-(--color-edge) list-none p-0" data-testid="rss-entries-list">
          {#each activeFeed.entries as entry (entry.url)}
            {@const isSaving = savingEntryUrl === entry.url}
            {@const isSaved = savedEntryUrls.has(entry.url)}
            {@const formattedDate = formatEntryDate(entry.publishedAt)}
            <li class="flex items-start justify-between gap-3 p-3">
              <div class="min-w-0 flex-1 space-y-0.5">
                <p class="line-clamp-2 text-sm font-medium text-(--color-primary)">
                  {entry.title}
                </p>
                {#if entry.author || formattedDate}
                  <p class="text-xs text-(--color-text-muted)">
                    {[entry.author, formattedDate].filter(Boolean).join(' · ')}
                  </p>
                {/if}
                {#if entry.summary}
                  <p class="line-clamp-2 text-xs text-(--color-secondary)">
                    {entry.summary}
                  </p>
                {/if}
              </div>
              <Button
                type="button"
                size="sm"
                variant={isSaved ? 'secondary' : 'accent'}
                disabled={savingEntryUrl !== null}
                loading={isSaving}
                loadingLabel={t('library.webArticle.rss.savingEntry')}
                onclick={() => void handleSaveEntry(entry)}
                data-testid={`rss-save-entry-${entry.id}`}
              >
                {#if isSaved}
                  <Check size={13} strokeWidth={2.2} aria-hidden="true" />
                  {t('library.webArticle.rss.savedEntry')}
                {:else}
                  {t('library.webArticle.rss.saveEntry')}
                {/if}
              </Button>
            </li>
          {/each}
        </ul>
      {/if}
    </div>
  {/if}
</div>
