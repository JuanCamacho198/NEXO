import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import {
  type AddressClass,
  classifyHostLiteral,
  classifyIp,
  isAddressAllowed,
  isHostLiteralAllowed,
} from '../src/networkGuard';

interface NetworkGuardCase {
  kind: 'ip' | 'host';
  input: string;
  class: AddressClass;
}

interface NetworkGuardFixture {
  cases: NetworkGuardCase[];
}

const fixture = JSON.parse(
  readFileSync(
    fileURLToPath(new URL('./fixtures/conformance/network-guard.json', import.meta.url)),
    'utf8',
  ),
) as NetworkGuardFixture;

describe('network guard conformance corpus', () => {
  for (const testCase of fixture.cases) {
    it(`${testCase.kind} ${JSON.stringify(testCase.input)} -> ${testCase.class}`, () => {
      if (testCase.kind === 'ip') {
        expect(classifyIp(testCase.input)).toBe(testCase.class);
      } else {
        expect(classifyHostLiteral(testCase.input)).toBe(testCase.class);
      }
    });
  }
});

describe('isAddressAllowed', () => {
  it('allows public addresses regardless of allowLocal', () => {
    expect(isAddressAllowed('8.8.8.8', false)).toBe(true);
    expect(isAddressAllowed('8.8.8.8', true)).toBe(true);
    expect(isAddressAllowed('2001:4860:4860::8888', false)).toBe(true);
    expect(isAddressAllowed('::ffff:8.8.8.8', true)).toBe(true);
  });

  it('allows LAN addresses only when allowLocal is true', () => {
    const lanAddresses = [
      '127.0.0.1',
      '10.0.0.1',
      '172.16.0.1',
      '192.168.1.10',
      '100.64.0.1',
      '169.254.1.1',
      '::1',
      'fc00::1',
      'fd12:3456:789a::1',
      'fe80::1',
      '::ffff:127.0.0.1',
    ];
    for (const address of lanAddresses) {
      expect(isAddressAllowed(address, false)).toBe(false);
      expect(isAddressAllowed(address, true)).toBe(true);
    }
  });

  it('never allows blocked or malformed addresses', () => {
    const blockedAddresses = [
      '0.0.0.0',
      '169.254.169.254',
      '224.0.0.1',
      '255.255.255.255',
      '::',
      'fd00:ec2::254',
      '64:ff9b::8.8.8.8',
      '2002::1',
      '2001:db8::1',
      'ff02::1',
      'not-an-ip',
      '',
      '300.1.1.1',
    ];
    for (const address of blockedAddresses) {
      expect(isAddressAllowed(address, false)).toBe(false);
      expect(isAddressAllowed(address, true)).toBe(false);
    }
  });
});

describe('isHostLiteralAllowed', () => {
  it('returns null for domains that need DNS resolution', () => {
    for (const host of [
      'example.com',
      'api.example.org',
      'not-an-ip',
      'localhost.evil.example',
      'foo.localhost.example',
    ]) {
      expect(classifyHostLiteral(host)).toBeNull();
      expect(isHostLiteralAllowed(host, false)).toBeNull();
      expect(isHostLiteralAllowed(host, true)).toBeNull();
    }
  });

  it('applies allowLocal to localhost and shorthand IPv4 literals', () => {
    for (const host of ['localhost', 'sub.localhost', 'LOCALHOST.', '127.1', '0x7f000001', '0177.0.0.1', '2130706433']) {
      expect(isHostLiteralAllowed(host, false)).toBe(false);
      expect(isHostLiteralAllowed(host, true)).toBe(true);
    }
  });

  it('allows public literals and rejects blocked literals even with allowLocal', () => {
    expect(isHostLiteralAllowed('8.8.8.8', false)).toBe(true);
    expect(isHostLiteralAllowed('0x08080808', false)).toBe(true);
    for (const host of ['169.254.169.254', '2852039166', '300.1.1.1', '1.2.3.4.5', '::gggg']) {
      expect(isHostLiteralAllowed(host, false)).toBe(false);
      expect(isHostLiteralAllowed(host, true)).toBe(false);
    }
  });
});
