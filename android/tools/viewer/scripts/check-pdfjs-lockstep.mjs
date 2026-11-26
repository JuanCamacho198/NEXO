#!/usr/bin/env bun
/**
 * Dev-only lockstep check for `android/app/src/main/assets/pdfjs`.
 *
 * Three things can each claim to be "the pdf.js the reader ships", and nothing
 * forces them to agree:
 *
 *   1. `android/tools/viewer/package.json` — what `tsc` types the viewer against.
 *      If it runs ahead of the assets, `bun run check` validates a contract that
 *      does not exist on the device.
 *   2. `desktop/package.json` — the desktop reader's pdf.js. The two readers
 *      share a highlight format and a selection payload; a major bump on one
 *      side only is how those silently diverge.
 *   3. The vendored bundle itself — the only one that reaches a device.
 *
 * (3) is read from the shipped code, not guessed: `build/pdf.min.mjs` exports
 * `version` and `build`, so it is imported and asked. The worker export has no
 * `version`, so the worker's own API-version guard is parsed instead — and an
 * unparseable worker is a FAILURE, never a skip: this check exists to be
 * incapable of drifting quietly.
 *
 * Usage: bun run check:pdfjs-lockstep
 * Exit 0 = in lockstep, non-zero = drift (or a source that could not be read).
 */
import { readFileSync, existsSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));
const toolsRoot = resolve(here, '..');
const repoRoot = resolve(toolsRoot, '../../..');
const assetsDir = resolve(repoRoot, 'android/app/src/main/assets/pdfjs');

const red = (s) => `\x1b[31m${s}\x1b[0m`;
const green = (s) => `\x1b[32m${s}\x1b[0m`;
const dim = (s) => `\x1b[2m${s}\x1b[0m`;

function fail(msg) {
  console.error(`${red('[lockstep] FAIL')} ${msg}`);
  process.exit(1);
}

const readJson = (path) => {
  try {
    return JSON.parse(readFileSync(path, 'utf8'));
  } catch (e) {
    fail(`cannot read ${path}: ${e.message}`);
  }
};

// A declared spec may be exact ("6.2.108") or a range ("^6.2.108"); the version
// the range points at is the only comparable part.
const declared = (spec) => String(spec).replace(/^[\^~>=<\s]+/, '').trim();

// 1. The tooling's own pin.
const toolsPkg = readJson(resolve(toolsRoot, 'package.json'));
const toolsSpec = toolsPkg.devDependencies?.['pdfjs-dist'] ?? toolsPkg.dependencies?.['pdfjs-dist'];
if (!toolsSpec) fail('android/tools/viewer/package.json declares no pdfjs-dist');

// 2. The desktop reader's pin, and — when its tree is installed — the version it
// actually resolved to. The spec alone cannot catch a lockfile that resolves a
// different build, so the installed copy is checked whenever it is present.
const desktopPkg = readJson(resolve(repoRoot, 'desktop/package.json'));
const desktopSpec = desktopPkg.dependencies?.['pdfjs-dist'] ?? desktopPkg.devDependencies?.['pdfjs-dist'];
if (!desktopSpec) fail('desktop/package.json declares no pdfjs-dist');

const desktopInstalledPath = resolve(repoRoot, 'desktop/node_modules/pdfjs-dist/package.json');
const desktopInstalled = existsSync(desktopInstalledPath)
  ? readJson(desktopInstalledPath).version
  : null;

// 3. The vendored bundle, asked rather than grepped.
const bundlePath = resolve(assetsDir, 'build/pdf.min.mjs');
if (!existsSync(bundlePath)) fail(`vendored bundle missing: ${bundlePath}`);

let vendored;
try {
  const bundle = await import(bundlePath);
  if (!bundle.version) fail('vendored build/pdf.min.mjs exports no `version`');
  vendored = { version: String(bundle.version), build: bundle.build ? String(bundle.build) : null };
} catch (e) {
  fail(`cannot import the vendored bundle: ${e.message}`);
}

// 3b. The worker ships beside the bundle and is a second artifact with its own
// idea of the API version: pdf.js throws at runtime when they disagree, which is
// exactly the failure this check should catch before a device does. The worker
// exports no version, so the API-version guard is read from its text. Its shape
// is a minified webpack build; if that changes, the extractor fails closed.
const workerPath = resolve(assetsDir, 'build/pdf.worker.min.mjs');
if (!existsSync(workerPath)) fail(`vendored worker missing: ${workerPath}`);
const workerText = readFileSync(workerPath, 'utf8');
const WORKER_GUARD = /apiVersion:[A-Za-z_$][\w$]*\}=[A-Za-z_$][\w$]*,([A-Za-z_$][\w$]*)="(\d+\.\d+\.\d+)"/;
const workerMatch = workerText.match(WORKER_GUARD);
if (!workerMatch) {
  fail(
    'cannot read the worker API version from build/pdf.worker.min.mjs — the minified ' +
      'guard changed shape. Update WORKER_GUARD in this script; do not skip the check.',
  );
}
const workerVersion = workerMatch[2];

const rows = [
  ['android/tools/viewer/package.json', declared(toolsSpec)],
  ['desktop/package.json', declared(desktopSpec)],
  ...(desktopInstalled ? [['desktop/node_modules/pdfjs-dist', desktopInstalled]] : []),
  [`assets/pdfjs/build/pdf.min.mjs (exported version)`, vendored.version],
  [`assets/pdfjs/build/pdf.worker.min.mjs (API guard)`, workerVersion],
];

const expected = vendored.version;
const drifted = rows.filter(([, v]) => v !== expected);

console.log(`${dim('pdf.js in lockstep:')} ${green(expected)}${vendored.build ? dim(` (build ${vendored.build})`) : ''}`);
for (const [source, version] of rows) {
  const mark = version === expected ? green('ok  ') : red('DRIFT');
  console.log(`  ${mark} ${version.padEnd(10)} ${dim(source)}`);
}
if (desktopInstalled === null) {
  console.log(dim('  note: desktop/node_modules is not installed here; desktop is compared by its declared spec only.'));
}

if (drifted.length > 0) {
  fail(
    `the sources above disagree with the vendored ${expected}. ` +
      'Pin `pdfjs-dist` to the vendored version, or re-vendor the assets — never move one without the others.',
  );
}

console.log(green('[lockstep] OK') + ` all ${rows.length} sources agree on pdf.js ${expected}`);
