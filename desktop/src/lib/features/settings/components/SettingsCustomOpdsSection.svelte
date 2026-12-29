<script lang="ts">
  import ArrowLeft from 'lucide-svelte/icons/arrow-left';
  import BookOpen from 'lucide-svelte/icons/book-open';
  import ChevronRight from 'lucide-svelte/icons/chevron-right';
  import Download from 'lucide-svelte/icons/download';
  import Folder from 'lucide-svelte/icons/folder';
  import KeyRound from 'lucide-svelte/icons/key-round';
  import Pencil from 'lucide-svelte/icons/pencil';
  import Plus from 'lucide-svelte/icons/plus';
  import Search from 'lucide-svelte/icons/search';
  import Server from 'lucide-svelte/icons/server';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import Wifi from 'lucide-svelte/icons/wifi';
  import X from 'lucide-svelte/icons/x';
  import Panel from '$lib/shared/ui/layout/Panel.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import { panelClass } from '$lib/shared/ui/emberStyles';
  import type { MessageKey } from '$lib/shared/i18n';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import { appState } from '$lib/shared/stores/AppState.svelte';
  import {
    CustomOpdsDataSource,
    customOpdsStore,
    downloadCustomOpdsBookToLibrary,
    validateCustomOpdsUrl,
    type CustomOpdsBook,
    type CustomOpdsBrowseResult,
    type CustomOpdsDownloadOption,
    type CustomOpdsServer,
    type CustomOpdsStore,
  } from '$lib/shared/services/catalog';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    store?: CustomOpdsStore;
    dataSource?: CustomOpdsDataSource;
    onLibraryUpdated?: () => void;
  };

  let {
    t,
    store = customOpdsStore,
    dataSource = new CustomOpdsDataSource(),
    onLibraryUpdated = undefined,
  }: Props = $props();

  // svelte-ignore state_referenced_locally
  let servers = $state<CustomOpdsServer[]>(store.list());
  $effect(() => {
    servers = store.list();
    return store.onChanged((next) => {
      servers = next;
    });
  });

  // Add / edit form state
  let formOpen = $state(false);
  let editingId = $state<string | null>(null);
  let draftName = $state('');
  let draftUrl = $state('');
  let draftUsername = $state('');
  let draftPassword = $state('');
  let formError = $state<string | null>(null);

  // Per-server test status
  let testingId = $state<string | null>(null);
  let testStatusById = $state<Record<string, { ok: boolean; message: string }>>({});

  // Inline OPDS catalog browser state
  let browsingServer = $state<CustomOpdsServer | null>(null);
  let browseResult = $state<CustomOpdsBrowseResult | null>(null);
  let browseHistory = $state<string[]>([]);
  let browseLoading = $state(false);
  let browseError = $state<string | null>(null);
  let searchQuery = $state('');
  let downloadingKey = $state<string | null>(null);

  const fieldClass =
    'w-full rounded-(--radius-md) border border-(--color-edge) bg-(--color-background) px-3 py-2 text-sm text-(--color-primary) placeholder:text-(--color-text-muted) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:opacity-60';

  function openAddForm(): void {
    editingId = null;
    draftName = '';
    draftUrl = '';
    draftUsername = '';
    draftPassword = '';
    formError = null;
    formOpen = true;
  }

  function openEditForm(server: CustomOpdsServer): void {
    editingId = server.id;
    draftName = server.name;
    draftUrl = server.url;
    draftUsername = server.username ?? '';
    draftPassword = server.password ?? '';
    formError = null;
    formOpen = true;
  }

  function closeForm(): void {
    formOpen = false;
    editingId = null;
    formError = null;
  }

  function handleSaveServer(): void {
    const name = draftName.trim();
    if (!name) {
      formError = t('settings.opds.nameRequired');
      return;
    }
    const urlCheck = validateCustomOpdsUrl(draftUrl);
    if (!urlCheck.ok) {
      formError = t('settings.opds.urlInvalid');
      return;
    }

    const payload = {
      name,
      url: urlCheck.normalizedUrl,
      username: draftUsername.trim() || null,
      password: draftUsername.trim() ? draftPassword || null : null,
    };

    try {
      if (editingId) {
        store.update(editingId, payload);
      } else {
        store.add(payload);
      }
      closeForm();
    } catch (err) {
      formError = err instanceof Error ? err.message : String(err);
    }
  }

  function handleDeleteServer(server: CustomOpdsServer): void {
    store.remove(server.id);
    if (browsingServer?.id === server.id) {
      closeBrowser();
    }
  }

  async function handleTestServer(server: CustomOpdsServer): Promise<void> {
    testingId = server.id;
    try {
      const result = await dataSource.testConnection(server);
      testStatusById = {
        ...testStatusById,
        [server.id]: result.ok
          ? { ok: true, message: t('settings.opds.testOk', { count: result.entryCount }) }
          : {
              ok: false,
              message: t('settings.opds.testFailed', { error: result.error ?? 'error' }),
            },
      };
    } finally {
      if (testingId === server.id) testingId = null;
    }
  }

  async function loadFeed(
    server: CustomOpdsServer,
    feedUrl?: string,
    pushHistory = false,
  ): Promise<void> {
    if (pushHistory && browseResult?.feedUrl) {
      browseHistory = [...browseHistory, browseResult.feedUrl];
    }
    browsingServer = server;
    browseLoading = true;
    browseError = null;
    try {
      browseResult = await dataSource.browse(server, feedUrl);
    } catch (err) {
      browseError = err instanceof Error ? err.message : String(err);
    } finally {
      browseLoading = false;
    }
  }

  function openBrowser(server: CustomOpdsServer): void {
    browseHistory = [];
    searchQuery = '';
    browseResult = null;
    void loadFeed(server, server.url, false);
  }

  function closeBrowser(): void {
    browsingServer = null;
    browseResult = null;
    browseHistory = [];
    browseError = null;
    searchQuery = '';
  }

  function handleBrowseBack(): void {
    if (!browsingServer || browseHistory.length === 0) return;
    const prevUrl = browseHistory[browseHistory.length - 1]!;
    browseHistory = browseHistory.slice(0, -1);
    void loadFeed(browsingServer, prevUrl, false);
  }

  async function handleSearch(): Promise<void> {
    if (!browsingServer) return;
    const q = searchQuery.trim();
    if (!q) {
      await loadFeed(browsingServer, browsingServer.url, false);
      return;
    }
    if (browseResult?.feedUrl) {
      browseHistory = [...browseHistory, browseResult.feedUrl];
    }
    browseLoading = true;
    browseError = null;
    try {
      browseResult = await dataSource.search(browsingServer, q, browseResult?.searchUrl);
    } catch (err) {
      browseError = err instanceof Error ? err.message : String(err);
    } finally {
      browseLoading = false;
    }
  }

  async function handleDownload(
    book: CustomOpdsBook,
    option: CustomOpdsDownloadOption,
  ): Promise<void> {
    if (!browsingServer) return;
    const key = `${book.id}:${option.format}`;
    downloadingKey = key;
    try {
      await downloadCustomOpdsBookToLibrary(browsingServer, book, option);
      pushToast('success', t('settings.opds.downloaded', { title: book.title }));
      if (onLibraryUpdated) onLibraryUpdated();
      else void appState.loadLibrary();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      pushToast('error', t('settings.opds.downloadFailed', { error: msg }));
    } finally {
      if (downloadingKey === key) downloadingKey = null;
    }
  }
</script>

<Panel title={t('settings.opds.title')} subtitle={t('settings.opds.description')}>
  <div class="flex w-full flex-col gap-4" data-testid="custom-opds-section">
    <!-- Saved servers list -->
    <div class="{panelClass} flex flex-col gap-3 p-5">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="flex items-center gap-2.5">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-secondary)"
            aria-hidden="true"
          >
            <Server size={16} strokeWidth={1.8} />
          </div>
          <div>
            <p class="m-0 text-sm font-semibold text-(--color-primary)">
              {t('settings.opds.title')}
            </p>
            <p class="m-0 text-xs text-(--color-text-muted)">Komga · Kavita · Calibre-Web</p>
          </div>
        </div>
        {#if !formOpen}
          <Button
            variant="secondary"
            size="sm"
            data-testid="custom-opds-add-btn"
            onclick={openAddForm}
          >
            <Plus size={14} strokeWidth={2} class="mr-1.5" aria-hidden="true" />
            {t('settings.opds.addServer')}
          </Button>
        {/if}
      </div>

      {#if formOpen}
        <div
          class="flex flex-col gap-3 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) p-4"
          data-testid="custom-opds-form"
        >
          <p class="m-0 text-xs font-semibold tracking-wide text-(--color-brand-text) uppercase">
            {editingId ? t('settings.opds.editServer') : t('settings.opds.addServer')}
          </p>
          <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
              {t('settings.opds.nameLabel')}
              <input
                type="text"
                class={fieldClass}
                placeholder={t('settings.opds.namePlaceholder')}
                bind:value={draftName}
                data-testid="custom-opds-name-input"
              />
            </label>
            <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
              {t('settings.opds.urlLabel')}
              <input
                type="url"
                class={fieldClass}
                placeholder={t('settings.opds.urlPlaceholder')}
                bind:value={draftUrl}
                data-testid="custom-opds-url-input"
              />
            </label>
            <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
              {t('settings.opds.usernameLabel')}
              <input
                type="text"
                autocomplete="off"
                class={fieldClass}
                bind:value={draftUsername}
                data-testid="custom-opds-username-input"
              />
            </label>
            <label class="flex flex-col gap-1.5 text-xs font-medium text-(--color-secondary)">
              {t('settings.opds.passwordLabel')}
              <input
                type="password"
                autocomplete="new-password"
                class={fieldClass}
                bind:value={draftPassword}
                data-testid="custom-opds-password-input"
              />
            </label>
          </div>
          <p class="m-0 text-xs text-(--color-text-muted)">{t('settings.opds.urlHint')}</p>
          {#if formError}
            <p
              role="alert"
              class="m-0 text-xs text-(--color-danger)"
              data-testid="custom-opds-error"
            >
              {formError}
            </p>
          {/if}
          <div class="flex items-center justify-end gap-2">
            <Button variant="secondary" size="sm" onclick={closeForm}>
              {t('settings.opds.cancel')}
            </Button>
            <Button
              variant="primary"
              size="sm"
              data-testid="custom-opds-save-btn"
              onclick={handleSaveServer}
            >
              {t('settings.opds.save')}
            </Button>
          </div>
        </div>
      {/if}

      {#if servers.length === 0}
        <p class="m-0 py-2 text-xs text-(--color-text-muted)" data-testid="custom-opds-empty">
          {t('settings.opds.empty')}
        </p>
      {:else}
        <div class="flex flex-col gap-2.5" data-testid="custom-opds-list">
          {#each servers as server (server.id)}
            {@const status = testStatusById[server.id]}
            <div
              class="flex flex-col gap-2 rounded-(--radius-md) border border-(--color-edge) bg-(--color-home-card) p-3.5"
              data-testid="custom-opds-item"
            >
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div class="min-w-0 flex-1">
                  <div class="flex items-center gap-2">
                    <span class="truncate text-sm font-semibold text-(--color-primary)">
                      {server.name}
                    </span>
                    {#if server.username}
                      <span
                        class="inline-flex items-center gap-1 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-2 py-0.5 text-[11px] text-(--color-secondary)"
                      >
                        <KeyRound size={11} strokeWidth={2} aria-hidden="true" />
                        {t('settings.opds.authConfigured')}
                      </span>
                    {/if}
                  </div>
                  <p class="m-0 mt-0.5 truncate font-mono text-xs text-(--color-text-muted)">
                    {server.url}
                  </p>
                </div>
                <div class="flex flex-wrap items-center gap-1.5">
                  <Button
                    variant="secondary"
                    size="sm"
                    disabled={testingId === server.id}
                    onclick={() => void handleTestServer(server)}
                  >
                    <Wifi size={13} strokeWidth={1.8} class="mr-1" aria-hidden="true" />
                    {t('settings.opds.test')}
                  </Button>
                  <Button
                    variant="primary"
                    size="sm"
                    data-testid="custom-opds-browse-btn"
                    onclick={() => openBrowser(server)}
                  >
                    <BookOpen size={13} strokeWidth={1.8} class="mr-1" aria-hidden="true" />
                    {t('settings.opds.browse')}
                  </Button>
                  <Button
                    variant="secondary"
                    size="sm"
                    aria-label={t('settings.opds.edit')}
                    onclick={() => openEditForm(server)}
                  >
                    <Pencil size={13} strokeWidth={1.8} aria-hidden="true" />
                  </Button>
                  <Button
                    variant="secondary"
                    size="sm"
                    aria-label={t('settings.opds.delete')}
                    onclick={() => handleDeleteServer(server)}
                  >
                    <Trash2 size={13} strokeWidth={1.8} aria-hidden="true" />
                  </Button>
                </div>
              </div>
              {#if status}
                <p
                  class="m-0 text-xs {status.ok
                    ? 'text-(--color-success)'
                    : 'text-(--color-danger)'}"
                >
                  {status.message}
                </p>
              {/if}
            </div>
          {/each}
        </div>
      {/if}
    </div>

    <!-- Inline OPDS Catalog Browser -->
    {#if browsingServer}
      <div class="{panelClass} flex flex-col gap-3 p-5" data-testid="custom-opds-browser">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex min-w-0 items-center gap-2">
            {#if browseHistory.length > 0}
              <Button variant="secondary" size="sm" onclick={handleBrowseBack}>
                <ArrowLeft size={14} strokeWidth={2} class="mr-1" aria-hidden="true" />
                {t('settings.opds.back')}
              </Button>
            {/if}
            <h4 class="m-0 truncate text-sm font-semibold text-(--color-primary)">
              {browseResult?.feedTitle ?? browsingServer.name}
            </h4>
          </div>
          <Button
            variant="secondary"
            size="sm"
            aria-label={t('settings.opds.closeBrowser')}
            onclick={closeBrowser}
          >
            <X size={14} strokeWidth={2} aria-hidden="true" />
          </Button>
        </div>

        <div class="flex items-center gap-2">
          <input
            type="search"
            class="{fieldClass} flex-1"
            placeholder={t('settings.opds.searchPlaceholder')}
            bind:value={searchQuery}
            onkeydown={(e) => {
              if (e.key === 'Enter') {
                e.preventDefault();
                void handleSearch();
              }
            }}
            data-testid="custom-opds-search-input"
          />
          <Button
            variant="secondary"
            size="sm"
            disabled={browseLoading}
            onclick={() => void handleSearch()}
          >
            <Search size={14} strokeWidth={2} class="mr-1" aria-hidden="true" />
            {t('settings.opds.searchButton')}
          </Button>
        </div>

        {#if browseLoading}
          <p class="m-0 py-4 text-center text-xs text-(--color-text-muted)">
            {t('settings.opds.loading')}
          </p>
        {:else if browseError}
          <p role="alert" class="m-0 text-xs text-(--color-danger)">{browseError}</p>
        {:else if browseResult}
          {#if browseResult.navigation.length === 0 && browseResult.books.length === 0}
            <p class="m-0 py-4 text-center text-xs text-(--color-text-muted)">
              {t('settings.opds.emptyFeed')}
            </p>
          {/if}

          {#if browseResult.navigation.length > 0}
            <div class="flex flex-col gap-1.5">
              {#each browseResult.navigation as nav (nav.id + nav.href)}
                <Button
                  variant="secondary"
                  size="sm"
                  class="flex w-full items-center justify-between gap-3 rounded-(--radius-md) px-3.5 py-2.5 text-left"
                  onclick={() => browsingServer && void loadFeed(browsingServer, nav.href, true)}
                >
                  <span class="flex min-w-0 items-center gap-2.5">
                    <Folder
                      size={15}
                      strokeWidth={1.8}
                      class="shrink-0 text-(--color-brand-text)"
                      aria-hidden="true"
                    />
                    <span class="min-w-0">
                      <span class="block truncate text-sm font-medium text-(--color-primary)">
                        {nav.title}
                      </span>
                      {#if nav.summary}
                        <span class="block truncate text-xs font-normal text-(--color-text-muted)"
                          >{nav.summary}</span
                        >
                      {/if}
                    </span>
                  </span>
                  <ChevronRight
                    size={15}
                    strokeWidth={1.8}
                    class="shrink-0 text-(--color-text-muted)"
                    aria-hidden="true"
                  />
                </Button>
              {/each}
            </div>
          {/if}

          {#if browseResult.books.length > 0}
            <div class="flex flex-col gap-2">
              {#each browseResult.books as book (book.id)}
                <div
                  class="flex flex-wrap items-center justify-between gap-3 rounded-(--radius-md) border border-(--color-edge) bg-(--color-home-card) px-3.5 py-2.5"
                >
                  <div class="min-w-0 flex-1">
                    <p class="m-0 truncate text-sm font-medium text-(--color-primary)">
                      {book.title}
                    </p>
                    {#if book.authors.length > 0}
                      <p class="m-0 truncate text-xs text-(--color-text-muted)">
                        {book.authors.join(', ')}
                      </p>
                    {/if}
                  </div>
                  <div class="flex flex-wrap items-center gap-1.5">
                    {#each book.downloads as option (option.format)}
                      {@const dlKey = `${book.id}:${option.format}`}
                      <Button
                        variant="secondary"
                        size="sm"
                        disabled={downloadingKey !== null}
                        onclick={() => void handleDownload(book, option)}
                      >
                        <Download size={13} strokeWidth={1.8} class="mr-1" aria-hidden="true" />
                        {downloadingKey === dlKey
                          ? t('settings.opds.downloading')
                          : t('settings.opds.download', { format: option.label })}
                      </Button>
                    {/each}
                  </div>
                </div>
              {/each}
            </div>
          {/if}

          {#if browseResult.nextUrl}
            <div class="flex justify-end pt-1">
              <Button
                variant="secondary"
                size="sm"
                onclick={() =>
                  browsingServer &&
                  browseResult?.nextUrl &&
                  void loadFeed(browsingServer, browseResult.nextUrl, true)}
              >
                {t('settings.opds.nextPage')}
              </Button>
            </div>
          {/if}
        {/if}
      </div>
    {/if}
  </div>
</Panel>
