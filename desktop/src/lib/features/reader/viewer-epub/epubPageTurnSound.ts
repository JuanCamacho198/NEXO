/**
 * The paper sound of a page turn.
 *
 * Kenney "RPG Audio" `bookFlip1-3` (CC0), stored as `public/sounds/page_flip_N.ogg`
 * with the same names the Android app uses. One of the three is picked at
 * random so repeated turns do not sound mechanical, at a low volume, and a new
 * turn stops the previous clip instead of layering on top of it.
 */
export const PAGE_TURN_SOUND_VOLUME = 0.35;

export const PAGE_TURN_SOUND_URLS = [
  './sounds/page_flip_1.ogg',
  './sounds/page_flip_2.ogg',
  './sounds/page_flip_3.ogg',
] as const;

/** The slice of `HTMLAudioElement` the player uses, so tests can stand in for it. */
export type SoundClip = {
  volume: number;
  currentTime: number;
  play(): Promise<void> | void;
  pause(): void;
};

/** Scroll mode has no page turns, so the sound is a pages-mode option only. */
export function shouldPlayPageTurnSound(options: {
  paginated: boolean;
  enabled: boolean;
}): boolean {
  return options.paginated && options.enabled;
}

export function createPageTurnSound(
  deps: {
    createClip?: (url: string) => SoundClip;
    random?: () => number;
  } = {},
): { play(): void } {
  const createClip = deps.createClip ?? ((url: string): SoundClip => new Audio(url));
  const random = deps.random ?? Math.random;
  const clips = new Map<string, SoundClip>();
  let playing: SoundClip | null = null;

  function clipFor(url: string): SoundClip {
    let clip = clips.get(url);
    if (!clip) {
      clip = createClip(url);
      clips.set(url, clip);
    }
    return clip;
  }

  function play(): void {
    if (playing) {
      playing.pause();
      playing.currentTime = 0;
    }
    const index = Math.min(
      Math.floor(random() * PAGE_TURN_SOUND_URLS.length),
      PAGE_TURN_SOUND_URLS.length - 1,
    );
    const clip = clipFor(PAGE_TURN_SOUND_URLS[index]!);
    clip.volume = PAGE_TURN_SOUND_VOLUME;
    clip.currentTime = 0;
    playing = clip;
    // A blocked or missing clip must never break the turn itself.
    try {
      void Promise.resolve(clip.play()).catch(() => undefined);
    } catch {
      // Same as above, for an implementation that throws synchronously.
    }
  }

  return { play };
}
