<script lang="ts">
  import type { AppRoute } from '$lib/shared/stores/HomeState';
  import type { NavItem } from '$lib/shared/stores/NavigationState.svelte';
  import type { MessageKey } from '../../i18n';
  import ThemeToggle from '$lib/shared/ui/navigation/ThemeToggle.svelte';
  import StatusChip from '$lib/shared/ui/forms/StatusChip.svelte';
  import NotificationCenter from '$lib/shared/ui/feedback/NotificationCenter.svelte';
  import NotificationArrivalAnnouncer from '$lib/shared/ui/feedback/NotificationArrivalAnnouncer.svelte';
  import TorrentTransfersDrawer from '$lib/features/addons/components/TorrentTransfersDrawer.svelte';
  import { notificationCenter, markAllRead } from '$lib/shared/stores/notificationCenter.svelte';
  import { torrentTransfersStore } from '$lib/shared/services/addons/torrentTransfersStore.svelte';
  import { Tooltip } from 'bits-ui';
  import Bell from 'lucide-svelte/icons/bell';
  import Download from 'lucide-svelte/icons/download';
  import ChevronRight from 'lucide-svelte/icons/chevron-right';
  import PanelLeftClose from 'lucide-svelte/icons/panel-left-close';
  import PanelLeftOpen from 'lucide-svelte/icons/panel-left-open';
  import Moon from 'lucide-svelte/icons/moon';
  import Sun from 'lucide-svelte/icons/sun';
  import { theme, toggleTheme } from '$lib/shared/stores/theme';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import {
    profileSessionFromAuthState,
    getProfileInitials,
  } from '$lib/features/settings/profileSession';

  type Props = {
    activeRoute: AppRoute;
    navItems: NavItem[];
    dataNavItems?: NavItem[];
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onNavigateSettings?: () => void;
  };

  let { activeRoute, navItems, dataNavItems = [], t, onNavigateSettings }: Props = $props();

  let collapsed = $state(false);

  let notificationOpen = $state(false);
  let transfersOpen = $state(false);

  $effect(() => {
    void torrentTransfersStore.init();
    return () => torrentTransfersStore.dispose();
  });

  /**
   * Collapsing the rail used to remove every label in the first frame while the
   * width still animated over 350ms, so the text popped against a moving edge.
   * The labels and wordmark stay mounted and fade with opacity, using the CSS
   * token timing (a Svelte transition cannot read `--ease-smooth`). The global
   * `prefers-reduced-motion` block zeroes the transition.
   *
   * The collapse is an IN-FLOW box (`max-w-0` + `overflow-hidden` + `opacity-0`),
   * never `position: absolute`. An absolutely positioned label paints over the
   * expand button and swallows the click, and inside a `relative` button its
   * content widens the button's scrollWidth until the rail grows a horizontal
   * scrollbar. A zero-width clipped box stays in flow, so it can neither overlay
   * a control nor widen its parent; `max-w-full` restores the natural width.
   */
  const labelFadeClass =
    'overflow-hidden whitespace-nowrap transition-[max-width,opacity] duration-(--duration-fast) ease-(--ease-smooth)';

  const focusRing =
    'focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent-nav-bar)';

  // The rail toggle: a quiet round control on the edge token, like the hero's
  // carousel arrows, that takes the ember on hover.
  const toggleClass = `flex shrink-0 items-center justify-center rounded-full border border-(--color-edge) text-(--color-text-muted) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) ${focusRing}`;

  let profile = $derived(profileSessionFromAuthState());

  // The lockup's wordmark is cream (#FFF6EC); the light export recolours only
  // the wordmark to the brand navy so it reads on a white rail.
  let wordmarkSrc = $derived(
    $theme === 'light' ? './nexo-logo-horizontal-light.svg' : './nexo-logo-horizontal-dark.svg',
  );

  /**
   * Intent groups, in the order the navigation model already returns them
   * (home, library, discover, addons, stats, highlights, settings). Grouping
   * inserts restrained separators only; it never reorders destinations.
   */
  const groupOf = (id: AppRoute): 'reading' | 'tools' | 'system' =>
    id === 'home' || id === 'library' ? 'reading' : id === 'settings' ? 'system' : 'tools';

  const handleUserBlockKeydown = (event: KeyboardEvent): void => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      onNavigateSettings?.();
    }
  };

  const openNotificationCenter = (): void => {
    notificationOpen = true;
    markAllRead();
  };

  /**
   * The badge caps the count at "9+" to stay legible in a 16px dot. WCAG 2.5.3
   * requires the accessible name to CONTAIN the visible label text, so the two
   * cannot drift: both the badge and the aria-label read this one string. The
   * full count is named alongside it for a screen reader.
   */
  const unreadBadgeText = $derived(
    notificationCenter.unreadCount > 9 ? '9+' : String(notificationCenter.unreadCount),
  );

  const torrentBadgeCount = $derived(torrentTransfersStore.badgeCount);
  const torrentBadgeText = $derived(torrentBadgeCount > 9 ? '9+' : String(torrentBadgeCount));
  const showTorrentTransfersButton = $derived(
    torrentTransfersStore.transfers.length > 0 || torrentBadgeCount > 0,
  );
</script>

{#snippet navButton(item: NavItem)}
  {@const ItemIcon = item.icon}
  {@const isActive = activeRoute === item.id}
  <Tooltip.Root>
    <Tooltip.Trigger
      class={`group/nav relative flex w-full items-center rounded-full text-[15px] font-medium transition-[background-color,color,transform] duration-(--duration-fast) ease-(--ease-out) active:scale-[0.97] ${focusRing} ${
        collapsed ? 'justify-center p-1' : 'gap-3 py-1 pr-3 pl-1'
      } ${
        isActive
          ? 'bg-linear-to-r from-(--color-accent-nav-bg) to-(--color-accent-nav-bg-end) text-(--color-accent-nav-fg)'
          : 'text-(--color-secondary) hover:bg-(--color-surface-subtle) hover:text-(--color-primary)'
      }`}
      aria-label={item.badgeKey
        ? `${t(item.messageKey)} (${t(item.badgeKey)})`
        : t(item.messageKey)}
      aria-current={isActive ? 'page' : undefined}
      data-tour="nav-{item.id}"
      onclick={() => {
        if (!isActive) playUiSound('tap');
        item.action();
      }}
    >
      <span
        class={`relative flex size-9 shrink-0 items-center justify-center rounded-full transition-[background-color,color,box-shadow,transform] duration-(--duration-fast) ease-(--ease-out) ${
          isActive
            ? 'nav-icon-pop bg-linear-to-br from-(--color-brand) to-(--color-brand-end) text-(--color-brand-mark-ink) shadow-[0_6px_16px_-6px_var(--color-brand-glow)]'
            : 'text-(--color-text-muted) group-hover/nav:text-(--color-primary)'
        }`}
      >
        <ItemIcon size={20} strokeWidth={1.8} aria-hidden="true" />
        {#if item.badgeKey && collapsed}
          <!--
            Collapsed there is no room to spell the status out, so the same
            signal reduces to a dot. It reuses the notification badge's
            geometry (bottom-right of the glyph) so the rail keeps one language
            for "there is something here".
          -->
          <StatusChip dot tone="danger" class="absolute right-1 bottom-1" />
        {/if}
      </span>
      <span
        class={labelFadeClass}
        class:max-w-0={collapsed}
        class:opacity-0={collapsed}
        class:max-w-full={!collapsed}
        class:opacity-100={!collapsed}
        aria-hidden={collapsed ? 'true' : undefined}
      >
        {t(item.messageKey)}
      </span>
      {#if item.badgeKey}
        <!--
          The chip sits outside the collapsing label box: inside it, its width
          would feed the 350ms max-width animation and the chip would visibly
          squeeze before disappearing. It stays mounted and fades on its own,
          matching how the labels collapse.
        -->
        <span
          class="transition-[max-width,opacity] duration-(--duration-fast) ease-(--ease-smooth) overflow-hidden whitespace-nowrap"
          class:max-w-0={collapsed}
          class:opacity-0={collapsed}
          class:max-w-full={!collapsed}
          class:opacity-100={!collapsed}
          aria-hidden={collapsed ? 'true' : undefined}
        >
          <StatusChip text={t(item.badgeKey)} tone="neutral" />
        </span>
      {/if}
    </Tooltip.Trigger>
    <!--
      The label is already visible while expanded, so the tooltip would only
      duplicate it. It is mounted only in the icon rail, where it carries the
      destination name; `aria-label` on the trigger covers both states.
    -->
    {#if collapsed}
      <Tooltip.Portal>
        <Tooltip.Content
          role="tooltip"
          side="right"
          sideOffset={10}
          class="z-50 whitespace-nowrap rounded-(--radius-sm) border border-(--color-edge) bg-(--color-elevated) px-2.5 py-1.5 text-xs font-medium text-(--color-primary) shadow-[0_8px_24px_-8px_rgba(0,0,0,0.5)]"
        >
          {item.badgeKey ? `${t(item.messageKey)} (${t(item.badgeKey)})` : t(item.messageKey)}
        </Tooltip.Content>
      </Tooltip.Portal>
    {/if}
  </Tooltip.Root>
{/snippet}

{#snippet divider()}
  <div class="mx-3 my-2.5 h-px bg-(--color-edge)" aria-hidden="true"></div>
{/snippet}

<!--
  The rail runs the full window height. The custom titlebar floats over its top
  band as a drag region (and hosts the macOS traffic lights there), so the
  header starts below that band.
-->
<aside
  class="sticky top-0 flex h-full shrink-0 flex-col overflow-hidden border-r border-(--color-edge) bg-linear-to-b from-(--color-sidebar-bg) to-(--color-sidebar-bg-end) transition-[width] duration-(--duration-slow) ease-(--ease-smooth) max-lg:hidden"
  class:w-68={!collapsed}
  class:w-18={collapsed}
>
  <div
    class="flex items-center pt-11 pb-6 {collapsed ? 'flex-col justify-center px-3' : 'pr-3 pl-6'}"
  >
    <span
      class="shrink-0 overflow-hidden transition-[max-width,opacity] duration-(--duration-fast) ease-(--ease-smooth)"
      class:max-w-0={collapsed}
      class:max-h-0={collapsed}
      class:opacity-0={collapsed}
      class:max-w-full={!collapsed}
      class:opacity-100={!collapsed}
      aria-hidden={collapsed ? 'true' : undefined}
    >
      <img src={wordmarkSrc} alt="NEXO" class="h-10 w-auto shrink-0" />
    </span>
    {#if collapsed}
      <!-- The rail keeps the brand in one control: the ribbon mark (without
        its tile) is the expand button, and hover or focus reveals the panel
        glyph so the action is never a guess. -->
      <button
        type="button"
        onclick={() => (collapsed = !collapsed)}
        class="group grid size-11 shrink-0 place-items-center rounded-(--radius-md) transition-colors hover:bg-(--color-surface-hover) {focusRing}"
        aria-label={t('sidebar.expand')}
        title={t('sidebar.expand')}
      >
        <img
          src="./nexo-mark.svg"
          alt=""
          class="col-start-1 row-start-1 h-9 w-auto transition-opacity duration-(--duration-fast) group-hover:opacity-0 group-focus-visible:opacity-0"
          aria-hidden="true"
        />
        <PanelLeftOpen
          size={20}
          strokeWidth={1.75}
          class="col-start-1 row-start-1 text-(--color-brand-text) opacity-0 transition-opacity duration-(--duration-fast) group-hover:opacity-100 group-focus-visible:opacity-100"
          aria-hidden="true"
        />
      </button>
    {:else}
      <button
        type="button"
        onclick={() => (collapsed = !collapsed)}
        class="{toggleClass} ml-auto size-9"
        aria-label={t('sidebar.collapse')}
        title={t('sidebar.collapse')}
      >
        <PanelLeftClose size={18} strokeWidth={1.75} aria-hidden="true" />
      </button>
    {/if}
  </div>

  <nav class="scrollbar-hidden flex min-h-0 flex-1 flex-col gap-1 overflow-y-auto px-3 py-1">
    <Tooltip.Provider delayDuration={0} skipDelayDuration={0}>
      {#each navItems as item, index (item.id)}
        {#if index > 0 && groupOf(navItems[index - 1].id) !== groupOf(item.id)}
          {@render divider()}
        {/if}
        {@render navButton(item)}
      {/each}

      {#if dataNavItems.length > 0}
        {@render divider()}
        {#each dataNavItems as item (item.id)}
          {@render navButton(item)}
        {/each}
      {/if}
    </Tooltip.Provider>
  </nav>

  <div class="flex flex-col gap-2 p-3 pb-4">
    {#if collapsed}
      <button
        type="button"
        onclick={toggleTheme}
        class="mx-auto flex size-10 shrink-0 items-center justify-center rounded-full border border-(--color-edge) bg-(--color-sidebar-card) text-(--color-text-muted) transition-colors hover:border-(--color-edge-strong) hover:text-(--color-primary) {focusRing}"
        aria-label={$theme === 'dark' ? t('theme.switchToLight') : t('theme.switchToDark')}
      >
        {#if $theme === 'dark'}
          <Moon size={16} aria-hidden="true" />
        {:else}
          <Sun size={16} aria-hidden="true" />
        {/if}
      </button>
    {:else}
      <ThemeToggle {t} />
    {/if}

    {#if showTorrentTransfersButton}
      <button
        type="button"
        onclick={() => (transfersOpen = true)}
        data-testid="sidebar-torrent-transfers-button"
        class="relative flex w-full items-center rounded-(--radius-lg) py-2.5 text-sm font-medium text-(--color-secondary) transition-colors hover:bg-(--color-surface-subtle) hover:text-(--color-primary) {focusRing}"
        class:justify-center={collapsed}
        class:gap-3={!collapsed}
        class:px-3.5={!collapsed}
        aria-label={torrentBadgeCount > 0
          ? t('addons.torrentTransfers.drawer.badge', {
              badge: torrentBadgeText,
              count: torrentTransfersStore.transfers.length,
            })
          : t('addons.torrentTransfers.drawer.label')}
      >
        <span class="relative shrink-0 text-(--color-text-muted)">
          <Download size={18} strokeWidth={1.8} aria-hidden="true" />
          {#if torrentBadgeCount > 0 && collapsed}
            <span
              class="absolute -top-1.5 -right-1.5 flex min-h-4 min-w-4 items-center justify-center rounded-full bg-(--color-accent) px-1 text-[10px] font-bold text-(--color-background)"
              aria-hidden="true"
            >
              {torrentBadgeText}
            </span>
          {/if}
        </span>
        <span
          class={labelFadeClass}
          class:max-w-0={collapsed}
          class:opacity-0={collapsed}
          class:max-w-full={!collapsed}
          class:opacity-100={!collapsed}
          aria-hidden={collapsed ? 'true' : undefined}
        >
          {t('addons.torrentTransfers.drawer.title')}
        </span>
        {#if torrentBadgeCount > 0 && !collapsed}
          <span
            class="ml-auto flex min-h-5 min-w-5 items-center justify-center rounded-full bg-(--color-accent) px-1.5 text-[11px] font-bold tabular-nums text-(--color-background)"
            aria-hidden="true"
          >
            {torrentBadgeText}
          </span>
        {/if}
      </button>
    {/if}

    <button
      type="button"
      onclick={openNotificationCenter}
      class="relative flex w-full items-center rounded-(--radius-lg) py-2.5 text-sm font-medium text-(--color-secondary) transition-colors hover:bg-(--color-surface-subtle) hover:text-(--color-primary) {focusRing}"
      class:justify-center={collapsed}
      class:gap-3={!collapsed}
      class:px-3.5={!collapsed}
      aria-label={notificationCenter.unreadCount > 0
        ? t('notifications.bell.unreadBadge', {
            badge: unreadBadgeText,
            count: notificationCenter.unreadCount,
          })
        : t('notifications.bell.label')}
    >
      <span class="relative shrink-0 text-(--color-text-muted)">
        <Bell size={18} strokeWidth={1.8} aria-hidden="true" />
        {#if notificationCenter.unreadCount > 0 && collapsed}
          <span
            class="absolute -top-1.5 -right-1.5 flex min-h-4 min-w-4 items-center justify-center rounded-full bg-(--color-error) px-1 text-[10px] font-bold text-(--color-background)"
            aria-hidden="true"
          >
            {unreadBadgeText}
          </span>
        {/if}
      </span>
      <span
        class={labelFadeClass}
        class:max-w-0={collapsed}
        class:opacity-0={collapsed}
        class:max-w-full={!collapsed}
        class:opacity-100={!collapsed}
        aria-hidden={collapsed ? 'true' : undefined}
      >
        {t('notifications.center.title')}
      </span>
      {#if notificationCenter.unreadCount > 0 && !collapsed}
        <span
          class="ml-auto flex min-h-5 min-w-5 items-center justify-center rounded-full bg-(--color-error) px-1.5 text-[11px] font-bold tabular-nums text-(--color-background)"
          aria-hidden="true"
        >
          {unreadBadgeText}
        </span>
      {/if}
    </button>

    <div
      class="relative flex w-full cursor-pointer items-center rounded-(--radius-lg) border transition-colors {focusRing} {collapsed
        ? 'border-transparent p-1 hover:bg-(--color-surface-subtle)'
        : 'border-(--color-edge) bg-(--color-sidebar-card) p-2.5 hover:border-(--color-edge-strong)'}"
      class:justify-center={collapsed}
      class:gap-3={!collapsed}
      role="button"
      tabindex="0"
      aria-label={`${getProfileInitials(profile.name)} ${profile.name} · ${profile.email}`}
      onclick={onNavigateSettings}
      onkeydown={handleUserBlockKeydown}
    >
      {#if authState.isAuthenticated && profile.avatarUrl}
        <img
          src={profile.avatarUrl}
          alt=""
          class="size-10 shrink-0 rounded-full object-cover ring-1 ring-(--color-edge-strong)"
          aria-hidden="true"
        />
      {:else}
        <div
          class="flex size-10 shrink-0 items-center justify-center rounded-full bg-linear-to-br from-(--color-brand-start) to-(--color-brand) text-xs font-bold text-(--color-brand-on)"
          aria-hidden="true"
        >
          {getProfileInitials(profile.name)}
        </div>
      {/if}
      <!-- Name over email; the hidden middle dot keeps the visible text a
        verbatim substring of the accessible name (WCAG 2.5.3). -->
      <p
        class="flex min-w-0 flex-1 flex-col {labelFadeClass}"
        class:max-w-0={collapsed}
        class:opacity-0={collapsed}
        class:max-w-full={!collapsed}
        class:opacity-100={!collapsed}
        aria-hidden={collapsed ? 'true' : undefined}
      >
        <span class="truncate text-sm font-semibold text-(--color-primary)">{profile.name}</span>
        <span class="truncate text-xs text-(--color-text-muted)"
          ><span class="sr-only">{'· '}</span>{profile.email}</span
        >
      </p>
      {#if !collapsed}
        <ChevronRight size={16} class="shrink-0 text-(--color-text-muted)" aria-hidden="true" />
      {/if}
    </div>
  </div>
</aside>

<NotificationArrivalAnnouncer {t} />
<NotificationCenter bind:open={notificationOpen} {t} />
<TorrentTransfersDrawer bind:open={transfersOpen} {t} />

<style>
  .nav-icon-pop {
    animation: sidebar-nav-icon-pop 220ms var(--ease-bounce);
  }

  @keyframes sidebar-nav-icon-pop {
    0% {
      transform: scale(0.88);
    }
    55% {
      transform: scale(1.08);
    }
    100% {
      transform: scale(1);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .nav-icon-pop {
      animation: none;
    }
  }
</style>
