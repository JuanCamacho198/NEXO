import { describe, expect, it } from 'vitest';
import { createStartupTimer } from '$lib/shared/stores/startupTimer';

describe('createStartupTimer', () => {
  it('reports each step and the total on one line', () => {
    const clock = [0, 40, 100, 130];
    const timer = createStartupTimer(() => clock.shift() ?? 0);
    timer.mark('session');
    timer.mark('library');
    expect(timer.summary()).toBe('startup: session=40ms library=60ms total=130ms');
  });
});
