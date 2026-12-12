<script lang="ts">
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import { renderQuoteCard } from './quoteCardRenderer';
  import { copyQuoteImage, loadCoverImage, saveQuoteImage } from './quoteCardActions';
  import {
    QUOTE_FORMATS,
    QUOTE_PAPERS,
    loadQuotePrefs,
    saveQuotePrefs,
    type QuoteFormat,
    type QuotePaperId,
  } from './quoteCardLayout';

  type Props = {
    open: boolean;
    text: string;
    title: string;
    author: string;
    coverPath: string | null;
    onClose: () => void;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { open, text, title, author, coverPath, onClose, t }: Props = $props();

  const initial = loadQuotePrefs();
  let paper = $state<QuotePaperId>(initial.paper);
  let format = $state<QuoteFormat>(initial.format);
  let coverBackground = $state(true);
  let cover = $state<ImageBitmap | null>(null);
  let blob = $state<Blob | null>(null);
  let previewUrl = $state<string | null>(null);
  let busy = $state(false);

  const formats: QuoteFormat[] = ['post', 'story'];

  $effect(() => {
    if (!open) return;
    let cancelled = false;
    cover = null;
    void loadCoverImage(coverPath).then((bitmap) => {
      if (!cancelled) cover = bitmap;
    });
    return () => {
      cancelled = true;
    };
  });

  $effect(() => {
    if (!open) return;
    const input = { text, title, author, cover, paper, format, coverBackground };
    let cancelled = false;
    void renderQuoteCard(input)
      .then((next) => {
        if (cancelled) return;
        blob = next;
        const url = URL.createObjectURL(next);
        const previous = previewUrl;
        previewUrl = url;
        if (previous) URL.revokeObjectURL(previous);
      })
      .catch(() => {
        if (!cancelled) pushToast('error', t('quote.renderFailed'));
      });
    return () => {
      cancelled = true;
    };
  });

  $effect(() => {
    if (open) return;
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = null;
    blob = null;
  });

  function choosePaper(id: QuotePaperId): void {
    paper = id;
    saveQuotePrefs({ paper, format });
  }

  function chooseFormat(next: QuoteFormat): void {
    format = next;
    saveQuotePrefs({ paper, format });
  }

  async function handleCopy(): Promise<void> {
    if (!blob || busy) return;
    busy = true;
    try {
      await copyQuoteImage(blob);
      pushToast('success', t('quote.copied'));
    } catch {
      pushToast('error', t('quote.copyFailed'));
    } finally {
      busy = false;
    }
  }

  async function handleSave(): Promise<void> {
    if (!blob || busy) return;
    busy = true;
    try {
      if (await saveQuoteImage(blob, title)) pushToast('success', t('quote.saved'));
    } catch {
      pushToast('error', t('quote.saveFailed'));
    } finally {
      busy = false;
    }
  }

  const aspect = $derived(`${QUOTE_FORMATS[format].width} / ${QUOTE_FORMATS[format].height}`);
</script>

<Modal
  {open}
  layer="reader"
  size="lg"
  title={t('quote.title')}
  closeLabel={t('highlight.cancel')}
  onOpenChange={(o) => {
    if (!o) onClose();
  }}
>
  {#snippet children()}
    <div class="flex flex-col gap-4">
      <div class="flex justify-center rounded-xl bg-(--color-background) p-3">
        <div
          class="max-h-[46vh] overflow-hidden rounded-lg"
          style="aspect-ratio: {aspect}; height: 46vh;"
        >
          {#if previewUrl}
            <img
              src={previewUrl}
              alt={t('quote.previewAlt')}
              class="h-full w-full object-contain"
              data-testid="quote-preview"
            />
          {/if}
        </div>
      </div>

      <div class="flex flex-wrap items-center gap-x-6 gap-y-3">
        <div class="flex items-center gap-3" role="radiogroup" aria-label={t('quote.paper')}>
          {#each QUOTE_PAPERS as option (option.id)}
            <button
              type="button"
              role="radio"
              aria-checked={paper === option.id}
              aria-label={t(`quote.paper.${option.id}` as MessageKey)}
              title={t(`quote.paper.${option.id}` as MessageKey)}
              data-testid="quote-paper-{option.id}"
              class="size-7 rounded-full border border-(--color-edge) transition-shadow focus-visible:outline-2 focus-visible:outline-(--color-brand) {paper ===
              option.id
                ? 'ring-2 ring-(--color-brand) ring-offset-2 ring-offset-(--color-surface)'
                : ''}"
              style="background-color: {option.base};"
              onclick={() => choosePaper(option.id)}
            ></button>
          {/each}
        </div>

        <div class="flex items-center gap-1" role="group" aria-label={t('quote.format')}>
          {#each formats as option (option)}
            <Button
              variant="tab"
              size="sm"
              selected={format === option}
              aria-pressed={format === option}
              data-testid="quote-format-{option}"
              onclick={() => chooseFormat(option)}
            >
              {t(option === 'post' ? 'quote.formatPost' : 'quote.formatStory')}
            </Button>
          {/each}
        </div>

        <label class="flex items-center gap-2 text-sm text-(--color-primary)">
          <input
            type="checkbox"
            bind:checked={coverBackground}
            disabled={!cover}
            class="size-4 accent-(--color-brand)"
            data-testid="quote-cover-toggle"
          />
          {t('quote.coverBackground')}
        </label>
      </div>
    </div>
  {/snippet}

  {#snippet footer()}
    <div class="ml-auto flex items-center gap-2">
      <Button
        variant="secondary"
        size="md"
        disabled={!blob || busy}
        onclick={handleCopy}
        data-testid="quote-copy"
      >
        {t('quote.copyImage')}
      </Button>
      <Button
        variant="accent"
        size="md"
        disabled={!blob || busy}
        onclick={handleSave}
        data-testid="quote-save"
      >
        {t('quote.savePng')}
      </Button>
    </div>
  {/snippet}
</Modal>
