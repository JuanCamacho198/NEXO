import { describe, expect, it } from 'vitest';

import { describeError } from '$lib/shared/utils/describeError';

describe('describeError', () => {
  it('spells out a plain PostgREST error object instead of "[object Object]"', () => {
    const postgrest = {
      message: 'there is no unique or exclusion constraint matching the ON CONFLICT specification',
      code: '42P10',
      details: null,
      hint: null,
    };

    expect(describeError(postgrest)).toBe(
      'there is no unique or exclusion constraint matching the ON CONFLICT specification (code: 42P10)',
    );
  });

  it('includes details and hint when the server sends them', () => {
    const postgrest = {
      message: 'insert or update violates foreign key constraint',
      code: '23503',
      details: 'Key (book_id)=(b1) is not present in table "books".',
      hint: 'Upload the book first',
    };

    expect(describeError(postgrest)).toBe(
      'insert or update violates foreign key constraint (code: 23503; details: Key (book_id)=(b1) is not present in table "books".; hint: Upload the book first)',
    );
  });

  it('keeps a plain Error as its message', () => {
    expect(describeError(new Error('network drop'))).toBe('network drop');
  });

  it('adds the code an Error carries', () => {
    const err = Object.assign(new Error('RLS denied'), { status: 400, code: '42501' });
    expect(describeError(err)).toBe('RLS denied (code: 42501)');
  });

  it('serialises an object with none of the known fields', () => {
    expect(describeError({ status: 503 })).toBe('{"status":503}');
  });

  it('passes strings through and stringifies other primitives', () => {
    expect(describeError('boom')).toBe('boom');
    expect(describeError(undefined)).toBe('undefined');
  });

  it('reads a Tauri command error, as an object or as its JSON text', () => {
    const dto = { code: 'IO', message: 'disk is full', recoverable: false };
    expect(describeError(dto)).toBe('disk is full (code: IO)');
    expect(describeError(JSON.stringify(dto))).toBe('disk is full (code: IO)');
  });

  it('leaves a string that only looks like JSON alone', () => {
    expect(describeError('{not json')).toBe('{not json');
    expect(describeError('{}')).toBe('{}');
  });
});
