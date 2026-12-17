/**
 * Addon payload parsing: pure, no I/O.
 *
 * Every payload is untrusted. The parsers are total: malformed input yields an
 * empty result with the rejected unit counted in `skipped`, never a throw.
 *
 * `assertDeliverableStream` is the single place a stream is accepted or
 * rejected. It classifies a valid entry into one of three delivery classes:
 * direct download (`url`), external page (`externalUrl`) or torrent
 * (`TorrentStream`). Anything outside the accepted shapes is rejected here and
 * counted, never thrown.
 */

import { TYPE_BOOK } from './constants';
import type { AddonShape } from './manifest';
import { shapeGutendexCatalog, shapeGutendexMeta } from './shapes/gutendex';
import { shapeLegacyV2Catalog, shapeLegacyV2Meta } from './shapes/legacy-v2';
import { shapeOpenlibraryCatalog, shapeOpenlibraryMeta } from './shapes/openlibrary';

const MAX_STRING_CHARS = 2048;
const MAX_METAS = 200;
const MAX_STREAMS = 100;
const MAX_TORRENT_SOURCES = 32;
const MAX_FORMAT_HINT_CHARS = 64;
const MAX_FILE_MUST_INCLUDE_CHARS = 256;
const MAX_TORRENT_FILE_IDX = 10_000;

const ACCESS_TYPES = ['public-domain', 'borrow', 'purchase'] as const;
const HTTP_PROTOCOLS = ['http:', 'https:'];
const INFO_HASH_HEX = /^[0-9a-fA-F]{40}$/;
const INFO_HASH_BASE32 = /^[A-Za-z2-7]{32}$/;
const FORMAT_HINT = /^[a-z0-9._|+-]+$/;
const BASE32_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

const TORRENT_KEYS: ReadonlySet<string> = new Set([
  'infoHash',
  'name',
  'title',
  'behaviorHints',
  'fileIdx',
  'fileMustInclude',
  'sources',
]);
const TORRENT_HINT_KEYS: ReadonlySet<string> = new Set([
  'format',
  'bingeGroup',
  'accessType',
]);

export type FileStreamSource = 'download' | 'external';
/** Delivery class of an accepted stream: file, external page or torrent. */
export type StreamSource = FileStreamSource | 'torrent';
export type StreamAccessType = 'public-domain' | 'borrow' | 'purchase' | 'unknown';
export type StreamFormat = 'epub' | 'pdf';

export interface MetaPreview {
  id: string;
  type: string;
  name: string;
  poster?: string;
  description?: string;
  releaseInfo?: string;
  publisher?: string;
  authors: string[];
  languages: string[];
  subjects: string[];
  isbn13?: string;
}

export interface BookStream {
  addonId?: string;
  source: FileStreamSource;
  url: string;
  name?: string;
  title?: string;
  accessType: StreamAccessType;
  format: StreamFormat;
  /**
   * Addon install time in epoch milliseconds, stamped by the caller. It is the
   * third ordering tier, so it rides on the stream: the ordering function never
   * reads the registry.
   */
  addedAt?: number;
}

/**
 * A validated torrent delivery option. `infoHash` is always the normalized
 * 40-char lowercase hex v1 form (base32 inputs are decoded), so callers can
 * rebuild a magnet only from validated fields. `sources` holds the validated
 * http(s) URLs from `sources[].url`; magnet/torrent/other schemes are rejected
 * and raw `magnet` strings are never accepted.
 */
export interface TorrentStream {
  addonId?: string;
  /**
   * Every addon that offered this option, winning `addonId` first. Only
   * populated by cross-addon dedupe (`dedupeStreams`); the parser never sets it.
   */
  contributors?: string[];
  source: 'torrent';
  infoHash: string;
  name?: string;
  title?: string;
  accessType: StreamAccessType;
  format: StreamFormat;
  formatHint?: string;
  fileIdx?: number;
  fileMustInclude?: string;
  sources: string[];
  addedAt?: number;
}

export type StreamDelivery = BookStream | TorrentStream;

export interface CatalogPayload {
  metas: MetaPreview[];
  skipped: number;
}

export interface StreamPayload {
  streams: StreamDelivery[];
  skipped: number;
}

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function truncate(value: string): string {
  return value.length > MAX_STRING_CHARS ? value.slice(0, MAX_STRING_CHARS) : value;
}

/** A non-empty string, truncated rather than rejected. */
function readString(value: unknown): string | undefined {
  if (typeof value !== 'string' || value.length === 0) return undefined;
  return truncate(value);
}

/**
 * Reads a string list, tolerating the two shapes addons send: bare strings and
 * `{ name }` objects. Unreadable entries are dropped, not fatal.
 */
function readStringArray(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  const entries: string[] = [];
  for (const entry of value) {
    const text =
      typeof entry === 'string'
        ? readString(entry)
        : isPlainObject(entry)
          ? readString(entry.name)
          : undefined;
    if (text !== undefined) entries.push(text);
  }
  return entries;
}

function isIsbn13(value: string): boolean {
  return /^\d{13}$/.test(value);
}

/** `isbn13` from the field, else derived from an `isbn:` id prefix. */
function readIsbn13(value: unknown, id: string): string | undefined {
  const explicit = readString(value);
  if (explicit !== undefined) return explicit;
  if (!id.startsWith('isbn:')) return undefined;
  const derived = id.slice('isbn:'.length);
  return isIsbn13(derived) ? derived : undefined;
}

/** The envelope list a resource answers with, or `null` when there is none. */
function readEnvelopeList(body: unknown, key: string): unknown[] | null {
  if (!isPlainObject(body)) return null;
  const value = body[key];
  return Array.isArray(value) ? value : null;
}

function toMetaPreview(value: unknown): MetaPreview | null {
  if (!isPlainObject(value)) return null;
  const id = readString(value.id);
  const name = readString(value.name);
  if (id === undefined || name === undefined) return null;

  const meta: MetaPreview = {
    id,
    type: readString(value.type) ?? TYPE_BOOK,
    name,
    authors: readStringArray(value.authors),
    languages: readStringArray(value.languages),
    subjects: readStringArray(value.subjects),
  };
  const poster = readString(value.poster);
  if (poster !== undefined) meta.poster = poster;
  const description = readString(value.description);
  if (description !== undefined) meta.description = description;
  const releaseInfo = readString(value.releaseInfo);
  if (releaseInfo !== undefined) meta.releaseInfo = releaseInfo;
  const publisher = readString(value.publisher);
  if (publisher !== undefined) meta.publisher = publisher;
  const isbn13 = readIsbn13(value.isbn13, id);
  if (isbn13 !== undefined) meta.isbn13 = isbn13;
  return meta;
}

function capMetas(candidates: MetaPreview[], skipped: number): CatalogPayload {
  if (candidates.length <= MAX_METAS) return { metas: candidates, skipped };
  return {
    metas: candidates.slice(0, MAX_METAS),
    skipped: skipped + (candidates.length - MAX_METAS),
  };
}

/**
 * `shape` selects the named adapter. `"raw"` is the Stremio envelope. A shape
 * outside the closed set counts one unreadable payload, the same as a malformed
 * envelope.
 */
export function parseCatalogPayload(body: unknown, shape: AddonShape): CatalogPayload {
  if (shape === 'gutendex') {
    const shaped = shapeGutendexCatalog(body);
    return capMetas(shaped.metas, shaped.skipped);
  }
  if (shape === 'openlibrary') {
    const shaped = shapeOpenlibraryCatalog(body);
    return capMetas(shaped.metas, shaped.skipped);
  }
  if (shape === 'legacy-v2') {
    const shaped = shapeLegacyV2Catalog(body);
    return capMetas(shaped.metas, shaped.skipped);
  }
  if (shape !== 'raw') return { metas: [], skipped: 1 };

  const entries = readEnvelopeList(body, 'metas');
  if (entries === null) return { metas: [], skipped: 1 };

  const metas: MetaPreview[] = [];
  let skipped = 0;
  for (const entry of entries) {
    const meta = toMetaPreview(entry);
    if (meta === null || metas.length >= MAX_METAS) {
      skipped += 1;
      continue;
    }
    metas.push(meta);
  }
  return { metas, skipped };
}

export function parseMetaPayload(body: unknown, shape: AddonShape): MetaPreview | null {
  if (shape === 'gutendex') return shapeGutendexMeta(body);
  if (shape === 'openlibrary') return shapeOpenlibraryMeta(body);
  if (shape === 'legacy-v2') return shapeLegacyV2Meta(body);
  if (shape !== 'raw') return null;
  if (!isPlainObject(body)) return null;
  return toMetaPreview(body.meta);
}

/** Torrent identity under a non-`infoHash` name. */
function hasTorrentSource(sources: unknown[]): boolean {
  return sources.some(
    (entry) =>
      isPlainObject(entry) &&
      typeof entry.type === 'string' &&
      entry.type.trim().toLowerCase() === 'torrent',
  );
}

/**
 * A payload may only be a link a browser can open. `magnet:` and `data:` are
 * torrent and script vectors, not books, so they never reach the option list.
 */
function isHttpUrl(value: string): boolean {
  try {
    return HTTP_PROTOCOLS.includes(new URL(value).protocol);
  } catch {
    return false;
  }
}

/** Normalizes a v1 infoHash to 40-char lowercase hex; base32 becomes hex. */
function normalizeInfoHash(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  if (INFO_HASH_HEX.test(value)) return value.toLowerCase();
  if (!INFO_HASH_BASE32.test(value)) return null;

  const upper = value.toUpperCase();
  let buffer = 0;
  let bitCount = 0;
  let hex = '';
  for (const char of upper) {
    const index = BASE32_ALPHABET.indexOf(char);
    if (index < 0) return null;
    buffer = (buffer << 5) | index;
    bitCount += 5;
    while (bitCount >= 8) {
      bitCount -= 8;
      hex += ((buffer >>> bitCount) & 0xff).toString(16).padStart(2, '0');
    }
    buffer &= (1 << bitCount) - 1;
  }
  return bitCount === 0 && hex.length === 40 ? hex : null;
}

type OptionalString = { ok: true; value?: string } | { ok: false };

function readOptionalBoundedString(value: unknown, maxChars: number): OptionalString {
  if (value === undefined) return { ok: true };
  if (typeof value !== 'string' || value.length === 0 || value.length > maxChars) {
    return { ok: false };
  }
  return { ok: true, value };
}

function formatFromHint(value: string | undefined): StreamFormat | null {
  if (value === undefined) return null;
  const normalized = value.trim().toLowerCase();
  if (normalized === 'pdf' || normalized.endsWith('.pdf')) return 'pdf';
  if (normalized === 'epub' || normalized.endsWith('.epub')) return 'epub';
  return null;
}

function readTorrentFormat(
  formatHint: string | undefined,
  fileMustInclude: string | undefined,
): StreamFormat {
  return formatFromHint(formatHint) ?? formatFromHint(fileMustInclude) ?? 'epub';
}

/**
 * Strict TorrentStream classifier. Validates the full accepted shape and
 * rejects unknown keys, invalid `infoHash`, non-http(s) `sources[].url`, and
 * raw `magnet` strings (callers rebuild a magnet from the normalized
 * `infoHash`, never from addon-provided magnet text).
 */
function classifyTorrentStream(raw: Record<string, unknown>): TorrentStream | null {
  for (const key of Object.keys(raw)) {
    if (!TORRENT_KEYS.has(key)) return null;
  }
  if (!('infoHash' in raw)) return null;

  const infoHash = normalizeInfoHash(raw.infoHash);
  if (infoHash === null) return null;

  let hints: Record<string, unknown> | undefined;
  if ('behaviorHints' in raw) {
    if (!isPlainObject(raw.behaviorHints)) return null;
    hints = raw.behaviorHints;
    for (const key of Object.keys(hints)) {
      if (!TORRENT_HINT_KEYS.has(key)) return null;
    }
  }

  const name = readOptionalBoundedString(raw.name, MAX_STRING_CHARS);
  if (!name.ok) return null;
  const title = readOptionalBoundedString(raw.title, MAX_STRING_CHARS);
  if (!title.ok) return null;

  let formatHint: string | undefined;
  if (hints !== undefined && 'format' in hints) {
    const rawHint = hints.format;
    if (typeof rawHint !== 'string') return null;
    const normalized = rawHint.trim().toLowerCase();
    if (
      normalized.length === 0 ||
      normalized.length > MAX_FORMAT_HINT_CHARS ||
      !FORMAT_HINT.test(normalized)
    ) {
      return null;
    }
    formatHint = normalized;
  }

  let fileIdx: number | undefined;
  if ('fileIdx' in raw) {
    const value = raw.fileIdx;
    if (
      typeof value !== 'number' ||
      !Number.isInteger(value) ||
      value < 0 ||
      value > MAX_TORRENT_FILE_IDX
    ) {
      return null;
    }
    fileIdx = value;
  }

  const fileMustInclude = readOptionalBoundedString(
    raw.fileMustInclude,
    MAX_FILE_MUST_INCLUDE_CHARS,
  );
  if (!fileMustInclude.ok) return null;

  const sources: string[] = [];
  if ('sources' in raw) {
    const value = raw.sources;
    if (!Array.isArray(value) || value.length > MAX_TORRENT_SOURCES) return null;
    for (const entry of value) {
      if (!isPlainObject(entry)) return null;
      const keys = Object.keys(entry);
      if (keys.length !== 1 || keys[0] !== 'url') return null;
      const url = entry.url;
      if (
        typeof url !== 'string' ||
        url.length === 0 ||
        url.length > MAX_STRING_CHARS ||
        !isHttpUrl(url)
      ) {
        return null;
      }
      sources.push(url);
    }
  }

  const stream: TorrentStream = {
    source: 'torrent',
    infoHash,
    accessType: readAccessType(hints),
    format: readTorrentFormat(formatHint, fileMustInclude.value),
    sources,
  };
  if (formatHint !== undefined) stream.formatHint = formatHint;
  if (fileIdx !== undefined) stream.fileIdx = fileIdx;
  if (fileMustInclude.value !== undefined) stream.fileMustInclude = fileMustInclude.value;
  if (name.value !== undefined) stream.name = name.value;
  if (title.value !== undefined) stream.title = title.value;
  return stream;
}

/**
 * The only decision point for a stream. Returns `null` — never throws — for:
 * an invalid torrent shape, `behaviorHints.bittorrent`, a direct stream
 * `sources` entry of type `torrent`, neither `url` nor `externalUrl`, or a link
 * that is not HTTP(S).
 *
 * A top-level `infoHash` or `magnet` routes to the strict torrent classifier
 * (never a fallback to `url`); `magnet` itself is rejected so raw magnet text
 * never reaches callers. Direct-file and external handling is unchanged.
 */
export function assertDeliverableStream(raw: unknown): StreamDelivery | null {
  if (!isPlainObject(raw)) return null;

  if ('infoHash' in raw || 'magnet' in raw) return classifyTorrentStream(raw);

  const hints = isPlainObject(raw.behaviorHints) ? raw.behaviorHints : undefined;
  if (hints !== undefined && 'bittorrent' in hints) return null;

  // A source set can point at a magnet link without an `infoHash` field.
  if (Array.isArray(raw.sources) && hasTorrentSource(raw.sources)) return null;

  const url = readString(raw.url);
  const externalUrl = readString(raw.externalUrl);
  const source: FileStreamSource = url !== undefined ? 'download' : 'external';
  const target = url ?? externalUrl;
  if (target === undefined || !isHttpUrl(target)) return null;

  const stream: BookStream = {
    source,
    url: target,
    accessType: readAccessType(hints),
    format: readFormat(hints, target),
  };
  const name = readString(raw.name);
  if (name !== undefined) stream.name = name;
  const title = readString(raw.title);
  if (title !== undefined) stream.title = title;
  return stream;
}

function readAccessType(hints: Record<string, unknown> | undefined): StreamAccessType {
  const declared = hints?.accessType;
  if (typeof declared !== 'string') return 'unknown';
  return (ACCESS_TYPES as readonly string[]).includes(declared)
    ? (declared as StreamAccessType)
    : 'unknown';
}

function readFormat(hints: Record<string, unknown> | undefined, url: string): StreamFormat {
  const declared = hints?.format;
  if (declared === 'epub' || declared === 'pdf') return declared;
  return inferFormat(url);
}

/** Path extension, ignoring query and fragment. Any other extension is `epub`. */
function inferFormat(url: string): StreamFormat {
  const path = url.split(/[?#]/)[0] ?? url;
  return path.toLowerCase().endsWith('.pdf') ? 'pdf' : 'epub';
}

export function parseStreamPayload(body: unknown): StreamPayload {
  const entries = readEnvelopeList(body, 'streams');
  if (entries === null) return { streams: [], skipped: 1 };

  const streams: StreamDelivery[] = [];
  let skipped = 0;
  for (const entry of entries) {
    const stream = assertDeliverableStream(entry);
    if (stream === null || streams.length >= MAX_STREAMS) {
      skipped += 1;
      continue;
    }
    streams.push(stream);
  }
  return { streams, skipped };
}

const ACCESS_RANK: Record<StreamAccessType, number> = {
  'public-domain': 0,
  borrow: 1,
  purchase: 2,
  unknown: 3,
};

const FORMAT_RANK: Record<StreamFormat, number> = { epub: 0, pdf: 1 };

/** An unstamped addon sorts after every stamped one. */
const UNSTAMPED_ADDON_ADDED_AT = Number.MAX_SAFE_INTEGER;

function compareAddonIds(a: string | undefined, b: string | undefined): number {
  const left = a ?? '';
  const right = b ?? '';
  if (left === right) return 0;
  // Code-unit order, not locale order: the result must not depend on the host.
  return left < right ? -1 : 1;
}

function compareStreams(a: StreamDelivery, b: StreamDelivery): number {
  const byAccess = ACCESS_RANK[a.accessType] - ACCESS_RANK[b.accessType];
  if (byAccess !== 0) return byAccess;

  const byFormat = FORMAT_RANK[a.format] - FORMAT_RANK[b.format];
  if (byFormat !== 0) return byFormat;

  const byAddedAt =
    (a.addedAt ?? UNSTAMPED_ADDON_ADDED_AT) - (b.addedAt ?? UNSTAMPED_ADDON_ADDED_AT);
  if (byAddedAt !== 0) return byAddedAt;

  return compareAddonIds(a.addonId, b.addonId);
}

/**
 * The product order of the option list, not install order: `public-domain` →
 * `borrow` → `purchase` → `unknown`, then `epub` → `pdf`, then addon `addedAt`,
 * then addon `id`. Stable, so ties keep the fan-out order.
 */
export function orderStreams(streams: StreamDelivery[]): StreamDelivery[] {
  return [...streams].sort(compareStreams);
}

type DedupedTorrentStream = TorrentStream & { contributors: string[] };

function mergeTorrentSources(winner: DedupedTorrentStream, source: readonly string[]): void {
  for (const url of source) {
    if (winner.sources.length >= MAX_TORRENT_SOURCES) return;
    if (!winner.sources.includes(url)) winner.sources.push(url);
  }
}

/**
 * Cross-addon option list: applies the product order, then collapses torrent
 * options sharing an `infoHash` into one option.
 *
 * The winner is the first torrent in product order — the same rule
 * `orderStreams` uses, so the better-ranked addon wins. Display fields
 * (`name`, `title`, `format`, `formatHint`) and file selection (`fileIdx`,
 * `fileMustInclude`) come from the winner; `sources` are unioned winner-first
 * and capped so no validated source URL is lost. `addonId` stays the winner and
 * `contributors` lists every addon that offered the hash, winner first.
 *
 * Direct `url`/`externalUrl` options pass through untouched; any URL dedupe
 * stays with the caller's existing behavior.
 */
export function dedupeStreams(streams: StreamDelivery[]): StreamDelivery[] {
  const ordered = orderStreams(streams);
  const byInfoHash = new Map<string, DedupedTorrentStream>();
  const result: StreamDelivery[] = [];

  for (const stream of ordered) {
    if (stream.source !== 'torrent') {
      result.push(stream);
      continue;
    }
    const key = stream.infoHash.toLowerCase();
    const winner = byInfoHash.get(key);
    if (winner === undefined) {
      const merged: DedupedTorrentStream = {
        ...stream,
        infoHash: key,
        sources: [...stream.sources],
        contributors: stream.addonId === undefined ? [] : [stream.addonId],
      };
      byInfoHash.set(key, merged);
      result.push(merged);
      continue;
    }
    if (stream.addonId !== undefined && !winner.contributors.includes(stream.addonId)) {
      winner.contributors.push(stream.addonId);
    }
    mergeTorrentSources(winner, stream.sources);
  }

  return result;
}
