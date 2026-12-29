<script lang="ts">
  import ALargeSmall from 'lucide-svelte/icons/a-large-small';
  import ChevronLeft from 'lucide-svelte/icons/chevron-left';
  import CloudOff from 'lucide-svelte/icons/cloud-off';
  import Download from 'lucide-svelte/icons/download';
  import ExternalLink from 'lucide-svelte/icons/external-link';
  import Headphones from 'lucide-svelte/icons/headphones';
  import Maximize from 'lucide-svelte/icons/maximize';
  import Minimize from 'lucide-svelte/icons/minimize';
  import Search from 'lucide-svelte/icons/search';
  import TableOfContents from 'lucide-svelte/icons/table-of-contents';
  import { CHROME_DIVIDER, CHROME_ICON_TOGGLE_IDLE, chromeIconButton } from './chromeControl';
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = {
    title: string;
    /** The chapter being read: the TOC button says where you are. */
    chapterTitle?: string | null;
    showTocPanel: boolean;
    searchPanelOpen: boolean;
    showTextSettings: boolean;
    isFullscreen: boolean;
    visible: boolean;
    isOffline?: boolean;
    highlightCount?: number;
    readAloudActive?: boolean;
    sourceUrl?: string | null;
    sourceDomain?: string | null;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onBackToHome: () => void;
    onToggleToc: () => void;
    onToggleSearch: () => void;
    onToggleTextSettings: () => void;
    onToggleFullscreen: () => void;
    onExportHighlights?: () => void;
    onToggleReadAloud?: () => void;
    onOpenSourceUrl?: () => void;
  };

  let {
    title,
    chapterTitle = null,
    showTocPanel,
    searchPanelOpen,
    showTextSettings,
    isFullscreen,
    visible,
    isOffline = false,
    highlightCount = 0,
    readAloudActive = false,
    sourceUrl = null,
    sourceDomain = null,
    t,
    onBackToHome,
    onToggleToc,
    onToggleSearch,
    onToggleTextSettings,
    onToggleFullscreen,
    onExportHighlights,
    onToggleReadAloud,
    onOpenSourceUrl,
  }: Props = $props();

  const barTransform = $derived(visible ? 'translate-y-0' : '-translate-y-full');

  // A panel's button keeps its own glyph while the panel is open: the ember
  // wash says "open", and three identical X's no longer said which was which.
  // The text-settings glyph is "Aa", what reading apps use for type, not a
  // gear that reads as the app's settings.
  const tocLabel = $derived(
    chapterTitle
      ? `${t('reader.tabla_contenidos')} · ${chapterTitle}`
      : t('reader.tabla_contenidos'),
  );
  const FullscreenIcon = $derived(isFullscreen ? Minimize : Maximize);
  const fullscreenLabel = $derived(
    isFullscreen ? t('pdf.fullscreenExit') : t('pdf.fullscreenEnter'),
  );
  const exportHighlightsLabel = $derived(
    highlightCount > 0
      ? t('highlightsExport.openAction')
      : t('highlightsExport.noHighlightsInBook'),
  );
  const openSourceLabel = $derived(
    sourceDomain
      ? `${t('reader.openOriginalSource')} (${sourceDomain})`
      : t('reader.openOriginalSource'),
  );
</script>

<!-- The single top bar. Bookmarks left this row for the bottom bar; row 2 is
  gone entirely, so this is the only header in both modes. -->
<header
  data-tour="reader-controls"
  class="grid shrink-0 grid-cols-[1fr_auto_1fr] items-center border-b border-(--color-edge) bg-(--color-reader-chrome) px-4 transition-transform duration-300 sm:px-8 {isFullscreen
    ? 'fixed inset-x-0 top-0 z-50 h-16'
    : 'h-16'} {barTransform}"
  class:shadow-md={isFullscreen}
>
  <!-- Left: back + biblioteca -->
  <div class="flex items-center gap-2 justify-self-start">
    <button
      type="button"
      onclick={onBackToHome}
      class="{CHROME_ICON_TOGGLE_IDLE} gap-1.5 pr-4 pl-3"
    >
      <ChevronLeft size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
      <span class="font-inter text-sm font-medium">{t('reader.biblioteca')}</span>
    </button>
    <!-- Grows into the left rail only: the grid's equal 1fr rails keep the
      title and the right-hand controls where they are when it appears. -->
    {#if isOffline}
      <span
        role="img"
        class="inline-flex h-8 w-8 shrink-0 items-center justify-center text-(--color-text-muted) opacity-70"
        aria-label={t('reader.offlineIndicator')}
        title={t('reader.offlineIndicator')}
        data-testid="reader-offline-indicator"
      >
        <CloudOff size={14} strokeWidth={2} class="h-3.5 w-3.5" aria-hidden="true" />
      </span>
    {/if}
  </div>

  <!-- Center: book title. It is centred by the grid's two equal 1fr rails, not
    by `flex-1 text-center`: that centred it within the leftover space, which
    moves with the width of the two side groups. -->
  <span
    class="font-inter text-sm font-semibold text-(--color-primary) min-w-0 truncate px-2 text-center max-[480px]:hidden"
  >
    {title}
  </span>

  <!-- Right: panels, then a quiet divider, then window mode.
    Grouping is the signal: the three panel toggles act on the reader content,
    the last one changes the window. The search toggle stays here by design. -->
  <div class="flex items-center gap-2 justify-self-end sm:gap-4">
    <div class="flex items-center gap-1">
      <button
        type="button"
        onclick={onToggleToc}
        class={chromeIconButton('toggle', showTocPanel)}
        aria-label={tocLabel}
        title={tocLabel}
        aria-pressed={showTocPanel}
      >
        <TableOfContents size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
      </button>
      <button
        type="button"
        onclick={onToggleSearch}
        class={chromeIconButton('toggle', searchPanelOpen)}
        aria-label={t('search.title')}
        title={t('search.title')}
        aria-pressed={searchPanelOpen}
        aria-keyshortcuts="Control+F"
      >
        <Search size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
      </button>
      <button
        type="button"
        onclick={onToggleTextSettings}
        class={chromeIconButton('toggle', showTextSettings)}
        aria-label={t('reader.ajustes_texto')}
        title={t('reader.ajustes_texto')}
        aria-pressed={showTextSettings}
        data-tour="reader-text-settings"
      >
        <ALargeSmall size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
      </button>
      {#if onToggleReadAloud}
        <button
          type="button"
          onclick={onToggleReadAloud}
          class={chromeIconButton('toggle', readAloudActive)}
          aria-label="Leer en voz alta"
          title="Leer en voz alta (Alt+R)"
          aria-pressed={readAloudActive}
          aria-keyshortcuts="Alt+R"
          data-testid="reader-read-aloud-button"
        >
          <Headphones size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
        </button>
      {/if}
      {#if onExportHighlights}
        <button
          type="button"
          onclick={onExportHighlights}
          disabled={highlightCount === 0}
          class="{chromeIconButton(
            'toggle',
            false,
          )} disabled:cursor-not-allowed disabled:opacity-40"
          aria-label={exportHighlightsLabel}
          title={exportHighlightsLabel}
          data-testid="reader-export-highlights-button"
        >
          <Download size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
        </button>
      {/if}
      {#if sourceUrl && onOpenSourceUrl}
        <button
          type="button"
          onclick={onOpenSourceUrl}
          class={chromeIconButton('toggle', false)}
          aria-label={t('reader.openOriginalSource')}
          title={openSourceLabel}
          data-testid="reader-open-source-button"
        >
          <ExternalLink size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
        </button>
      {/if}
    </div>
    <div class={CHROME_DIVIDER} aria-hidden="true"></div>
    <button
      type="button"
      onclick={onToggleFullscreen}
      class={chromeIconButton('toggle', isFullscreen)}
      aria-label={fullscreenLabel}
      title={fullscreenLabel}
      aria-pressed={isFullscreen}
      aria-keyshortcuts={isFullscreen ? 'Escape' : 'F'}
    >
      <FullscreenIcon size={16} strokeWidth={2} class="h-4 w-4" aria-hidden="true" />
    </button>
  </div>
</header>
