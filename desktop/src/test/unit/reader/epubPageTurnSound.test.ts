import { describe, expect, it } from 'vitest';
import {
  createPageTurnSound,
  PAGE_TURN_SOUND_URLS,
  PAGE_TURN_SOUND_VOLUME,
  shouldPlayPageTurnSound,
  type SoundClip,
} from '$lib/features/reader/viewer-epub/epubPageTurnSound';

type FakeClip = SoundClip & { url: string; plays: number; pauses: number };

function fakeClips(): { createClip: (url: string) => SoundClip; made: FakeClip[] } {
  const made: FakeClip[] = [];
  const createClip = (url: string): SoundClip => {
    const clip: FakeClip = {
      url,
      volume: 1,
      currentTime: 0,
      plays: 0,
      pauses: 0,
      play() {
        clip.plays++;
        clip.currentTime = 0.4;
        return Promise.resolve();
      },
      pause() {
        clip.pauses++;
      },
    };
    made.push(clip);
    return clip;
  };
  return { createClip, made };
}

describe('shouldPlayPageTurnSound', () => {
  it.each([
    [true, true, true],
    [true, false, false],
    [false, true, false],
    [false, false, false],
  ])('paginated=%s enabled=%s -> %s', (paginated, enabled, expected) => {
    expect(shouldPlayPageTurnSound({ paginated, enabled })).toBe(expected);
  });
});

describe('createPageTurnSound', () => {
  it('plays one of the three clips at low volume', () => {
    const { createClip, made } = fakeClips();
    createPageTurnSound({ createClip, random: () => 0.5 }).play();
    expect(made).toHaveLength(1);
    expect(made[0]!.url).toBe(PAGE_TURN_SOUND_URLS[1]);
    expect(made[0]!.volume).toBe(PAGE_TURN_SOUND_VOLUME);
    expect(made[0]!.plays).toBe(1);
  });

  it('picks the variant at random, covering all three', () => {
    const { createClip, made } = fakeClips();
    const values = [0, 0.4, 0.99];
    const sound = createPageTurnSound({ createClip, random: () => values.shift() ?? 0 });
    sound.play();
    sound.play();
    sound.play();
    expect(made.map((clip) => clip.url)).toEqual([...PAGE_TURN_SOUND_URLS]);
  });

  it('a new turn stops the previous sound instead of overlapping', () => {
    const { createClip, made } = fakeClips();
    const values = [0, 0.7];
    const sound = createPageTurnSound({ createClip, random: () => values.shift() ?? 0 });
    sound.play();
    sound.play();
    expect(made[0]!.pauses).toBe(1);
    expect(made[0]!.currentTime).toBe(0);
    expect(made[1]!.plays).toBe(1);
  });

  it('a blocked clip never throws into the turn', () => {
    const sound = createPageTurnSound({
      createClip: () => ({
        volume: 1,
        currentTime: 0,
        play: () => Promise.reject(new Error('NotAllowedError')),
        pause: () => undefined,
      }),
    });
    expect(() => sound.play()).not.toThrow();
  });
});
