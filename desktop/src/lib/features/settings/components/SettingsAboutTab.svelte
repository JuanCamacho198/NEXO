<script lang="ts">
  import { headingMarker, panelClass } from '$lib/shared/ui/emberStyles';
  import { onMount } from 'svelte';
  import Bug from 'lucide-svelte/icons/bug';
  import Check from 'lucide-svelte/icons/check';
  import ChevronDown from 'lucide-svelte/icons/chevron-down';
  import ClipboardCheck from 'lucide-svelte/icons/clipboard-check';
  import Copy from 'lucide-svelte/icons/copy';
  import FileText from 'lucide-svelte/icons/file-text';
  import LifeBuoy from 'lucide-svelte/icons/life-buoy';
  import Scale from 'lucide-svelte/icons/scale';
  import Star from 'lucide-svelte/icons/star';
  import Stethoscope from 'lucide-svelte/icons/stethoscope';
  import { openUrl } from '@tauri-apps/plugin-opener';
  import { invoke } from '@tauri-apps/api/core';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { UiLocale } from '$lib/shared/types';
  import {
    defaultUpdateCheckDeps,
    getInstalledAppVersion,
    resolveUpdateFeedUrl,
    type UpdateCheckDeps,
  } from '$lib/features/settings/update/updateChecker';
  import DailyQuote from '$lib/features/settings/about/DailyQuote.svelte';
  import UpdatesSection from '$lib/features/settings/update/UpdatesSection.svelte';
  import { READING_QUOTES, selectDailyQuote } from '$lib/features/settings/about/readingQuotes';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    locale: UiLocale;
    updateDeps?: Partial<UpdateCheckDeps>;
  };

  let { t, locale, updateDeps }: Props = $props();

  const REPOSITORY_URL = 'https://github.com/JuanCamacho198/NEXO';
  const ISSUES_URL = 'https://github.com/JuanCamacho198/NEXO/issues';
  const LICENSE_URL = `${REPOSITORY_URL}/blob/main/LICENSE`;

  let installedVersion = $state<string | null>(null);
  let versionFailed = $state(false);
  let feedEnabled = $state(false);
  let versionCopied = $state(false);
  let copyResetTimer: ReturnType<typeof setTimeout> | null = null;
  // T14 — diagnostics export. `'idle' | 'copying' | 'copied' | 'failed'`
  // states the outcome in a live region instead of a toast: the support
  // surface is where a user already is, and a toast would race the Settings
  // overlay's own announcements.
  let diagnosticsPhase = $state<'idle' | 'copying' | 'copied' | 'failed'>('idle');
  let diagnosticsResetTimer: ReturnType<typeof setTimeout> | null = null;
  let creditsOpen = $state(false);

  // Rotation is deterministic: same day of year, same quote. Never localized
  // away — a quote is a factual attribution.
  const dailyQuote = $derived(selectDailyQuote(READING_QUOTES, new Date()));

  const buildDeps = (): UpdateCheckDeps => ({
    ...defaultUpdateCheckDeps(resolveUpdateFeedUrl()),
    ...updateDeps,
  });

  const copyVersion = async (): Promise<void> => {
    if (!installedVersion) return;
    try {
      await navigator.clipboard.writeText(installedVersion);
    } catch {
      return;
    }
    versionCopied = true;
    if (copyResetTimer) clearTimeout(copyResetTimer);
    copyResetTimer = setTimeout(() => {
      versionCopied = false;
      copyResetTimer = null;
    }, 2000);
  };

  /**
   * Assemble the diagnostics bundle and copy it. The bundle is redacted by the
   * Rust boundary (`commands/diagnostics.rs` scrubs secrets, absolute paths and
   * reader content before the JSON crosses IPC), so this path never handles a
   * raw log line — it copies what the command returned or nothing at all.
   */
  const exportDiagnostics = async (): Promise<void> => {
    if (diagnosticsPhase === 'copying') return;
    diagnosticsPhase = 'copying';
    if (diagnosticsResetTimer) clearTimeout(diagnosticsResetTimer);
    let text: string;
    try {
      const bundle = await invoke<unknown>('collectDiagnosticsBundle');
      // `null`/`undefined` from the command serialises to `'null'`/`undefined`;
      // both are treated as a failure below rather than pasted as a payload.
      text = JSON.stringify(bundle, null, 2) ?? '';
    } catch {
      diagnosticsPhase = 'failed';
      return;
    }
    if (text.trim().length === 0 || text.trim() === 'null' || text.trim() === 'undefined') {
      diagnosticsPhase = 'failed';
      return;
    }
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      diagnosticsPhase = 'failed';
      return;
    }
    diagnosticsPhase = 'copied';
    diagnosticsResetTimer = setTimeout(() => {
      diagnosticsPhase = 'idle';
      diagnosticsResetTimer = null;
    }, 3000);
  };

  onMount(() => {
    let cancelled = false;
    void (async () => {
      const version = updateDeps?.getInstalledVersion
        ? await updateDeps.getInstalledVersion()
        : await getInstalledAppVersion();
      if (cancelled) return;
      if (version) {
        installedVersion = version;
      } else {
        versionFailed = true;
      }
      const feedUrl = buildDeps().feedUrl;
      feedEnabled = feedUrl.trim().length > 0;
    })();

    // The automatic startup check now runs once at app launch (see App.svelte),
    // so this tab owns only the manual check. The feed gate stays: a feed that
    // cannot answer is never promised.
    return () => {
      cancelled = true;
      if (copyResetTimer) clearTimeout(copyResetTimer);
      if (diagnosticsResetTimer) clearTimeout(diagnosticsResetTimer);
    };
  });
</script>

<section class="w-full max-w-5xl space-y-6">
  <header class="flex flex-col gap-1">
    <div class="flex items-center gap-3">
      <div class="h-7 {headingMarker}" aria-hidden="true"></div>
      <h1 class="m-0 text-[1.75rem] font-bold tracking-[-0.02em] text-(--color-primary)">
        {t('settings.tab.about')}
      </h1>
    </div>
    <p class="text-sm text-(--color-text-muted)">{t('settings.about.subtitle')}</p>
  </header>

  <!-- Block 1: Brand Hero + Version + Updates -->
  <section class="{panelClass} p-6">
    <div class="flex flex-wrap items-center justify-between gap-x-8 gap-y-4">
      <div class="flex min-w-0 items-center gap-4">
        <img src="./nexo-mark.svg" alt="" aria-hidden="true" class="h-12 w-auto shrink-0" />
        <div class="flex min-w-0 flex-col gap-0.5">
          <span class="text-xl leading-tight font-semibold text-(--color-primary)"
            >{t('settings.about.appName')}</span
          >
          <p class="m-0 text-sm text-(--color-text-muted)">{t('settings.about.tagline')}</p>
        </div>
      </div>
      <div class="flex shrink-0 flex-wrap items-center gap-2.5">
        <span
          class="inline-flex items-center rounded-full border border-(--color-edge) bg-(--color-surface-subtle) px-2.5 py-1 text-xs font-medium text-(--color-text-muted)"
        >
          {t('settings.about.channel', { channel: t('settings.about.channelStable') })}
        </span>
        {#if installedVersion}
          <Button
            variant="secondary"
            size="sm"
            class="gap-2 tabular-nums"
            onclick={() => void copyVersion()}
            aria-label={t('settings.about.copyVersion')}
            title={t('settings.about.copyVersion')}
          >
            <span>{t('settings.about.version', { version: installedVersion })}</span>
            {#if versionCopied}
              <Check
                size={14}
                strokeWidth={1.8}
                class="text-(--color-text-muted)"
                aria-hidden="true"
              />
            {:else}
              <Copy
                size={14}
                strokeWidth={1.8}
                class="text-(--color-text-muted)"
                aria-hidden="true"
              />
            {/if}
          </Button>
        {:else if versionFailed}
          <span class="text-xs text-(--color-text-muted)">{t('settings.about.versionUnknown')}</span
          >
        {:else}
          <span class="text-xs text-(--color-text-muted)">{t('settings.about.versionLoading')}</span
          >
        {/if}
        <span class="sr-only" aria-live="polite">
          {versionCopied ? t('settings.about.versionCopied') : ''}
        </span>
      </div>
    </div>

    {#if feedEnabled}
      <div class="mt-5">
        <UpdatesSection {t} {locale} deps={buildDeps} />
      </div>
    {/if}
  </section>

  <!-- Block 2: Support & Community -->
  <div class="grid gap-5 md:grid-cols-2">
    <!-- Left Card: Help & Diagnostics -->
    <section class="{panelClass} flex flex-col gap-4 p-5">
      <div class="flex items-center gap-3">
        <div
          class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-primary)"
          aria-hidden="true"
        >
          <LifeBuoy size={17} strokeWidth={1.8} />
        </div>
        <h2 class="m-0 text-base font-semibold text-(--color-primary)">
          {t('settings.about.help')}
        </h2>
      </div>

      <div class="flex flex-1 flex-col divide-y divide-(--color-edge)">
        <div class="flex flex-col gap-3 pb-4">
          <div class="min-w-0">
            <h3 class="m-0 text-sm font-medium text-(--color-primary)">
              {t('settings.about.reportIssueTitle')}
            </h3>
            <p class="m-0 mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.about.reportIssueBody')}
            </p>
          </div>
          <div>
            <Button onclick={() => void openUrl(ISSUES_URL)} variant="secondary" size="sm">
              {#snippet leadingIcon()}
                <Bug size={14} strokeWidth={1.8} aria-hidden="true" />
              {/snippet}
              {t('settings.about.reportIssue')}
            </Button>
          </div>
        </div>

        <div class="flex flex-col gap-3 pt-4">
          <div class="min-w-0">
            <h3 class="m-0 text-sm font-medium text-(--color-primary)">
              {t('settings.about.diagnostics')}
            </h3>
            <p class="m-0 mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.about.diagnosticsBody')}
            </p>
            <span
              class="mt-2 block text-xs text-(--color-text-muted)"
              role="status"
              aria-live="polite"
            >
              {#if diagnosticsPhase === 'copied'}
                {t('settings.about.diagnosticsCopied')}
              {:else if diagnosticsPhase === 'failed'}
                {t('settings.about.diagnosticsFailed')}
              {/if}
            </span>
          </div>
          <div>
            <Button
              onclick={() => void exportDiagnostics()}
              variant="secondary"
              size="sm"
              disabled={diagnosticsPhase === 'copying'}
              data-testid="about-export-diagnostics"
            >
              {#snippet leadingIcon()}
                {#if diagnosticsPhase === 'copied'}
                  <ClipboardCheck size={14} strokeWidth={1.8} aria-hidden="true" />
                {:else}
                  <Stethoscope size={14} strokeWidth={1.8} aria-hidden="true" />
                {/if}
              {/snippet}
              {diagnosticsPhase === 'copying'
                ? t('settings.about.diagnosticsExporting')
                : t('settings.about.diagnosticsExport')}
            </Button>
          </div>
        </div>
      </div>
    </section>

    <!-- Right Card: Project & Community -->
    <section class="{panelClass} flex flex-col gap-4 p-5">
      <div class="flex items-center gap-3">
        <div
          class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-brand-soft) text-(--color-brand-text)"
          aria-hidden="true"
        >
          <Star size={17} strokeWidth={1.8} />
        </div>
        <h2 class="m-0 text-base font-semibold text-(--color-primary)">
          {t('settings.about.support')}
        </h2>
      </div>

      <div class="flex flex-1 flex-col justify-between divide-y divide-(--color-edge)">
        <div class="flex flex-col gap-3 pb-4">
          <p class="m-0 text-sm leading-relaxed text-(--color-text-muted)">
            {t('settings.about.starBody')}
          </p>
          <div>
            <Button onclick={() => void openUrl(REPOSITORY_URL)} variant="secondary" size="sm">
              {#snippet leadingIcon()}
                <Star size={14} strokeWidth={1.8} aria-hidden="true" />
              {/snippet}
              {t('settings.about.starCta')}
            </Button>
          </div>
        </div>

        <div class="flex flex-wrap items-center justify-between gap-3 pt-4">
          <span class="inline-flex items-center gap-2 text-sm text-(--color-text-muted)">
            <Scale size={15} strokeWidth={1.8} class="shrink-0" aria-hidden="true" />
            <span>
              {t('settings.about.license')}:
              <span class="font-medium text-(--color-primary)">
                {t('settings.about.licenseName')}
              </span>
            </span>
          </span>
          <Button variant="link" size="sm" class="-mr-3" onclick={() => void openUrl(LICENSE_URL)}>
            {t('settings.about.viewLicense')}
          </Button>
        </div>
      </div>
    </section>
  </div>

  <!-- Block 3: Daily Quote & Legal Credits -->
  <div class="space-y-4">
    {#if dailyQuote}
      <DailyQuote quote={dailyQuote} {t} {locale} />
    {/if}

    <div class="{panelClass} overflow-hidden">
      <Button
        variant="ghost"
        size="md"
        fullWidth
        class="justify-between rounded-none px-5 py-3.5 text-left"
        aria-expanded={creditsOpen}
        aria-controls="about-credits-panel"
        data-testid="about-credits-toggle"
        onclick={() => (creditsOpen = !creditsOpen)}
      >
        <span class="flex min-w-0 items-center gap-3">
          <FileText
            size={16}
            strokeWidth={1.8}
            class="shrink-0 text-(--color-text-muted)"
            aria-hidden="true"
          />
          <span class="flex min-w-0 flex-col items-start">
            <span class="text-sm font-semibold text-(--color-primary)">
              {t('settings.about.creditsTitle')}
            </span>
            <span class="text-xs font-normal text-(--color-text-muted)">
              {t('settings.about.creditsDescription')}
            </span>
          </span>
        </span>
        <ChevronDown
          size={16}
          strokeWidth={1.8}
          class="shrink-0 text-(--color-text-muted) transition-transform duration-200 {creditsOpen
            ? 'rotate-180'
            : ''}"
          aria-hidden="true"
        />
      </Button>

      {#if creditsOpen}
        <div
          id="about-credits-panel"
          class="grid gap-4 border-t border-(--color-edge) px-5 py-4 sm:grid-cols-2"
          data-testid="about-credits-panel"
        >
          <p
            class="m-0 text-xs leading-relaxed text-(--color-text-muted)"
            data-testid="about-sounds-credit"
          >
            {t('settings.about.sounds')}
          </p>
          <p
            class="m-0 text-xs leading-relaxed text-(--color-text-muted)"
            data-testid="about-fonts-credit"
          >
            {t('settings.about.fonts')}
          </p>
        </div>
      {/if}
    </div>
  </div>
</section>
