<script lang="ts">
  import './welcome.css';
  import { onDestroy, tick } from 'svelte';
  import { prefersReducedMotion } from 'svelte/motion';
  import { fly } from 'svelte/transition';
  import ArrowLeft from 'lucide-svelte/icons/arrow-left';
  import type { MessageKey } from '$lib/shared/i18n';
  import { abandonPasswordReset } from '$lib/shared/services/EmailAuthService';
  import { authState, setLocalUser } from '$lib/shared/stores/AuthState.svelte';
  import { savePersistedAuth, type LocalUserProfile } from '$lib/shared/stores/authPersistence';
  import { navigationState } from '$lib/shared/stores/NavigationDomainState.svelte';
  import { passwordRecovery } from '$lib/shared/stores/PasswordRecoveryState.svelte';
  import EmailAuthPanel, { type EmailView } from './components/EmailAuthPanel.svelte';
  import LocalUserForm from './components/LocalUserForm.svelte';
  import WelcomeArtwork from './components/WelcomeArtwork.svelte';
  import WelcomeMain from './components/WelcomeMain.svelte';
  import WelcomePitch from './components/WelcomePitch.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { t }: Props = $props();

  type View = 'main' | 'local' | EmailView;

  const DEV_PROFILE = { name: 'Dev', email: 'dev@local' };

  /**
   * Dev escape hatch: in `import.meta.env.DEV`, the "Continuar en local"
   * action immediately seeds a mock local user and routes home. The
   * form is skipped — keeps dev iteration fast.
   */
  const isDev = import.meta.env.DEV;

  let root: HTMLDivElement | undefined = $state();
  let card: HTMLDivElement | undefined = $state();
  let viewHeight = $state(0);
  let chosen = $state<View>('main');
  let email = $state('');
  let busy = $state(false);
  let isCreatingLocal = $state(false);
  let localFormError = $state<string | null>(null);

  // The reset link lands outside this screen, so once it does it decides.
  const view = $derived<View>(
    passwordRecovery.stage === 'choosePassword'
      ? 'newPassword'
      : passwordRecovery.stage === 'linkFailed'
        ? 'reset'
        : chosen,
  );

  function show(next: View): void {
    if (next !== 'checkEmail') void abandonPasswordReset();
    localFormError = null;
    chosen = next;
  }

  function goBack(): void {
    if (busy || isCreatingLocal) return;
    show(view === 'reset' || view === 'checkEmail' || view === 'newPassword' ? 'signIn' : 'main');
  }

  function handleKeydown(event: KeyboardEvent): void {
    if (event.key !== 'Escape' || event.defaultPrevented || view === 'main') return;
    event.preventDefault();
    goBack();
  }

  let shownView: View = 'main';
  $effect(() => {
    if (view === shownView) return;
    shownView = view;
    void tick().then(() => {
      const target = card?.querySelector<HTMLElement>('[data-focus-first]') ?? card;
      target?.focus({ preventScroll: true });
      if (card) card.scrollTop = 0;
    });
  });

  async function enterLocally(name: string, address: string | null): Promise<void> {
    if (isCreatingLocal) return;
    isCreatingLocal = true;
    try {
      const profile: LocalUserProfile = { name, email: address, avatarUrl: null, localOnly: true };
      setLocalUser(profile);
      await savePersistedAuth({ kind: 'local', profile });
      navigationState.navigateToHome();
    } finally {
      isCreatingLocal = false;
    }
  }

  function handleLocal(): void {
    if (isDev) void enterLocally(DEV_PROFILE.name, DEV_PROFILE.email);
    else show('local');
  }

  function handleLocalSubmit(name: string, address: string | null): void {
    const trimmed = name.trim();
    if (!trimmed) {
      localFormError = t('welcome.localNameRequired');
      return;
    }
    void enterLocally(trimmed, address);
  }

  // ─── Supabase auth → navigate home ───
  // The Supabase session is already persisted by TauriStorage adapter
  // (supabase-session.json in appDataDir). When a real login completes and
  // authState.isAuthenticated becomes true, navigate to home. The DA-3
  // anonymous fallback session is NOT a login — it must not skip the gate.
  $effect(() => {
    if (authState.isAuthenticated && authState.accessToken) {
      navigationState.navigateToHome();
    }
  });

  // A link nobody is waiting for must not turn a local profile into an account.
  onDestroy(() => {
    if (passwordRecovery.stage === 'waiting') void abandonPasswordReset();
  });
</script>

<svelte:window onkeydown={handleKeydown} />

<div bind:this={root} class="welcome relative flex h-full w-full overflow-hidden">
  <WelcomeArtwork host={root} />
  <main
    id="main-content"
    tabindex="-1"
    class="welcome-shell relative mx-auto grid min-h-0 flex-1 items-center overflow-x-hidden overflow-y-auto pt-11 pb-5 outline-none max-[899px]:content-center min-[900px]:grid-rows-[minmax(0,1fr)] min-[900px]:overflow-hidden"
  >
    <WelcomePitch {t} />

    <!-- The height chain is unchanged: section max-h-full → card max-h-full
         overflow-y-auto, so the card becomes the sole scroll container on short
         windows. -->
    <section
      class="relative flex max-h-full min-h-0 min-w-0 flex-col"
      aria-label={t('welcome.signInAria')}
    >
      <div
        bind:this={card}
        data-testid="welcome-login-card"
        data-welcome-solid
        tabindex="-1"
        class="welcome-card relative max-h-full w-full overflow-y-auto outline-none"
      >
        <div class="welcome-card-body" style:height={viewHeight ? `${viewHeight}px` : undefined}>
          {#key view}
            <div
              bind:offsetHeight={viewHeight}
              class="welcome-view flex flex-col"
              in:fly={{ y: 10, duration: prefersReducedMotion.current ? 0 : 240 }}
            >
              {#if view !== 'main'}
                <button
                  type="button"
                  class="welcome-back welcome-quiet flex cursor-pointer items-center justify-center"
                  aria-label={t('welcome.back')}
                  title={t('welcome.back')}
                  disabled={busy || isCreatingLocal}
                  onclick={goBack}
                >
                  <ArrowLeft class="size-5" strokeWidth={1.8} aria-hidden="true" />
                </button>
              {/if}
              {#if view === 'main'}
                <WelcomeMain
                  {t}
                  {isDev}
                  {isCreatingLocal}
                  onEmail={() => show('signIn')}
                  onRegister={() => show('register')}
                  onLocal={handleLocal}
                />
              {:else if view === 'local'}
                <LocalUserForm
                  {t}
                  error={localFormError}
                  isSubmitting={isCreatingLocal}
                  onSubmit={handleLocalSubmit}
                />
              {:else}
                <EmailAuthPanel {t} {view} bind:email bind:busy onView={show} />
              {/if}
            </div>
          {/key}
        </div>
      </div>
    </section>
  </main>
</div>
