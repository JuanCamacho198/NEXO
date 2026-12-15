/**
 * SSRF address classification. Pure, no I/O, no DNS.
 *
 * Every entry point fails closed: an input that cannot be parsed is treated
 * as `blocked`, never `public`. Hostnames are never resolved here; callers
 * must resolve them and check every returned address with `isAddressAllowed`.
 */

export type AddressClass = 'public' | 'lan' | 'blocked';

type Ipv6Groups = readonly [
  number,
  number,
  number,
  number,
  number,
  number,
  number,
  number,
];

const IPV4_OCTET = /^(0|[1-9][0-9]{0,2})$/;
const HEX_GROUP = /^[0-9a-f]{1,4}$/;
const DECIMAL_NUMBER = /^[0-9]+$/;
const HEX_NUMBER = /^0[xX][0-9a-fA-F]+$/;
const OCTAL_NUMBER = /^0[0-7]*$/;

function parseIpv4Strict(input: string): number | null {
  const parts = input.split('.');
  if (parts.length !== 4) return null;
  let value = 0;
  for (const part of parts) {
    if (!IPV4_OCTET.test(part)) return null;
    const octet = Number(part);
    if (octet > 255) return null;
    value = value * 256 + octet;
  }
  return value >>> 0;
}

function parseIpv6Groups(parts: readonly string[], allowIpv4Tail: boolean): number[] | null {
  const groups: number[] = [];
  for (let index = 0; index < parts.length; index += 1) {
    const part = parts[index];
    if (part.length === 0) return null;
    const isLast = index === parts.length - 1;
    if (allowIpv4Tail && isLast && part.includes('.')) {
      const embedded = parseIpv4Strict(part);
      if (embedded === null) return null;
      groups.push((embedded >>> 16) & 0xffff, embedded & 0xffff);
      continue;
    }
    if (!HEX_GROUP.test(part)) return null;
    groups.push(Number.parseInt(part, 16));
  }
  return groups;
}

function parseIpv6(input: string): Ipv6Groups | null {
  const lower = input.toLowerCase();
  if (lower.length === 0 || lower.includes('%')) return null;
  const compression = lower.indexOf('::');
  if (compression !== -1 && lower.indexOf('::', compression + 2) !== -1) return null;
  if (compression === -1) {
    if (lower.startsWith(':') || lower.endsWith(':')) return null;
    const groups = parseIpv6Groups(lower.split(':'), true);
    if (groups === null || groups.length !== 8) return null;
    return groups as Ipv6Groups;
  }
  const left = lower.slice(0, compression);
  const right = lower.slice(compression + 2);
  if (left.startsWith(':') || right.startsWith(':') || right.endsWith(':')) return null;
  const leftGroups = parseIpv6Groups(left === '' ? [] : left.split(':'), false);
  const rightGroups = parseIpv6Groups(right === '' ? [] : right.split(':'), true);
  if (leftGroups === null || rightGroups === null) return null;
  const missing = 8 - (leftGroups.length + rightGroups.length);
  if (missing < 1) return null;
  const groups = [...leftGroups, ...new Array<number>(missing).fill(0), ...rightGroups];
  return groups as Ipv6Groups;
}

function classifyIpv4(value: number): AddressClass {
  const a = (value >>> 24) & 0xff;
  const b = (value >>> 16) & 0xff;
  const c = (value >>> 8) & 0xff;
  const d = value & 0xff;
  if (a === 0) return 'blocked';
  if (a === 127) return 'lan';
  if (a === 10) return 'lan';
  if (a === 172 && b >= 16 && b <= 31) return 'lan';
  if (a === 192 && b === 168) return 'lan';
  if (a === 100 && b >= 64 && b <= 127) return 'lan';
  if (a === 169 && b === 254) return c === 169 && d === 254 ? 'blocked' : 'lan';
  if (a >= 224) return 'blocked';
  if (a === 192 && b === 0 && (c === 0 || c === 2)) return 'blocked';
  if (a === 198 && b === 51 && c === 100) return 'blocked';
  if (a === 203 && b === 0 && c === 113) return 'blocked';
  if (a === 198 && (b === 18 || b === 19)) return 'blocked';
  if (a === 192 && b === 88 && c === 99) return 'blocked';
  return 'public';
}

function classifyIpv6(groups: Ipv6Groups): AddressClass {
  const [g0, g1, g2, g3, g4, g5, g6, g7] = groups;
  if (groups.every((group) => group === 0)) return 'blocked';
  if (g0 === 0 && g1 === 0 && g2 === 0 && g3 === 0 && g4 === 0 && g5 === 0 && g6 === 0 && g7 === 1) {
    return 'lan';
  }
  if (g0 === 0 && g1 === 0 && g2 === 0 && g3 === 0 && g4 === 0 && g5 === 0xffff) {
    return classifyIpv4(((g6 << 16) | g7) >>> 0);
  }
  if (g0 === 0x0064 && g1 === 0xff9b) {
    if ((g2 | g3 | g4 | g5) === 0) return 'blocked';
    if (g2 === 0x0001) return 'blocked';
  }
  if (g0 === 0x2002) return 'blocked';
  if (g0 === 0x2001 && g1 === 0x0000) return 'blocked';
  if (g0 === 0x2001 && g1 === 0x0db8) return 'blocked';
  if (g0 === 0x2001 && g1 === 0x0002 && g2 === 0x0000) return 'blocked';
  if (g0 === 0xfd00 && g1 === 0x0ec2 && g2 === 0 && g3 === 0 && g4 === 0 && g5 === 0 && g6 === 0 && g7 === 0x0254) {
    return 'blocked';
  }
  if ((g0 & 0xfe00) === 0xfc00) return 'lan';
  if ((g0 & 0xffc0) === 0xfe80) return 'lan';
  if ((g0 & 0xff00) === 0xff00) return 'blocked';
  if ((g0 & 0xe000) === 0x2000) return 'public';
  return 'blocked';
}

/** Classify a dotted or colon-separated IP literal. Malformed input is blocked. */
export function classifyIp(ip: string): AddressClass {
  if (typeof ip !== 'string' || ip.length === 0) return 'blocked';
  if (ip.includes(':')) {
    const groups = parseIpv6(ip);
    return groups === null ? 'blocked' : classifyIpv6(groups);
  }
  const value = parseIpv4Strict(ip);
  return value === null ? 'blocked' : classifyIpv4(value);
}

function lastLabel(host: string): string | null {
  const labels = host.split('.');
  if (labels.length > 0 && labels[labels.length - 1] === '') {
    if (labels.length === 1) return null;
    labels.pop();
  }
  return labels[labels.length - 1] ?? null;
}

function looksNumericHost(host: string): boolean {
  const last = lastLabel(host);
  if (last === null || last.length === 0) return false;
  return DECIMAL_NUMBER.test(last) || HEX_NUMBER.test(last);
}

function parseIpv4Loose(input: string): number | null {
  const parts = input.split('.');
  if (parts.length > 1 && parts[parts.length - 1] === '') parts.pop();
  if (parts.length === 0 || parts.length > 4) return null;
  const numbers: number[] = [];
  for (const part of parts) {
    if (part.length === 0) return null;
    let value: number;
    if (/^0[xX]/.test(part)) {
      if (!HEX_NUMBER.test(part)) return null;
      value = Number.parseInt(part.slice(2), 16);
    } else if (part.length > 1 && part.startsWith('0')) {
      if (!OCTAL_NUMBER.test(part)) return null;
      value = Number.parseInt(part, 8);
    } else {
      if (!DECIMAL_NUMBER.test(part)) return null;
      value = Number.parseInt(part, 10);
    }
    numbers.push(value);
  }
  for (let index = 0; index < numbers.length - 1; index += 1) {
    if (numbers[index] > 255) return null;
  }
  const last = numbers[numbers.length - 1];
  if (last >= 256 ** (5 - numbers.length)) return null;
  let value = last;
  for (let index = 0; index < numbers.length - 1; index += 1) {
    value += numbers[index] * 256 ** (3 - index);
  }
  return value >>> 0;
}

/**
 * Classify a URL host when it is an IP literal or localhost-like name.
 * Returns `null` for a domain name: the caller must resolve it and check every
 * resolved address with `isAddressAllowed`.
 */
export function classifyHostLiteral(host: string): AddressClass | null {
  if (typeof host !== 'string' || host.length === 0) return 'blocked';
  let normalized = host;
  if (normalized.startsWith('[') && normalized.endsWith(']')) {
    const groups = parseIpv6(normalized.slice(1, -1));
    return groups === null ? 'blocked' : classifyIpv6(groups);
  }
  if (normalized.includes(':')) {
    const groups = parseIpv6(normalized);
    return groups === null ? 'blocked' : classifyIpv6(groups);
  }
  const lower = normalized.toLowerCase();
  const withoutTrailingDot = lower.endsWith('.') ? lower.slice(0, -1) : lower;
  if (withoutTrailingDot === 'localhost' || withoutTrailingDot.endsWith('.localhost')) {
    return 'lan';
  }
  if (looksNumericHost(lower)) {
    const value = parseIpv4Loose(lower);
    return value === null ? 'blocked' : classifyIpv4(value);
  }
  return null;
}

/** True when the address is public, or LAN when `allowLocal` is set. Blocked never passes. */
export function isAddressAllowed(ip: string, allowLocal: boolean): boolean {
  const addressClass = classifyIp(ip);
  return addressClass === 'public' || (allowLocal && addressClass === 'lan');
}

/**
 * `null` means the host is a domain name and must be resolved first.
 * Literal hosts are allowed or rejected immediately.
 */
export function isHostLiteralAllowed(host: string, allowLocal: boolean): boolean | null {
  const hostClass = classifyHostLiteral(host);
  if (hostClass === null) return null;
  return hostClass === 'public' || (allowLocal && hostClass === 'lan');
}
