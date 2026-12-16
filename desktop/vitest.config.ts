import { defineConfig } from 'vitest/config';
import { svelte } from '@sveltejs/vite-plugin-svelte';
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath, URL } from 'node:url';

const TEST_INCLUDE = [
  'src/test/**/*.test.ts',
  'src/test/**/*.test.tsx',
  'src/test/**/*.test.svelte.ts',
];

// Which suites need a DOM. Read as data rather than imported, so the Vite
// config loader stays on a plain module graph.
const JSDOM_TEST_FILES: string[] = JSON.parse(
  readFileSync(fileURLToPath(new URL('./src/test/jsdomTestFiles.json', import.meta.url)), 'utf8'),
).jsdomTestFiles;

// The two projects must partition the suite exactly. A stale or misspelled
// entry is excluded from the node project *and* collected by the jsdom project,
// so a wrong path would silently drop tests: refuse to start instead. A DOM
// suite that is *missing* from the manifest lands in the node project and fails
// there on its first DOM access, loudly (see src/test/setup.node.ts).
for (const file of JSDOM_TEST_FILES) {
  if (!existsSync(fileURLToPath(new URL(file, import.meta.url)))) {
    throw new Error(
      `[vitest] jsdomTestFiles.json lists a file that does not exist: ${file}. ` +
        'Remove it from src/test/jsdomTestFiles.json.',
    );
  }
  if (!/\.test\.(ts|tsx)$|\.test\.svelte\.ts$/.test(file)) {
    throw new Error(
      `[vitest] jsdomTestFiles.json lists a file that the test include does not collect: ${file}.`,
    );
  }
}

export default defineConfig({
  plugins: [svelte()],
  resolve: {
    conditions: ['browser'],
    alias: {
      $lib: fileURLToPath(new URL('./src/lib', import.meta.url)),
    },
  },
  test: {
    projects: [
      {
        // Suites that never touch the DOM: no jsdom, no testing-library, no DOM
        // harness. Only the Tauri IPC mock and the structuredClone parity shim.
        extends: true,
        test: {
          name: 'node',
          environment: 'node',
          globals: true,
          setupFiles: ['./src/test/setup.node.ts'],
          include: TEST_INCLUDE,
          exclude: ['**/node_modules/**', '**/dist/**', ...JSDOM_TEST_FILES],
        },
      },
      {
        // Suites that need a real DOM. setup.ts stays the single source of truth
        // for the jsdom harness; it is not forked for this project.
        extends: true,
        test: {
          name: 'jsdom',
          environment: 'jsdom',
          globals: true,
          setupFiles: ['./src/test/setup.ts'],
          include: [...JSDOM_TEST_FILES],
        },
      },
    ],
    coverage: {
      provider: 'v8',
      reporter: ['text', 'html', 'json-summary'],
      reportsDirectory: './coverage',
      // Product code only. Measuring the suite's own fixtures/doubles would
      // inflate the numbers with files that exist to be partially executed.
      include: ['src/**/*.{ts,svelte.ts,svelte}'],
      exclude: [
        'src/test/**',
        'src/**/*.d.ts',
        'src/**/index.ts',
        'src/main.ts',
        'src/lib/dev/**',
        'src/lib/shared/i18n/messages.*.ts',
        '**/*.config.*',
      ],
      // Thresholds are set a little below the first measured baseline
      // (lines 70.15 / statements 67.92 / functions 67.64 / branches 58.00 on
      // the 3031-test suite). The gaps leave room for small refactors without
      // blocking every run, while still catching a real regression. Raise these
      // as the suite grows; do not lower them to make a failing run pass.
      thresholds: {
        lines: 66,
        statements: 63,
        functions: 64,
        branches: 52,
      },
    },
  },
});
