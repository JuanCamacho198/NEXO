<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n';
  import type { ReaderPageTurnAnimation, ReaderSettings } from '$lib/shared/types';
  import Dropdown from '$lib/shared/ui/navigation/Dropdown.svelte';

  type Props = {
    readerSettings: ReaderSettings;
    onSettingsChange: (settings: ReaderSettings) => void;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { readerSettings, onSettingsChange, t }: Props = $props();

  // Scroll mode has no page turns: the rows stay visible so the reader knows
  // the options exist, but they cannot be changed and the saved values wait for
  // pages mode.
  const pagesOnly = $derived(!readerSettings.paginated);

  const animationOptions = $derived(
    (['none', 'slide', 'fade'] as const).map((value) => ({
      value,
      label: t(`reader.page_turn_animation_${value}`),
    })),
  );
</script>

<div class="flex flex-col gap-4" data-testid="reader-reading-section">
  <h3 class="text-xs font-semibold tracking-[0.08em] text-(--color-brand-text) uppercase">
    {t('reader.section_reading')}
  </h3>
  <div class="flex flex-col gap-1">
    <div class="flex items-center justify-between gap-3">
      <span class="text-sm text-(--color-text-muted)">{t('reader.page_turn_animation')}</span>
      <div class="shrink-0" data-testid="page-turn-animation-select">
        <Dropdown
          options={animationOptions}
          value={readerSettings.pageTurnAnimation}
          disabled={pagesOnly}
          class="max-w-40 truncate rounded-full border-(--color-edge) bg-(--color-home-card) px-3.5 py-2 text-(--color-primary) hover:border-(--color-brand)/60"
          onchange={(e) =>
            onSettingsChange({
              ...readerSettings,
              pageTurnAnimation: e.value as ReaderPageTurnAnimation,
            })}
        />
      </div>
    </div>
    {#if pagesOnly}
      <p class="m-0 text-xs text-(--color-text-muted)" data-testid="page-turn-animation-hint">
        {t('reader.pages_mode_only')}
      </p>
    {/if}
  </div>
</div>
