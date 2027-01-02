import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

function readTauriCsp(): string {
  const here = dirname(fileURLToPath(import.meta.url));
  const confPath = resolve(here, '../../../../src-tauri/tauri.conf.json');
  const raw = readFileSync(confPath, 'utf8');
  const parsed = JSON.parse(raw) as { app?: { security?: { csp?: string } } };
  return parsed.app?.security?.csp ?? '';
}

function getDirectiveTokens(csp: string, directive: string): string[] {
  const part = csp
    .split(';')
    .map((entry) => entry.trim())
    .find((entry) => entry.startsWith(`${directive} `));
  return part ? part.split(/\s+/).slice(1) : [];
}

describe('tauri.conf.json CSP', () => {
  it('allows Supabase Storage cover URLs in img-src', () => {
    const csp = readTauriCsp();
    const imgSrc = getDirectiveTokens(csp, 'img-src');
    expect(imgSrc).toContain('https://*.supabase.co');
    expect(imgSrc).toContain("'self'");
    expect(imgSrc).toContain('asset:');
    expect(imgSrc).toContain('https://archive.org');
    expect(imgSrc).toContain('https://*.archive.org');
  });
});
