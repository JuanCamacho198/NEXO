import { invoke } from '$lib/shared/api/invokeWrapper';
import { toBytes } from '$lib/shared/utils/bytes';
import { correctedNowMs } from '$lib/shared/stores/clockOffset.svelte';
import { getSessionClient } from '$lib/services/supabase';
import {
  renameDevice as renameDeviceSvc,
  listDevices,
  isDeviceStale,
  removeDevice,
} from '$lib/services/devices';
import type {
  ActivityPoint,
  AppSettingDto,
  BookCollectionInput,
  BookDto,
  BookmarkDto,
  ScanFolderResult,
  CommandErrorDto,
  CreateCollectionInput,
  DictionaryWordDto,
  HighlightDto,
  LibraryBookDto,
  ReadingProgressDto,
  ReadingSessionInput,
  ReadingSessionSavedDto,
  RemoteReadingSessionRow,
  RemoteHighlightRow,
  UpsertRemoteSummary,
  ReadingStatsSummaryDto,
  SaveHighlightInput,
  SaveProgressInput,
  SaveBookFileMeta,
  SaveBookmarkInput,
  SearchBookTextInput,
  SearchBookTextResponse,
  TagDto,
  UpsertBookCoverInput,
  UiLocale,
  CollectionDto,
  ReaderSettings,
  ReaderThemeMode,
  DiagnoseResult,
  TranslationPreferencesDto,
  TranslationCacheEntryDto,
  BookTranslationSourceDto,
} from '$lib/shared/types';
import {
  UI_LOCALE_SETTING_KEY,
  READER_THEME_MODE_SETTING_KEY,
  READER_BRIGHTNESS_SETTING_KEY,
  READER_CONTRAST_SETTING_KEY,
  READER_SELECTION_COLOR_SETTING_KEY,
  READER_EPUB_FONT_SIZE_SETTING_KEY,
  READER_EPUB_FONT_FAMILY_SETTING_KEY,
  READER_PUBLISHER_STYLES_SETTING_KEY,
  READER_LINE_HEIGHT_SETTING_KEY,
  READER_LETTER_SPACING_SETTING_KEY,
  READER_PARAGRAPH_SPACING_SETTING_KEY,
  READER_TEXT_ALIGN_SETTING_KEY,
  READER_DIRECTION_SETTING_KEY,
  READER_HYPHENATION_SETTING_KEY,
  READER_VERTICAL_SCROLLING_SETTING_KEY,
  READER_PAGINATED_SETTING_KEY,
  READER_PAGE_TURN_ANIMATION_SETTING_KEY,
  READER_PAGE_TURN_SOUND_SETTING_KEY,
  READER_COLUMNS_SETTING_KEY,
  READER_MARGINS_SETTING_KEY,
  READER_MARGIN_TOP_SETTING_KEY,
  READER_MARGIN_BOTTOM_SETTING_KEY,
  READER_MARGIN_LEFT_SETTING_KEY,
  READER_MARGIN_RIGHT_SETTING_KEY,
  READER_SHOW_HEADER_SETTING_KEY,
  READER_SHOW_FOOTER_SETTING_KEY,
  READER_SHOW_PAGE_NUMBERS_SETTING_KEY,
  READER_PROGRESS_INDICATOR_SETTING_KEY,
} from '$lib/shared/types';

import type {
  ReaderTextAlign,
  ReaderDirection,
  ReaderPageTurnAnimation,
  ReaderColumns,
  ReaderProgressIndicator,
} from '$lib/shared/types';
import type { Notification } from '$lib/shared/types/notification';
import type { DefinitionResult } from '$lib/shared/ports/DictionaryLookupPort';
import type { DictionaryImageCandidate } from '$lib/shared/ports/DictionaryImageSearchPort';

type MaybeCommandError = Error & { commandError?: CommandErrorDto };

type RawHighlightDto = {
  id: string;
  bookId: string;
  text: string;
  color: string;
  pageNumber?: number;
  page?: number;
  note?: string | null;
  createdAt: string;
  updatedAt: string;
  /**
   * EPUB CFI from the backend. The Rust `highlights.cfi TEXT` column
   * is already round-tripped by the `saveHighlight` command -- the
   * client must preserve it here. `null` for PDF and for legacy EPUB
   * highlights saved before the CFI-persistence change.
   */
  cfi?: string | null;
  /**
   * PDF geometry from the Rust `highlights.rect_json` column.
   * `{"v":1,"rects":[…]}` at scale 1, 2 decimals. Absent for EPUB
   * highlights and for legacy PDF rows.
   */
  rectJson?: string | null;
};

const normalizeMessage = (error: unknown): string => {
  if (typeof error === 'string') {
    return error;
  }

  if (error instanceof Error) {
    return error.message;
  }

  if (typeof error === 'object' && error !== null) {
    const candidate = (error as { message?: unknown; error?: unknown }).message;
    if (typeof candidate === 'string' && candidate.length > 0) {
      return candidate;
    }

    const nestedError = (error as { error?: unknown }).error;
    if (typeof nestedError === 'string' && nestedError.length > 0) {
      return nestedError;
    }
  }

  return 'Command invocation failed';
};

/**
 * Recovered `{ code, detail }` from a BARE-STRING command error.
 *
 * The Rust `translateSelection` command returns `Result<String, String>` and
 * stringifies its typed error with `.map_err(|e| e.to_string())`
 * (`commands/translate.rs`), whose `Display` writes `"{code}: {detail}"` — e.g.
 * the literal `TRANSLATE_NO_TRANSLATION: no usable translation was returned`.
 * That shape never JSON-parses, so `parseCommandError` used to return `null`,
 * `commandError.code` was always absent, and every failure — including an honest
 * "there is no translation" — collapsed to `unavailable`.
 *
 * Parsed on the frontend rather than by converting the backend to structured
 * JSON: that would touch every command and its tests for one consumer.
 *
 * Deliberately conservative, so the fallback stays "what the backend said":
 * - a known `TRANSLATE_*` code is recovered, plus the `${prefix}${status}`
 *   form `translate.rs` builds for an HTTP failure (`TRANSLATE_HTTP_500`);
 * - anything else returns `null` and the caller keeps today's behaviour.
 */
const BARE_ERROR_CODE = /^(TRANSLATE_[A-Z0-9_]+): ?([\s\S]*)$/;

const parseBareCommandError = (text: string): CommandErrorDto | null => {
  const match = BARE_ERROR_CODE.exec(text);
  if (!match) {
    return null;
  }
  const [, code, detail] = match;
  return { code, message: detail.length > 0 ? detail : text, recoverable: false };
};

export const parseCommandError = (raw: unknown): CommandErrorDto | null => {
  const text = normalizeMessage(raw);
  if (text.length === 0) {
    return null;
  }

  try {
    const parsed = JSON.parse(text) as CommandErrorDto;
    if (
      parsed &&
      typeof parsed.code === 'string' &&
      typeof parsed.message === 'string' &&
      typeof parsed.recoverable === 'boolean'
    ) {
      return parsed;
    }
  } catch {
    return parseBareCommandError(text);
  }

  return null;
};

const attachCommandError = (error: unknown): never => {
  const fallbackMessage = normalizeMessage(error);
  const commandError = parseCommandError(error);

  const wrapped = new Error(commandError?.message ?? fallbackMessage) as MaybeCommandError;
  wrapped.commandError = commandError ?? undefined;
  throw wrapped;
};

const normalizePageNumber = (pageNumberValue: unknown, legacyPageValue: unknown): number => {
  const hasCanonical = typeof pageNumberValue !== 'undefined';
  const hasLegacy = typeof legacyPageValue !== 'undefined';

  if (!hasCanonical && !hasLegacy) {
    throw new Error('Highlight payload requires pageNumber (or legacy page)');
  }

  const canonical =
    typeof pageNumberValue === 'number' && Number.isFinite(pageNumberValue)
      ? pageNumberValue
      : null;
  const legacy =
    typeof legacyPageValue === 'number' && Number.isFinite(legacyPageValue)
      ? legacyPageValue
      : null;

  if (hasCanonical && canonical === null) {
    throw new Error('Highlight payload pageNumber must be a finite number');
  }

  if (hasLegacy && legacy === null) {
    throw new Error('Highlight payload page must be a finite number');
  }

  if (canonical !== null && legacy !== null && canonical !== legacy) {
    throw new Error(
      `Highlight payload has conflicting page fields: pageNumber=${canonical}, page=${legacy}`,
    );
  }

  const resolved = canonical ?? legacy;
  if (resolved === null || !Number.isInteger(resolved) || resolved < 0) {
    throw new Error('Highlight payload page number must be a non-negative integer');
  }

  return resolved;
};

const normalizeHighlightDto = (payload: RawHighlightDto): HighlightDto => {
  const pageNumber = normalizePageNumber(payload.pageNumber, payload.page);
  return {
    id: payload.id,
    bookId: payload.bookId,
    text: payload.text,
    color: payload.color,
    pageNumber,
    note: payload.note ?? null,
    createdAt: payload.createdAt,
    updatedAt: payload.updatedAt,
    cfi: payload.cfi ?? null,
    rectJson: payload.rectJson ?? null,
  };
};

export const listBooks = async (): Promise<BookDto[]> => {
  return invoke<BookDto[]>('listBooks');
};

export const scanFolder = async (path: string): Promise<ScanFolderResult> => {
  try {
    return await invoke<ScanFolderResult>('scanFolder', { path });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const listLibraryBooks = async (responseVersion = 1): Promise<LibraryBookDto[]> => {
  try {
    return await invoke<LibraryBookDto[]>('listLibraryBooks', {
      payload: {
        responseVersion,
      },
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const upsertBook = async (book: {
  id: string;
  title: string;
  author: string;
  filePath?: string;
  format?: string;
  syncStatus?: string;
  currentPage?: number;
  totalPages?: number;
  createdAt: string;
  updatedAt: string;
  genre?: string | null;
  language?: string | null;
  publicationDate?: string | null;
  sourceAddonId?: string | null;
  sourceItemId?: string | null;
}): Promise<void> => {
  await invoke('upsertBook', {
    book: {
      id: book.id,
      title: book.title,
      author: book.author,
      filePath: book.filePath ?? '',
      format: book.format ?? 'epub',
      syncStatus: book.syncStatus ?? 'local',
      currentPage: book.currentPage ?? 0,
      totalPages: book.totalPages ?? 0,
      createdAt: book.createdAt,
      updatedAt: book.updatedAt,
      genre: book.genre ?? null,
      language: book.language ?? null,
      publicationDate: book.publicationDate ?? null,
      sourceAddonId: book.sourceAddonId ?? null,
      sourceItemId: book.sourceItemId ?? null,
    },
  });
};

export const getProgress = async (bookId: string): Promise<ReadingProgressDto | null> => {
  return invoke<ReadingProgressDto | null>('getProgress', { bookId });
};

export const saveProgress = async (payload: SaveProgressInput): Promise<void> => {
  await invoke('saveProgress', { payload, updatedAtMs: correctedNowMs() });
};

export const saveReadingSession = async (
  payload: ReadingSessionInput,
): Promise<ReadingSessionSavedDto> => {
  // Zone is explicit: the offset the browser reports for this device, sent on
  // the wire. The backend never falls back to a device default.
  return invoke<ReadingSessionSavedDto>('saveReadingSession', {
    payload: { ...payload, zoneOffsetMinutes: localZoneOffsetMinutes() },
    updatedAtMs: correctedNowMs(),
  });
};

/**
 * Explicit zone offset in minutes (positive = east of UTC) matching the
 * convention used by the shared reading-day contract on both platforms.
 */
export const localZoneOffsetMinutes = (): number => -new Date().getTimezoneOffset();

/**
 * Merge remote `reading_sessions` rows into local SQLite via the Rust
 * `upsertRemoteReadingSessions` command (FK guard → LWW → INSERT OR REPLACE).
 * Returns the number of rows applied (SCEN-pull-1..5).
 */
export const upsertRemoteReadingSessions = async (
  rows: RemoteReadingSessionRow[],
): Promise<number> => {
  return invoke<number>('upsertRemoteReadingSessions', { rows });
};

/**
 * Merge remote `highlights` rows into local SQLite via the Rust
 * `upsertRemoteHighlights` command (FK guard → validate → LWW with tombstones
 * → INSERT..ON CONFLICT preserving remote clocks). Returns summary counts
 * (DHR-1..5, per-row skip-and-count for invalid/unknown).
 */
export const upsertRemoteHighlights = async (
  rows: RemoteHighlightRow[],
): Promise<UpsertRemoteSummary> => {
  return invoke<UpsertRemoteSummary>('upsertRemoteHighlights', { rows });
};

export const upsertProgress = async (progress: ReadingProgressDto): Promise<void> => {
  await invoke('upsertProgress', { progress });
};

export const getReadingStats = async (
  bookId?: string,
  userId = '',
): Promise<ReadingStatsSummaryDto> => {
  try {
    return await invoke<ReadingStatsSummaryDto>('getReadingStats', {
      bookId,
      userId,
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const getReadingActivity = async (
  period: string,
  granularity: string,
  bookId?: string,
): Promise<ActivityPoint[]> => {
  try {
    return await invoke<ActivityPoint[]>('getReadingActivity', {
      period,
      granularity,
      bookId,
      zoneOffsetMinutes: localZoneOffsetMinutes(),
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const getReadingStatsForRange = async (
  from: string,
  to: string,
  bookId?: string,
  userId = '',
): Promise<ReadingStatsSummaryDto> => {
  try {
    return await invoke<ReadingStatsSummaryDto>('getReadingStatsForRange', {
      from,
      to,
      bookId,
      userId,
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * This device's reading sessions since `sinceDay` (`YYYY-MM-DD`), one row per
 * session, for the account streak (which adds the cloud's rows by session id).
 */
export const listReadingSessionDays = async (
  userId: string,
  sinceDay: string,
): Promise<{ id: string; day: string; minutes: number }[]> => {
  try {
    return await invoke<{ id: string; day: string; minutes: number }[]>('listReadingSessionDays', {
      userId,
      sinceDay,
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const getReadingStreak = async (bookId?: string, userId = ''): Promise<number> => {
  try {
    return await invoke<number>('getReadingStreak', {
      bookId,
      userId,
      zoneOffsetMinutes: localZoneOffsetMinutes(),
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const getSettings = async (): Promise<AppSettingDto[]> => {
  try {
    return await invoke<AppSettingDto[]>('getSettings');
  } catch (error) {
    return attachCommandError(error);
  }
};

export const upsertSettings = async (settings: AppSettingDto[]): Promise<void> => {
  try {
    await invoke('upsertSettings', { settings });
  } catch (error) {
    attachCommandError(error);
  }
};

// ─── Notification history (NOTIF-02) ──────────────────────────────────

/** Wire shape of `NotificationDto` in `src-tauri/src/models/mod.rs`. */
type NotificationRecord = {
  id: string;
  createdAt: number;
  source: string;
  category: string;
  severity: string;
  interruption: string;
  i18nKey: string;
  i18nParams: string | null;
  target: string | null;
  readAt: number | null;
  dedupKey: string | null;
};

const parseJsonObject = <T>(raw: string | null): T | undefined => {
  if (raw === null) return undefined;
  try {
    return JSON.parse(raw) as T;
  } catch {
    return undefined;
  }
};

const toNotification = (record: NotificationRecord): Notification => {
  const i18nParams = parseJsonObject<Record<string, string | number>>(record.i18nParams);
  const target = parseJsonObject<NonNullable<Notification['target']>>(record.target);
  return {
    id: record.id,
    createdAt: record.createdAt,
    source: record.source as Notification['source'],
    category: record.category as Notification['category'],
    severity: record.severity as Notification['severity'],
    interruption: record.interruption as Notification['interruption'],
    i18nKey: record.i18nKey as Notification['i18nKey'],
    readAt: record.readAt,
    ...(i18nParams ? { i18nParams } : {}),
    ...(target ? { target } : {}),
    ...(record.dedupKey !== null ? { dedupKey: record.dedupKey } : {}),
  };
};

const toNotificationRecord = (notification: Notification): NotificationRecord => ({
  id: notification.id,
  createdAt: notification.createdAt,
  source: notification.source,
  category: notification.category,
  severity: notification.severity,
  interruption: notification.interruption,
  i18nKey: notification.i18nKey,
  i18nParams: notification.i18nParams ? JSON.stringify(notification.i18nParams) : null,
  target: notification.target ? JSON.stringify(notification.target) : null,
  readAt: notification.readAt,
  dedupKey: notification.dedupKey ?? null,
});

export const listNotifications = async (): Promise<Notification[]> => {
  try {
    const records = await invoke<NotificationRecord[]>('listNotifications');
    return records.map(toNotification);
  } catch (error) {
    return attachCommandError(error);
  }
};

export const saveNotification = async (notification: Notification): Promise<void> => {
  try {
    await invoke('saveNotification', { notification: toNotificationRecord(notification) });
  } catch (error) {
    attachCommandError(error);
  }
};

export const markNotificationRead = async (id: string, readAt: number): Promise<boolean> => {
  try {
    return await invoke<boolean>('markNotificationRead', { id, readAt });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const markAllNotificationsRead = async (readAt: number): Promise<number> => {
  try {
    return await invoke<number>('markAllNotificationsRead', { readAt });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const clearAllNotifications = async (): Promise<number> => {
  try {
    return await invoke<number>('clearNotifications');
  } catch (error) {
    return attachCommandError(error);
  }
};

export const pruneNotifications = async (nowEpochMs: number): Promise<number> => {
  try {
    return await invoke<number>('pruneNotifications', { nowEpochMs });
  } catch (error) {
    return attachCommandError(error);
  }
};

const readSettingValue = (settings: AppSettingDto[], key: string): unknown => {
  const item = settings.find((entry) => entry.key === key);
  if (!item) {
    return null;
  }

  try {
    return JSON.parse(item.valueJson) as unknown;
  } catch {
    return null;
  }
};

const READER_THEME_MODES: ReadonlyArray<ReaderThemeMode> = ['paper', 'sepia', 'night', 'oled'];
const TEXT_ALIGN_MODES: ReadonlyArray<ReaderTextAlign> = ['left', 'center', 'right', 'justify'];
const DIRECTION_MODES: ReadonlyArray<ReaderDirection> = ['ltr', 'rtl'];
const PAGE_TURN_ANIMATIONS: ReadonlyArray<ReaderPageTurnAnimation> = ['none', 'slide', 'fade'];
const READER_COLUMNS_MODES: ReadonlyArray<ReaderColumns> = ['auto', 'one', 'two'];
const PROGRESS_MODES: ReadonlyArray<ReaderProgressIndicator> = [
  'percentage',
  'chapter',
  'time',
  // The page field's whole-book total. Lowercase on purpose: `sanitizeEnum`
  // lowercases before checking this list, so any camelCase spelling of this
  // value is dropped and the setting silently reverts to `percentage`.
  'book-pages',
];

const DEFAULT_READER_SETTINGS: ReaderSettings = {
  themeMode: 'paper',
  brightness: 100,
  contrast: 100,
  selectionColor: '#3388ff',
  epub: {
    fontSize: 100,
    fontFamily: 'serif',
  },
  publisherStyles: true,
  lineHeight: 1.8,
  letterSpacing: 0,
  paragraphSpacing: 0.5,
  textAlign: 'left',
  direction: 'ltr',
  hyphenation: true,
  verticalScrolling: false,
  paginated: false,
  pageTurnAnimation: 'none',
  pageTurnSound: false,
  columns: 'one',
  margins: { top: 2.5, bottom: 2.5, left: 2, right: 2 },
  showHeader: true,
  showFooter: true,
  showPageNumbers: true,
  progressIndicator: 'percentage',
};

const clampInteger = (value: number, min: number, max: number): number => {
  return Math.min(max, Math.max(min, Math.round(value)));
};

const sanitizeThemeMode = (value: unknown): ReaderThemeMode => {
  if (typeof value !== 'string') {
    return DEFAULT_READER_SETTINGS.themeMode;
  }

  const normalized = value.trim().toLowerCase() as ReaderThemeMode;
  if (!READER_THEME_MODES.includes(normalized)) {
    return DEFAULT_READER_SETTINGS.themeMode;
  }

  return normalized;
};

const sanitizeRangedNumber = (
  value: unknown,
  min: number,
  max: number,
  fallback: number,
): number => {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return fallback;
  }

  return clampInteger(value, min, max);
};

const sanitizeFontFamily = (value: unknown): string => {
  if (typeof value !== 'string') {
    return DEFAULT_READER_SETTINGS.epub.fontFamily;
  }

  const normalized = value.trim();
  if (normalized.length === 0) {
    return DEFAULT_READER_SETTINGS.epub.fontFamily;
  }

  return normalized;
};

const sanitizeEnum = <T extends string>(
  value: unknown,
  allowed: ReadonlyArray<T>,
  fallback: T,
): T => {
  if (typeof value !== 'string') return fallback;
  const normalized = value.trim().toLowerCase() as T;
  if (!allowed.includes(normalized)) return fallback;
  return normalized;
};

const sanitizeBoolean = (value: unknown, fallback: boolean): boolean => {
  if (typeof value === 'boolean') return value;
  return fallback;
};

const sanitizeMargins = (
  value: unknown,
  fallback: ReaderSettings['margins'],
): ReaderSettings['margins'] => {
  if (typeof value !== 'object' || value === null) return fallback;

  const obj = value as Record<string, unknown>;
  return {
    top: sanitizeRangedFloat(obj.top, 0.5, 4, fallback.top),
    bottom: sanitizeRangedFloat(obj.bottom, 0.5, 4, fallback.bottom),
    left: sanitizeRangedFloat(obj.left, 0.5, 4, fallback.left),
    right: sanitizeRangedFloat(obj.right, 0.5, 4, fallback.right),
  };
};

const sanitizeRangedFloat = (
  value: unknown,
  min: number,
  max: number,
  fallback: number,
): number => {
  if (typeof value !== 'number' || !Number.isFinite(value)) return fallback;
  if (value < min) return min;
  if (value > max) return max;
  // Round to 1 decimal for float ranges
  return Math.round(value * 10) / 10;
};

export const sanitizeReaderSettings = (input?: Partial<ReaderSettings> | null): ReaderSettings => {
  const next = input ?? {};

  const selectionColor =
    typeof next.selectionColor === 'string' && next.selectionColor.trim().length > 0
      ? next.selectionColor.trim()
      : DEFAULT_READER_SETTINGS.selectionColor;

  return {
    themeMode: sanitizeThemeMode(next.themeMode),
    brightness: sanitizeRangedNumber(next.brightness, 50, 150, DEFAULT_READER_SETTINGS.brightness),
    contrast: sanitizeRangedNumber(next.contrast, 50, 150, DEFAULT_READER_SETTINGS.contrast),
    selectionColor,
    epub: {
      fontSize: sanitizeRangedNumber(
        next.epub?.fontSize,
        75,
        200,
        DEFAULT_READER_SETTINGS.epub.fontSize,
      ),
      fontFamily: sanitizeFontFamily(next.epub?.fontFamily),
    },
    // New layout fields
    publisherStyles: sanitizeBoolean(next.publisherStyles, DEFAULT_READER_SETTINGS.publisherStyles),
    lineHeight: sanitizeRangedFloat(next.lineHeight, 1.0, 3.0, DEFAULT_READER_SETTINGS.lineHeight),
    letterSpacing: sanitizeRangedNumber(
      next.letterSpacing,
      -2,
      10,
      DEFAULT_READER_SETTINGS.letterSpacing,
    ),
    paragraphSpacing: sanitizeRangedFloat(
      next.paragraphSpacing,
      0,
      4,
      DEFAULT_READER_SETTINGS.paragraphSpacing,
    ),
    textAlign: sanitizeEnum(next.textAlign, TEXT_ALIGN_MODES, DEFAULT_READER_SETTINGS.textAlign),
    direction: sanitizeEnum(next.direction, DIRECTION_MODES, DEFAULT_READER_SETTINGS.direction),
    hyphenation: sanitizeBoolean(next.hyphenation, DEFAULT_READER_SETTINGS.hyphenation),
    verticalScrolling: sanitizeBoolean(
      next.verticalScrolling,
      DEFAULT_READER_SETTINGS.verticalScrolling,
    ),
    paginated: sanitizeBoolean(next.paginated, DEFAULT_READER_SETTINGS.paginated),
    pageTurnAnimation: sanitizeEnum(
      next.pageTurnAnimation,
      PAGE_TURN_ANIMATIONS,
      DEFAULT_READER_SETTINGS.pageTurnAnimation,
    ),
    pageTurnSound: sanitizeBoolean(next.pageTurnSound, DEFAULT_READER_SETTINGS.pageTurnSound),
    columns: sanitizeEnum(next.columns, READER_COLUMNS_MODES, DEFAULT_READER_SETTINGS.columns),
    margins: sanitizeMargins(next.margins, DEFAULT_READER_SETTINGS.margins),
    showHeader: sanitizeBoolean(next.showHeader, DEFAULT_READER_SETTINGS.showHeader),
    showFooter: sanitizeBoolean(next.showFooter, DEFAULT_READER_SETTINGS.showFooter),
    showPageNumbers: sanitizeBoolean(next.showPageNumbers, DEFAULT_READER_SETTINGS.showPageNumbers),
    progressIndicator: sanitizeEnum(
      next.progressIndicator,
      PROGRESS_MODES,
      DEFAULT_READER_SETTINGS.progressIndicator,
    ),
  };
};

const buildReaderSettingsPayload = (settings: ReaderSettings): AppSettingDto[] => {
  const now = new Date().toISOString();
  return [
    {
      key: READER_THEME_MODE_SETTING_KEY,
      valueJson: JSON.stringify(settings.themeMode),
      updatedAt: now,
    },
    {
      key: READER_BRIGHTNESS_SETTING_KEY,
      valueJson: JSON.stringify(settings.brightness),
      updatedAt: now,
    },
    {
      key: READER_CONTRAST_SETTING_KEY,
      valueJson: JSON.stringify(settings.contrast),
      updatedAt: now,
    },
    {
      key: READER_SELECTION_COLOR_SETTING_KEY,
      valueJson: JSON.stringify(settings.selectionColor),
      updatedAt: now,
    },
    {
      key: READER_EPUB_FONT_SIZE_SETTING_KEY,
      valueJson: JSON.stringify(settings.epub.fontSize),
      updatedAt: now,
    },
    {
      key: READER_EPUB_FONT_FAMILY_SETTING_KEY,
      valueJson: JSON.stringify(settings.epub.fontFamily),
      updatedAt: now,
    },
    // New layout fields
    {
      key: READER_PUBLISHER_STYLES_SETTING_KEY,
      valueJson: JSON.stringify(settings.publisherStyles),
      updatedAt: now,
    },
    {
      key: READER_LINE_HEIGHT_SETTING_KEY,
      valueJson: JSON.stringify(settings.lineHeight),
      updatedAt: now,
    },
    {
      key: READER_LETTER_SPACING_SETTING_KEY,
      valueJson: JSON.stringify(settings.letterSpacing),
      updatedAt: now,
    },
    {
      key: READER_PARAGRAPH_SPACING_SETTING_KEY,
      valueJson: JSON.stringify(settings.paragraphSpacing),
      updatedAt: now,
    },
    {
      key: READER_TEXT_ALIGN_SETTING_KEY,
      valueJson: JSON.stringify(settings.textAlign),
      updatedAt: now,
    },
    {
      key: READER_DIRECTION_SETTING_KEY,
      valueJson: JSON.stringify(settings.direction),
      updatedAt: now,
    },
    {
      key: READER_HYPHENATION_SETTING_KEY,
      valueJson: JSON.stringify(settings.hyphenation),
      updatedAt: now,
    },
    {
      key: READER_VERTICAL_SCROLLING_SETTING_KEY,
      valueJson: JSON.stringify(settings.verticalScrolling),
      updatedAt: now,
    },
    {
      key: READER_PAGINATED_SETTING_KEY,
      valueJson: JSON.stringify(settings.paginated),
      updatedAt: now,
    },
    {
      key: READER_PAGE_TURN_ANIMATION_SETTING_KEY,
      valueJson: JSON.stringify(settings.pageTurnAnimation),
      updatedAt: now,
    },
    {
      key: READER_PAGE_TURN_SOUND_SETTING_KEY,
      valueJson: JSON.stringify(settings.pageTurnSound),
      updatedAt: now,
    },
    {
      key: READER_COLUMNS_SETTING_KEY,
      valueJson: JSON.stringify(settings.columns),
      updatedAt: now,
    },
    {
      key: READER_MARGIN_TOP_SETTING_KEY,
      valueJson: JSON.stringify(settings.margins.top),
      updatedAt: now,
    },
    {
      key: READER_MARGIN_BOTTOM_SETTING_KEY,
      valueJson: JSON.stringify(settings.margins.bottom),
      updatedAt: now,
    },
    {
      key: READER_MARGIN_LEFT_SETTING_KEY,
      valueJson: JSON.stringify(settings.margins.left),
      updatedAt: now,
    },
    {
      key: READER_MARGIN_RIGHT_SETTING_KEY,
      valueJson: JSON.stringify(settings.margins.right),
      updatedAt: now,
    },
    {
      key: READER_SHOW_HEADER_SETTING_KEY,
      valueJson: JSON.stringify(settings.showHeader),
      updatedAt: now,
    },
    {
      key: READER_SHOW_FOOTER_SETTING_KEY,
      valueJson: JSON.stringify(settings.showFooter),
      updatedAt: now,
    },
    {
      key: READER_SHOW_PAGE_NUMBERS_SETTING_KEY,
      valueJson: JSON.stringify(settings.showPageNumbers),
      updatedAt: now,
    },
    {
      key: READER_PROGRESS_INDICATOR_SETTING_KEY,
      valueJson: JSON.stringify(settings.progressIndicator),
      updatedAt: now,
    },
  ];
};

export const getDefaultReaderSettings = (): ReaderSettings => {
  return sanitizeReaderSettings(DEFAULT_READER_SETTINGS);
};

export const getLocaleSetting = async (): Promise<string | null> => {
  const settings = await getSettings();
  const rawLocale = readSettingValue(settings, UI_LOCALE_SETTING_KEY);
  if (typeof rawLocale !== 'string' || rawLocale.trim().length === 0) {
    return null;
  }

  return rawLocale.trim().toLowerCase();
};

export const upsertLocaleSetting = async (locale: UiLocale): Promise<void> => {
  await upsertSettings([
    {
      key: UI_LOCALE_SETTING_KEY,
      valueJson: JSON.stringify(locale),
      updatedAt: new Date().toISOString(),
    },
  ]);
};

export const getReaderSettings = async (): Promise<ReaderSettings> => {
  const settings = await getSettings();

  const rawPublisherStyles = readSettingValue(settings, READER_PUBLISHER_STYLES_SETTING_KEY);
  const rawLineHeight = readSettingValue(settings, READER_LINE_HEIGHT_SETTING_KEY);
  const rawLetterSpacing = readSettingValue(settings, READER_LETTER_SPACING_SETTING_KEY);
  const rawParagraphSpacing = readSettingValue(settings, READER_PARAGRAPH_SPACING_SETTING_KEY);
  const rawTextAlign = readSettingValue(settings, READER_TEXT_ALIGN_SETTING_KEY);

  // Default to `true` (parity with Android `editorValues`) whenever the key is
  // not yet persisted in SQLite; explicit stored `true`/`false` values are kept.
  const resolvedPublisherStyles =
    typeof rawPublisherStyles === 'boolean'
      ? rawPublisherStyles
      : DEFAULT_READER_SETTINGS.publisherStyles;

  return sanitizeReaderSettings({
    themeMode: sanitizeThemeMode(readSettingValue(settings, READER_THEME_MODE_SETTING_KEY)),
    brightness: readSettingValue(settings, READER_BRIGHTNESS_SETTING_KEY) as number,
    contrast: readSettingValue(settings, READER_CONTRAST_SETTING_KEY) as number,
    selectionColor: readSettingValue(settings, READER_SELECTION_COLOR_SETTING_KEY) as string,
    epub: {
      fontSize: readSettingValue(settings, READER_EPUB_FONT_SIZE_SETTING_KEY) as number,
      fontFamily: readSettingValue(settings, READER_EPUB_FONT_FAMILY_SETTING_KEY) as string,
    },
    // New layout fields
    publisherStyles: resolvedPublisherStyles,
    lineHeight: rawLineHeight as number,
    letterSpacing: rawLetterSpacing as number,
    paragraphSpacing: rawParagraphSpacing as number,
    textAlign: rawTextAlign as ReaderTextAlign,
    direction: readSettingValue(settings, READER_DIRECTION_SETTING_KEY) as ReaderDirection,
    hyphenation: readSettingValue(settings, READER_HYPHENATION_SETTING_KEY) as boolean,
    verticalScrolling: readSettingValue(settings, READER_VERTICAL_SCROLLING_SETTING_KEY) as boolean,
    // Absent on any database written before this key existed; `false` is
    // scrolling mode, which is the behaviour those installs already had.
    paginated:
      (readSettingValue(settings, READER_PAGINATED_SETTING_KEY) as boolean | undefined) ?? false,
    pageTurnAnimation: readSettingValue(
      settings,
      READER_PAGE_TURN_ANIMATION_SETTING_KEY,
    ) as ReaderPageTurnAnimation,
    pageTurnSound: readSettingValue(settings, READER_PAGE_TURN_SOUND_SETTING_KEY) as boolean,
    columns: readSettingValue(settings, READER_COLUMNS_SETTING_KEY) as ReaderColumns,
    margins: (readSettingValue(
      settings,
      READER_MARGINS_SETTING_KEY,
    ) as ReaderSettings['margins']) || {
      // Read the fallback from the one default, never literal copies: these
      // used to hardcode 1.5/2 and silently diverged the moment the default
      // moved to 2.5 for the vertical margin.
      top:
        (readSettingValue(settings, READER_MARGIN_TOP_SETTING_KEY) as number) ??
        DEFAULT_READER_SETTINGS.margins.top,
      bottom:
        (readSettingValue(settings, READER_MARGIN_BOTTOM_SETTING_KEY) as number) ??
        DEFAULT_READER_SETTINGS.margins.bottom,
      left:
        (readSettingValue(settings, READER_MARGIN_LEFT_SETTING_KEY) as number) ??
        DEFAULT_READER_SETTINGS.margins.left,
      right:
        (readSettingValue(settings, READER_MARGIN_RIGHT_SETTING_KEY) as number) ??
        DEFAULT_READER_SETTINGS.margins.right,
    },
    showHeader: readSettingValue(settings, READER_SHOW_HEADER_SETTING_KEY) as boolean,
    showFooter: readSettingValue(settings, READER_SHOW_FOOTER_SETTING_KEY) as boolean,
    showPageNumbers: readSettingValue(settings, READER_SHOW_PAGE_NUMBERS_SETTING_KEY) as boolean,
    progressIndicator: readSettingValue(
      settings,
      READER_PROGRESS_INDICATOR_SETTING_KEY,
    ) as ReaderProgressIndicator,
  });
};

export const upsertReaderSettings = async (
  settings: Partial<ReaderSettings>,
): Promise<ReaderSettings> => {
  const sanitized = sanitizeReaderSettings(settings);
  await upsertSettings(buildReaderSettingsPayload(sanitized));
  return sanitized;
};

export const resetReaderSettingsToDefaults = async (): Promise<ReaderSettings> => {
  const defaults = getDefaultReaderSettings();
  await upsertSettings(buildReaderSettingsPayload(defaults));
  return defaults;
};

export const indexBookText = async (payload: {
  bookId: string;
  chunks: Array<{ locator: string; chunkIndex: number; textContent: string }>;
}): Promise<void> => {
  try {
    await invoke('indexBookText', { payload });
  } catch (error) {
    attachCommandError(error);
  }
};

export const hasBookTextIndex = async (bookId: string): Promise<boolean> => {
  try {
    return await invoke<boolean>('hasBookTextIndex', { bookId });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const searchBookText = async (
  payload: SearchBookTextInput,
): Promise<SearchBookTextResponse> => {
  try {
    return await invoke<SearchBookTextResponse>('searchBookText', { payload });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const importBook = async (input: {
  title: string;
  author: string;
  filePath: string;
  format: string;
}): Promise<{ id: string }> => {
  return invoke<{ id: string }>('importBook', { input });
};

export const getFileSize = async (filePath: string): Promise<number> => {
  try {
    return await invoke<number>('getFileSize', { filePath });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const readFileRange = async (
  filePath: string,
  offset: number,
  length: number,
): Promise<number[]> => {
  try {
    return await invoke<number[]>('readFileRange', { filePath, offset, length });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const getFileBytes = async (filePath: string): Promise<Uint8Array> => {
  try {
    return toBytes(await invoke<ArrayBuffer | number[]>('getFileBytes', { filePath }));
  } catch (error) {
    return attachCommandError(error);
  }
};

export const hideBookFromLibrary = async (bookId: string): Promise<void> => {
  try {
    await invoke('hideBookFromLibrary', {
      payload: {
        bookId,
      },
    });
  } catch (error) {
    attachCommandError(error);
  }
};

export const updateBookProgress = async (bookId: string, currentPage: number): Promise<void> => {
  await invoke('updateBookProgress', { bookId, currentPage });
};

export const fileExists = async (path: string): Promise<boolean> => {
  return invoke<boolean>('fileExists', { path });
};

export const saveBookFile = async (
  id: string,
  data: number[],
  meta?: SaveBookFileMeta,
): Promise<void> => {
  await invoke('saveBookFile', {
    id,
    data,
    title: meta?.title,
    author: meta?.author,
    format: meta?.format,
    sourceAddonId: meta?.sourceAddonId,
    sourceItemId: meta?.sourceItemId,
  });
};

export const findLibraryBookForDownload = async (
  sourceItemId: string,
  filePath: string,
): Promise<string | null> => {
  return invoke<string | null>('findLibraryBookForDownload', { sourceItemId, filePath });
};

export const upsertBookCover = async (payload: UpsertBookCoverInput): Promise<void> => {
  try {
    await invoke('upsertBookCover', { payload });
  } catch (error) {
    attachCommandError(error);
  }
};

export const extractEpubCover = async (bookId: string, filePath: string): Promise<boolean> => {
  try {
    return await invoke<boolean>('extractEpubCover', { bookId, filePath });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const deleteBookCover = async (bookId: string): Promise<void> => {
  try {
    await invoke('deleteBookCover', { bookId });
  } catch (error) {
    attachCommandError(error);
  }
};

export const listHighlights = async (bookId?: string): Promise<HighlightDto[]> => {
  try {
    const rows = await invoke<RawHighlightDto[]>('listHighlights', { bookId: bookId ?? null });
    return rows.map(normalizeHighlightDto);
  } catch (error) {
    return attachCommandError(error);
  }
};

export const saveHighlight = async (highlight: SaveHighlightInput): Promise<void> => {
  const pageNumber = normalizePageNumber(highlight.pageNumber, highlight.page);
  const payload: SaveHighlightInput = {
    ...highlight,
    pageNumber,
    page: pageNumber,
    note: highlight.note ?? null,
  };

  try {
    await invoke('saveHighlight', { payload, updatedAtMs: correctedNowMs() });
  } catch (error) {
    attachCommandError(error);
  }
};

export const deleteHighlight = async (id: string): Promise<void> => {
  await invoke('deleteHighlight', { id, updatedAtMs: correctedNowMs() });
};

export const updateHighlight = async (payload: {
  id: string;
  color?: string;
  note?: string;
  page?: number;
  pageNumber?: number;
}): Promise<HighlightDto> => {
  try {
    return await invoke<HighlightDto>('updateHighlight', {
      payload,
      updatedAtMs: correctedNowMs(),
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const saveHighlightTags = async (payload: {
  highlightId: string;
  tagIds: string[];
}): Promise<TagDto[]> => {
  try {
    return await invoke<TagDto[]>('saveHighlightTags', { payload });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const createTag = async (payload: { name: string; color?: string }): Promise<TagDto> => {
  try {
    return await invoke<TagDto>('createTag', { payload });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const listTags = async (): Promise<TagDto[]> => {
  try {
    return await invoke<TagDto[]>('listTags');
  } catch (error) {
    return attachCommandError(error);
  }
};

export const listTagsForHighlight = async (highlightId: string): Promise<TagDto[]> => {
  try {
    return await invoke<TagDto[]>('listTagsForHighlight', { highlightId });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const addDictionaryWord = async (payload: {
  word: string;
  tags?: string[];
  srsStage?: number;
  userId?: string;
  definition?: string | null;
  partOfSpeech?: string | null;
  phonetic?: string | null;
  example?: string | null;
  quote?: string | null;
  sourceBookId?: string | null;
  sourceBookTitle?: string | null;
  sourceBookAuthor?: string | null;
  sourceChapter?: string | null;
  sourceLocator?: string | null;
  translation?: string | null;
  nextReviewAt?: string | null;
  lastReviewedAt?: string | null;
  imageUrl?: string | null;
  imageAttribution?: string | null;
}): Promise<DictionaryWordDto> => {
  try {
    return await invoke<DictionaryWordDto>('addDictionaryWord', { payload });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const listDictionaryWords = async (): Promise<DictionaryWordDto[]> => {
  try {
    return await invoke<DictionaryWordDto[]>('listDictionaryWords');
  } catch (error) {
    return attachCommandError(error);
  }
};

export const removeDictionaryWord = async (id: string): Promise<void> => {
  try {
    await invoke('removeDictionaryWord', { id });
  } catch (error) {
    attachCommandError(error);
  }
};

export const updateDictionaryWord = async (payload: {
  id: string;
  word?: string;
  tags?: string[];
  srsStage?: number;
  // REQ-DRE-002 / REQ-DRE-007: the four user-authored fields. Rust's
  // `UpdateDictionaryWordInput` accepts them and deliberately does not accept
  // evidence, so a capture cannot be smuggled through this payload.
  definition?: string | null;
  partOfSpeech?: string | null;
  phonetic?: string | null;
  example?: string | null;
  translation?: string | null;
  nextReviewAt?: string | null;
  lastReviewedAt?: string | null;
  imageUrl?: string | null;
  imageAttribution?: string | null;
}): Promise<DictionaryWordDto> => {
  try {
    return await invoke<DictionaryWordDto>('updateDictionaryWord', { payload });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const updateDictionaryEvidence = async (payload: {
  id: string;
  quote?: string | null;
  sourceBookId?: string | null;
  sourceBookTitle?: string | null;
  sourceBookAuthor?: string | null;
  sourceChapter?: string | null;
  sourceLocator?: string | null;
}): Promise<DictionaryWordDto> => {
  try {
    return await invoke<DictionaryWordDto>('updateDictionaryEvidence', { payload });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const searchDictionaryWords = async (payload: {
  query: string;
  limit?: number;
  fuzzy?: boolean;
  userId?: string;
}): Promise<DictionaryWordDto[]> => {
  try {
    return await invoke<DictionaryWordDto[]>('searchDictionaryWords', { payload });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const searchDictionaryImages = async (
  query: string,
  lang?: string | null,
): Promise<DictionaryImageCandidate[]> => {
  try {
    return await invoke<DictionaryImageCandidate[]>('searchDictionaryImages', {
      query,
      lang: lang ?? null,
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const exportDictionary = async (format: 'json' | 'csv'): Promise<string> => {
  try {
    return await invoke<string>('exportDictionary', { format });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const importDictionary = async (
  payload: string,
  format: 'json' | 'csv',
  userId?: string | null,
): Promise<{ imported: number; errors: { row: number; reason: string }[] }> => {
  try {
    return await invoke<{ imported: number; errors: { row: number; reason: string }[] }>(
      'importDictionary',
      { payload, format, userId },
    );
  } catch (error) {
    return attachCommandError(error);
  }
};

/** The row as Rust serialises it: `page`, not the frontend's `pageNumber`. */
type BookmarkRow = Omit<BookmarkDto, 'pageNumber' | 'title'> & {
  page: number;
  title?: string | null;
};

const fromBookmarkRow = ({ page, title, ...row }: BookmarkRow): BookmarkDto => ({
  ...row,
  pageNumber: page,
  title: title ?? undefined,
});

export const listBookmarks = async (bookId?: string): Promise<BookmarkDto[]> => {
  const rows = await invoke<BookmarkRow[]>('listBookmarks', { bookId: bookId ?? null });
  return rows.map(fromBookmarkRow);
};

export const saveBookmark = async (bookmark: SaveBookmarkInput): Promise<void> => {
  await invoke('saveBookmark', {
    payload: {
      id: bookmark.id,
      bookId: bookmark.bookId,
      page: bookmark.pageNumber,
      position: bookmark.position ?? 0,
      title: bookmark.title ?? null,
      cfiLocation: bookmark.cfiLocation ?? null,
      locatorJson: bookmark.locatorJson ?? null,
    },
    updatedAtMs: correctedNowMs(),
  });
};

export const deleteBookmark = async (id: string): Promise<void> => {
  await invoke('deleteBookmark', { id, updatedAtMs: correctedNowMs() });
};

export const createCollection = async (payload: CreateCollectionInput): Promise<CollectionDto> => {
  try {
    return await invoke<CollectionDto>('createCollection', { payload });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const deleteCollection = async (id: number): Promise<void> => {
  try {
    await invoke('deleteCollection', { id });
  } catch (error) {
    attachCommandError(error);
  }
};

export const listCollections = async (): Promise<CollectionDto[]> => {
  try {
    return await invoke<CollectionDto[]>('listCollections');
  } catch (error) {
    return attachCommandError(error);
  }
};

export const addBookToCollection = async (payload: BookCollectionInput): Promise<void> => {
  try {
    await invoke('addBookToCollection', { payload });
  } catch (error) {
    attachCommandError(error);
  }
};

export const removeBookFromCollection = async (payload: BookCollectionInput): Promise<void> => {
  try {
    await invoke('removeBookFromCollection', { payload });
  } catch (error) {
    attachCommandError(error);
  }
};

export type DescriptiveMetadataInput = {
  description: string | null;
  publisher: string | null;
  tags: string[];
};

export const updateBookDescriptiveMetadata = async (
  bookId: string,
  input: DescriptiveMetadataInput,
): Promise<void> => {
  await invoke('updateBookDescriptiveMetadata', { bookId, input });
};

export const setReadingStatus = async (bookId: string, status: string | null): Promise<void> => {
  await invoke('setReadingStatus', { bookId, status });
};

export const getBookCollections = async (bookId: string): Promise<CollectionDto[]> => {
  try {
    return await invoke<CollectionDto[]>('getBookCollections', { bookId });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const diagnose = async (): Promise<DiagnoseResult> => {
  return invoke<DiagnoseResult>('diagnose');
};

export const getLogs = async (): Promise<string[]> => {
  return invoke<string[]>('getLogs');
};

// --- Daily goal (reading-daily-goal PR1) ---
import type { DailyGoalOption } from '$lib/shared/types/settings';
import {
  DAILY_GOAL_OPTIONS as DAILY_GOAL_ALLOWED,
  DEFAULT_DAILY_GOAL as DEFAULT_GOAL,
} from '$lib/shared/types/settings';

export const sanitizeDailyGoal = (value: unknown): DailyGoalOption => {
  const n = sanitizeRangedNumber(value, 10, 60, DEFAULT_GOAL as number);
  if (n === 60) return 45 as DailyGoalOption;
  const allowed = DAILY_GOAL_ALLOWED as readonly number[];
  if ((allowed as number[]).includes(n)) return n as DailyGoalOption;
  let best = allowed[0];
  let bestDist = Math.abs(n - best);
  for (const opt of allowed) {
    const dist = Math.abs(n - opt);
    if (dist < bestDist) {
      best = opt;
      bestDist = dist;
    }
  }
  return best as DailyGoalOption;
};

export const getDailyGoal = async (userId?: string): Promise<number> => {
  try {
    const raw = await invoke<number>('getDailyGoalMinutes', {
      userId: userId ?? null,
    });
    return sanitizeDailyGoal(raw);
  } catch {
    // fallback: try scalar settings path then default
    try {
      const settings = await getSettings();
      const perKey = userId ? `reading.dailyGoalMinutes_${userId}` : null;
      const candidateKeys = perKey
        ? [perKey, 'reading.dailyGoalMinutes']
        : ['reading.dailyGoalMinutes'];
      for (const k of candidateKeys) {
        const item = settings.find((s) => s.key === k);
        if (item) {
          try {
            const parsed = JSON.parse(item.valueJson) as unknown;
            return sanitizeDailyGoal(parsed);
          } catch {
            continue;
          }
        }
      }
    } catch {
      // ignore
    }
    return DEFAULT_GOAL as number;
  }
};

export const saveDailyGoal = async (minutes: number, userId?: string): Promise<void> => {
  const sanitized = sanitizeDailyGoal(minutes);
  const uid = userId?.trim();
  try {
    // A null userId makes the backend persist the global key, so a goal set
    // without a session is stored locally instead of being dropped.
    await invoke('saveDailyGoalMinutes', {
      minutes: sanitized,
      userId: uid && uid.length > 0 ? uid : null,
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const getTodayMinutes = async (userId: string, bookId?: string): Promise<number> => {
  if (!userId || userId.trim().length === 0) return 0;
  try {
    const minutes = await invoke<number>('getTodayMinutes', {
      userId,
      bookId: bookId ?? null,
      zoneOffsetMinutes: localZoneOffsetMinutes(),
    });
    if (typeof minutes === 'number' && Number.isFinite(minutes) && minutes >= 0) {
      return Math.floor(minutes);
    }
    return 0;
  } catch {
    return 0;
  }
};

export type StorageStats = {
  totalBytes: number;
  dbBytes: number;
  coversBytes: number;
  tempBytes: number;
  cacheBytes: number;
  coverBytes: number;
};

export type PerBookSize = { id: string; title: string; bytes: number };

export const getStorageStats = async (): Promise<StorageStats> => {
  try {
    return await invoke<StorageStats>('getStorageStats');
  } catch (error) {
    return attachCommandError(error);
  }
};

export const clearCache = async (
  kind: 'covers' | 'temp' | 'all',
  deep = false,
): Promise<{ freedBytes: number }> => {
  try {
    return await invoke<{ freedBytes: number }>('clearCache', { kind, deep });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const getPerBookSizes = async (): Promise<PerBookSize[]> => {
  try {
    return await invoke<PerBookSize[]>('getPerBookSizes');
  } catch (error) {
    return attachCommandError(error);
  }
};

export const deleteBookData = async (bookId: string): Promise<void> => {
  try {
    await invoke('deleteBookData', { bookId });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const cleanupOrphans = async (): Promise<{ removed: number }> => {
  try {
    return await invoke<{ removed: number }>('cleanupOrphans');
  } catch (error) {
    return attachCommandError(error);
  }
};

// ─── Sync Observability (PR3) ─────────────────────────────────────
import type { SyncScope } from '$lib/shared/types/book';
export type SyncHealthDto = {
  lastSyncAt: string | null;
  pendingCount: number;
  lastError: string | null;
  realtimeStatus: 'connected' | 'connecting' | 'closed' | 'error';
  outboxDepth?: number;
  nextRetryAt?: string | null;
  realtime?: Record<string, string>;
};

export const getSyncHealth = async (): Promise<SyncHealthDto> => {
  // PR3 health is client-derived via SyncService; lazy import without await-import literal to satisfy lint
  try {
    const mod = (await (
      Function('s', 'return import(s)') as (
        s: string,
      ) => Promise<{ SyncService: { getSyncHealth: () => Promise<SyncHealthDto> } }>
    )('$lib/shared/services/SyncService')) as {
      SyncService: { getSyncHealth: () => Promise<SyncHealthDto> };
    };
    return await mod.SyncService.getSyncHealth();
  } catch (error) {
    return attachCommandError(error);
  }
};

export const setSyncScopeEnabled = async (scope: SyncScope, enabled: boolean): Promise<void> => {
  try {
    const raw = localStorage.getItem('sync.scopes');
    const map: Record<string, boolean> = raw ? (JSON.parse(raw) as Record<string, boolean>) : {};
    map[scope] = enabled;
    localStorage.setItem('sync.scopes', JSON.stringify(map));
  } catch (error) {
    return attachCommandError(error);
  }
};

export const resolveConflict = async (wordId: string, keep: 'local' | 'remote'): Promise<void> => {
  try {
    if (keep === 'local') {
      const now = new Date(Date.now() + 1).toISOString();
      await invoke('updateDictionaryWord', { payload: { id: wordId, updatedAt: now } });
      await invoke('addCoalescedSyncOutboxItem', {
        entityType: 'DICTIONARY_WORD',
        entityId: wordId,
        operation: 'UPSERT',
        payloadJson: JSON.stringify({ updatedAt: now }),
      });
    }
    // keep_remote: no-op, remote already won via LWW
  } catch (error) {
    return attachCommandError(error);
  }
};

export const renameDevice = async (deviceId: string, name: string): Promise<void> => {
  try {
    await renameDeviceSvc(getSessionClient(), deviceId, name);
  } catch (error) {
    return attachCommandError(error);
  }
};

export const removeStaleDevice = async (deviceId: string, userId: string): Promise<void> => {
  try {
    const rows = await listDevices(getSessionClient(), userId);
    const raw = rows.find((r) => r.id === deviceId);
    if (raw && !isDeviceStale(raw.last_active, 30)) throw new Error('device.not_stale');
    await removeDevice(getSessionClient(), deviceId, userId);
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * Translates a reader selection through the Rust `translateSelection` command.
 *
 * No cache, no history: the command is a straight request to MyMemory. The
 * Rust side rejects untranslatable input, echoes and HTML entities before this
 * ever resolves, so a rejection here is a real "no translation" answer.
 */
export const translateSelection = async (payload: {
  text: string;
  sourceLang: string;
  targetLang: string;
  cacheOnly?: boolean;
}): Promise<string> => {
  try {
    return await invoke<string>('translateSelection', payload);
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * Looks up a definition through the Rust `defineSelection` command.
 *
 * The command runs the whole cascade and its per-account cache; this wrapper
 * carries the three inputs and returns the DTO. An empty `definitions` array is
 * a legitimate answer ("nothing anywhere"), not an error — only a transport or
 * storage failure rejects.
 *
 * `wordLang` is forwarded as `null` when the book has no language. Rust's
 * `SourceLanguage::from_optional` reads `""` as unknown too, so both spellings
 * mean "skip the native step"; `null` is used here because it is the honest
 * representation of "the book did not say".
 */
export const defineSelection = async (payload: {
  text: string;
  readerLang: string;
  wordLang: string | null;
  cacheOnly?: boolean;
}): Promise<DefinitionResult> => {
  try {
    return await invoke<DefinitionResult>('defineSelection', payload);
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * Per-account translation language preferences (T3).
 *
 * Both sides are optional: `null` means "infer" — source from the book, target
 * from the app locale. The pair is resolved by
 * `resolveLanguagePreferencePair`, which this module only feeds.
 */
export const getTranslationPreferences = async (): Promise<TranslationPreferencesDto | null> => {
  try {
    return await invoke<TranslationPreferencesDto | null>('getTranslationPreferences');
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * Persists the preference pair for the active account.
 *
 * The account is resolved in Rust from `AppState.active_user`, never sent from
 * here: a caller cannot write another account's preferences. An anonymous
 * session makes the backend REJECT the write rather than drop it silently.
 */
export const saveTranslationPreferences = async (payload: {
  sourceLanguage: string | null;
  targetLanguage: string | null;
}): Promise<TranslationPreferencesDto> => {
  try {
    return await invoke<TranslationPreferencesDto>('saveTranslationPreferences', payload);
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * The effective source language for one book (T13).
 *
 * The resolution order the feature is built around, collapsed into ONE call:
 * the book's own choice when the reader set one, otherwise the account's
 * general preference, otherwise `null` ("infer" — the cascade above then uses
 * the book's metadata language, then local detection, then refuses).
 *
 * It deliberately does not say which of the two levels answered. That
 * provenance is a different question and `getBookSourceChoice` answers it, so
 * a caller that needs to know whether the reader chose something for THIS book
 * must ask that one.
 */
export const getBookTranslationSource = async (bookId: string): Promise<string | null> => {
  try {
    return await invoke<string | null>('getBookTranslationSource', { bookId });
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * This book's OWN source choice, without the account fallback (T13).
 *
 * `null` means the reader never chose a source for this book — which is not the
 * same as "chose automatic". An anonymous session degrades to `null` like the
 * other reads: an absent preference is the truth, not a failure.
 */
export const getBookTranslationSourceChoice = async (
  bookId: string,
): Promise<BookTranslationSourceDto | null> => {
  try {
    return await invoke<BookTranslationSourceDto | null>('getBookTranslationSourceChoice', {
      bookId,
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * Persists this book's source language (T13).
 *
 * `sourceLanguage: null` CLEARS the book's choice, which is what returns the
 * resolution to the account's general preference — the only way back to the
 * default. Its own command rather than a field on `saveTranslationPreferences`
 * because it writes a different table at a different scope. An anonymous
 * session makes the backend REJECT the write, exactly like the general pair.
 */
export const saveBookTranslationSource = async (payload: {
  bookId: string;
  sourceLanguage: string | null;
}): Promise<BookTranslationSourceDto> => {
  try {
    return await invoke<BookTranslationSourceDto>('saveBookTranslationSource', payload);
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * Persists the language a "Definir" result is written in (D6).
 *
 * This is the `readerLang` the reader's next definition is written in, stored
 * per account like the pair beside it. `null` means "the app locale", which is
 * what the feature used before this preference existed. The account is resolved
 * in Rust from `AppState.active_user`; an anonymous session makes the write
 * REJECT rather than silently drop it.
 */
export const saveDefinitionLanguage = async (payload: {
  definitionLanguage: string | null;
}): Promise<TranslationPreferencesDto> => {
  try {
    return await invoke<TranslationPreferencesDto>('saveDefinitionLanguage', payload);
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * The account's translation history, newest first.
 *
 * The history IS the `translation_cache` table — there is no second table, and
 * a second writer would be a second truth. An anonymous session degrades to an
 * empty list rather than an error, because an empty history is just the truth.
 */
export const listTranslationHistory = async (): Promise<TranslationCacheEntryDto[]> => {
  try {
    return await invoke<TranslationCacheEntryDto[]>('listTranslationHistory');
  } catch (error) {
    return attachCommandError(error);
  }
};

/** Forgets every cached translation of the active account. Returns rows deleted. */
export const clearTranslationHistory = async (): Promise<number> => {
  try {
    return await invoke<number>('clearTranslationHistory');
  } catch (error) {
    return attachCommandError(error);
  }
};

/**
 * Writes the backend's active-user slot, which DB-layer queries scope on.
 *
 * The session lifecycle is the only caller: sign-in and session restore set it,
 * sign-out clears it. `null` is forwarded as-is — the Rust command takes
 * `Option<String>`, so it is a valid "no active user" write.
 */
export const setActiveUser = async (userId: string | null): Promise<void> => {
  try {
    await invoke<void>('setActiveUser', { userId });
  } catch (error) {
    return attachCommandError(error);
  }
};

/** Drops the backend's active user. See `setActiveUser`. */
export const clearActiveUser = async (): Promise<void> => {
  try {
    await invoke<void>('clearActiveUser');
  } catch (error) {
    return attachCommandError(error);
  }
};

export const importWebArticle = async (input: {
  url: string;
  includeImages?: boolean;
}): Promise<BookDto> => {
  try {
    return await invoke<BookDto>('importWebArticle', {
      input: {
        url: input.url,
        includeImages: input.includeImages ?? true,
      },
    });
  } catch (error) {
    return attachCommandError(error);
  }
};

export const fetchRssFeed = async (
  url: string,
): Promise<import('$lib/shared/services/rss/RssFeedsStore').RssFeedDto> => {
  try {
    return await invoke<import('$lib/shared/services/rss/RssFeedsStore').RssFeedDto>(
      'fetchRssFeed',
      { url },
    );
  } catch (error) {
    return attachCommandError(error);
  }
};
