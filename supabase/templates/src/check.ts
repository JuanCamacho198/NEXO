import { existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import { copy, footer, type EmailKind, type Locale } from './copy';
import { ASSETS_URL, dark, light } from './theme';

const GMAIL_CLIP_BYTES = 102 * 1024;
const IF_ENGLISH = '{{ if eq .Data.locale "en" }}';
const ALLOWED_ACTIONS = [IF_ENGLISH, '{{ else }}', '{{ end }}', '{{ .Token }}', '{{ .Email }}'];

const IMAGES = ['nexo-mark.png', 'book.png'];

let failures = 0;
function expect(condition: boolean, message: string): void {
  if (condition) return;
  failures += 1;
  console.error(`FAIL ${message}`);
}

function count(source: string, needle: string): number {
  return source.split(needle).length - 1;
}

function checkActions(source: string, name: string): void {
  const actions = source.match(/\{\{[\s\S]*?\}\}/g) ?? [];
  for (const action of actions) {
    expect(ALLOWED_ACTIONS.includes(action), `${name}: unexpected action ${action}`);
  }
  expect(count(source, '{{') === actions.length, `${name}: unbalanced braces`);
  expect(count(source, '{{ if ') === 1, `${name}: exactly one {{ if }}`);
  expect(count(source, '{{ else }}') === 1, `${name}: exactly one {{ else }}`);
  expect(count(source, '{{ end }}') === 1, `${name}: exactly one {{ end }}`);
  expect(source.startsWith(IF_ENGLISH), `${name}: starts with the language condition`);
  expect(source.trimEnd().endsWith('{{ end }}'), `${name}: ends with {{ end }}`);
}

function checkBranch(html: string, kind: EmailKind, locale: Locale): void {
  const name = `${kind}/${locale}`;
  expect(count(html, '{{ .Token }}') === 1, `${name}: {{ .Token }} once`);
  expect(/<p[^>]*>\{\{ \.Token \}\}<\/p>/.test(html), `${name}: the code is alone in its element`);
  expect(count(html, '{{ .Email }}') === 1, `${name}: {{ .Email }} once`);
  expect(html.includes(`lang="${locale}"`), `${name}: lang attribute`);
  expect(count(html, '<title>') === 1, `${name}: one <title>`);
  expect(count(html, '<h1') === 1, `${name}: one <h1>`);
  expect(html.includes(copy[kind][locale].preheader), `${name}: preheader`);

  const links = [...html.matchAll(/href="([^"]*)"/g)].map((match) => match[1]);
  const allowed: string[] = Object.values(footer[locale]).map(({ href }) => href);
  expect(links.length === allowed.length, `${name}: ${links.length} links`);
  for (const link of links) expect(allowed.includes(link), `${name}: unexpected link ${link}`);

  expect(!/<(img|picture|source)\b/.test(html), `${name}: art must be a background, not an <img>`);
  expect(/<span[^>]*>NEXO<\/span>/.test(html), `${name}: NEXO as live text`);
  const images = new Set(
    [...html.matchAll(/url\((?:&#x27;|')([^)]*?)(?:&#x27;|')\)/g)].map((match) => match[1]),
  );
  expect(
    count(html, 'url(') > 0 && images.size === IMAGES.length,
    `${name}: ${images.size} images`,
  );
  for (const image of IMAGES) expect(images.has(`${ASSETS_URL}/${image}`), `${name}: ${image}`);
}

function luminance(hex: string): number {
  const [r, g, b] = [1, 3, 5].map((at) => {
    const channel = parseInt(hex.slice(at, at + 2), 16) / 255;
    return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function contrast(a: string, b: string): number {
  const [high, low] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (high + 0.05) / (low + 0.05);
}

for (const [mode, theme] of Object.entries({ light, dark })) {
  const pairs = [
    ['ink/card', theme.ink, theme.card],
    ['ink/panel', theme.ink, theme.panel],
    ['muted/card', theme.muted, theme.card],
    ['muted/panel', theme.muted, theme.panel],
    ['muted/page', theme.muted, theme.page],
    ['link/page', theme.link, theme.page],
  ];
  for (const [name, foreground, background] of pairs) {
    const ratio = contrast(foreground, background);
    expect(ratio >= 4.5, `${mode} ${name}: contrast ${ratio.toFixed(2)}`);
    console.log(`${mode} ${name}: ${ratio.toFixed(2)}`);
  }
}

for (const image of IMAGES) {
  const file = new URL(`../../../nexo-web/public/email/${image}`, import.meta.url);
  expect(existsSync(file), `missing ${image} in nexo-web/public/email`);
}

for (const kind of Object.keys(copy) as EmailKind[]) {
  const read = (file: string): Promise<string> =>
    readFile(new URL(`../compiled/${file}`, import.meta.url), 'utf8');
  const html = await read(`${kind}.html`);
  const subject = await read(`${kind}.subject.txt`);
  checkActions(html, `${kind}.html`);
  checkActions(subject, `${kind}.subject.txt`);

  const [en, es] = html.split('{{ else }}');
  checkBranch(en, kind, 'en');
  checkBranch(es, kind, 'es');

  expect(!/MARKER|undefined|\[object|NaN/.test(html), `${kind}: unresolved value`);
  expect(
    !/ConfirmationURL|TokenHash|data:image|\.svg|<!--/.test(html),
    `${kind}: forbidden content`,
  );
  expect(Buffer.byteLength(html) < GMAIL_CLIP_BYTES / 2, `${kind}: too heavy`);
}

console.log(failures === 0 ? 'OK' : `${failures} failures`);
process.exit(failures === 0 ? 0 : 1);
