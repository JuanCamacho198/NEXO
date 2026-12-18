/**
 * Rebuilds the PNGs in nexo-web/public/email from the brand art.
 * Uses the copy of sharp installed in nexo-web (`bun install` there first).
 */
import { createRequire } from 'node:module';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { light } from './theme';

const path = (relative: string): string =>
  fileURLToPath(new URL(`../../../${relative}`, import.meta.url));
const sharp = createRequire(path('nexo-web/package.json'))('sharp');
const out = path('nexo-web/public/email/');

const WIDTH = 272;
const HEIGHT = 128;

async function logo(source: string, file: string, plate: boolean): Promise<void> {
  const art = await sharp(path(source), { density: 72 })
    .trim()
    .resize({ width: WIDTH - 36, height: HEIGHT - 20, fit: 'inside' })
    .png()
    .toBuffer();
  // Gmail's dark mode recolours the page but not images: the plate, invisible
  // on the cream page, keeps the navy letters readable there.
  const backdrop = Buffer.from(
    `<svg xmlns="http://www.w3.org/2000/svg" width="${WIDTH}" height="${HEIGHT}"><rect width="100%" height="100%" rx="28" fill="${light.page}" fill-opacity="${plate ? 1 : 0}"/></svg>`,
  );
  await sharp(backdrop)
    .composite([{ input: art, gravity: 'centre' }])
    .png({ compressionLevel: 9, palette: true, quality: 95 })
    .toFile(out + file);
}

await mkdir(out, { recursive: true });
await logo('desktop/public/nexo-logo-horizontal-light.svg', 'nexo-logo.png', true);
await logo('brand/nexo-logo-horizontal.svg', 'nexo-logo-dark.png', false);

const book = sharp(path('desktop/public/welcome/book-front.webp'));
const { width } = await book.metadata();
await book
  .extract({ left: 0, top: 0, width, height: Math.round(width / 2) })
  .resize(240, 120)
  .png({ compressionLevel: 9, palette: true, quality: 90 })
  .toFile(`${out}book.png`);
