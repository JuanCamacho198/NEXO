import { readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import type { SupabaseClient } from '@supabase/supabase-js';
import {
  AUDIOBOOK_TRANSCRIPTION_MODELS,
  DEFAULT_TRANSCRIPTION_MODEL_ID,
} from '$lib/features/audiobook/audiobookTranscription';
import { parseAudiobookCues, cuesToWebVtt } from '$lib/features/audiobook/audiobookCueParser';
import {
  AudiobookTranscriptSync,
  fromSupabaseAudiobookTranscriptRow,
  resolveAudiobookTranscriptLww,
  toSupabaseAudiobookTranscriptRow,
  type SupabaseAudiobookTranscriptRow,
} from '$lib/features/audiobook/audiobookTranscriptSync';
import type { AudiobookTranscriptSyncRow } from '$lib/shared/types';

type Fixture = {
  defaultModelId: string;
  models: unknown[];
  syncRow: { sample: AudiobookTranscriptSyncRow };
  lwwCases: Array<{
    name: string;
    input: {
      local: AudiobookTranscriptSyncRow | null;
      remote: AudiobookTranscriptSyncRow | null;
    };
    expected: 'local' | 'remote';
  }>;
  vttRoundtripCases: Array<{
    name: string;
    vtt: string;
    cues: Array<{ startMs: number; endMs: number; text: string }>;
  }>;
};

function locateFixture(): string {
  let dir = resolve(process.cwd());
  for (;;) {
    const candidate = join(dir, 'packages', 'sync-contract-fixtures', 'audiobook-transcript.json');
    try {
      statSync(candidate);
      return candidate;
    } catch {
      const parent = dirname(dir);
      if (parent === dir)
        throw new Error(`audiobook-transcript.json not found above ${process.cwd()}`);
      dir = parent;
    }
  }
}

const fixture = JSON.parse(readFileSync(locateFixture(), 'utf-8')) as Fixture;

describe('sync contract: audiobook transcript', () => {
  it('matches the canonical downloadable transcription model registry', () => {
    expect(fixture.models).toHaveLength(3);
    expect(AUDIOBOOK_TRANSCRIPTION_MODELS).toEqual(fixture.models);
    expect(DEFAULT_TRANSCRIPTION_MODEL_ID).toBe(fixture.defaultModelId);
    const whisper = AUDIOBOOK_TRANSCRIPTION_MODELS.find(
      (model) => model.id === 'whisper-base-q5_0',
    );
    const parakeet = AUDIOBOOK_TRANSCRIPTION_MODELS.find(
      (model) => model.id === 'parakeet-tdt-0.6b-v3-int8',
    );
    const tinyasr = AUDIOBOOK_TRANSCRIPTION_MODELS.find(
      (model) => model.id === 'tinyasr-en-es-it-pt',
    );
    expect(whisper).toMatchObject({
      engine: 'whisper',
      approxSizeBytes: 59_768_832,
      default: true,
    });
    expect(parakeet).toMatchObject({
      engine: 'parakeet',
      approxSizeBytes: 640_000_000,
      default: false,
    });
    expect(tinyasr).toMatchObject({
      engine: 'tinyasr',
      approxSizeBytes: 38_731_524,
      languages: ['en', 'es', 'it', 'pt'],
      default: false,
    });
  });

  for (const lwwCase of fixture.lwwCases) {
    it(`LWW: ${lwwCase.name}`, () => {
      expect(resolveAudiobookTranscriptLww(lwwCase.input.local, lwwCase.input.remote)).toBe(
        lwwCase.expected,
      );
    });
  }

  for (const roundtrip of fixture.vttRoundtripCases) {
    it(`WebVTT roundtrip: ${roundtrip.name}`, () => {
      expect(parseAudiobookCues(roundtrip.vtt)).toEqual(roundtrip.cues);
      expect(parseAudiobookCues(cuesToWebVtt(roundtrip.cues))).toEqual(roundtrip.cues);
    });
  }

  it('maps the canonical sync row shape to and from the Supabase columns', () => {
    const row = fixture.syncRow.sample;
    const remote = toSupabaseAudiobookTranscriptRow(row);
    expect(remote).toEqual({
      user_id: row.userId,
      book_id: row.bookId,
      track_index: row.trackIndex,
      vtt_content: row.vttContent,
      engine: row.engine,
      model_id: row.modelId,
      language: row.language,
      updated_at: row.updatedAt,
    });
    expect(fromSupabaseAudiobookTranscriptRow(remote as Record<string, unknown>)).toEqual(row);
  });

  it('pushes and pulls through Supabase with conflict key user_id,book_id,track_index', async () => {
    const stored: SupabaseAudiobookTranscriptRow[] = [];
    const upserts: Array<{
      table: string;
      payload: SupabaseAudiobookTranscriptRow;
      options: unknown;
    }> = [];
    const fakeClient = {
      from(table: string) {
        return {
          async upsert(payload: SupabaseAudiobookTranscriptRow, options: unknown) {
            upserts.push({ table, payload, options });
            const index = stored.findIndex(
              (row) =>
                row.user_id === payload.user_id &&
                row.book_id === payload.book_id &&
                row.track_index === payload.track_index,
            );
            if (index >= 0) stored[index] = payload;
            else stored.push(payload);
            return { error: null };
          },
          select() {
            const filters: Array<[string, unknown]> = [];
            const builder = {
              eq(column: string, value: unknown) {
                filters.push([column, value]);
                return builder;
              },
              async maybeSingle() {
                const found = stored.find((row) =>
                  filters.every(
                    ([column, value]) =>
                      row[column as keyof SupabaseAudiobookTranscriptRow] === value,
                  ),
                );
                return { data: found ? { ...found } : null, error: null };
              },
            };
            return builder;
          },
        };
      },
    } as unknown as SupabaseClient;

    const sync = new AudiobookTranscriptSync(fixture.syncRow.sample.userId, fakeClient);
    const row = fixture.syncRow.sample;
    await sync.upsertTranscript(row);
    expect(upserts).toEqual([
      {
        table: 'audiobook_transcripts',
        payload: toSupabaseAudiobookTranscriptRow(row),
        options: { onConflict: 'user_id,book_id,track_index', ignoreDuplicates: false },
      },
    ]);
    await expect(sync.fetchTranscript(row.bookId, row.trackIndex)).resolves.toEqual(row);
    await expect(sync.fetchTranscript(row.bookId, 99)).resolves.toBeNull();
  });
});
