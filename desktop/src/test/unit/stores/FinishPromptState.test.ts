import { beforeEach, describe, expect, it } from 'vitest';
import { FinishPromptState } from '$lib/shared/stores/FinishPromptState.svelte';

describe('FinishPromptState', () => {
  beforeEach(() => localStorage.clear());

  it('does not show before the end', () => {
    const state = new FinishPromptState();
    state.onProgress('b1', 99);
    expect(state.bookId).toBeNull();
  });

  it('shows once per book, even across instances', () => {
    const state = new FinishPromptState();
    state.onProgress('b1', 100);
    expect(state.bookId).toBe('b1');
    state.dismiss();
    state.onProgress('b1', 100);
    expect(state.bookId).toBeNull();
    const reloaded = new FinishPromptState();
    reloaded.onProgress('b1', 100);
    expect(reloaded.bookId).toBeNull();
    reloaded.onProgress('b2', 100);
    expect(reloaded.bookId).toBe('b2');
  });
});
