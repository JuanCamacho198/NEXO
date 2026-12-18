/**
 * Rebuilds the PNGs in nexo-web/public/email from the brand art.
 * Uses the copy of sharp installed in nexo-web (`bun install` there first).
 */
import { createRequire } from 'node:module';
import { mkdir } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const path = (relative: string): string =>
  fileURLToPath(new URL(`../../../${relative}`, import.meta.url));
const sharp = createRequire(path('nexo-web/package.json'))('sharp');
const out = path('nexo-web/public/email/');

await mkdir(out, { recursive: true });
await sharp(path('brand/nexo-mark-only.svg'), { density: 72 })
  .trim()
  .resize({ width: 64, height: 92, fit: 'inside' })
  .png({ compressionLevel: 9, palette: true, quality: 95 })
  .toFile(`${out}nexo-mark.png`);

const book = sharp(path('desktop/public/welcome/book-front.webp'));
const { width } = await book.metadata();
await book
  .extract({ left: 0, top: 0, width, height: Math.round(width / 2) })
  .resize(240, 120)
  .png({ compressionLevel: 9, palette: true, quality: 90 })
  .toFile(`${out}book.png`);
