// Setup for the "node" vitest project: every suite that needs no DOM.
// The jsdom side keeps ./setup.ts (testing-library, DOM harness, polyfills);
// this file must stay minimal, because its cost is paid once per test file in
// the ~220 suites that run here.
import { vi } from 'vitest';

// Global mock for Tauri IPC, identical to the jsdom side: the IPC boundary is
// mocked for every suite, DOM or not.
vi.mock('@tauri-apps/api/core', () => ({
  invoke: vi.fn(),
}));

// Node's native structuredClone throws DataCloneError on mock objects with
// private slots (e.g. vitest MockProxy). ./setup.ts replaces it for the same
// reason; keep both sides identical so a suite behaves the same in either.
globalThis.structuredClone = (obj: unknown) => JSON.parse(JSON.stringify(obj));
