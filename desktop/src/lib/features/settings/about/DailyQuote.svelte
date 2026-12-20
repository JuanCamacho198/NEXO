<script lang="ts">
  import ChevronDown from 'lucide-svelte/icons/chevron-down';
  import ExternalLink from 'lucide-svelte/icons/external-link';
  import Quote from 'lucide-svelte/icons/quote';
  import { openUrl } from '@tauri-apps/plugin-opener';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import { panelClass } from '$lib/shared/ui/emberStyles';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { UiLocale } from '$lib/shared/types';
  import { quoteDisplayText, type ReadingQuote } from './readingQuotes';

  type Props = {
    quote: ReadingQuote;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    locale: UiLocale;
  };

  let { quote, t, locale }: Props = $props();

  let originalOpen = $state(false);

  const display = $derived(quoteDisplayText(quote, locale));
  const originalPanelId = $derived(`daily-quote-original-${quote.id}`);
</script>

<section
  class="{panelClass} border-l-2 border-l-(--color-brand) px-6 py-5"
  data-testid="about-daily-quote"
>
  <div class="flex items-start gap-3.5">
    <Quote
      size={18}
      strokeWidth={1.6}
      class="mt-1 shrink-0 text-(--color-brand)/60"
      aria-hidden="true"
    />
    <blockquote class="m-0 min-w-0 flex-1">
      <p
        class="m-0 whitespace-pre-line text-[1.125rem] leading-relaxed text-(--color-primary)"
        style="font-family: var(--font-serif)"
      >
        {display.text}
      </p>
    </blockquote>
  </div>

  <div
    class="mt-4 flex flex-wrap items-center justify-between gap-2 border-t border-(--color-edge)/60 pt-3"
  >
    <div class="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-(--color-text-muted)">
      <span class="font-medium text-(--color-primary)">{quote.author}</span>
      <span aria-hidden="true">·</span>
      <span>{quote.work}</span>
      <span aria-hidden="true">·</span>
      <span>{quote.year}</span>
      {#if display.isTranslation}
        <span
          class="rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-2 py-0.5 text-[11px] font-medium text-(--color-text-muted)"
        >
          {t('settings.about.quoteTranslated')}
        </span>
      {/if}
    </div>

    <div class="flex shrink-0 items-center gap-1">
      {#if display.isTranslation}
        <Button
          variant="ghost"
          size="sm"
          class="group -my-1"
          aria-expanded={originalOpen}
          aria-controls={originalPanelId}
          data-testid="daily-quote-original-toggle"
          onclick={() => (originalOpen = !originalOpen)}
        >
          <span
            class="inline-flex items-center gap-1.5 text-xs text-(--color-text-muted) transition-colors group-hover:text-(--color-primary)"
          >
            <span>{t('settings.about.quoteOriginal', { lang: quote.lang })}</span>
            <ChevronDown
              size={13}
              strokeWidth={1.8}
              class="shrink-0 transition-transform duration-200 {originalOpen ? 'rotate-180' : ''}"
              aria-hidden="true"
            />
          </span>
        </Button>
      {/if}

      <Button
        variant="ghost"
        size="sm"
        class="group -my-1 -mr-2"
        onclick={() => void openUrl(quote.sourceUrl)}
      >
        <span
          class="inline-flex items-center gap-1.5 text-xs text-(--color-text-muted) transition-colors group-hover:text-(--color-brand-text)"
        >
          <span>{t('settings.about.quoteSource')}</span>
          <ExternalLink size={12} strokeWidth={1.8} class="shrink-0" aria-hidden="true" />
        </span>
      </Button>
    </div>
  </div>

  {#if display.isTranslation && originalOpen}
    <div
      id={originalPanelId}
      class="mt-3 rounded-(--radius-md) border border-(--color-edge)/70 bg-(--color-surface-subtle) px-4 py-3"
      data-testid="daily-quote-original-panel"
    >
      <p
        lang={quote.lang}
        class="m-0 whitespace-pre-line text-sm italic leading-relaxed text-(--color-primary)"
        style="font-family: var(--font-serif)"
      >
        {quote.original}
      </p>
    </div>
  {/if}
</section>
