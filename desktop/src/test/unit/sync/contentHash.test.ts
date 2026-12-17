import { describe, expect, it } from 'vitest';
import { computeContentHash } from '$lib/shared/sync/contentHash';

describe('computeContentHash', () => {
  it('returns sha256:<hex> for a number array', async () => {
    expect(await computeContentHash([1, 2, 3])).toBe(
      'sha256:039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81',
    );
  });

  it('gives the same value for a Uint8Array', async () => {
    expect(await computeContentHash(new Uint8Array([1, 2, 3]))).toBe(
      'sha256:039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81',
    );
  });
});
