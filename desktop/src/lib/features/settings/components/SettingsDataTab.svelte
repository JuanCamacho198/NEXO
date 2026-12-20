<script lang="ts">
  import { headingMarker, panelClass } from '$lib/shared/ui/emberStyles';
  import SettingsPrivacySection from './SettingsPrivacySection.svelte';
  import SettingsDebugSection from './SettingsDebugSection.svelte';
  import Dropdown from '$lib/shared/ui/navigation/Dropdown.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import Archive from 'lucide-svelte/icons/archive';
  import BookA from 'lucide-svelte/icons/book-a';
  import BookOpen from 'lucide-svelte/icons/book-open';
  import ChevronDown from 'lucide-svelte/icons/chevron-down';
  import GoogleDriveIcon from '$lib/shared/ui/icons/GoogleDriveIcon.svelte';
  import Download from 'lucide-svelte/icons/download';
  import Folder from 'lucide-svelte/icons/folder';
  import Highlighter from 'lucide-svelte/icons/highlighter';
  import Info from 'lucide-svelte/icons/info';
  import Library from 'lucide-svelte/icons/library';
  import SlidersHorizontal from 'lucide-svelte/icons/sliders-horizontal';
  import HighlightExportModal from '$lib/features/highlights/components/HighlightExportModal.svelte';
  import {
    groupHighlightsByBook,
    type ExportableBookHighlights,
  } from '$lib/features/highlights/exportHighlights';
  import { TauriViewerAdapter, type ViewerPort } from '$lib/shared/ports';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { CollectionDto, LibraryBookDto } from '$lib/shared/types';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    books: LibraryBookDto[];
    collections?: CollectionDto[];
    selectedExportBook?: string;
    selectedExportFormat?: 'json' | 'markdown';
    annotationsOnlyWithNote?: boolean;
    isExportingLibrary?: boolean;
    isExportingHighlights: boolean;
    isExportingCollections?: boolean;
    isExportingBook?: boolean;
    isExportingEverything?: boolean;
    isExportingColdBackup?: boolean;
    isImportingColdBackup?: boolean;
    isExportingDictionary?: boolean;
    isImportingDictionary?: boolean;
    dictionaryExportError?: string | null;
    dictionaryImportResult?: string | null;
    dictionaryImportError?: string | null;
    isDriveConnected?: boolean;
    /** False when the account has no Google identity to connect Drive with. */
    canConnectDrive?: boolean;
    isConnectingDrive?: boolean;
    onExportLibrary: () => void;
    onExportHighlights: () => void;
    onExportCollections?: () => void;
    onExportBook?: (bookId: string) => void;
    onExportEverything?: () => void;
    onExportColdBackup?: () => void;
    onImportColdBackup?: () => void;
    onExportDictionary?: (format: 'json' | 'csv') => void;
    onImportDictionary?: (file: File) => void;
    onConnectDrive?: () => void;
    onSelectedExportBookChange?: (value: string) => void;
    onSelectedExportFormatChange?: (value: 'json' | 'markdown') => void;
    onAnnotationsOnlyWithNoteChange?: (value: boolean) => void;
    viewerPort?: ViewerPort;
  };

  let {
    t,
    books,
    collections = [],
    selectedExportBook = 'all',
    isExportingLibrary = false,
    isExportingHighlights,
    isExportingCollections = false,
    isExportingBook = false,
    isExportingEverything = false,
    isExportingColdBackup = false,
    isImportingColdBackup = false,
    isExportingDictionary = false,
    isImportingDictionary = false,
    dictionaryExportError = null,
    dictionaryImportResult = null,
    dictionaryImportError = null,
    isDriveConnected = true,
    canConnectDrive = true,
    isConnectingDrive = false,
    onExportLibrary,
    onExportHighlights,
    onExportCollections = () => {},
    onExportBook = () => {},
    onExportEverything = () => {},
    onExportColdBackup = () => {},
    onImportColdBackup = () => {},
    onExportDictionary = () => {},
    onImportDictionary = () => {},
    onConnectDrive = () => {},
    viewerPort,
  }: Props = $props();

  const driveUnavailable = $derived(!isDriveConnected && !canConnectDrive);

  let selectedBookForExport = $state('');
  let advancedOpen = $state(false);
  let showHighlightsExportModal = $state(false);
  let exportModalBooks = $state<ExportableBookHighlights[]>([]);
  let loadingExportModal = $state(false);

  const booksCount = $derived((books ?? []).length);
  const collectionsCount = $derived((collections ?? []).length);

  const booksSummaryLabel = $derived(
    booksCount === 1
      ? t('settings.data.summary.booksOne')
      : t('settings.data.summary.booksMany', { count: booksCount }),
  );

  const collectionsSummaryLabel = $derived(
    collectionsCount === 1
      ? t('settings.data.summary.collectionsOne')
      : t('settings.data.summary.collectionsMany', { count: collectionsCount }),
  );

  const bookScopeOptions = $derived((books ?? []).map((b) => ({ value: b.id, label: b.title })));

  async function handleOpenHighlightsExportModal(): Promise<void> {
    showHighlightsExportModal = true;
    loadingExportModal = true;
    try {
      const port: ViewerPort = viewerPort ?? new TauriViewerAdapter();
      const allHighlights = await port.listHighlights();
      const tagsByHighlight = new Map<string, string[]>();
      await Promise.all(
        allHighlights.map(async (h) => {
          try {
            const tags = await port.listTagsForHighlight(h.id);
            tagsByHighlight.set(
              h.id,
              tags.map((tag) => tag.name),
            );
          } catch {
            tagsByHighlight.set(h.id, []);
          }
        }),
      );
      exportModalBooks = groupHighlightsByBook(allHighlights, books ?? [], tagsByHighlight, t);
    } catch {
      exportModalBooks = [];
    } finally {
      loadingExportModal = false;
    }
  }

  async function handleDictionaryFile(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) return;
    try {
      await onImportDictionary(file);
    } finally {
      input.value = '';
    }
  }
</script>

{#snippet groupHeading(testId: string, label: string)}
  <h3 class="pt-2 text-xl font-semibold tracking-tight text-(--color-primary)" data-testid={testId}>
    {label}
  </h3>
{/snippet}

<section class="w-full max-w-5xl space-y-6">
  <!-- Header + Quick Summary Pills + Inline Boundary Notice -->
  <header class="flex flex-col gap-3">
    <div class="flex flex-col gap-1">
      <div class="flex items-center gap-3">
        <div class="h-7 {headingMarker}" aria-hidden="true"></div>
        <h1 class="m-0 text-[1.75rem] font-bold tracking-[-0.02em] text-(--color-primary)">
          {t('settings.tab.data')}
        </h1>
      </div>
      <p class="text-sm text-(--color-text-muted)">{t('settings.data.subtitle')}</p>
    </div>

    <div class="flex flex-wrap items-center gap-2" data-testid="data-summary-pills">
      <span
        class="inline-flex items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-1 text-xs font-medium text-(--color-secondary)"
      >
        <BookOpen size={13} strokeWidth={1.8} aria-hidden="true" />
        {booksSummaryLabel}
      </span>
      <span
        class="inline-flex items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-1 text-xs font-medium text-(--color-secondary)"
      >
        <Folder size={13} strokeWidth={1.8} aria-hidden="true" />
        {collectionsSummaryLabel}
      </span>
      <span
        class="inline-flex items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-1 text-xs font-medium text-(--color-secondary)"
        data-testid="drive-status-pill"
      >
        <span
          class="size-2 shrink-0 rounded-full {isDriveConnected
            ? 'bg-(--color-success)'
            : 'bg-(--color-warning)'}"
          aria-hidden="true"
        ></span>
        {isDriveConnected
          ? t('settings.data.summary.driveConnected')
          : t('settings.data.summary.driveDisconnected')}
      </span>
    </div>

    <div
      class="flex items-start gap-2.5 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) px-3.5 py-2.5 text-xs leading-relaxed text-(--color-text-muted)"
      data-testid="export-files-boundary"
    >
      <Info
        size={14}
        strokeWidth={1.8}
        class="mt-0.5 shrink-0 text-(--color-secondary)"
        aria-hidden="true"
      />
      <span>{t('settings.data.exportFilesNotIncluded')}</span>
    </div>
  </header>

  <!-- Block A: Quick Backup (2-column hero grid) -->
  <div class="space-y-3">
    {@render groupHeading('settings-group-backup', t('settings.data.group.backup'))}

    <div class="grid grid-cols-1 gap-4 md:grid-cols-2">
      <!-- Card 1: Full Local Backup -->
      <article class="{panelClass} flex flex-col justify-between gap-4 p-5">
        <div class="flex items-start gap-3.5">
          <div
            class="flex size-10 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-brand-soft) text-(--color-brand-text)"
            aria-hidden="true"
          >
            <Archive size={18} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="text-base font-semibold text-(--color-primary)">
              {t('settings.data.exportEverything')}
            </h2>
            <p class="mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.data.exportEverythingDescription')}
            </p>
          </div>
        </div>
        <div class="flex flex-wrap items-center gap-2">
          <Button
            variant="accent"
            size="md"
            onclick={onExportEverything}
            disabled={isExportingEverything}
            data-testid="export-everything-button"
          >
            {#snippet leadingIcon()}
              <Download size={14} strokeWidth={2} aria-hidden="true" />
            {/snippet}
            {isExportingEverything
              ? t('settings.data.exporting')
              : t('settings.data.exportEverythingButton')}
          </Button>
        </div>
      </article>

      <!-- Card 2: Google Drive Cold Backup -->
      <article class="{panelClass} flex flex-col justify-between gap-4 p-5">
        <div class="flex items-start gap-3.5">
          <div
            class="flex size-10 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-primary)"
            aria-hidden="true"
          >
            <GoogleDriveIcon size={19} />
          </div>
          <div class="min-w-0 flex-1">
            <div class="flex items-center gap-2">
              <h2 class="text-base font-semibold text-(--color-primary)">
                {t('settings.data.coldBackup')}
              </h2>
              <span
                class="size-2 shrink-0 rounded-full {isDriveConnected
                  ? 'bg-(--color-success)'
                  : 'bg-(--color-warning)'}"
                aria-hidden="true"
              ></span>
            </div>
            <p class="mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {#if isDriveConnected}
                {t('settings.data.coldBackupDescription')}
              {:else}
                {t(
                  canConnectDrive
                    ? 'settings.data.driveNotConnected'
                    : 'settings.data.driveGoogleOnly',
                )}
              {/if}
            </p>
          </div>
        </div>
        <div class="flex flex-wrap items-center gap-2">
          {#if !isDriveConnected && canConnectDrive}
            <Button
              variant="accent"
              size="md"
              onclick={onConnectDrive}
              disabled={isConnectingDrive || isExportingColdBackup || isImportingColdBackup}
            >
              {isConnectingDrive
                ? t('settings.sync.drive.connecting')
                : t('settings.data.connectDrive')}
            </Button>
          {/if}
          <Button
            variant={isDriveConnected ? 'accent' : 'secondary'}
            size="md"
            onclick={onExportColdBackup}
            disabled={driveUnavailable || isExportingColdBackup || isImportingColdBackup}
          >
            {isExportingColdBackup ? t('settings.data.exporting') : t('settings.data.coldExport')}
          </Button>
          <Button
            variant="secondary"
            size="md"
            onclick={onImportColdBackup}
            disabled={driveUnavailable || isExportingColdBackup || isImportingColdBackup}
          >
            {isImportingColdBackup ? t('settings.data.importing') : t('settings.data.coldImport')}
          </Button>
        </div>
      </article>
    </div>
  </div>

  <!-- Block B: Export by Category (2x2 visual card grid) -->
  <div class="space-y-3">
    {@render groupHeading('settings-group-export', t('settings.data.group.export'))}

    <div class="grid grid-cols-1 gap-4 md:grid-cols-2">
      <!-- Card 1: Highlights & Notes (unified) -->
      <article class="{panelClass} flex flex-col justify-between gap-4 p-5">
        <div class="flex items-start gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-primary)"
            aria-hidden="true"
          >
            <Highlighter size={17} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="text-base font-semibold text-(--color-primary)">
              {t('highlightsExport.settingsCardTitle')}
            </h2>
            <p class="mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('highlightsExport.settingsCardDescription')}
            </p>
          </div>
        </div>
        <div class="flex flex-wrap items-center gap-2">
          <Button
            variant="secondary"
            size="md"
            onclick={() => void handleOpenHighlightsExportModal()}
            data-testid="open-highlights-export-modal-button"
          >
            {#snippet leadingIcon()}
              <Download size={14} strokeWidth={2} aria-hidden="true" />
            {/snippet}
            {t('settings.data.highlightsConfigureButton')}
          </Button>
          <Button
            variant="ghost"
            size="md"
            onclick={onExportHighlights}
            disabled={isExportingHighlights}
            data-testid="export-highlights-button"
          >
            {isExportingHighlights
              ? t('settings.data.exporting')
              : t('settings.data.highlightsJsonButton')}
          </Button>
        </div>
      </article>

      <!-- Card 2: Library & Collections -->
      <article class="{panelClass} flex flex-col justify-between gap-4 p-5">
        <div class="flex items-start gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-primary)"
            aria-hidden="true"
          >
            <Library size={17} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="text-base font-semibold text-(--color-primary)">
              {t('settings.data.libraryAndCollectionsTitle')}
            </h2>
            <p class="mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.data.libraryAndCollectionsDescription')}
            </p>
          </div>
        </div>
        <div class="flex flex-wrap items-center gap-2">
          <Button
            variant="secondary"
            size="md"
            onclick={onExportLibrary}
            disabled={isExportingLibrary}
            data-testid="export-library-button"
          >
            {#snippet leadingIcon()}
              <Download size={14} strokeWidth={2} aria-hidden="true" />
            {/snippet}
            {isExportingLibrary
              ? t('settings.data.exporting')
              : t('settings.data.exportLibraryButton')}
          </Button>
          <Button
            variant="secondary"
            size="md"
            onclick={onExportCollections}
            disabled={isExportingCollections || collectionsCount === 0}
            data-testid="export-collections-button"
          >
            {#snippet leadingIcon()}
              <Folder size={14} strokeWidth={2} aria-hidden="true" />
            {/snippet}
            {isExportingCollections
              ? t('settings.data.exporting')
              : t('settings.data.exportCollectionsButton')}
          </Button>
        </div>
      </article>

      <!-- Card 3: Personal Dictionary -->
      <article class="{panelClass} flex flex-col justify-between gap-4 p-5">
        <div class="flex items-start gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-primary)"
            aria-hidden="true"
          >
            <BookA size={17} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="text-base font-semibold text-(--color-primary)">
              {t('settings.data.dictionary.title')}
            </h2>
            <p class="mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.data.dictionary.description')}
            </p>
          </div>
        </div>
        <div>
          <div class="flex flex-wrap items-center gap-2" data-testid="dictionary-transfer-actions">
            <Button
              variant="secondary"
              size="md"
              onclick={() => onExportDictionary('json')}
              disabled={isExportingDictionary || isImportingDictionary}
            >
              {t('settings.data.dictionary.exportJson')}
            </Button>
            <Button
              variant="secondary"
              size="md"
              onclick={() => onExportDictionary('csv')}
              disabled={isExportingDictionary || isImportingDictionary}
            >
              {t('settings.data.dictionary.exportCsv')}
            </Button>
            <Button
              as="label"
              variant="secondary"
              size="md"
              disabled={isExportingDictionary || isImportingDictionary}
            >
              <input
                type="file"
                accept=".json,.csv"
                class="hidden"
                data-testid="dictionary-import-input"
                onchange={handleDictionaryFile}
                disabled={isExportingDictionary || isImportingDictionary}
              />
              <span>{t('settings.data.dictionary.import')}</span>
            </Button>
          </div>
          {#if dictionaryExportError}
            <p
              class="mt-2 text-xs text-(--color-error)"
              data-testid="dictionary-export-error"
              role="alert"
            >
              {dictionaryExportError}
            </p>
          {/if}
          {#if dictionaryImportResult}
            <p
              class="mt-2 text-xs text-(--color-success)"
              data-testid="dictionary-import-result"
              role="status"
              aria-live="polite"
            >
              {dictionaryImportResult}
            </p>
          {/if}
          {#if dictionaryImportError}
            <p
              class="mt-2 text-xs text-(--color-warning)"
              data-testid="dictionary-import-error"
              role="alert"
            >
              {dictionaryImportError}
            </p>
          {/if}
        </div>
      </article>

      <!-- Card 4: Single Book Export (JSON) -->
      <article class="{panelClass} flex flex-col justify-between gap-4 p-5">
        <div class="flex items-start gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-primary)"
            aria-hidden="true"
          >
            <BookOpen size={17} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="text-base font-semibold text-(--color-primary)">
              {t('settings.data.exportOneBook')}
            </h2>
            <p class="mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.data.exportOneBookDescription')}
            </p>
          </div>
        </div>
        <div class="flex flex-wrap items-center gap-2" data-testid="export-book-scope">
          <Dropdown
            options={bookScopeOptions}
            value={selectedBookForExport}
            placeholder={t('settings.data.selectBook')}
            class="min-w-44 flex-1"
            onchange={({ value }) => (selectedBookForExport = value)}
          />
          <Button
            variant="secondary"
            size="md"
            class="shrink-0"
            onclick={() => onExportBook(selectedBookForExport)}
            disabled={isExportingBook || !selectedBookForExport}
            data-testid="export-book-button"
          >
            {#snippet leadingIcon()}
              <Download size={14} strokeWidth={2} aria-hidden="true" />
            {/snippet}
            {isExportingBook
              ? t('settings.data.exporting')
              : t('settings.data.exportOneBookButton')}
          </Button>
        </div>
      </article>
    </div>
  </div>

  <!-- Block C: Privacy & Advanced (compact + collapsible) -->
  <div class="space-y-4">
    {@render groupHeading('settings-group-privacy-addons', t('settings.data.group.privacyAddons'))}
    <SettingsPrivacySection {t} />

    <div class="{panelClass} overflow-hidden">
      <Button
        variant="ghost"
        size="md"
        fullWidth
        class="justify-between rounded-none px-5 py-3.5 text-left"
        aria-expanded={advancedOpen}
        aria-controls="settings-data-advanced-panel"
        data-testid="advanced-options-toggle"
        onclick={() => (advancedOpen = !advancedOpen)}
      >
        <span class="flex min-w-0 items-center gap-3">
          <SlidersHorizontal
            size={16}
            strokeWidth={1.8}
            class="shrink-0 text-(--color-text-muted)"
            aria-hidden="true"
          />
          <span class="flex min-w-0 flex-col items-start">
            <span class="text-sm font-semibold text-(--color-primary)">
              {t('settings.data.advancedOptions')}
            </span>
            <span class="text-xs font-normal text-(--color-text-muted)">
              {t('settings.data.advancedOptionsDescription')}
            </span>
          </span>
        </span>
        <ChevronDown
          size={16}
          strokeWidth={1.8}
          class="shrink-0 text-(--color-text-muted) transition-transform duration-200 {advancedOpen
            ? 'rotate-180'
            : ''}"
          aria-hidden="true"
        />
      </Button>

      {#if advancedOpen}
        <div
          id="settings-data-advanced-panel"
          class="border-t border-(--color-edge) px-5 pb-5"
          data-testid="advanced-options-panel"
        >
          <SettingsDebugSection {t} />
        </div>
      {/if}
    </div>
  </div>

  <HighlightExportModal
    open={showHighlightsExportModal}
    books={exportModalBooks}
    allowBookSelection={true}
    initialBookId={selectedExportBook || 'all'}
    loading={loadingExportModal}
    {t}
    onClose={() => (showHighlightsExportModal = false)}
  />
</section>
