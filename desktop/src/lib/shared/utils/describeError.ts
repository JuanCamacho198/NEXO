type ErrorFields = { message?: unknown; code?: unknown; details?: unknown; hint?: unknown };

/**
 * The structured payload of a rejection, if it carries one. Tauri commands
 * reject with `{ code, message, … }`, either as an object or as its JSON text;
 * Supabase/PostgREST rejects with a plain object.
 */
export function errorFields(error: unknown): ErrorFields | null {
  if (typeof error === 'object' && error !== null) return error as ErrorFields;
  if (typeof error !== 'string' || !error.trimStart().startsWith('{')) return null;
  try {
    const parsed = JSON.parse(error) as unknown;
    return typeof parsed === 'object' && parsed !== null ? (parsed as ErrorFields) : null;
  } catch {
    return null;
  }
}

const fieldText = (value: unknown): string | null => {
  if (typeof value === 'number') return String(value);
  if (typeof value !== 'string') return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
};

/**
 * Readable text for any thrown value. `String()` turns the plain objects that
 * Tauri and Supabase reject with into "[object Object]", so their message,
 * code, details and hint are spelled out.
 */
export function describeError(error: unknown): string {
  const fields = errorFields(error);
  if (fields === null) return String(error);
  const message = fieldText(fields.message);
  const extras = (['code', 'details', 'hint'] as const)
    .map((key) => [key, fieldText(fields[key])] as const)
    .filter(([, value]) => value !== null)
    .map(([key, value]) => `${key}: ${value}`);
  if (message === null && extras.length === 0) {
    if (typeof error === 'string') return error;
    try {
      const json = JSON.stringify(error);
      if (json && json !== '{}') return json;
    } catch {
      // Circular or otherwise unserialisable: fall through.
    }
    return String(error);
  }
  const head = message ?? (error instanceof Error ? error.name : 'Error');
  return extras.length > 0 ? `${head} (${extras.join('; ')})` : head;
}
