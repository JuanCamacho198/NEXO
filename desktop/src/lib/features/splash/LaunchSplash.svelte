<script lang="ts">
  import { onMount } from 'svelte';
  import { fade } from 'svelte/transition';
  import { get } from 'svelte/store';
  import { i18n } from '$lib/shared/i18n';
  import type { AnimationItem } from 'lottie-web';
  import {
    SPLASH_FADE_MS,
    SPLASH_STATUS_DELAY_MS,
    chooseVariant,
    isAnimationDone,
    isSkipKey,
    isWaitingOnApp,
    markIntroSeen,
    prefersReducedMotion,
    readIntroSeen,
    shouldDismiss,
  } from '$lib/features/splash/launchSplash';
  import { loadSplashAnimationData, loadSplashPlayer } from '$lib/features/splash/splashAnimation';

  interface Props {
    appReady: boolean;
  }

  let { appReady }: Props = $props();

  const variant = chooseVariant(readIntroSeen());
  let container: HTMLDivElement | undefined = $state();
  let animationDone = $state(false);
  let visible = $state(true);
  let showStatus = $state(false);
  const waiting = $derived(isWaitingOnApp({ animationDone, appReady }));
  let animation: AnimationItem | null = null;

  function finish(): void {
    if (animationDone) return;
    animationDone = true;
    if (variant === 'intro') markIntroSeen();
  }

  function showLastFrame(): void {
    if (animation && !isAnimationDone(animation.currentFrame, animation.totalFrames)) {
      animation.goToAndStop(animation.totalFrames - 1, true);
    }
  }

  function skip(): void {
    showLastFrame();
    finish();
  }

  function releaseAnimation(): void {
    animation?.destroy();
    animation = null;
  }

  function handleKeydown(event: KeyboardEvent): void {
    if (!visible || !isSkipKey(event.key)) return;
    event.preventDefault();
    event.stopPropagation();
    skip();
  }

  onMount(() => {
    const reduced = prefersReducedMotion();
    let disposed = false;
    window.addEventListener('keydown', handleKeydown, true);

    void (async () => {
      try {
        if (!container) {
          finish();
          return;
        }
        const [player, animationData] = await Promise.all([
          loadSplashPlayer(),
          loadSplashAnimationData(variant),
        ]);
        if (disposed || !container) return;
        animation = player.loadAnimation({
          container,
          renderer: 'svg',
          loop: false,
          autoplay: !reduced,
          animationData,
          rendererSettings: { preserveAspectRatio: 'xMidYMid meet' },
        });
        animation.addEventListener('complete', finish);
        if (reduced || animationDone) skip();
      } catch {
        if (!disposed) finish();
      }
    })();

    return () => {
      disposed = true;
      window.removeEventListener('keydown', handleKeydown, true);
      releaseAnimation();
    };
  });

  $effect(() => {
    if (!waiting) return;
    const timer = setTimeout(() => (showStatus = true), SPLASH_STATUS_DELAY_MS);
    return () => clearTimeout(timer);
  });

  $effect(() => {
    if (shouldDismiss({ animationDone, appReady })) visible = false;
  });
</script>

{#if visible}
  <!-- Pointerdown, not click: on the drag region Tauri starts a window drag on
       mousedown, which swallows the mouseup a click would need. -->
  <div
    class="fixed inset-0 z-10000 flex flex-col items-center justify-center gap-6 bg-[#1A1512]"
    role="img"
    aria-label="NEXO"
    data-tauri-drag-region
    data-testid="launch-splash"
    onpointerdown={skip}
    out:fade={{ duration: SPLASH_FADE_MS }}
    onoutroend={releaseAnimation}
  >
    <div
      bind:this={container}
      class="pointer-events-none aspect-[1100/560] w-[min(560px,80vw)]"
      class:splash-alive={waiting}
      data-variant={variant}
    ></div>
    <p
      class="splash-status pointer-events-none h-5 text-sm text-[#CDBFB0]"
      class:splash-status-visible={showStatus}
      aria-live="polite"
      data-testid="launch-splash-status"
    >
      {showStatus ? i18n.t(get(i18n.locale), 'splash.preparingLibrary') : ''}
    </p>
  </div>
{/if}

<style>
  .splash-alive {
    animation: splash-breathe 2.4s ease-in-out infinite;
  }

  .splash-status {
    opacity: 0;
    transition: opacity 400ms ease;
  }

  .splash-status-visible {
    opacity: 1;
  }

  @keyframes splash-breathe {
    0%,
    100% {
      transform: scale(1);
      opacity: 1;
    }
    50% {
      transform: scale(1.02);
      opacity: 0.82;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .splash-alive {
      animation: none;
    }

    .splash-status {
      transition: none;
    }
  }
</style>
