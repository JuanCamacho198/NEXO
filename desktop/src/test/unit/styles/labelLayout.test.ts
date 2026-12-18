import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';

describe('default label styles', () => {
  it('leave a flex label alone, so its checkbox stays next to its text', () => {
    const css = readFileSync(join(__dirname, '../../../styles.css'), 'utf8');
    const selector = /^(label\S*) \{/m.exec(css)?.[1] ?? '';
    const label = document.createElement('label');
    expect(label.matches(selector)).toBe(true);
    label.className = 'flex items-center gap-2';
    expect(label.matches(selector)).toBe(false);
    label.className = 'inline-flex';
    expect(label.matches(selector)).toBe(false);
  });
});
