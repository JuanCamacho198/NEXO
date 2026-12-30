<script lang="ts">
  import { headingMarker, panelClass } from '$lib/shared/ui/emberStyles';
  import { GoogleLoginButton } from '$lib/features/library';
  import Dropdown from '$lib/shared/ui/navigation/Dropdown.svelte';
  import { Button } from '$lib/shared/ui';
  import SwitchTrack from '$lib/shared/ui/forms/SwitchTrack.svelte';
  import {
    isUiSoundsEnabled,
    playUiSound,
    setUiSoundsEnabled,
    subscribeUiSoundsEnabled,
  } from '$lib/shared/audio/uiSounds';
  import ProfileCard from './ProfileCard.svelte';
  import SettingsNotificationsSection from './SettingsNotificationsSection.svelte';
  import ToursSettingsSection from '$lib/features/tours/ToursSettingsSection.svelte';
  import ConnectedDevices from './ConnectedDevices.svelte';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { settingsState } from '$lib/shared/stores/SettingsDomainState.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { ProfileSessionViewModel } from '../profileSession';
  import type { DeviceViewModel } from '$lib/services/devices';
  import type { createSettingsProfile } from '../useSettingsProfile.svelte';
  import type { createSettingsLocale } from '../useSettingsLocale.svelte';
  import { setTheme, theme } from '$lib/shared/stores/theme';
  import Globe from 'lucide-svelte/icons/globe';
  import Laptop from 'lucide-svelte/icons/laptop';
  import Moon from 'lucide-svelte/icons/moon';
  import Palette from 'lucide-svelte/icons/palette';
  import Sun from 'lucide-svelte/icons/sun';
  import Target from 'lucide-svelte/icons/target';
  import Volume2 from 'lucide-svelte/icons/volume-2';

  type ProfileState = ReturnType<typeof createSettingsProfile>;
  type LocaleState = ReturnType<typeof createSettingsLocale>;

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    // New composable-driven API (preferred)
    profileState?: ProfileState;
    localeState?: LocaleState;
    // Legacy scalars (fallback)
    profile?: ProfileSessionViewModel;
    isProfileLoading?: boolean;
    profileError?: string | null;
    locale?: string;
    localeOptions?: { value: string; label: string }[];
    onLocaleChange?: (value: string) => void;
    isSigningOut?: boolean;
    onSignOut?: () => void;
    devices?: DeviceViewModel[];
    devicesError?: string | null;
    devicesLoading?: boolean;
    onRemoveDevice?: (id: string) => void;
    selectedDailyGoal?: number;
    dailyGoalCards?: {
      value: number;
      labelKey: MessageKey;
      minutesLabel: string;
    }[];
    isSavingDailyGoal?: boolean;
    onSelectDailyGoal?: (value: number) => void;
    onSaveDailyGoal?: () => void;
    settingsUnavailable?: string | null;
    settingsError?: string | null;
  };

  let {
    t,
    profileState,
    localeState,
    profile: legacyProfile,
    isProfileLoading: legacyProfileLoading,
    profileError: legacyProfileError,
    locale: legacyLocale,
    localeOptions: legacyLocaleOptions,
    onLocaleChange: legacyOnLocaleChange,
    isSigningOut: legacySigningOut,
    onSignOut: legacyOnSignOut,
    devices: legacyDevices,
    devicesError: legacyDevicesError,
    devicesLoading: legacyDevicesLoading,
    onRemoveDevice: legacyOnRemoveDevice,
    selectedDailyGoal: legacySelectedGoal,
    dailyGoalCards: legacyCards,
    isSavingDailyGoal: legacySavingGoal,
    onSelectDailyGoal: legacyOnSelectGoal,
    onSaveDailyGoal: legacyOnSaveGoal,
    settingsUnavailable: legacyUnavailable,
    settingsError: legacyError,
  }: Props = $props();

  const profile = $derived(profileState?.profile ?? legacyProfile!);
  const isProfileLoading = $derived(
    profileState?.isProfileLoading ?? legacyProfileLoading ?? false,
  );
  const profileError = $derived(profileState?.profileError ?? legacyProfileError ?? null);
  const locale = $derived((localeState?.locale as string) ?? legacyLocale ?? 'es');
  const localeOptions = $derived(
    legacyLocaleOptions ?? [
      { value: 'es', label: t('settings.languageSpanish') },
      { value: 'en', label: t('settings.languageEnglish') },
    ],
  );
  const isSigningOut = $derived(profileState?.isSigningOut ?? legacySigningOut ?? false);
  const devices = $derived(profileState?.devicesState.devices ?? legacyDevices ?? []);
  const devicesError = $derived(profileState?.devicesState.error ?? legacyDevicesError ?? null);
  const devicesLoading = $derived(
    profileState?.devicesState.isLoading ?? legacyDevicesLoading ?? false,
  );
  const selectedDailyGoal = $derived(profileState?.selectedDailyGoal ?? legacySelectedGoal ?? 20);
  const dailyGoalCards = $derived(profileState?.dailyGoalCards ?? legacyCards ?? []);
  const isSavingDailyGoal = $derived(profileState?.isSavingDailyGoal ?? legacySavingGoal ?? false);
  const settingsUnavailable = $derived(
    localeState?.settingsUnavailable ?? legacyUnavailable ?? null,
  );
  const settingsError = $derived(localeState?.settingsError ?? legacyError ?? null);

  // Daily goal — collapsed row + inline chips. The row always reports the
  // persisted value; the chips highlight the pending selection. Without a
  // session the goal is still editable and is stored on this device, so the
  // control is never disabled; `isDailyGoalLocal` only drives the hint.
  const isDailyGoalLocal = $derived(profileState?.isDailyGoalLocal ?? false);
  const savedDailyGoalMinutes = $derived(settingsState.dailyGoalMinutes);
  let isGoalEditorOpen = $state(false);
  let uiSoundsEnabled = $state(isUiSoundsEnabled());

  $effect(() => {
    uiSoundsEnabled = isUiSoundsEnabled();
    return subscribeUiSoundsEnabled((enabled) => {
      uiSoundsEnabled = enabled;
    });
  });

  function handleToggleUiSounds(): void {
    const next = !uiSoundsEnabled;
    uiSoundsEnabled = next;
    setUiSoundsEnabled(next);
    if (next) playUiSound('tap');
  }

  function handleSelectTheme(next: 'light' | 'dark'): void {
    if ($theme === next) return;
    setTheme(next);
    playUiSound('pill');
  }

  const saveStatusMessage = $derived(
    isSavingDailyGoal
      ? t('settings.saving')
      : profileState?.dailyGoalSaveState === 'success'
        ? t('settings.daily_goal_saved')
        : profileState?.dailyGoalSaveState === 'error'
          ? t('settings.daily_goal_save_error')
          : '',
  );
  const isSaveStatusError = $derived(
    !isSavingDailyGoal && profileState?.dailyGoalSaveState === 'error',
  );

  // The goal trigger is an atom (a component instance cannot take
  // `bind:this` as an element), so focus moves through its forwarded id.
  const GOAL_TRIGGER_ID = 'daily-goal-trigger';
  function focusGoalTrigger(): void {
    document.getElementById(GOAL_TRIGGER_ID)?.focus();
  }

  function handleLocaleChange(value: string): void {
    if (localeState) void localeState.handleLocaleSelect(value);
    else legacyOnLocaleChange?.(value);
  }
  function handleSignOut(): void {
    if (!confirm(t('settings.signOutConfirm'))) return;
    if (profileState) void profileState.handleSignOut();
    else legacyOnSignOut?.();
  }
  function handleRemoveDevice(id: string): void {
    if (profileState) void profileState.devicesState.remove(id, authState.userId!);
    else legacyOnRemoveDevice?.(id);
  }
  function handleSelectDailyGoal(v: number): void {
    if (profileState) profileState.handleSelectDailyGoal(v);
    else legacyOnSelectGoal?.(v);
  }
  function handleSaveDailyGoal(): void {
    if (profileState) void profileState.handleSaveDailyGoal();
    else legacyOnSaveGoal?.();
  }

  function toggleGoalEditor(): void {
    isGoalEditorOpen = !isGoalEditorOpen;
  }

  async function chooseGoal(value: number): Promise<void> {
    playUiSound('pill');
    // Collapse first so focus is never lost with the removed chips.
    isGoalEditorOpen = false;
    focusGoalTrigger();
    if (profileState) {
      await profileState.applyDailyGoal(value);
    } else {
      handleSelectDailyGoal(value);
      handleSaveDailyGoal();
    }
  }

  function handleGoalOptionsKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      event.preventDefault();
      isGoalEditorOpen = false;
      focusGoalTrigger();
    }
  }
</script>

<div
  role="tabpanel"
  id="tabpanel-cuenta"
  aria-labelledby="tab-cuenta"
  class="relative flex flex-1 flex-col overflow-y-auto px-8 pt-4 pb-12"
>
  <section class="w-full max-w-5xl space-y-6">
    <header class="flex flex-col gap-1">
      <div class="flex items-center gap-3">
        <div class="h-7 {headingMarker}" aria-hidden="true"></div>
        <h1 class="m-0 text-[1.75rem] font-bold tracking-[-0.02em] text-(--color-primary)">
          {t('settings.tab.account')}
        </h1>
      </div>
      <p class="text-sm text-(--color-text-muted)">{t('settings.account.subtitle')}</p>
    </header>

    <!-- Block 1: Profile & Connected Devices -->
    <section class="{panelClass} p-6" aria-labelledby="account-auth-heading">
      <div class="mb-4">
        <h2 id="account-auth-heading" class="m-0 text-base font-semibold text-(--color-primary)">
          {t('settings.authentication')}
        </h2>
        {#if !authState.isAuthenticated}
          <p class="mt-1 mb-0 text-sm leading-relaxed text-(--color-text-muted)">
            {t('settings.authDescription')}
          </p>
        {/if}
      </div>

      <ProfileCard {profile} {isProfileLoading} {profileError} {t}>
        {#snippet actions()}
          {#if authState.isAuthenticated}
            <Button
              variant="danger-outline"
              size="md"
              disabled={isSigningOut}
              onclick={handleSignOut}
            >
              {isSigningOut ? t('welcome.signingOut') : t('welcome.signOut')}
            </Button>
          {/if}
        {/snippet}
      </ProfileCard>

      <!-- Stays mounted when signed in: it owns the "signed in" toast. Its own
        status box is off here because the account row already says it. -->
      <div class="max-w-sm {authState.isAuthenticated ? '' : 'mt-5'}">
        <GoogleLoginButton {t} showSignedInStatus={false} />
      </div>

      {#if settingsUnavailable}
        <p
          class="mt-3 mb-0 rounded border border-(--color-warning)/40 bg-(--color-warning)/10 px-2.5 py-1.5 text-xs text-(--color-primary)"
        >
          {settingsUnavailable}
        </p>
      {/if}
      {#if settingsError}
        <p
          class="mt-3 mb-0 rounded border border-(--color-error)/40 bg-(--color-error-soft) px-2.5 py-1.5 text-xs text-(--color-primary)"
        >
          {settingsError}
        </p>
      {/if}

      {#if authState.isAuthenticated && authState.userId}
        <div class="mt-6 space-y-3 border-t border-(--color-edge) pt-5">
          <div class="flex items-center gap-2">
            <Laptop
              size={15}
              strokeWidth={1.8}
              class="shrink-0 text-(--color-text-muted)"
              aria-hidden="true"
            />
            <h3 class="m-0 text-sm font-semibold text-(--color-primary)">
              {t('settings.connectedDevices.title')}
            </h3>
          </div>
          <ConnectedDevices
            {devices}
            error={devicesError}
            isLoading={devicesLoading}
            onremove={handleRemoveDevice}
            {t}
          />
        </div>
      {/if}
    </section>

    <!-- Block 2: Preferences & Reading Habit -->
    <div class="grid gap-5 md:grid-cols-2">
      <!-- Left Card: Appearance & Language -->
      <section class="{panelClass} flex flex-col gap-5 p-5">
        <div class="flex items-start gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-surface-subtle) text-(--color-primary)"
            aria-hidden="true"
          >
            <Palette size={17} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="m-0 text-base font-semibold text-(--color-primary)">
              {t('settings.account.preferencesTitle')}
            </h2>
            <p class="mt-1 mb-0 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.account.preferencesDescription')}
            </p>
          </div>
        </div>

        <div class="space-y-2">
          <span class="flex items-center gap-2 text-sm font-medium text-(--color-primary)">
            <Globe
              size={15}
              strokeWidth={1.8}
              class="shrink-0 text-(--color-text-muted)"
              aria-hidden="true"
            />
            {t('settings.language')}
          </span>
          <Dropdown
            options={localeOptions}
            value={locale}
            class="w-full"
            onchange={({ value }) => handleLocaleChange(value)}
          />
        </div>

        <div class="space-y-2 border-t border-(--color-edge) pt-4">
          <span class="flex items-center gap-2 text-sm font-medium text-(--color-primary)">
            <Sun
              size={15}
              strokeWidth={1.8}
              class="shrink-0 text-(--color-text-muted)"
              aria-hidden="true"
            />
            {t('settings.theme')}
          </span>
          <!-- Segmented pair in the same track as the settings tabs: the active
               side takes the ember wash and outline. Selection is also in
               `aria-pressed`. -->
          <div
            class="flex w-fit gap-1 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) p-1"
            role="group"
            aria-label={t('settings.theme')}
          >
            <Button
              variant="tab"
              selected={$theme === 'light'}
              aria-pressed={$theme === 'light'}
              onclick={() => handleSelectTheme('light')}
            >
              <Sun size={15} strokeWidth={1.8} aria-hidden="true" />
              <span class="ml-2">{t('settings.theme.light')}</span>
            </Button>
            <Button
              variant="tab"
              selected={$theme === 'dark'}
              aria-pressed={$theme === 'dark'}
              onclick={() => handleSelectTheme('dark')}
            >
              <Moon size={15} strokeWidth={1.8} aria-hidden="true" />
              <span class="ml-2">{t('settings.theme.dark')}</span>
            </Button>
          </div>
        </div>

        <div class="border-t border-(--color-edge) pt-4">
          <Button
            variant="ghost"
            size="md"
            role="switch"
            aria-checked={uiSoundsEnabled}
            data-testid="ui-sounds-switch"
            class="-mx-4 w-[calc(100%+2rem)] gap-4"
            onclick={handleToggleUiSounds}
          >
            <span
              class="flex min-w-0 flex-1 flex-col items-start gap-0.5 text-left whitespace-normal"
            >
              <span class="flex items-center gap-2 text-(--color-primary)">
                <Volume2
                  size={15}
                  strokeWidth={1.8}
                  class="shrink-0 text-(--color-text-muted)"
                  aria-hidden="true"
                />
                {t('settings.uiSounds')}
              </span>
              <span class="text-xs font-normal text-(--color-text-muted)">
                {t('settings.uiSoundsDescription')}
              </span>
            </span>
            <SwitchTrack checked={uiSoundsEnabled} />
          </Button>
        </div>
      </section>

      <!-- Right Card: Reading Habit (Daily Goal + Reminders) -->
      <section class="{panelClass} flex flex-col gap-4 p-5">
        <div class="flex items-start gap-3">
          <div
            class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-brand-soft) text-(--color-brand-text)"
            aria-hidden="true"
          >
            <Target size={17} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="m-0 text-base font-semibold text-(--color-primary)">
              {t('settings.account.habitTitle')}
            </h2>
            <p class="mt-1 mb-0 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.account.habitDescription')}
            </p>
          </div>
        </div>

        <!-- Daily goal sub-block: h3 heading is preserved for heading-order tests. -->
        <div
          class="rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) p-4"
          aria-label={t('settings.daily_goal_label')}
        >
          <div class="flex items-center justify-between gap-3">
            <h3
              class="m-0 flex min-w-0 flex-wrap items-center gap-2 text-base font-semibold text-(--color-primary)"
            >
              <span>{t('settings.daily_goal_label')}</span>
              <span
                class="inline-flex items-center rounded-full bg-(--color-brand-soft) px-2.5 py-0.5 text-xs font-medium text-(--color-brand-text) tabular-nums"
              >
                {savedDailyGoalMinutes} min
              </span>
            </h3>
            <Button
              variant="secondary"
              size="sm"
              id={GOAL_TRIGGER_ID}
              aria-expanded={isGoalEditorOpen}
              aria-controls="daily-goal-options"
              onclick={toggleGoalEditor}
            >
              {isGoalEditorOpen ? t('settings.daily_goal_close') : t('settings.daily_goal_change')}
            </Button>
          </div>

          {#if isDailyGoalLocal}
            <p class="mt-1.5 mb-0 text-xs text-(--color-text-muted)">
              {t('settings.daily_goal_local_hint')}
            </p>
          {/if}

          {#if isGoalEditorOpen}
            <!-- svelte-ignore a11y_no_noninteractive_element_interactions -->
            <div
              id="daily-goal-options"
              class="mt-3.5 flex flex-wrap gap-2"
              role="group"
              aria-label={t('settings.daily_goal_label')}
              onkeydown={handleGoalOptionsKeydown}
            >
              {#each dailyGoalCards as card}
                <Button
                  variant={selectedDailyGoal === card.value ? 'accent' : 'secondary'}
                  size="sm"
                  aria-pressed={selectedDailyGoal === card.value}
                  onclick={() => void chooseGoal(card.value)}
                >
                  {t(card.labelKey)}
                  <span> · {card.minutesLabel}</span>
                </Button>
              {/each}
            </div>
          {/if}

          <p
            role="status"
            aria-live="polite"
            class="m-0 text-xs {saveStatusMessage ? 'mt-3' : 'sr-only'}"
            class:text-(--color-error)={isSaveStatusError}
            class:text-(--color-text-muted)={!isSaveStatusError}
          >
            {saveStatusMessage}
          </p>
        </div>

        <!-- Reminders live alongside the daily goal inside the reading habit card. -->
        <SettingsNotificationsSection {t} />
      </section>
    </div>

    <!-- Block 3: Interactive Guides (compact unobtrusive footer) -->
    <div class="pt-1">
      <ToursSettingsSection {t} />
    </div>
  </section>
</div>
