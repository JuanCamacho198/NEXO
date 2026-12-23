import type { SupabaseClient } from '@supabase/supabase-js';
import { getSessionClient, hasLiveSession } from '$lib/services/supabase';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import type { AudiobookTranscriptSyncRow } from '$lib/shared/types';

export const AUDIOBOOK_TRANSCRIPTS_TABLE = 'audiobook_transcripts';

export type SupabaseAudiobookTranscriptRow = {
  user_id: string;
  book_id: string;
  track_index: number;
  vtt_content: string;
  engine: string;
  model_id: string;
  language: string | null;
  updated_at: string;
};

export interface AudiobookTranscriptSyncPort {
  upsertTranscript(row: AudiobookTranscriptSyncRow): Promise<void>;
  fetchTranscript(bookId: string, trackIndex: number): Promise<AudiobookTranscriptSyncRow | null>;
}

export function toSupabaseAudiobookTranscriptRow(
  row: AudiobookTranscriptSyncRow,
): SupabaseAudiobookTranscriptRow {
  return {
    user_id: row.userId,
    book_id: row.bookId,
    track_index: row.trackIndex,
    vtt_content: row.vttContent,
    engine: row.engine,
    model_id: row.modelId,
    language: row.language,
    updated_at: row.updatedAt,
  };
}

export function fromSupabaseAudiobookTranscriptRow(
  raw: Record<string, unknown>,
): AudiobookTranscriptSyncRow {
  return {
    userId: String(raw.user_id ?? ''),
    bookId: String(raw.book_id ?? ''),
    trackIndex: Math.max(0, Math.trunc(Number(raw.track_index ?? 0))),
    vttContent: String(raw.vtt_content ?? ''),
    engine: String(raw.engine ?? ''),
    modelId: String(raw.model_id ?? ''),
    language: raw.language === null || raw.language === undefined ? null : String(raw.language),
    updatedAt: String(raw.updated_at ?? ''),
  };
}

/** Strictly newer remote wins; equal or unparseable timestamps keep local. */
export function resolveAudiobookTranscriptLww(
  local: AudiobookTranscriptSyncRow | null,
  remote: AudiobookTranscriptSyncRow | null,
): 'local' | 'remote' {
  if (!local) return remote ? 'remote' : 'local';
  if (!remote) return 'local';
  const localMs = Date.parse(local.updatedAt);
  const remoteMs = Date.parse(remote.updatedAt);
  if (!Number.isFinite(remoteMs)) return 'local';
  if (!Number.isFinite(localMs)) return 'remote';
  return remoteMs > localMs ? 'remote' : 'local';
}

export function mergeAudiobookTranscriptLww(
  local: AudiobookTranscriptSyncRow | null,
  remote: AudiobookTranscriptSyncRow | null,
): AudiobookTranscriptSyncRow | null {
  const source = resolveAudiobookTranscriptLww(local, remote);
  return source === 'remote' ? remote : local;
}

export class AudiobookTranscriptSync implements AudiobookTranscriptSyncPort {
  private readonly supabase: SupabaseClient;
  private readonly userId: string;
  private readonly injectedClient: boolean;

  constructor(userId: string, client?: SupabaseClient) {
    this.userId = userId;
    this.injectedClient = client !== undefined;
    this.supabase = client ?? getSessionClient();
  }

  private isGated(): boolean {
    if (this.injectedClient) return false;
    return !hasLiveSession() || authState.userId !== this.userId;
  }

  async upsertTranscript(row: AudiobookTranscriptSyncRow): Promise<void> {
    if (this.isGated()) return;
    const { error } = await this.supabase
      .from(AUDIOBOOK_TRANSCRIPTS_TABLE)
      .upsert(toSupabaseAudiobookTranscriptRow(row), {
        onConflict: 'user_id,book_id,track_index',
        ignoreDuplicates: false,
      });
    if (error) throw error;
  }

  async fetchTranscript(
    bookId: string,
    trackIndex: number,
  ): Promise<AudiobookTranscriptSyncRow | null> {
    if (this.isGated()) return null;
    const { data, error } = await this.supabase
      .from(AUDIOBOOK_TRANSCRIPTS_TABLE)
      .select('*')
      .eq('user_id', this.userId)
      .eq('book_id', bookId)
      .eq('track_index', trackIndex)
      .maybeSingle();
    if (error) throw error;
    return data ? fromSupabaseAudiobookTranscriptRow(data as Record<string, unknown>) : null;
  }

  async fetchBookTranscripts(bookId: string): Promise<AudiobookTranscriptSyncRow[]> {
    if (this.isGated()) return [];
    const { data, error } = await this.supabase
      .from(AUDIOBOOK_TRANSCRIPTS_TABLE)
      .select('*')
      .eq('user_id', this.userId)
      .eq('book_id', bookId)
      .order('track_index', { ascending: true });
    if (error) throw error;
    return ((data ?? []) as Record<string, unknown>[]).map(fromSupabaseAudiobookTranscriptRow);
  }
}

export function defaultAudiobookTranscriptSyncPort(
  userId: string | null,
): AudiobookTranscriptSyncPort | null {
  if (!userId) return null;
  return new AudiobookTranscriptSync(userId);
}
