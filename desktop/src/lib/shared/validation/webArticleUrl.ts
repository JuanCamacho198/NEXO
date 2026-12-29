import type { MessageKey } from '$lib/shared/i18n';
import type { CommandErrorDto } from '$lib/shared/types';

export type WebArticleUrlErrorReason =
  'empty' | 'invalid_url' | 'https_required' | 'blocked_address';

export type WebArticleUrlValidationResult =
  { ok: true; url: string } | { ok: false; reason: WebArticleUrlErrorReason };

const MAX_URL_LENGTH = 4096;

function parseIpv4Strict(host: string): [number, number, number, number] | null {
  const parts = host.split('.');
  if (parts.length !== 4) return null;
  const nums: number[] = [];
  for (const part of parts) {
    if (!/^\d{1,3}$/.test(part)) return null;
    const n = Number(part);
    if (!Number.isInteger(n) || n < 0 || n > 255) return null;
    nums.push(n);
  }
  return [nums[0], nums[1], nums[2], nums[3]];
}

function isBlockedIpv4(octets: [number, number, number, number]): boolean {
  const [a, b, c] = octets;
  if (a === 0) return true; // 0.0.0.0/8
  if (a === 127) return true; // 127.0.0.0/8 loopback
  if (a === 10) return true; // 10.0.0.0/8 private
  if (a === 172 && b >= 16 && b <= 31) return true; // 172.16.0.0/12 private
  if (a === 192 && b === 168) return true; // 192.168.0.0/16 private
  if (a === 100 && b >= 64 && b <= 127) return true; // 100.64.0.0/10 CGNAT
  if (a === 169 && b === 254) return true; // 169.254.0.0/16 link-local & cloud metadata
  if (a >= 224) return true; // multicast & reserved
  if (a === 192 && b === 0 && (c === 0 || c === 2)) return true; // IETF / TEST-NET-1
  if (a === 198 && b === 51 && c === 100) return true; // TEST-NET-2
  if (a === 203 && b === 0 && c === 113) return true; // TEST-NET-3
  if (a === 198 && (b === 18 || b === 19)) return true; // benchmark
  if (a === 192 && b === 88 && c === 99) return true; // 6to4 relay
  return false;
}

function expandIpv6(raw: string): number[] | null {
  const lowered = raw.toLowerCase();
  // Handle IPv4-mapped suffix like ::ffff:127.0.0.1
  const lastColon = lowered.lastIndexOf(':');
  let normalized = lowered;
  if (lastColon !== -1 && lowered.slice(lastColon + 1).includes('.')) {
    const v4 = parseIpv4Strict(lowered.slice(lastColon + 1));
    if (!v4) return null;
    const hi = ((v4[0] << 8) | v4[1]).toString(16);
    const lo = ((v4[2] << 8) | v4[3]).toString(16);
    normalized = `${lowered.slice(0, lastColon)}:${hi}:${lo}`;
  }

  const halves = normalized.split('::');
  if (halves.length > 2) return null;

  const parseGroups = (part: string): number[] | null => {
    if (part === '') return [];
    const tokens = part.split(':');
    const out: number[] = [];
    for (const token of tokens) {
      if (!/^[0-9a-f]{1,4}$/.test(token)) return null;
      out.push(parseInt(token, 16));
    }
    return out;
  };

  const left = parseGroups(halves[0]);
  if (!left) return null;
  if (halves.length === 1) {
    return left.length === 8 ? left : null;
  }
  const right = parseGroups(halves[1]);
  if (!right) return null;
  const missing = 8 - (left.length + right.length);
  if (missing < 1) return null;
  return [...left, ...new Array<number>(missing).fill(0), ...right];
}

function isBlockedIpv6(raw: string): boolean {
  const segs = expandIpv6(raw);
  if (!segs) return true;
  if (segs.every((s) => s === 0)) return true; // ::
  if (segs.slice(0, 7).every((s) => s === 0) && segs[7] === 1) return true; // ::1
  // IPv4-mapped ::ffff:a.b.c.d
  if (segs.slice(0, 5).every((s) => s === 0) && segs[5] === 0xffff) {
    const octets: [number, number, number, number] = [
      (segs[6] >> 8) & 0xff,
      segs[6] & 0xff,
      (segs[7] >> 8) & 0xff,
      segs[7] & 0xff,
    ];
    return isBlockedIpv4(octets);
  }
  const [g0, g1, g2] = segs;
  if (g0 === 0x0064 && g1 === 0xff9b) return true; // NAT64
  if (g0 === 0x2002) return true; // 6to4
  if (g0 === 0x2001 && (g1 === 0x0000 || g1 === 0x0db8 || (g1 === 0x0002 && g2 === 0))) {
    return true;
  }
  if ((g0 & 0xfe00) === 0xfc00) return true; // ULA fc00::/7 (includes AWS fd00:ec2::254)
  if ((g0 & 0xffc0) === 0xfe80) return true; // link-local fe80::/10
  if ((g0 & 0xff00) === 0xff00) return true; // multicast
  // Only global unicast 2000::/3 is public.
  return (g0 & 0xe000) !== 0x2000;
}

/**
 * Early client-side check matching the Rust `addon_fetch` / `web_article` SSRF
 * guard (`allow_local = false`). Blocks localhost, private/loopback/metadata
 * IPv4/IPv6 literals before invoking the backend.
 */
export function isBlockedArticleHost(rawHostname: string): boolean {
  const lower = rawHostname.trim().toLowerCase();
  if (!lower) return true;

  if (lower.startsWith('[') && lower.endsWith(']')) {
    return isBlockedIpv6(lower.slice(1, -1));
  }
  if (lower.includes(':')) {
    return isBlockedIpv6(lower);
  }

  const withoutDot = lower.endsWith('.') ? lower.slice(0, -1) : lower;
  if (
    withoutDot === '' ||
    withoutDot === 'localhost' ||
    withoutDot.endsWith('.localhost') ||
    withoutDot === 'localhost.localdomain'
  ) {
    return true;
  }

  const ipv4 = parseIpv4Strict(withoutDot);
  if (ipv4) {
    return isBlockedIpv4(ipv4);
  }

  // Reject purely numeric last labels (e.g. hex/octal/decimal IPv4 tricks if
  // an engine did not normalize them).
  const labels = withoutDot.split('.');
  const last = labels[labels.length - 1] ?? '';
  if (/^\d+$/.test(last) || /^0x[0-9a-f]+$/.test(last)) {
    return true;
  }

  return false;
}

export function validateWebArticleUrl(raw: string): WebArticleUrlValidationResult {
  const trimmed = raw.trim();
  if (trimmed.length === 0) {
    return { ok: false, reason: 'empty' };
  }
  if (trimmed.length > MAX_URL_LENGTH) {
    return { ok: false, reason: 'invalid_url' };
  }

  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return { ok: false, reason: 'invalid_url' };
  }

  if (parsed.protocol !== 'https:') {
    return { ok: false, reason: 'https_required' };
  }

  if (!parsed.hostname) {
    return { ok: false, reason: 'invalid_url' };
  }

  if (isBlockedArticleHost(parsed.hostname)) {
    return { ok: false, reason: 'blocked_address' };
  }

  return { ok: true, url: parsed.toString() };
}

export type WebArticleErrorMessage = {
  key: MessageKey;
  params?: Record<string, string | number>;
};

export function validationReasonToMessage(
  reason: WebArticleUrlErrorReason,
): WebArticleErrorMessage {
  switch (reason) {
    case 'empty':
      return { key: 'library.webArticle.error.empty' };
    case 'invalid_url':
      return { key: 'library.webArticle.error.invalidUrl' };
    case 'https_required':
      return { key: 'library.webArticle.error.httpsRequired' };
    case 'blocked_address':
      return { key: 'library.webArticle.error.blockedAddress' };
  }
}

type MaybeCommandError = Error & { commandError?: CommandErrorDto };

export function mapWebArticleError(error: unknown): WebArticleErrorMessage {
  const code = (error as MaybeCommandError | null | undefined)?.commandError?.code;
  if (!code) {
    return { key: 'library.webArticle.error.generic' };
  }

  if (code.startsWith('ARTICLE_HTTP_')) {
    const status = code.slice('ARTICLE_HTTP_'.length);
    return { key: 'library.webArticle.error.httpStatus', params: { status } };
  }

  switch (code) {
    case 'ARTICLE_INVALID_URL':
      return { key: 'library.webArticle.error.invalidUrl' };
    case 'ARTICLE_HTTPS_REQUIRED':
      return { key: 'library.webArticle.error.httpsRequired' };
    case 'ARTICLE_BLOCKED_ADDRESS':
      return { key: 'library.webArticle.error.blockedAddress' };
    case 'ARTICLE_TOO_LARGE':
      return { key: 'library.webArticle.error.tooLarge' };
    case 'ARTICLE_UNSUPPORTED_CONTENT_TYPE':
      return { key: 'library.webArticle.error.unsupportedContentType' };
    case 'ARTICLE_EMPTY_CONTENT':
      return { key: 'library.webArticle.error.emptyContent' };
    case 'ARTICLE_NETWORK':
      return { key: 'library.webArticle.error.network' };
    default:
      return { key: 'library.webArticle.error.generic' };
  }
}

export function mapRssFeedError(error: unknown): WebArticleErrorMessage {
  const code = (error as MaybeCommandError | null | undefined)?.commandError?.code;
  if (!code) {
    return { key: 'library.webArticle.rss.error.generic' };
  }

  if (code.startsWith('RSS_HTTP_')) {
    const status = code.slice('RSS_HTTP_'.length);
    return { key: 'library.webArticle.error.httpStatus', params: { status } };
  }

  switch (code) {
    case 'RSS_INVALID_URL':
      return { key: 'library.webArticle.error.invalidUrl' };
    case 'RSS_HTTPS_REQUIRED':
      return { key: 'library.webArticle.error.httpsRequired' };
    case 'RSS_BLOCKED_ADDRESS':
      return { key: 'library.webArticle.error.blockedAddress' };
    case 'RSS_TOO_LARGE':
      return { key: 'library.webArticle.rss.error.tooLarge' };
    case 'RSS_PARSE_ERROR':
      return { key: 'library.webArticle.rss.error.parseError' };
    case 'RSS_NETWORK':
      return { key: 'library.webArticle.rss.error.network' };
    default:
      return { key: 'library.webArticle.rss.error.generic' };
  }
}
