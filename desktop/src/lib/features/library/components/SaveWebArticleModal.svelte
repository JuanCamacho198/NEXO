<script lang="ts">
  import Globe from 'lucide-svelte/icons/globe';
  import Rss from 'lucide-svelte/icons/rss';
  import { Button, Modal } from '$lib/shared/ui';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { BookDto } from '$lib/shared/types';
  import type { RssFeedDto, RssFeedsStore } from '$lib/shared/services/rss/RssFeedsStore';
  import {
    mapWebArticleError,
    validateWebArticleUrl,
    validationReasonToMessage,
  } from '$lib/shared/validation/webArticleUrl';
  import RssFeedsPanel from './RssFeedsPanel.svelte';

  type Props = {
    open: boolean;
    onClose: () => void;
    onSave: (input: { url: string; includeImages: boolean }) => Promise<BookDto>;
    onImported?: (book: BookDto) => void | Promise<void>;
    onFetchFeed?: (url: string) => Promise<RssFeedDto>;
    rssStore?: RssFeedsStore;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { open, onClose, onSave, onImported, onFetchFeed, rssStore, t }: Props = $props();

  const uid = $props.id();
  const urlInputId = `${uid}-url`;
  const urlHintId = `${uid}-hint`;
  const urlErrorId = `${uid}-error`;
  const imagesToggleId = `${uid}-images`;

  let activeTab = $state<'url' | 'rss'>('url');
  let url = $state('');
  let includeImages = $state(true);
  let status = $state<'idle' | 'loading' | 'error'>('idle');
  let errorMessage = $state<string | null>(null);
  let urlInputEl = $state<HTMLInputElement | null>(null);

  $effect(() => {
    if (open) {
      activeTab = 'url';
      url = '';
      includeImages = true;
      status = 'idle';
      errorMessage = null;
    }
  });

  function handleOpenAutoFocus(event: Event): void {
    event.preventDefault();
    if (activeTab === 'url') {
      urlInputEl?.focus();
    }
  }

  function handleClose(): void {
    if (status === 'loading') return;
    onClose();
  }

  function handleUrlInput(): void {
    if (status === 'error') {
      status = 'idle';
      errorMessage = null;
    }
  }

  async function submitArticle(): Promise<void> {
    if (status === 'loading') return;

    const validation = validateWebArticleUrl(url);
    if (!validation.ok) {
      const msg = validationReasonToMessage(validation.reason);
      errorMessage = t(msg.key, msg.params);
      status = 'error';
      urlInputEl?.focus();
      return;
    }

    status = 'loading';
    errorMessage = null;

    try {
      const book = await onSave({ url: validation.url, includeImages });
      status = 'idle';
      await onImported?.(book);
    } catch (error) {
      const mapped = mapWebArticleError(error);
      errorMessage = t(mapped.key, mapped.params);
      status = 'error';
      urlInputEl?.focus();
    }
  }

  function handleSubmit(event: SubmitEvent): void {
    event.preventDefault();
    void submitArticle();
  }
</script>

{#if open}
  <Modal
    bind:open
    title={t('library.webArticle.title')}
    description={t('library.webArticle.description')}
    size={activeTab === 'rss' ? 'lg' : 'md'}
    noCloseButton={status === 'loading'}
    onOpenAutoFocus={handleOpenAutoFocus}
    onOpenChange={(nextOpen) => {
      if (!nextOpen) handleClose();
    }}
  >
    {#snippet children()}
      <div class="space-y-4">
        <div
          role="tablist"
          aria-label={t('library.webArticle.title')}
          class="grid grid-cols-2 gap-1 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) p-1"
        >
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'url'}
            data-testid="web-article-tab-url"
            disabled={status === 'loading'}
            class="inline-flex cursor-pointer items-center justify-center gap-1.5 rounded-(--radius-sm) px-3 py-1.5 text-sm font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) {activeTab ===
            'url'
              ? 'bg-(--color-home-card) text-(--color-primary) shadow-xs'
              : 'text-(--color-text-muted) hover:text-(--color-primary)'}"
            onclick={() => {
              activeTab = 'url';
            }}
          >
            <Globe size={14} strokeWidth={1.8} aria-hidden="true" />
            {t('library.webArticle.tabUrl')}
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'rss'}
            data-testid="web-article-tab-rss"
            disabled={status === 'loading'}
            class="inline-flex cursor-pointer items-center justify-center gap-1.5 rounded-(--radius-sm) px-3 py-1.5 text-sm font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) {activeTab ===
            'rss'
              ? 'bg-(--color-home-card) text-(--color-primary) shadow-xs'
              : 'text-(--color-text-muted) hover:text-(--color-primary)'}"
            onclick={() => {
              activeTab = 'rss';
            }}
          >
            <Rss size={14} strokeWidth={1.8} aria-hidden="true" />
            {t('library.webArticle.tabRss')}
          </button>
        </div>

        {#if activeTab === 'url'}
          <form class="space-y-4" onsubmit={handleSubmit} novalidate>
            <div class="space-y-1.5">
              <label for={urlInputId} class="block text-sm font-medium text-(--color-primary)">
                {t('library.webArticle.urlLabel')}
              </label>
              <input
                bind:this={urlInputEl}
                id={urlInputId}
                type="url"
                inputmode="url"
                autocomplete="url"
                spellcheck="false"
                bind:value={url}
                oninput={handleUrlInput}
                disabled={status === 'loading'}
                placeholder={t('library.webArticle.urlPlaceholder')}
                aria-invalid={status === 'error' ? 'true' : undefined}
                aria-describedby={errorMessage ? `${urlHintId} ${urlErrorId}` : urlHintId}
                class="w-full rounded-(--radius-md) border bg-(--color-surface) px-3.5 py-2.5 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) transition-colors focus:outline-none focus:ring-2 focus:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-60 {status ===
                'error'
                  ? 'border-(--color-error)'
                  : 'border-(--color-edge) hover:border-(--color-brand)/50'}"
              />
              <p id={urlHintId} class="text-xs text-(--color-text-muted)">
                {t('library.webArticle.urlHint')}
              </p>
            </div>

            <label
              for={imagesToggleId}
              class="flex cursor-pointer items-start gap-3 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) p-3 transition-colors hover:border-(--color-brand)/40"
            >
              <input
                id={imagesToggleId}
                type="checkbox"
                bind:checked={includeImages}
                disabled={status === 'loading'}
                class="mt-0.5 size-4 shrink-0 rounded accent-(--color-brand) disabled:cursor-not-allowed"
              />
              <span class="min-w-0">
                <span class="block text-sm font-medium text-(--color-primary)">
                  {t('library.webArticle.includeImages')}
                </span>
                <span class="mt-0.5 block text-xs text-(--color-text-muted)">
                  {t('library.webArticle.includeImagesHint')}
                </span>
              </span>
            </label>

            {#if errorMessage}
              <div
                id={urlErrorId}
                role="alert"
                class="rounded-(--radius-md) border border-(--color-error)/40 bg-(--color-error-soft) px-3.5 py-2.5 text-sm text-(--color-error)"
              >
                {errorMessage}
              </div>
            {/if}
          </form>
        {:else}
          <RssFeedsPanel onSaveArticle={onSave} {onImported} {onFetchFeed} store={rssStore} {t} />
        {/if}
      </div>
    {/snippet}

    {#snippet footer()}
      <Button variant="secondary" onclick={handleClose} disabled={status === 'loading'}>
        {t('library.webArticle.cancel')}
      </Button>
      {#if activeTab === 'url'}
        <Button
          type="button"
          variant="accent"
          onclick={() => void submitArticle()}
          loading={status === 'loading'}
          loadingLabel={t('library.webArticle.saving')}
        >
          {t('library.webArticle.save')}
        </Button>
      {/if}
    {/snippet}
  </Modal>
{/if}
