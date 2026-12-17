<script lang="ts">
  import { openUrl } from '@tauri-apps/plugin-opener';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import Panel from '$lib/shared/ui/layout/Panel.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { UiLocale } from '$lib/shared/types';
  import { quoteDisplayText, type ReadingQuote } from './readingQuotes';

  type Props = {
    quote: ReadingQuote;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    locale: UiLocale;
  };

  let { quote, t, locale }: Props = $props();

  const display = $derived(quoteDisplayText(quote, locale));
</script>

<Panel>
  <blockquote class="m-0">
    <p
      class="whitespace-pre-line text-[1.0625rem] leading-relaxed text-(--color-primary)"
      style="font-family: var(--font-serif)"
    >
      {display.text}
    </p>
  </blockquote>
  <div class="mt-2 flex flex-wrap items-baseline gap-x-2 gap-y-1 text-xs text-(--color-text-muted)">
    <span class="font-medium text-(--color-primary)">{quote.author}</span>
    <span aria-hidden="true">·</span>
    <span>{quote.work}</span>
    <span aria-hidden="true">·</span>
    <span>{quote.year}</span>
    {#if display.isTranslation}
      <span class="rounded-full border border-(--color-edge) px-2 py-0.5">
        {t('settings.about.quoteTranslated')}
      </span>
    {/if}
    <Button
      variant="ghost"
      size="sm"
      class="underline decoration-dotted underline-offset-2"
      onclick={() => void openUrl(quote.sourceUrl)}
    >
      {t('settings.about.quoteSource')}
    </Button>
    {#if display.isTranslation}
      <details class="w-full text-xs text-(--color-text-muted)">
        <summary class="cursor-pointer">
          {t('settings.about.quoteOriginal', { lang: quote.lang })}
        </summary>
        <p lang={quote.lang} class="mt-1 whitespace-pre-line italic text-(--color-primary)">
          {quote.original}
        </p>
      </details>
    {/if}
  </div>
</Panel>
