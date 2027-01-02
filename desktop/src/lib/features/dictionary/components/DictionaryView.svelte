<script lang="ts">
  import DeferredSkeleton from '$lib/shared/ui/feedback/DeferredSkeleton.svelte';
  import Skeleton from '$lib/shared/ui/feedback/Skeleton.svelte';
  import FilterChip from '$lib/shared/ui/forms/FilterChip.svelte';
  import { headingMarker, panelClass } from '$lib/shared/ui/emberStyles';
  import { onDestroy, onMount } from 'svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import {
    dictionaryState,
    type DictionaryStateApi,
  } from '$lib/shared/stores/DictionaryState.svelte';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
  import { navigationState } from '$lib/shared/stores/NavigationDomainState.svelte';
  import { searchState } from '$lib/shared/stores/SearchDomainState.svelte';
  import { statsState } from '$lib/shared/stores/StatsDomainState.svelte';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { settingsState } from '$lib/shared/stores/SettingsDomainState.svelte';
  import type { DictionaryImageSearchPort } from '$lib/shared/ports/DictionaryImageSearchPort';
  import type { DictionaryLookupPort } from '$lib/shared/ports/DictionaryLookupPort';
  import type { TranslationPort } from '$lib/shared/ports/TranslationPort';
  import { TauriDictionaryImageSearchAdapter } from '$lib/shared/ports/adapters/tauri/TauriDictionaryImageSearchAdapter';
  import { TauriDictionaryLookupAdapter } from '$lib/shared/ports/adapters/tauri/TauriDictionaryLookupAdapter';
  import { TauriTranslationAdapter } from '$lib/shared/ports/adapters/tauri/TauriTranslationAdapter';
  import { notify } from '$lib/shared/stores/notificationCenter.svelte';
  import EmptyState from '$lib/shared/ui/feedback/EmptyState.svelte';
  import SearchBar from '$lib/shared/ui/navigation/SearchBar.svelte';
  import GraduationCap from 'lucide-svelte/icons/graduation-cap';
  import Plus from 'lucide-svelte/icons/plus';
  import Sparkles from 'lucide-svelte/icons/sparkles';
  import X from 'lucide-svelte/icons/x';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import DictionaryKpiRow from './DictionaryKpiRow.svelte';
  import DictionaryRow from './DictionaryRow.svelte';
  import DictionaryDetailPanel from './DictionaryDetailPanel.svelte';
  import DictionaryReviewView from './DictionaryReviewView.svelte';
  import DictionaryIncompleteWizard from './DictionaryIncompleteWizard.svelte';
  import { deriveDictionaryKpis } from '../dictionaryKpis';
  import {
    computeReviewStreakDays,
    computeVocabularyMastery,
    countDueWords,
  } from '../dictionarySrs';
  import { createDictionaryLookupHandlers, type LookupPatch } from '../dictionaryLookup';
  import {
    EMPTY_USER_FIELD_DRAFT,
    userFieldDraft,
    userFieldPatchFrom,
    type UserFieldDraft,
  } from '../dictionaryEntry';
  import {
    openDictionaryBook,
    type DictionaryBookNavigationDeps,
    type DictionaryBookTarget,
  } from '../dictionaryBookNavigation';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    dictionary?: DictionaryStateApi;
    /**
     * Overrides the reader-navigation surface behind `Ver libro`. Production
     * uses `storeBookNavigation` below, the Highlights pattern bound to the
     * domain stores; tests inject a fake to observe the sequence.
     */
    bookNavigation?: DictionaryBookNavigationDeps;
    dictionaryLookupPort?: DictionaryLookupPort;
    translationPort?: TranslationPort;
    imageSearchPort?: DictionaryImageSearchPort;
    /** Notified when an edit session for the user-authored fields opens. */
    onEdit?: (id: string) => void;
  };

  let {
    t,
    dictionary = dictionaryState,
    bookNavigation,
    dictionaryLookupPort: dictionaryLookupPortProp,
    translationPort: translationPortProp,
    imageSearchPort: imageSearchPortProp,
    onEdit,
  }: Props = $props();

  // svelte-ignore state_referenced_locally
  const lookupPort = dictionaryLookupPortProp ?? new TauriDictionaryLookupAdapter();
  // svelte-ignore state_referenced_locally
  const translationPort = translationPortProp ?? new TauriTranslationAdapter();
  // svelte-ignore state_referenced_locally
  const imageSearchPort = imageSearchPortProp ?? new TauriDictionaryImageSearchAdapter();

  const lookupHandlers = createDictionaryLookupHandlers({
    lookupPort,
    translationPort,
    imageSearchPort,
    getBookLanguage: (bookId) => libraryState.getBookById(bookId)?.language ?? null,
    getUiLocale: () => settingsState.locale ?? 'es',
  });

  const storeBookNavigation: DictionaryBookNavigationDeps = {
    getBookById: (bookId) => libraryState.getBookById(bookId),
    promoteBookForReading: (bookId) => libraryState.promoteBookForReading(bookId),
    setActiveReadingBookId: (bookId) => {
      readerState.activeReadingBookId = bookId;
    },
    clearShelfDetails: () => {
      navigationState.shelfDetailsBookId = null;
    },
    openReader: () => {
      navigationState.route = 'reader';
    },
    openAudiobook: (bookId) => {
      navigationState.openAudiobook(bookId);
    },
    resetSearch: () => searchState.resetSearch(),
    recordReaderOpenMetric: (format) => libraryState.recordReaderOpenMetric(format),
    startReading: (book) => readerState.startReading(book),
    loadStats: (bookId) => {
      void statsState.loadStats(bookId, authState.userId ?? '');
    },
    setSearchTargetLocator: (locator) => {
      searchState.searchTargetLocator = locator;
    },
  };

  function handleViewBook(target: DictionaryBookTarget): void {
    void openDictionaryBook(target, bookNavigation ?? storeBookNavigation);
  }

  type Tab = 'all' | 'recent' | 'az';

  let searchQuery = $state('');
  let debouncedQuery = $state('');
  let activeTab = $state<Tab>('all');
  let selectedId = $state<string | null>(null);
  /** The entry whose user-authored fields are being edited, or null. */
  let editingId = $state<string | null>(null);
  let editDraft = $state<UserFieldDraft>(EMPTY_USER_FIELD_DRAFT);
  let showAddForm = $state(false);
  let newWord = $state('');
  let newTags = $state('');
  let isAdding = $state(false);
  let errorMsg = $state<string | null>(null);
  let duplicateWord = $state<string | null>(null);
  /** Polite live-region text announced after add/save/delete succeed. */
  let announcement = $state('');
  /** Error from a failed save/delete, surfaced in a visible alert. */
  let actionError = $state<string | null>(null);
  let reviewMode = $state(false);
  let reviewIncludeAll = $state(false);
  let wizardOpen = $state(false);
  let lastNudgeDedupKey = $state<string | null>(null);
  let debounceTimer: ReturnType<typeof setTimeout> | null = null;

  const tabs: { id: Tab; label: MessageKey }[] = [
    { id: 'all', label: 'dictionary.tabAll' },
    { id: 'recent', label: 'dictionary.tabRecent' },
    { id: 'az', label: 'dictionary.tabAz' },
  ];

  const kpis = $derived(deriveDictionaryKpis(dictionary.words));
  const dueCount = $derived(countDueWords(dictionary.words));
  const mastery = $derived(computeVocabularyMastery(dictionary.words));
  const streakDays = $derived(computeReviewStreakDays(dictionary.words));

  const masteryNewPct = $derived(
    mastery.total > 0 ? Math.round((mastery.newCount / mastery.total) * 100) : 0,
  );
  const masteryLearningPct = $derived(
    mastery.total > 0 ? Math.round((mastery.learningCount / mastery.total) * 100) : 0,
  );
  const masteryMasteredPct = $derived(
    mastery.total > 0 ? Math.max(0, 100 - masteryNewPct - masteryLearningPct) : 0,
  );

  function todayLocalIsoDate(): string {
    const now = new Date();
    const y = now.getFullYear();
    const m = String(now.getMonth() + 1).padStart(2, '0');
    const d = String(now.getDate()).padStart(2, '0');
    return `${y}-${m}-${d}`;
  }

  $effect(() => {
    if (dictionary.isLoading || dueCount <= 0) return;
    const dedupKey = `dictionary-review-nudge-${todayLocalIsoDate()}`;
    if (lastNudgeDedupKey === dedupKey) return;
    lastNudgeDedupKey = dedupKey;
    try {
      notify({
        source: 'goal',
        category: 'nudge',
        severity: 'info',
        i18nKey: 'dictionary.reviewNudgeTitle',
        i18nParams: { count: dueCount },
        dedupKey,
      });
    } catch {
      // Safe no-op in headless/test environments where notification services are unavailable.
    }
  });

  const filteredWords = $derived.by(() => {
    const query = debouncedQuery.trim();
    const base = query ? dictionary.search(query, 50) : [...dictionary.words];
    if (activeTab === 'recent') {
      return [...base].sort((a, b) => (b.createdAt ?? '').localeCompare(a.createdAt ?? ''));
    }
    if (activeTab === 'az') {
      return [...base].sort((a, b) => (a.word ?? '').localeCompare(b.word ?? ''));
    }
    return base;
  });

  const selectedWord = $derived(dictionary.words.find((w) => w.id === selectedId) ?? null);

  /**
   * The edit session is open only for the entry the panel is showing, so
   * selecting another row closes it without a second state to keep in sync.
   */
  const isEditing = $derived(editingId != null && editingId === selectedWord?.id);

  $effect(() => {
    const q = searchQuery;
    if (debounceTimer) clearTimeout(debounceTimer);
    debounceTimer = setTimeout(() => {
      debouncedQuery = q;
    }, 250);
  });

  onMount(() => {
    void dictionary.load();
  });

  onDestroy(() => {
    if (debounceTimer) clearTimeout(debounceTimer);
  });

  async function handleAdd(): Promise<void> {
    const trimmed = newWord.trim();
    if (!trimmed) return;
    const tags = newTags
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean);
    isAdding = true;
    errorMsg = null;
    duplicateWord = null;
    actionError = null;
    try {
      const created = await dictionary.add(trimmed, { tags });
      newWord = '';
      newTags = '';
      showAddForm = false;
      selectedId = created.id;
      announcement = t('dictionary.added', { word: created.word ?? trimmed });
    } catch (e) {
      const msg = e instanceof Error ? e.message : t('errors.commandFailure');
      if (msg.includes('dictionary.duplicate') || msg.includes('duplicate')) {
        duplicateWord = trimmed;
        errorMsg = t('dictionary.duplicate', { word: trimmed });
      } else {
        errorMsg = msg;
      }
    } finally {
      isAdding = false;
    }
  }

  async function handleDelete(id: string): Promise<void> {
    const entry = dictionary.words.find((w) => w.id === id);
    if (!confirm(t('dictionary.deleteConfirm', { word: entry?.word ?? '' }))) return;
    actionError = null;
    try {
      await dictionary.remove(id);
      if (selectedId === id) selectedId = null;
      if (editingId === id) closeEdit();
      announcement = t('dictionary.deleted', { word: entry?.word ?? '' });
    } catch (e) {
      actionError = e instanceof Error ? e.message : t('errors.commandFailure');
    }
  }

  /**
   * Opens or closes the add form and clears any stale validation or action
   * error, so reopening never shows a previous failed attempt.
   */
  function toggleAddForm(): void {
    showAddForm = !showAddForm;
    if (showAddForm) {
      errorMsg = null;
      duplicateWord = null;
      actionError = null;
    }
  }

  function handleSelect(id: string): void {
    selectedId = id;
    closeEdit();
  }

  function closeEdit(): void {
    editingId = null;
    editDraft = EMPTY_USER_FIELD_DRAFT;
  }

  /**
   * Opens the edit session with a draft seeded from the stored entry, so the
   * inputs start from what is saved rather than from a stale draft.
   */
  function handleEdit(id: string): void {
    if (editingId === id) return;
    const entry = dictionary.words.find((w) => w.id === id);
    if (!entry) return;
    editingId = id;
    editDraft = userFieldDraft(entry);
    onEdit?.(id);
  }

  /**
   * REQ-DRE-002 / REQ-DRE-007: the only write an edit session performs. The
   * payload is built from the user-authored fields, so no evidence value
   * can travel through it — a re-capture stays the reader flow.
   */
  async function handleSaveEdit(): Promise<void> {
    const id = editingId;
    if (!id) return;
    actionError = null;
    try {
      await dictionary.update(id, userFieldPatchFrom(editDraft));
      closeEdit();
      announcement = t('dictionary.saved');
    } catch (e) {
      actionError = e instanceof Error ? e.message : t('errors.commandFailure');
    }
  }

  async function handleApplyLookupPatch(id: string, patch: LookupPatch): Promise<void> {
    actionError = null;
    try {
      await dictionary.update(id, patch);
      announcement = t('dictionary.saved');
    } catch (e) {
      actionError = e instanceof Error ? e.message : t('errors.commandFailure');
    }
  }

  function handleStartReview(): void {
    if (dictionary.words.length === 0) return;
    reviewIncludeAll = dueCount === 0;
    reviewMode = true;
  }
</script>

{#if wizardOpen}
  <DictionaryIncompleteWizard
    {t}
    words={dictionary.words}
    onDefine={lookupHandlers.defineWord}
    onTranslate={lookupHandlers.translateWord}
    onSearchImages={lookupHandlers.searchImages}
    onApplyPatch={handleApplyLookupPatch}
    onClose={() => (wizardOpen = false)}
  />
{:else if reviewMode}
  <DictionaryReviewView
    {t}
    {dictionary}
    includeAll={reviewIncludeAll}
    onExit={() => (reviewMode = false)}
    onViewBook={handleViewBook}
    onDefine={lookupHandlers.defineWord}
    onTranslate={lookupHandlers.translateWord}
    onResolvePair={lookupHandlers.resolveTranslatePair}
    onSearchImages={lookupHandlers.searchImages}
    onResolveSpeechLang={lookupHandlers.resolveSpeechLang}
    onApplyPatch={handleApplyLookupPatch}
  />
{:else}
  <section class="flex w-full flex-col gap-5">
    <header class="flex items-end justify-between gap-4">
      <div class="flex min-w-0 flex-col gap-1">
        <div class="flex items-center gap-3">
          <div class="h-8 {headingMarker}" aria-hidden="true"></div>
          <h1 class="truncate text-[1.75rem] font-bold tracking-[-0.02em] text-(--color-primary)">
            {t('dictionary.title')}
          </h1>
        </div>
        <p class="truncate text-sm text-(--color-text-muted)">{t('dictionary.subtitle')}</p>
      </div>
      <div class="flex shrink-0 items-center gap-2">
        {#if mastery.incompleteCount > 0}
          <Button
            variant="secondary"
            class="shrink-0 gap-2"
            data-testid="dictionary-open-wizard"
            onclick={() => (wizardOpen = true)}
          >
            <Sparkles size={16} strokeWidth={1.8} class="h-4 w-4" aria-hidden="true" />
            <span
              >{t('dictionary.completeIncompleteButton', { count: mastery.incompleteCount })}</span
            >
          </Button>
        {/if}

        {#if dictionary.words.length > 0}
          <Button
            variant={dueCount > 0 ? 'accent' : 'secondary'}
            class="shrink-0 gap-2"
            data-testid="dictionary-start-review"
            onclick={handleStartReview}
          >
            <GraduationCap size={16} strokeWidth={1.8} class="h-4 w-4" aria-hidden="true" />
            <span>
              {dueCount > 0
                ? t('dictionary.reviewDueButton', { count: dueCount })
                : t('dictionary.freePracticeButton')}
            </span>
          </Button>
        {/if}

        <Button
          variant={dueCount > 0 ? 'secondary' : 'accent'}
          class="shrink-0 gap-2"
          aria-expanded={showAddForm}
          aria-controls="dictionary-add-form"
          onclick={toggleAddForm}
        >
          {#if showAddForm}
            <X size={16} strokeWidth={1.8} class="h-4 w-4" aria-hidden="true" />
          {:else}
            <Plus size={16} strokeWidth={1.8} class="h-4 w-4" aria-hidden="true" />
          {/if}
          <span>{t('dictionary.newWord')}</span>
        </Button>
      </div>
    </header>

    <p class="sr-only" role="status" aria-live="polite">{announcement}</p>

    {#if actionError}
      <p
        class="rounded-(--radius-md) border border-(--color-error)/40 bg-(--color-error-soft) px-4 py-2.5 text-sm text-(--color-primary)"
        role="alert"
        data-testid="dictionary-action-error"
      >
        {actionError}
      </p>
    {/if}

    {#if dictionary.words.length > 0}
      <DictionaryKpiRow {t} {kpis} />

      <div
        class="flex flex-col gap-2.5 rounded-(--radius-lg) border border-(--color-panel-border) bg-(--color-panel) px-4 py-3"
        data-testid="dictionary-mastery-bar"
      >
        <div class="flex flex-wrap items-center justify-between gap-2 text-xs">
          <div class="flex flex-wrap items-center gap-4">
            <span
              class="inline-flex items-center gap-1.5 text-(--color-text-muted)"
              data-testid="dictionary-mastery-new"
            >
              <span class="size-2 rounded-full bg-(--color-panel-border)" aria-hidden="true"></span>
              {t('dictionary.masteryNew')}:
              <strong class="tabular-nums text-(--color-primary)">{mastery.newCount}</strong>
            </span>
            <span
              class="inline-flex items-center gap-1.5 text-(--color-text-muted)"
              data-testid="dictionary-mastery-learning"
            >
              <span class="size-2 rounded-full bg-(--color-warning)" aria-hidden="true"></span>
              {t('dictionary.masteryLearning')}:
              <strong class="tabular-nums text-(--color-primary)">{mastery.learningCount}</strong>
            </span>
            <span
              class="inline-flex items-center gap-1.5 text-(--color-text-muted)"
              data-testid="dictionary-mastery-mastered"
            >
              <span class="size-2 rounded-full bg-(--color-brand)" aria-hidden="true"></span>
              {t('dictionary.masteryMastered')}:
              <strong class="tabular-nums text-(--color-primary)">{mastery.masteredCount}</strong>
            </span>
          </div>

          <span
            class="rounded-full bg-(--color-accent-fill) px-2.5 py-0.5 text-xs font-semibold tabular-nums text-(--color-brand-text)"
            data-testid="dictionary-streak"
          >
            {streakDays === 1
              ? t('dictionary.streakLabelOne')
              : t('dictionary.streakLabel', { count: streakDays })}
          </span>
        </div>

        <div
          class="flex h-2 w-full overflow-hidden rounded-full bg-(--color-panel-input)"
          role="presentation"
          data-testid="dictionary-mastery-progress"
        >
          {#if mastery.masteredCount > 0}
            <div
              class="h-full bg-(--color-brand) transition-[width] duration-200"
              style={`width: ${masteryMasteredPct}%`}
            ></div>
          {/if}
          {#if mastery.learningCount > 0}
            <div
              class="h-full bg-(--color-warning) transition-[width] duration-200"
              style={`width: ${masteryLearningPct}%`}
            ></div>
          {/if}
          {#if mastery.newCount > 0}
            <div
              class="h-full bg-(--color-panel-border) transition-[width] duration-200"
              style={`width: ${masteryNewPct}%`}
            ></div>
          {/if}
        </div>
      </div>
    {/if}

    <div class="flex gap-5">
      <div
        class="flex w-110 shrink-0 flex-col gap-3.5 {panelClass} p-4"
        data-testid="dictionary-words-panel"
      >
        <label for="dictionary-search" class="sr-only">{t('dictionary.searchLabel')}</label>
        <SearchBar
          id="dictionary-search"
          bind:value={searchQuery}
          placeholder={t('dictionary.searchPlaceholder')}
          shortcutKey="/"
          shortcutLabel={t('dictionary.searchShortcut')}
          shortcutAriaLabel={t('dictionary.searchShortcutAria')}
        />

        <div class="flex items-center gap-2" data-testid="dictionary-tabs">
          {#each tabs as tab (tab.id)}
            <FilterChip selected={activeTab === tab.id} onclick={() => (activeTab = tab.id)}>
              {t(tab.label)}
            </FilterChip>
          {/each}
        </div>

        {#if showAddForm}
          <form
            id="dictionary-add-form"
            class="flex flex-col gap-2 border-y border-(--color-panel-border) py-3"
            onsubmit={(event) => {
              event.preventDefault();
              void handleAdd();
            }}
          >
            <div class="flex flex-wrap gap-2">
              <input
                type="text"
                class="h-10 w-full rounded-full border border-(--color-panel-border) bg-(--color-panel) px-4 text-sm text-(--color-primary) placeholder:text-(--color-text-muted)"
                placeholder={t('dictionary.wordPlaceholder')}
                bind:value={newWord}
                disabled={isAdding}
              />
              <input
                type="text"
                class="h-10 min-w-0 flex-1 rounded-full border border-(--color-panel-border) bg-(--color-panel) px-3 text-xs text-(--color-primary) placeholder:text-(--color-text-muted)"
                placeholder={t('dictionary.tagsPlaceholder')}
                bind:value={newTags}
                disabled={isAdding}
              />
              <Button
                size="sm"
                variant="accent"
                type="submit"
                disabled={!newWord.trim() || isAdding}
              >
                {#if isAdding}
                  {t('settings.saving')}
                {:else}
                  {t('dictionary.addWord')}
                {/if}
              </Button>
            </div>
            {#if errorMsg}
              <p
                class="text-xs {duplicateWord ? 'text-(--color-warning)' : 'text-(--color-error)'}"
              >
                {errorMsg}
              </p>
            {/if}
          </form>
        {/if}

        {#if dictionary.isLoading}
          <DeferredSkeleton
            testId="dictionary-loading"
            label={t('stats.loading')}
            minHeight="12rem"
          >
            <ul class="space-y-3">
              {#each [0, 1, 2, 3, 4] as row (row)}
                <li class="flex flex-col gap-2">
                  <Skeleton variant="text" width="9rem" height="1rem" />
                  <Skeleton variant="text" width="70%" height="0.75rem" />
                </li>
              {/each}
            </ul>
          </DeferredSkeleton>
        {:else if dictionary.error}
          <div
            class="flex min-h-[24vh] items-center justify-center"
            data-testid="dictionary-load-error"
          >
            <EmptyState
              icon="error"
              title={t('dictionary.loadErrorTitle')}
              description={t('dictionary.loadErrorDescription')}
            >
              {#snippet action()}
                <Button type="button" size="sm" onclick={() => void dictionary.load()}>
                  {t('dictionary.retry')}
                </Button>
              {/snippet}
            </EmptyState>
          </div>
        {:else if filteredWords.length === 0}
          <div class="flex min-h-[24vh] items-center justify-center">
            <EmptyState
              icon="search"
              title={dictionary.words.length === 0
                ? t('dictionary.emptyTitle')
                : t('dictionary.noResultsTitle')}
              description={dictionary.words.length === 0
                ? t('dictionary.emptyDescription')
                : t('dictionary.noResultsDescription')}
            />
          </div>
        {:else}
          <ul class="m-0 flex list-none flex-col gap-1 p-0" data-testid="dictionary-list">
            {#each filteredWords as w, index (w.id)}
              <DictionaryRow
                word={w}
                {index}
                selected={selectedId === w.id}
                {t}
                onselect={(id) => handleSelect(id)}
              />
            {/each}
          </ul>
        {/if}
      </div>

      <DictionaryDetailPanel
        word={selectedWord}
        {t}
        editing={isEditing}
        draft={editDraft}
        onChangeDraft={(next) => (editDraft = next)}
        onViewBook={handleViewBook}
        onEdit={handleEdit}
        onDelete={handleDelete}
        onSave={handleSaveEdit}
        onCancelEdit={closeEdit}
        onDefine={lookupHandlers.defineWord}
        onTranslate={lookupHandlers.translateWord}
        onResolvePair={lookupHandlers.resolveTranslatePair}
        onSearchImages={lookupHandlers.searchImages}
        onResolveSpeechLang={lookupHandlers.resolveSpeechLang}
        onApplyLookupPatch={handleApplyLookupPatch}
      />
    </div>
  </section>
{/if}
