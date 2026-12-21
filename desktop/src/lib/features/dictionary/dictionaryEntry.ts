import type { DictionaryWordDto } from '$lib/shared/types';
import type { MessageKey } from '$lib/shared/i18n';

export type Translator = (key: MessageKey, params?: Record<string, string | number>) => string;

export type CompletenessInput = Pick<
  DictionaryWordDto,
  'definition' | 'partOfSpeech' | 'phonetic' | 'example' | 'quote'
>;

function isNonBlank(value: string | null | undefined): boolean {
  return typeof value === 'string' && value.trim().length > 0;
}

/**
 * The single completeness predicate (Decision 16). Its only consumer is the
 * per-row badge; completeness is deliberately not aggregated into a KPI.
 *
 * An entry is complete when all four user-authored fields carry non-blank text
 * and a captured `quote` exists (REQ-DRE-009).
 */
export function isComplete(entry: CompletenessInput): boolean {
  return (
    isNonBlank(entry.definition) &&
    isNonBlank(entry.partOfSpeech) &&
    isNonBlank(entry.phonetic) &&
    isNonBlank(entry.example) &&
    entry.quote != null
  );
}

/** The user-authored fields an edit session may write (REQ-DRE-002 + translation). */
export type UserFieldKey = 'definition' | 'translation' | 'partOfSpeech' | 'phonetic' | 'example';

/**
 * The update payload an edit session may build. The type names the user-authored
 * fields and nothing else, so a payload built from it cannot carry `quote` or a
 * book-reference field — the read-only half of REQ-DRE-007 is enforced by the
 * payload's shape, mirroring the Rust `UpdateDictionaryWordInput` (Decision 7).
 * Evidence moves only through the reader capture path (`DictionaryState.capture`).
 */
export type DictionaryUserFieldPatch = Pick<DictionaryWordDto, UserFieldKey>;

/** Explicit image association patch (nullable to allow clearing an image). */
export type DictionaryImagePatch = Pick<DictionaryWordDto, 'imageUrl' | 'imageAttribution'>;

/** Combined edit patch covering text user fields and optional image association. */
export type DictionaryEditPatch = DictionaryUserFieldPatch & Partial<DictionaryImagePatch>;

/** Normalizes an image URL + attribution pair into a clean patch (blank clears to null). */
export function imagePatchFrom(
  imageUrl?: string | null,
  imageAttribution?: string | null,
): DictionaryImagePatch {
  const cleanUrl =
    typeof imageUrl === 'string' && imageUrl.trim().length > 0 ? imageUrl.trim() : null;
  if (!cleanUrl) {
    return { imageUrl: null, imageAttribution: null };
  }
  const cleanAttr =
    typeof imageAttribution === 'string' && imageAttribution.trim().length > 0
      ? imageAttribution.trim()
      : null;
  return { imageUrl: cleanUrl, imageAttribution: cleanAttr };
}

/** Whether the entry carries a visual association image. */
export function hasImage(entry: Pick<DictionaryWordDto, 'imageUrl'>): boolean {
  return isNonBlank(entry.imageUrl);
}

/** What the edit form holds while a session is open. */
export type UserFieldDraft = Record<UserFieldKey, string>;

/** The user-authored fields in section order. */
export const USER_FIELD_KEYS: readonly UserFieldKey[] = [
  'definition',
  'translation',
  'partOfSpeech',
  'phonetic',
  'example',
];

export const EMPTY_USER_FIELD_DRAFT: UserFieldDraft = {
  definition: '',
  translation: '',
  partOfSpeech: '',
  phonetic: '',
  example: '',
};

/** The draft a session opens with: the entry's user fields, blank-safe. */
export function userFieldDraft(entry: DictionaryUserFieldPatch): UserFieldDraft {
  return {
    definition: entry.definition ?? '',
    translation: entry.translation ?? '',
    partOfSpeech: entry.partOfSpeech ?? '',
    phonetic: entry.phonetic ?? '',
    example: entry.example ?? '',
  };
}

/**
 * Turns a draft into the update payload. The stored value is what the user
 * typed — clearing a field stores an empty value, which the completeness
 * predicate already reads as missing.
 */
export function userFieldPatchFrom(draft: UserFieldDraft): DictionaryUserFieldPatch {
  return {
    definition: draft.definition,
    translation: draft.translation,
    partOfSpeech: draft.partOfSpeech,
    phonetic: draft.phonetic,
    example: draft.example,
  };
}

/** The frame's seven avatar colours, in rotation order (frame ZPZb7). */
const AVATAR_TOKEN_COUNT = 7;

/** Zero-based rotation over the measured avatar palette, as a CSS token reference. */
export function avatarColorVariable(index: number): string {
  const slot = ((index % AVATAR_TOKEN_COUNT) + AVATAR_TOKEN_COUNT) % AVATAR_TOKEN_COUNT;
  return `var(--color-avatar-${slot + 1})`;
}

/** The row's letter badge: the term's first character, uppercased. */
export function entryInitial(word: string): string {
  return word.trim().charAt(0).toUpperCase();
}

/**
 * The detail panel's phonetic line. The frame draws the value wrapped in
 * presentation slashes; the stored value carries none, so the wrapper is added
 * here and any slashes already stored are not doubled.
 */
export function formatPhonetic(value: string): string {
  const core = value.trim().replace(/^\/+|\/+$/g, '');
  return core.length > 0 ? `/${core}/` : '';
}

/** The book cover's initials: the leading letter of the first two words. */
export function bookInitials(title: string): string {
  return title
    .trim()
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((part) => part.charAt(0).toUpperCase())
    .join('');
}

/**
 * The reference card's third line, `author · chapter`. Whichever half is blank
 * is omitted, so the separator never dangles.
 */
export function bookReferenceLine(author?: string | null, chapter?: string | null): string {
  return [author, chapter]
    .map((value) => (typeof value === 'string' ? value.trim() : ''))
    .filter(Boolean)
    .join(' · ');
}

/**
 * Evidence presence for the detail panel. The reference card renders exactly
 * title / author / chapter, so those three decide whether it exists at all;
 * the reader captures them as a set with `sourceBookId` and `sourceLocator`.
 */
export function hasBookReference(
  entry: Pick<DictionaryWordDto, 'sourceBookTitle' | 'sourceBookAuthor' | 'sourceChapter'>,
): boolean {
  return [entry.sourceBookTitle, entry.sourceBookAuthor, entry.sourceChapter].some(isNonBlank);
}

/** Whether the entry carries a captured quote (REQ-DRE-007 evidence). */
export function hasQuote(entry: Pick<DictionaryWordDto, 'quote'>): boolean {
  return isNonBlank(entry.quote);
}

/**
 * Whether the detail panel has anything to show past the term itself. Drives
 * 4C.3's empty state; a false value means the entry has no field at all.
 */
export function hasAnyDetail(
  entry: Pick<
    DictionaryWordDto,
    | 'definition'
    | 'translation'
    | 'partOfSpeech'
    | 'phonetic'
    | 'example'
    | 'quote'
    | 'sourceBookTitle'
    | 'sourceBookAuthor'
    | 'sourceChapter'
  > &
    Partial<Pick<DictionaryWordDto, 'imageUrl'>>,
): boolean {
  return (
    isNonBlank(entry.definition) ||
    isNonBlank(entry.translation) ||
    isNonBlank(entry.partOfSpeech) ||
    isNonBlank(entry.phonetic) ||
    isNonBlank(entry.example) ||
    hasImage(entry) ||
    hasQuote(entry) ||
    hasBookReference(entry)
  );
}

const DAY_MS = 24 * 60 * 60 * 1000;

/**
 * The row's date column. The frame draws relative dates ("Hoy", "Ayer") but its
 * own strings are sample data, so only the anatomy is binding: a short relative
 * label. Future or unparseable dates degrade to today / empty rather than throw.
 */
export function formatEntryDate(iso: string, now: Date, t: Translator): string {
  const created = Date.parse(iso);
  if (!Number.isFinite(created)) return '';

  const diffDays = Math.floor((now.getTime() - created) / DAY_MS);
  if (diffDays <= 0) return t('dictionary.dateToday');
  if (diffDays === 1) return t('dictionary.dateYesterday');
  if (diffDays < 7) return t('dictionary.dateDaysAgo', { n: diffDays });
  if (diffDays < 30) return t('dictionary.dateWeeksAgo', { n: Math.floor(diffDays / 7) });
  if (diffDays < 365) return t('dictionary.dateMonthsAgo', { n: Math.floor(diffDays / 30) });
  return t('dictionary.dateYearsAgo', { n: Math.floor(diffDays / 365) });
}
