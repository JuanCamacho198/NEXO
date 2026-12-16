import type { TransitionConfig } from 'svelte/transition';

/**
 * The bookmark ribbon's motion, matched to Android's `PageBookmarkRibbon`:
 * it drops in on a spring (damping ratio 0.5, Compose `StiffnessMediumLow` =
 * 400, so ω₀ = 20 rad/s) with a 120 ms fade, and lifts away in 240 ms on a
 * fast-out-linear-in curve with a fade.
 */
const DAMPING = 0.5;
const OMEGA = 20;
const DAMPED = OMEGA * Math.sqrt(1 - DAMPING * DAMPING);
/** Long enough for the spring to settle within a tenth of a percent. */
export const DROP_MS = 650;
const FADE_IN_MS = 120;
export const LIFT_MS = 240;

/** Spring position at progress `t` of the drop: 0 at rest above, 1 hanging, overshooting once. */
export function springDrop(t: number): number {
  const s = (t * DROP_MS) / 1000;
  const decay = Math.exp(-DAMPING * OMEGA * s);
  return 1 - decay * (Math.cos(DAMPED * s) + ((DAMPING * OMEGA) / DAMPED) * Math.sin(DAMPED * s));
}

/** cubic-bezier(0.4, 0, 1, 1), Android's FastOutLinearIn, sampled by bisection. */
export function fastOutLinearIn(t: number): number {
  let lo = 0;
  let hi = 1;
  for (let i = 0; i < 24; i += 1) {
    const u = (lo + hi) / 2;
    const x = 3 * (1 - u) * (1 - u) * u * 0.4 + 3 * (1 - u) * u * u + u * u * u;
    if (x < t) lo = u;
    else hi = u;
  }
  const u = (lo + hi) / 2;
  return 3 * (1 - u) * u * u + u * u * u;
}

const prefersReducedMotion = (): boolean =>
  typeof window !== 'undefined' &&
  typeof window.matchMedia === 'function' &&
  window.matchMedia('(prefers-reduced-motion: reduce)').matches;

export function ribbonDrop(_node?: Element): TransitionConfig {
  if (prefersReducedMotion()) return { duration: 150, css: (t) => `opacity: ${t}` };
  return {
    duration: DROP_MS,
    css: (t) =>
      `transform: translateY(${((1 - springDrop(t)) * -100).toFixed(2)}%); opacity: ${Math.min(1, (t * DROP_MS) / FADE_IN_MS)}`,
  };
}

export function ribbonLift(_node?: Element): TransitionConfig {
  if (prefersReducedMotion()) return { duration: 150, css: (t) => `opacity: ${t}` };
  return {
    duration: LIFT_MS,
    // Svelte runs an outro from t = 1 down to 0; `u = 1 - t` is how far it has lifted.
    css: (t, u) =>
      `transform: translateY(${(fastOutLinearIn(u) * -100).toFixed(2)}%); opacity: ${t}`,
  };
}
