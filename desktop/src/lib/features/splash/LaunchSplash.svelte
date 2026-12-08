<script lang="ts">
  import { onMount } from 'svelte';
  import { fade } from 'svelte/transition';
  import type { AnimationItem } from 'lottie-web';
  import {
    SPLASH_FADE_MS,
    chooseVariant,
    isAnimationDone,
    isSkipKey,
    markIntroSeen,
    prefersReducedMotion,
    readIntroSeen,
    shouldDismiss,
  } from '$lib/features/splash/launchSplash';
  import { splashAnimationData, splashPlayer } from '$lib/features/splash/splashAnimation';

  interface Props {
    appReady: boolean;
  }

  let { appReady }: Props = $props();

  const variant = chooseVariant(readIntroSeen());
  let container: HTMLDivElement | undefined = $state();
  let animationDone = $state(false);
  let visible = $state(true);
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
    window.addEventListener('keydown', handleKeydown, true);

    try {
      if (container) {
        animation = splashPlayer.loadAnimation({
          container,
          renderer: 'svg',
          loop: false,
          autoplay: !reduced,
          animationData: splashAnimationData(variant),
          rendererSettings: { preserveAspectRatio: 'xMidYMid meet' },
        });
        animation.addEventListener('complete', finish);
        if (reduced) skip();
      } else finish();
    } catch {
      finish();
    }

    return () => {
      window.removeEventListener('keydown', handleKeydown, true);
      releaseAnimation();
    };
  });

  $effect(() => {
    if (shouldDismiss({ animationDone, appReady })) visible = false;
  });
</script>

{#if visible}
  <!-- Pointerdown, not click: on the drag region Tauri starts a window drag on
       mousedown, which swallows the mouseup a click would need. -->
  <div
    class="fixed inset-0 z-10000 flex items-center justify-center bg-[#1A1512]"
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
      data-variant={variant}
    ></div>
  </div>
{/if}
