#!/usr/bin/env node
// `svelte-check --tsgo` transpiles every Svelte file to disk under `.svelte-check/` and never
// prunes a generated file whose source was deleted. The overlay tsconfig globs that directory,
// so a stale copy keeps reporting errors for a file that no longer exists (and a rename leaves
// a phantom duplicate of the old one). Wiping the overlay first keeps every run a full,
// hermetic check whose error list matches `bun run check`.
//
// TypeScript 7 lives in the `@typescript/native` alias; `typescript` stays on 6 so
// typescript-eslint keeps working. Extra arguments are forwarded to svelte-check.

import { spawnSync } from 'node:child_process';
import { rmSync } from 'node:fs';
import { createRequire } from 'node:module';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const desktopRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const require = createRequire(import.meta.url);
const cli = require.resolve('svelte-check/bin/svelte-check');

rmSync(path.join(desktopRoot, '.svelte-check'), { recursive: true, force: true });

const result = spawnSync(
  process.execPath,
  [cli, '--tsconfig', './tsconfig.json', '--tsgo', ...process.argv.slice(2)],
  { cwd: desktopRoot, stdio: 'inherit' },
);

process.exit(result.status ?? 1);
