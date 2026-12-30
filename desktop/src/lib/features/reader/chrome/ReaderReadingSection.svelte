<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n';
  import type { ReaderColumns, ReaderPageTurnAnimation, ReaderSettings } from '$lib/shared/types';
  import Dropdown from '$lib/shared/ui/navigation/Dropdown.svelte';
  import SwitchTrack from '$lib/shared/ui/forms/SwitchTrack.svelte';
  import { playUiSound } from '$lib/shared/audio/uiSounds';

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

  const columnsOptions = $derived(
    (['auto', 'one', 'two'] as const).map((value) => ({
      value,
      label: t(`reader.columns_${value}`),
    })),
  );
</script>

<div class="flex flex-col gap-4" data-testid="reader-reading-section">
  <h3 class="text-xs font-semibold tracking-[0.08em] text-(--color-brand-text) uppercase">
    {t('reader.section_reading')}
  </h3>
  {#if pagesOnly}
    <p class="-mt-2 mb-0 text-xs text-(--color-text-muted)" data-testid="reading-pages-only-hint">
      {t('reader.pages_mode_only')}
    </p>
  {/if}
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
  </div>
  <div class="flex flex-col gap-1">
    <div class="flex items-center justify-between">
      <span class="text-sm text-(--color-text-muted)">{t('reader.page_turn_sound')}</span>
      <button
        type="button"
        class="flex shrink-0 cursor-pointer rounded-full focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-reader-chrome) disabled:cursor-not-allowed disabled:opacity-50"
        role="switch"
        aria-checked={readerSettings.pageTurnSound}
        aria-label={t('reader.page_turn_sound')}
        disabled={pagesOnly}
        data-testid="page-turn-sound-switch"
        onclick={() => {
          const next = !readerSettings.pageTurnSound;
          playUiSound(next ? 'tap' : 'toggleOff');
          onSettingsChange({ ...readerSettings, pageTurnSound: next });
        }}
      >
        <SwitchTrack checked={readerSettings.pageTurnSound} />
      </button>
    </div>
  </div>
  <div class="flex flex-col gap-1">
    <div class="flex items-center justify-between gap-3">
      <span class="text-sm text-(--color-text-muted)">{t('reader.columns')}</span>
      <div class="shrink-0" data-testid="columns-select">
        <Dropdown
          options={columnsOptions}
          value={readerSettings.columns}
          disabled={pagesOnly}
          class="max-w-40 truncate rounded-full border-(--color-edge) bg-(--color-home-card) px-3.5 py-2 text-(--color-primary) hover:border-(--color-brand)/60"
          onchange={(e) =>
            onSettingsChange({
              ...readerSettings,
              columns: e.value as ReaderColumns,
            })}
        />
      </div>
    </div>
  </div>
  <div class="flex flex-col gap-1">
    <div class="flex items-center justify-between">
      <span class="text-sm text-(--color-text-muted)">{t('reader.hyphenation')}</span>
      <button
        type="button"
        class="flex shrink-0 cursor-pointer rounded-full focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-reader-chrome)"
        role="switch"
        aria-checked={readerSettings.hyphenation}
        aria-label={t('reader.hyphenation')}
        data-testid="hyphenation-switch"
        onclick={() => {
          const next = !readerSettings.hyphenation;
          playUiSound(next ? 'tap' : 'toggleOff');
          onSettingsChange({ ...readerSettings, hyphenation: next });
        }}
      >
        <SwitchTrack checked={readerSettings.hyphenation} />
      </button>
    </div>
  </div>
</div>
