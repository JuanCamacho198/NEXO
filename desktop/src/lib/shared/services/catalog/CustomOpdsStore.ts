/**
 * Persistent store for user-configured Custom OPDS 1.2 servers
 * (Komga, Kavita, Calibre-Web, LAN or HTTPS).
 *
 * Allows HTTPS anywhere and plain HTTP on loopback/private LAN hosts.
 */
import { isLocalOrLanOpdsHost } from './OpdsCatalogParser';

export const CUSTOM_OPDS_STORAGE_KEY = 'nexo.customOpds.servers.v1';

export interface CustomOpdsServer {
  readonly id: string;
  readonly name: string;
  readonly url: string;
  readonly username: string | null;
  readonly password: string | null;
  readonly createdAt: string;
  readonly updatedAt: string;
}

export interface CustomOpdsServerInput {
  name: string;
  url: string;
  username?: string | null;
  password?: string | null;
}

export type CustomOpdsUrlError =
  'empty' | 'invalid_url' | 'unsupported_scheme' | 'http_remote_not_allowed';

export type CustomOpdsUrlValidation =
  | { readonly ok: true; readonly normalizedUrl: string }
  | { readonly ok: false; readonly error: CustomOpdsUrlError };

export interface CustomOpdsStorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
}

export function validateCustomOpdsUrl(rawUrl: string): CustomOpdsUrlValidation {
  const trimmed = rawUrl.trim();
  if (!trimmed) return { ok: false, error: 'empty' };

  let parsed: URL;
  try {
    parsed = new URL(trimmed);
  } catch {
    return { ok: false, error: 'invalid_url' };
  }

  if (parsed.protocol === 'https:') {
    return { ok: true, normalizedUrl: parsed.toString() };
  }
  if (parsed.protocol === 'http:') {
    if (isLocalOrLanOpdsHost(parsed.hostname)) {
      return { ok: true, normalizedUrl: parsed.toString() };
    }
    return { ok: false, error: 'http_remote_not_allowed' };
  }
  return { ok: false, error: 'unsupported_scheme' };
}

function sanitizeServer(raw: unknown): CustomOpdsServer | null {
  if (!raw || typeof raw !== 'object') return null;
  const obj = raw as Record<string, unknown>;
  const id = typeof obj.id === 'string' ? obj.id.trim() : '';
  const name = typeof obj.name === 'string' ? obj.name.trim() : '';
  const rawUrl = typeof obj.url === 'string' ? obj.url.trim() : '';
  if (!id || !name) return null;
  const checked = validateCustomOpdsUrl(rawUrl);
  if (!checked.ok) return null;

  const username =
    typeof obj.username === 'string' && obj.username.trim() !== '' ? obj.username.trim() : null;
  const password = typeof obj.password === 'string' && obj.password !== '' ? obj.password : null;
  const now = new Date().toISOString();

  return {
    id,
    name,
    url: checked.normalizedUrl,
    username,
    password: username ? password : null,
    createdAt: typeof obj.createdAt === 'string' && obj.createdAt ? obj.createdAt : now,
    updatedAt: typeof obj.updatedAt === 'string' && obj.updatedAt ? obj.updatedAt : now,
  };
}

function generateId(): string {
  if (
    typeof globalThis.crypto !== 'undefined' &&
    typeof globalThis.crypto.randomUUID === 'function'
  ) {
    return globalThis.crypto.randomUUID();
  }
  return `opds-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

export interface CustomOpdsStore {
  list(): CustomOpdsServer[];
  get(id: string): CustomOpdsServer | null;
  add(input: CustomOpdsServerInput): CustomOpdsServer;
  update(id: string, patch: Partial<CustomOpdsServerInput>): CustomOpdsServer | null;
  remove(id: string): boolean;
  onChanged(listener: (servers: CustomOpdsServer[]) => void): () => void;
}

export function createCustomOpdsStore(storage?: CustomOpdsStorageLike | null): CustomOpdsStore {
  const listeners = new Set<(servers: CustomOpdsServer[]) => void>();

  function resolveStorage(): CustomOpdsStorageLike | null {
    if (storage !== undefined) return storage;
    if (typeof globalThis.localStorage !== 'undefined') return globalThis.localStorage;
    return null;
  }

  function readAll(): CustomOpdsServer[] {
    const store = resolveStorage();
    if (!store) return [];
    try {
      const raw = store.getItem(CUSTOM_OPDS_STORAGE_KEY);
      if (!raw) return [];
      const parsed = JSON.parse(raw) as unknown;
      if (!Array.isArray(parsed)) return [];
      return parsed.map(sanitizeServer).filter((item): item is CustomOpdsServer => item !== null);
    } catch {
      return [];
    }
  }

  function writeAll(servers: CustomOpdsServer[]): void {
    const store = resolveStorage();
    if (store) {
      try {
        store.setItem(CUSTOM_OPDS_STORAGE_KEY, JSON.stringify(servers));
      } catch {
        // Ignore storage quota / privacy errors.
      }
    }
    for (const listener of listeners) {
      listener(servers);
    }
  }

  return {
    list(): CustomOpdsServer[] {
      return readAll();
    },

    get(id: string): CustomOpdsServer | null {
      return readAll().find((s) => s.id === id) ?? null;
    },

    add(input: CustomOpdsServerInput): CustomOpdsServer {
      const name = input.name.trim();
      if (!name) throw new Error('OPDS server name is required');
      const checked = validateCustomOpdsUrl(input.url);
      if (!checked.ok) throw new Error(`Invalid OPDS URL: ${checked.error}`);

      const username = input.username?.trim() || null;
      const password = username && input.password ? input.password : null;
      const now = new Date().toISOString();

      const created: CustomOpdsServer = {
        id: generateId(),
        name,
        url: checked.normalizedUrl,
        username,
        password,
        createdAt: now,
        updatedAt: now,
      };
      const next = [...readAll(), created];
      writeAll(next);
      return created;
    },

    update(id: string, patch: Partial<CustomOpdsServerInput>): CustomOpdsServer | null {
      const current = readAll();
      const idx = current.findIndex((s) => s.id === id);
      if (idx < 0) return null;
      const existing = current[idx]!;

      const nextName = patch.name !== undefined ? patch.name.trim() : existing.name;
      if (!nextName) throw new Error('OPDS server name is required');

      let nextUrl = existing.url;
      if (patch.url !== undefined) {
        const checked = validateCustomOpdsUrl(patch.url);
        if (!checked.ok) throw new Error(`Invalid OPDS URL: ${checked.error}`);
        nextUrl = checked.normalizedUrl;
      }

      const nextUsername =
        patch.username !== undefined ? patch.username?.trim() || null : existing.username;
      const nextPassword = !nextUsername
        ? null
        : patch.password !== undefined
          ? patch.password || null
          : existing.password;

      const updated: CustomOpdsServer = {
        ...existing,
        name: nextName,
        url: nextUrl,
        username: nextUsername,
        password: nextPassword,
        updatedAt: new Date().toISOString(),
      };
      const next = [...current];
      next[idx] = updated;
      writeAll(next);
      return updated;
    },

    remove(id: string): boolean {
      const current = readAll();
      const next = current.filter((s) => s.id !== id);
      if (next.length === current.length) return false;
      writeAll(next);
      return true;
    },

    onChanged(listener: (servers: CustomOpdsServer[]) => void): () => void {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
  };
}

export const customOpdsStore: CustomOpdsStore = createCustomOpdsStore();
