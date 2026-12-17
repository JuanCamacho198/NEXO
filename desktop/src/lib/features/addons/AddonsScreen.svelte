<script lang="ts">
  import { headingMarker } from '$lib/shared/ui/emberStyles';
  import StatusChip from '$lib/shared/ui/forms/StatusChip.svelte';
  import { addonsState, bindAddonsNotifier } from './addonsStore.svelte';
  import { createAddonConsentState } from './useAddonConsentState.svelte';
  import { createAddonLocalNetworkState } from './useAddonLocalNetworkState.svelte';
  import {
    createAddonReadSheet,
    type AddonReadDownloadOutcome,
    type AddonReadDownloadTask,
  } from './useAddonReadSheet.svelte';
  import AddonsInstalledList from './components/AddonsInstalledList.svelte';
  import AddonsFirstPartySection from './components/AddonsFirstPartySection.svelte';
  import AddonInstallForm from './components/AddonInstallForm.svelte';
  import AddonConsentToggle from './components/AddonConsentToggle.svelte';
  import AddonLocalNetworkToggle from './components/AddonLocalNetworkToggle.svelte';
  import AddonCapabilityBadges from './components/AddonCapabilityBadges.svelte';
  import AddonReadSheet from './components/AddonReadSheet.svelte';
  import TorrentTransfersPanel from './components/TorrentTransfersPanel.svelte';
  import {
    torrentTransfersStore,
    type StartTorrentTransferInput,
  } from '$lib/shared/services/addons/torrentTransfersStore.svelte';
  import { addonHealthStore } from '$lib/shared/services/addons/addonHealthStore.svelte';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { CatalogBook } from '$lib/shared/services/catalog/CatalogProvider';
  import { addonSourceIdOf } from '$lib/shared/services/catalog/CatalogProvider';
  import { liveCatalogProvider } from '$lib/shared/services/catalog/liveComposite';
  import { EMPTY_ADDON_ACCESS } from '$lib/shared/services/addons/AddonCatalogProvider';
  import { addonConsent } from '$lib/shared/services/addons/AddonConsent';
  import { discoverState } from '$lib/features/discover/DiscoverDomainState.svelte';
  import { declaredCapabilities } from '@nexo/manifest-validator';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let { t }: { t: Translate } = $props();

  // Same shared state as the Settings panel: managing an addon from either
  // surface updates the other. The deep-link confirm dialog stays reachable
  // here because it is shell-global (AppModals), not route-gated.
  const consentState = createAddonConsentState();
  const localNetworkState = createAddonLocalNetworkState({
    get t() {
      return t;
    },
  });

  // ADD-02 H: the shared store's feedback now reaches the global toast host.
  // Install failures are already shown by the inline role="alert" block inside
  // AddonInstallForm, so the store's matching error toast is dropped on this
  // surface to avoid a duplicate notice; install success, refresh failures, and
  // uninstall success/failure are forwarded.
  const surfaceToast: typeof pushToast = (kind, message) => {
    const outcome = addonsState.installOutcome;
    const isInlineInstallProblem = outcome.kind === 'error' || outcome.kind === 'offline';
    if (kind === 'error' && isInlineInstallProblem) return;
    pushToast(kind, message);
  };

  // ADD-02 G: the initial registry read drives the installed list's loading
  // state so an empty registry never flashes as "no addons installed".
  let isLoading = $state(true);

  $effect(() => {
    bindAddonsNotifier({ t, pushToast: surfaceToast });
    isLoading = true;
    void addonsState.refresh().finally(() => {
      isLoading = false;
    });
  });

  $effect(() => {
    void addonHealthStore.init();
    return () => addonHealthStore.dispose();
  });

  // The consent snapshot follows the visible rows: whenever the installed
  // set changes, re-read the persisted grants so every toggle reflects the
  // durable state (grants/withdrawals survive a restart).
  $effect(() => {
    const ids = addonsState.installed.map((row) => row.id);
    void consentState.refresh(ids);
  });

  $effect(() => {
    void localNetworkState.refresh();
  });

  // Addon read sheet (slice 9, addon-source books only): resolve runs through
  // the live composite (already consent-gated per addon); non-addon books
  // short-circuit to the empty resolution with zero I/O. The in-app download
  // consumes the SINGLE Discover download machine's backend progress (no
  // second pipeline): bytes are polled from its progress fields and the
  // terminal machine state maps to the sheet outcome.
  const readSheet = createAddonReadSheet({
    consent: {
      grant: (id: string) => addonConsent.grant(id),
      revoke: (id: string) => addonConsent.revoke(id),
    },
    addonNameOf: (id: string) =>
      addonsState.installed.find((row) => row.id === id)?.manifest.name ?? id,
    resolve: (book: CatalogBook) =>
      addonSourceIdOf(book.provider) === null
        ? Promise.resolve({ ...EMPTY_ADDON_ACCESS, options: [] })
        : (liveCatalogProvider.resolveAddonAccess?.(book) ??
          Promise.resolve({ ...EMPTY_ADDON_ACCESS, options: [] })),
    download: (
      book: CatalogBook,
      url: string,
      onProgress: (downloaded: number, total: number | null) => void,
    ): AddonReadDownloadTask => {
      const promise = (async (): Promise<AddonReadDownloadOutcome> => {
        onProgress(0, null);
        const timer = setInterval(() => {
          onProgress(discoverState.progressBytes, discoverState.progressTotal);
        }, 100);
        try {
          await discoverState.startDownloadUrl(book, url);
        } finally {
          clearInterval(timer);
        }
        if (discoverState.downloadState === 'imported') return { kind: 'imported' };
        if (discoverState.downloadState === 'cancelled') return { kind: 'cancelled' };
        return { kind: 'failed', code: 'UPSTREAM_ERROR' };
      })();
      return { promise, cancel: () => discoverState.cancelDownload() };
    },
    // Explicit user click on a torrent option only; never auto-started. The
    // backend re-checks master switch + per-addon consent before any I/O.
    startTorrent: async (book, option) => {
      const addonId = option.addonId ?? addonSourceIdOf(book.provider) ?? '';
      const input: StartTorrentTransferInput = {
        addonId,
        bookId: book.id,
        infoHash: option.infoHash,
        sources: [...option.sources],
        ...(option.name !== undefined ? { name: option.name } : {}),
        ...(option.title !== undefined ? { title: option.title } : {}),
        ...(option.formatHint !== undefined ? { formatHint: option.formatHint } : {}),
        ...(option.fileIdx !== undefined ? { fileIdx: option.fileIdx } : {}),
        ...(option.fileMustInclude !== undefined
          ? { fileMustInclude: option.fileMustInclude }
          : {}),
      };
      await torrentTransfersStore.start(input);
    },
  });
</script>

<!--
  Addons screen content (slices 7–9): the shared installed list, the read-only
  first-party section, and the inline install error/offline block (rendered by
  AddonsInstalledList without unmounting either list). The consent toggle
  (slice 8) fills the list's consentControl slot and the capability badges
  (slice 9) fill its capabilityBadges slot; the read sheet (slice 9) is hosted
  at screen level with the production ports above (Hidden by default, so it
  composes nothing until an addon-source book opens it).
-->
<section aria-labelledby="addons-heading" class="flex h-auto max-w-6xl flex-col gap-6">
  <div class="flex max-w-3xl flex-col gap-1">
    <div class="flex items-center gap-3">
      <div class="h-8 {headingMarker}" aria-hidden="true"></div>
      <h1
        id="addons-heading"
        class="m-0 text-[1.75rem] font-bold tracking-[-0.02em] text-(--color-primary)"
      >
        {t('addons.title')}
      </h1>
      <StatusChip text={t('sidebar.beta')} tone="neutral" />
    </div>
    <p class="m-0 text-sm text-(--color-text-muted)">{t('addons.subtitle')}</p>
  </div>

  <AddonLocalNetworkToggle
    {t}
    enabled={localNetworkState.enabled}
    disabled={localNetworkState.isLoading || localNetworkState.isSaving}
    onToggle={(next: boolean) => void localNetworkState.handleToggle(next)}
  />

  <!-- Wide windows: your addons and the install form on the left, the
       read-only first-party sources beside them. Grid placement keeps the DOM
       (and reading) order: list, first-party, install form. -->
  <div class="grid items-start gap-x-10 gap-y-6 lg:grid-cols-[minmax(0,1fr)_minmax(16rem,20rem)]">
    <div class="min-w-0 lg:col-start-1 lg:row-start-1">
      <AddonsInstalledList
        {t}
        url={addonsState.url}
        installed={addonsState.installed}
        isBusy={addonsState.isBusy}
        isRefreshingManifests={addonsState.isRefreshingManifests}
        installOutcome={addonsState.installOutcome}
        {isLoading}
        onRefreshManifests={(addonId?: string) =>
          void addonsState.refreshManifests({ force: true, addonId })}
        showInstallForm={false}
        consentById={consentState.consentById}
        degradedByAddon={addonHealthStore.reasonByAddon}
        onUrlChange={(v: string) => (addonsState.url = v)}
        onInstall={() => void addonsState.handleInstall()}
        onToggle={(id: string, enabled: boolean) => void addonsState.handleToggle(id, enabled)}
        onUninstall={(id: string) => void addonsState.handleUninstall(id)}
        onReorder={(id: string, direction: 'up' | 'down') =>
          void addonsState.handleReorder(id, direction)}
      >
        {#snippet consentControl({ addon, granted })}
          <AddonConsentToggle
            {t}
            addonId={addon.id}
            addonName={addon.manifest.name}
            {granted}
            disabled={addonsState.isBusy}
            onToggle={(id: string, next: boolean) =>
              void consentState.handleConsentToggle(id, next)}
          />
          <!--
            The library-metadata scope is a SECOND, independent grant: it discloses
            which books the reader owns, so it is never implied by network access
            and is off until the reader turns it on for this addon.
          -->
          <AddonConsentToggle
            {t}
            scope="library_meta"
            addonId={addon.id}
            addonName={addon.manifest.name}
            granted={consentState.libraryMetaById[addon.id] ?? false}
            disabled={addonsState.isBusy}
            onToggle={(id: string, next: boolean) =>
              void consentState.handleLibraryMetaToggle(id, next)}
          />
          <!--
            The torrent scope is a THIRD, independent grant: it permits offering
            torrent delivery options (still gated by the global master switch in
            T9) and withdrawing it invokes the transfer withdrawal seam.
          -->
          <AddonConsentToggle
            {t}
            scope="torrent"
            addonId={addon.id}
            addonName={addon.manifest.name}
            granted={consentState.torrentById[addon.id] ?? false}
            disabled={addonsState.isBusy}
            onToggle={(id: string, next: boolean) =>
              void consentState.handleTorrentToggle(id, next)}
          />
        {/snippet}
        {#snippet capabilityBadges(addon)}
          <AddonCapabilityBadges
            capabilities={'capabilities' in addon.manifest
              ? declaredCapabilities(addon.manifest)
              : []}
            {t}
          />
        {/snippet}
      </AddonsInstalledList>
    </div>

    <div class="min-w-0 lg:col-start-2 lg:row-span-2 lg:row-start-1">
      <AddonsFirstPartySection {t} />
    </div>

    <!-- ADD-01 A: install-by-URL is the secondary affordance, presented last. -->
    <div class="min-w-0 lg:col-start-1 lg:row-start-2">
      <AddonInstallForm
        {t}
        url={addonsState.url}
        isBusy={addonsState.isBusy}
        installOutcome={addonsState.installOutcome}
        onUrlChange={(v: string) => (addonsState.url = v)}
        onInstall={() => void addonsState.handleInstall()}
      />
    </div>
  </div>

  <AddonReadSheet
    state={readSheet.state}
    {t}
    degradedByAddon={addonHealthStore.reasonByAddon}
    onClose={() => readSheet.close()}
    onRetry={() => void readSheet.retry()}
    onAllow={() => void readSheet.allow()}
    onDeny={() => void readSheet.deny()}
    onCancel={() => readSheet.cancelDownload()}
    onDownloadOption={(url) => void readSheet.downloadOption(url)}
    onStartTorrent={(option) => void readSheet.startTorrent(option)}
  />
  <TorrentTransfersPanel {t} />
</section>
