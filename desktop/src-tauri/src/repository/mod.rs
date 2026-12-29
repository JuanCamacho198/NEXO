// TRANSITION FACADE: LibraryRepository remains the stable public API while domain slices are extracted.
// REMOVE ONLY AFTER VERIFY: remove facade delegation only when parity + serde contract checks are green in verify.

pub mod audiobook_links;
pub mod audiobook_tracks;
pub mod book_descriptive;
pub mod book_user_state;
pub mod bookmarks;
pub mod collections;
pub mod covers;
pub mod definition;
pub mod dictionary;
pub mod files;
pub mod highlights;
pub mod library;
pub mod lookup_cache;
pub mod metrics;
pub mod notifications;
pub mod progress;
pub mod reading_stats;
pub mod reading_status;
pub mod search;
pub mod settings;
pub mod sql_text;
pub mod tags;
pub mod translation;

use std::cell::RefCell;
use std::collections::HashSet;

use std::path::{Path, PathBuf};

use rusqlite::Connection;

use crate::error::{AppError, AppResult};
use crate::models::{
    ActivityPoint, AddDictionaryWordInput, AppSettingDto, AudiobookTrackDto, AudiobookTrackInput,
    BookCoverDto, BookDeleteInput, BookDto, BookImportInput, BookTranslationSourceDto, BookmarkDto,
    CollectionDto, CreateTagInput, DefinitionCacheEntryDto, DictionaryWordDto, HighlightDto,
    IndexBookTextInput, LibraryBookDto, NotificationDto, ReadingProgressDto, ReadingSessionInput,
    ReadingSessionSavedDto, ReadingStatsSummaryDto, RemoteHighlightRow, RemoteReadingSessionRow,
    SaveBookmarkInput, SaveHighlightInput, SaveHighlightTagsInput, SaveProgressInput,
    ScanFolderResultDto, SearchBookTextInput, SearchBookTextResponse, SessionDayDto, TagDto,
    TranslationCacheEntryDto, TranslationPreferencesDto, UpdateHighlightInput, UpsertRemoteSummary,
};
pub use crate::models::{LibraryDefinitionResult, LibraryDefinitionSource};

const MAX_SETTING_BATCH: usize = 100;
const MAX_SEARCH_PAGE_SIZE: i64 = 200;
const DEFAULT_SEARCH_PAGE_SIZE: i64 = 50;

/// A highlight that arrived (via sync pull) for a book that is not present
/// locally yet. It is held here instead of being written to `highlights`, which
/// would violate the `book_id` foreign key, and instead of a placeholder `books`
/// row, which would outlive the arrival of the real book. It is replayed once
/// the catalog lands the book.
///
/// The buffer is intentionally in-memory. Supabase re-delivers every highlight
/// of the user on each pull (`fetchAllHighlightsForPull` selects the full table
/// for the user), so a pending row that a restart drops is simply deferred again
/// on the next pull — it is never lost permanently. A highlight whose book never
/// arrives is dropped, as the feature requires.
#[derive(Debug, Clone)]
pub(crate) struct PendingHighlight {
    pub row: RemoteHighlightRow,
}

/// Cap on the pending buffer so a long-lived process pulling for many absent
/// books cannot grow without bound. The oldest entries are dropped first, and
/// the next pull re-defers them.
const MAX_PENDING_HIGHLIGHTS: usize = 5_000;

pub(crate) fn stamp_utc(updated_at_ms: Option<i64>) -> chrono::DateTime<chrono::Utc> {
    updated_at_ms
        .and_then(|ms| chrono::TimeZone::timestamp_millis_opt(&chrono::Utc, ms).single())
        .unwrap_or_else(chrono::Utc::now)
}

pub struct LibraryRepository {
    connection: Connection,
    pending_highlights: RefCell<Vec<PendingHighlight>>,
}

impl LibraryRepository {
    pub fn new(connection: Connection) -> Self {
        Self { connection, pending_highlights: RefCell::new(Vec::new()) }
    }

    pub fn connection(&self) -> &Connection {
        &self.connection
    }

    pub fn list_books(&self) -> AppResult<Vec<BookDto>> {
        library::list_books(self)
    }

    pub fn upsert_book(&self, book: BookDto) -> AppResult<()> {
        library::upsert_book(self, book)
    }

    /// Queue a highlight whose book is not present locally yet. See
    /// [`PendingHighlight`] for why this is in-memory rather than a table.
    pub(crate) fn defer_highlight(&self, row: RemoteHighlightRow) {
        let mut pending = self.pending_highlights.borrow_mut();
        // Re-deferring the same row (full pull re-delivers it) must not stack
        // duplicates: the newest remote clock wins for that id.
        if let Some(existing) = pending.iter_mut().find(|p| p.row.id == row.id) {
            existing.row = row;
            return;
        }
        if pending.len() >= MAX_PENDING_HIGHLIGHTS {
            pending.remove(0);
        }
        pending.push(PendingHighlight { row });
    }

    #[cfg(test)]
    pub(crate) fn pending_highlight_count(&self) -> usize {
        self.pending_highlights.borrow().len()
    }

    /// Apply every pending highlight whose book now exists locally. Called from
    /// the two entry points that land a book row: a catalog upsert
    /// ([`library::upsert_book`]) and a downloaded/recovered file
    /// ([`files::commit_book_file_row`]). Rows still missing a book stay queued.
    pub(crate) fn replay_pending_highlights_for_book(&self, book_id: &str) {
        let ready: Vec<RemoteHighlightRow> = {
            let mut pending = self.pending_highlights.borrow_mut();
            let (ready, rest): (Vec<_>, Vec<_>) =
                pending.drain(..).partition(|p| p.row.book_id == book_id);
            *pending = rest;
            ready.into_iter().map(|p| p.row).collect()
        };
        if ready.is_empty() {
            return;
        }
        // The book exists now, so the FK can no longer be violated.
        match highlights::upsert_remote_highlights(self, &ready) {
            Ok(summary) => {
                let unresolved = ready.len() as i64 - summary.applied;
                if unresolved != 0 {
                    eprintln!(
                        "replay_pending_highlights: book {} applied {} of {} (unknown_book={}, invalid={})",
                        book_id,
                        summary.applied,
                        ready.len(),
                        summary.skipped_unknown_book,
                        summary.skipped_invalid
                    );
                }
            }
            Err(err) => {
                // Put them back so a later attempt can retry rather than drop.
                let mut pending = self.pending_highlights.borrow_mut();
                for row in ready {
                    pending.push(PendingHighlight { row });
                }
                eprintln!("replay_pending_highlights: retry later for book {}: {}", book_id, err);
            }
        }
    }

    pub fn get_settings(&self) -> AppResult<Vec<AppSettingDto>> {
        settings::get_settings(self)
    }
    pub fn upsert_settings(&mut self, settings: Vec<AppSettingDto>) -> AppResult<()> {
        self::settings::upsert_settings(self, settings)
    }

    pub fn get_daily_goal_minutes(&self, user_id: Option<&str>) -> AppResult<i64> {
        settings::get_daily_goal_minutes_for_user(self, user_id)
    }

    pub fn save_daily_goal_minutes(
        &mut self,
        minutes: i64,
        user_id: Option<&str>,
    ) -> AppResult<()> {
        settings::save_daily_goal_minutes(self, minutes, user_id)
    }

    /// The stored pair for one account, or `None` when there is no row.
    ///
    /// `None` covers both "no active account" and "this account never chose a
    /// pair" — the caller treats both as "infer", which is why no default row is
    /// ever created.
    pub fn get_translation_preferences(
        &self,
        user_id: &str,
    ) -> AppResult<Option<TranslationPreferencesDto>> {
        translation::get_translation_preferences(self, user_id)
    }

    pub fn save_translation_preferences(
        &self,
        user_id: &str,
        source_language: Option<&str>,
        target_language: Option<&str>,
    ) -> AppResult<TranslationPreferencesDto> {
        translation::save_translation_preferences(self, user_id, source_language, target_language)
    }

    /// The language a definition is written in, for one account (D6).
    ///
    /// Separate from `save_translation_preferences` because the two are written
    /// from different controls; see the repository function for the reasoning.
    pub fn save_definition_language(
        &self,
        user_id: &str,
        definition_language: Option<&str>,
    ) -> AppResult<TranslationPreferencesDto> {
        translation::save_definition_language(self, user_id, definition_language)
    }

    // ─── Per-book source preference (T12/T13) ───
    //
    // The second level of the preference model. The book WINS over the account:
    // `resolve_book_translation_source` reads this table first and only falls
    // through to `translation_preferences` when the reader has made no choice for
    // the book. Both are scoped by `user_id`, and the empty-user short-circuit is
    // applied in `repository::translation`, not here.

    /// This book's own source choice, or `None` when none was made.
    ///
    /// `None` also covers "no active account". Whether a language was chosen for
    /// the BOOK or inherited from the ACCOUNT is provenance the caller needs
    /// before it may offer to clear a choice, so this is the read that answers
    /// that question — never a guess derived from the effective value.
    pub fn get_book_translation_source(
        &self,
        user_id: &str,
        book_id: &str,
    ) -> AppResult<Option<BookTranslationSourceDto>> {
        translation::get_book_translation_source(self, user_id, book_id)
    }

    /// The effective source for this book: the book's choice, else the account's
    /// general preference, else `None` ("infer" — the frontend's own cascade).
    pub fn resolve_book_translation_source(
        &self,
        user_id: &str,
        book_id: &str,
    ) -> AppResult<Option<String>> {
        translation::resolve_book_translation_source(self, user_id, book_id)
    }

    /// Upsert this book's source choice. `None` clears it back to the account's
    /// general preference. Requires an active account.
    pub fn save_book_translation_source(
        &self,
        user_id: &str,
        book_id: &str,
        source_language: Option<&str>,
    ) -> AppResult<BookTranslationSourceDto> {
        translation::save_book_translation_source(self, user_id, book_id, source_language)
    }

    // ─── Translation cache / history (T4) ───
    //
    // Every method below short-circuits to "nothing" when `user_id` is empty.
    // That is the option-A product decision and it is applied in
    // `repository::translation`, not here: see `cache_owner` there. Anonymous
    // translations still work, they are simply never persisted.

    pub fn read_cached_translation(
        &self,
        user_id: &str,
        source_language: &str,
        target_language: &str,
        original_text: &str,
    ) -> AppResult<Option<String>> {
        translation::read_cached_translation(
            self,
            user_id,
            source_language,
            target_language,
            original_text,
        )
    }

    pub fn cache_translation(
        &self,
        user_id: &str,
        source_language: &str,
        target_language: &str,
        original_text: &str,
        translated_text: &str,
    ) -> AppResult<bool> {
        translation::cache_translation(
            self,
            user_id,
            source_language,
            target_language,
            original_text,
            translated_text,
        )
    }

    pub fn list_translation_history(
        &self,
        user_id: &str,
    ) -> AppResult<Vec<TranslationCacheEntryDto>> {
        translation::list_translation_history(self, user_id)
    }

    /// Delete every cached translation of ONE account. Returns rows deleted, `0`
    /// when there is no active account.
    pub fn clear_translation_history(&self, user_id: &str) -> AppResult<i64> {
        translation::clear_translation_history(self, user_id)
    }

    /// Sweep one account's translation cache back to the documented cap.
    pub fn prune_translation_cache(&self, user_id: &str) -> AppResult<i64> {
        translation::prune_translation_cache(self, user_id, translation::TRANSLATION_CACHE_MAX_ROWS)
    }

    // ─── Definition cache (D4) ───
    //
    // Same option-A contract as the translation cache above, and the same place
    // it is enforced: `repository::definition::cache_owner`, not here. With an
    // empty `user_id` every method below is a silent no-op returning "nothing",
    // so no caller has to remember the rule and none can opt out of it.

    /// The cached definition for one account, or `None` on a miss.
    ///
    /// `None` covers both "no active account" and "this account never looked up
    /// this exact word in this reader language" — the caller treats both as
    /// "run the cascade".
    pub fn read_cached_definition(
        &self,
        user_id: &str,
        word: &str,
        reader_language: &str,
        word_language: &str,
    ) -> AppResult<Option<LibraryDefinitionResult>> {
        definition::read_cached_definition(self, user_id, word, reader_language, word_language)
    }

    /// Persist one resolved definition result for one account. Returns `false`
    /// — not an error — when there is no active account, and `false` again when
    /// the result is empty (see `repository::definition` for why an empty result
    /// is deliberately never cached).
    pub fn cache_definition(
        &self,
        user_id: &str,
        word: &str,
        reader_language: &str,
        word_language: &str,
        result: &LibraryDefinitionResult,
    ) -> AppResult<bool> {
        definition::cache_definition(self, user_id, word, reader_language, word_language, result)
    }

    /// The account's definition history, newest first. Empty for an anonymous
    /// caller, for the same option-A reason.
    pub fn list_definition_history(
        &self,
        user_id: &str,
        limit: i64,
    ) -> AppResult<Vec<DefinitionCacheEntryDto>> {
        definition::list_definition_history(self, user_id, limit)
    }

    // ─── Notification history (NOTIF-02) ───

    pub fn list_notifications(&self) -> AppResult<Vec<NotificationDto>> {
        notifications::list_notifications(self)
    }

    pub fn save_notification(&self, notification: NotificationDto) -> AppResult<()> {
        notifications::insert_notification(self, &notification)
    }

    pub fn mark_notification_read(&self, id: &str, read_at: i64) -> AppResult<bool> {
        notifications::mark_notification_read(self, id, read_at)
    }

    pub fn mark_all_notifications_read(&self, read_at: i64) -> AppResult<i64> {
        notifications::mark_all_notifications_read(self, read_at)
    }

    pub fn clear_notifications(&self) -> AppResult<i64> {
        notifications::delete_all_notifications(self)
    }

    /// Sweep both durable retention bounds using the documented defaults.
    pub fn apply_notification_retention(&self, now_ms: i64) -> AppResult<i64> {
        notifications::apply_notification_retention(
            self,
            now_ms,
            notifications::MAX_NOTIFICATION_COUNT,
            notifications::MAX_NOTIFICATION_AGE_MS,
        )
    }

    pub fn get_today_minutes(
        &self,
        user_id: &str,
        book_id: Option<&str>,
        zone_offset_minutes: i32,
    ) -> AppResult<i64> {
        progress::get_today_minutes(self, user_id, book_id, zone_offset_minutes)
    }
    pub fn is_feature_enabled(&self, feature_name: &str) -> AppResult<bool> {
        metrics::is_feature_enabled(self, feature_name)
    }

    pub fn has_metrics_table(&self) -> AppResult<bool> {
        metrics::has_metrics_table(self)
    }

    pub fn ensure_metrics_table(&self) -> AppResult<()> {
        metrics::ensure_metrics_table(self)
    }

    pub fn record_metric(&self, name: &str, value: f64, tags: Option<&str>) -> AppResult<()> {
        metrics::record_metric(self, name, value, tags)
    }

    pub fn get_metrics(&self, name: &str, days: i32) -> AppResult<Vec<(String, f64, String)>> {
        metrics::get_metrics(self, name, days)
    }

    pub fn get_metrics_summary(&self, name: &str, days: i32) -> AppResult<(i64, f64, f64, f64)> {
        metrics::get_metrics_summary(self, name, days)
    }

    pub fn import_book(&self, app: tauri::AppHandle, input: BookImportInput) -> AppResult<BookDto> {
        library::import_book(self, app, input)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn register_web_article_book(
        &self,
        app: &tauri::AppHandle,
        dest_path: &Path,
        format: crate::models::BookFormat,
        title: &str,
        author: Option<&str>,
        language: Option<&str>,
        description: Option<&str>,
        publisher: Option<&str>,
        publication_date: Option<&str>,
        source_url: &str,
        estimated_read_minutes: Option<i32>,
        total_pages: i32,
    ) -> AppResult<BookDto> {
        library::register_web_article_book(
            self,
            app,
            dest_path,
            format,
            title,
            author,
            language,
            description,
            publisher,
            publication_date,
            source_url,
            estimated_read_minutes,
            total_pages,
        )
    }

    pub fn scan_folder(&self, path: &str) -> AppResult<ScanFolderResultDto> {
        library::scan_folder(self, path)
    }

    pub fn delete_book(&mut self, app: tauri::AppHandle, input: BookDeleteInput) -> AppResult<()> {
        library::delete_book(self, app, input)
    }

    pub fn delete_book_metadata(&mut self, book_id: &str) -> AppResult<Option<String>> {
        library::delete_book_metadata(self, book_id)
    }

    pub fn save_audiobook_tracks(
        &mut self,
        book_id: &str,
        tracks: Vec<AudiobookTrackInput>,
    ) -> AppResult<()> {
        audiobook_tracks::save_audiobook_tracks(self, book_id, &tracks)
    }

    pub fn get_audiobook_tracks(&self, book_id: &str) -> AppResult<Vec<AudiobookTrackDto>> {
        audiobook_tracks::get_audiobook_tracks(self, book_id)
    }

    pub fn delete_audiobook_tracks(&self, book_id: &str) -> AppResult<()> {
        audiobook_tracks::delete_audiobook_tracks(self, book_id)
    }

    pub fn link_audiobook_to_epub(&self, audiobook_id: &str, epub_book_id: &str) -> AppResult<()> {
        audiobook_links::link_audiobook_to_epub(self, audiobook_id, epub_book_id)
    }

    pub fn unlink_audiobook_epub(&self, audiobook_id: &str) -> AppResult<()> {
        audiobook_links::unlink_audiobook_epub(self, audiobook_id)
    }

    pub fn get_linked_epub_for_audiobook(&self, audiobook_id: &str) -> AppResult<Option<String>> {
        audiobook_links::get_linked_epub_for_audiobook(self, audiobook_id)
    }

    pub fn get_linked_audiobook_for_epub(&self, epub_book_id: &str) -> AppResult<Option<String>> {
        audiobook_links::get_linked_audiobook_for_epub(self, epub_book_id)
    }

    pub fn upsert_book_cover_from_file(
        &self,
        app: &tauri::AppHandle,
        book_id: &str,
        source_cover_path: &Path,
    ) -> AppResult<BookCoverDto> {
        covers::upsert_book_cover_from_file(self, app, book_id, source_cover_path)
    }

    pub fn upsert_book_cover_from_bytes(
        &self,
        app: &tauri::AppHandle,
        book_id: &str,
        data: &[u8],
        mime_type: Option<&str>,
    ) -> AppResult<BookCoverDto> {
        covers::upsert_book_cover_from_bytes(self, app, book_id, data, mime_type)
    }

    pub fn update_book_progress(&self, book_id: &str, current_page: i32) -> AppResult<()> {
        files::update_book_progress(self, book_id, current_page)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn save_book_file(
        &self,
        app: &tauri::AppHandle,
        id: &str,
        data: &[u8],
        title: Option<&str>,
        author: Option<&str>,
        format: Option<&str>,
        source_addon_id: Option<&str>,
        source_item_id: Option<&str>,
    ) -> AppResult<()> {
        files::save_book_file(
            self,
            app,
            id,
            data,
            title,
            author,
            format,
            source_addon_id,
            source_item_id,
        )
    }
    pub fn hide_book_from_library(&self, book_id: &str) -> AppResult<()> {
        files::hide_book_from_library(self, book_id)
    }

    pub fn get_progress(&self, book_id: &str) -> AppResult<Option<ReadingProgressDto>> {
        progress::get_progress(self, book_id)
    }

    pub fn save_progress(&self, payload: SaveProgressInput) -> AppResult<()> {
        progress::save_progress(self, payload)
    }

    pub fn save_progress_at(
        &self,
        payload: SaveProgressInput,
        updated_at_ms: Option<i64>,
    ) -> AppResult<()> {
        progress::save_progress_at(self, payload, updated_at_ms)
    }

    pub fn upsert_progress(&self, progress: ReadingProgressDto) -> AppResult<()> {
        progress::upsert_progress(self, progress)
    }

    pub fn list_library_books(&self) -> AppResult<Vec<LibraryBookDto>> {
        library::list_library_books(self)
    }

    pub fn save_reading_session(
        &self,
        session: ReadingSessionInput,
    ) -> AppResult<ReadingSessionSavedDto> {
        progress::save_reading_session(self, session)
    }

    pub fn save_reading_session_at(
        &self,
        session: ReadingSessionInput,
        updated_at_ms: Option<i64>,
    ) -> AppResult<ReadingSessionSavedDto> {
        progress::save_reading_session_at(self, session, updated_at_ms)
    }

    pub fn get_reading_stats(
        &self,
        book_id: Option<&str>,
        user_id: &str,
    ) -> AppResult<ReadingStatsSummaryDto> {
        progress::get_reading_stats(self, book_id, user_id)
    }

    pub fn get_reading_activity(
        &self,
        period: &str,
        granularity: &str,
        book_id: Option<&str>,
        zone_offset_minutes: i32,
    ) -> AppResult<Vec<ActivityPoint>> {
        progress::get_reading_activity(self, period, granularity, book_id, zone_offset_minutes)
    }

    pub fn get_reading_stats_for_range(
        &self,
        from: &str,
        to: &str,
        book_id: Option<&str>,
        user_id: &str,
    ) -> AppResult<ReadingStatsSummaryDto> {
        progress::get_reading_stats_for_range(self, from, to, book_id, user_id)
    }

    pub fn get_reading_streak(
        &self,
        book_id: Option<&str>,
        user_id: &str,
        zone_offset_minutes: i32,
    ) -> AppResult<i64> {
        progress::get_reading_streak(self, book_id, user_id, zone_offset_minutes)
    }

    pub fn list_reading_session_days(
        &self,
        user_id: &str,
        since_day: &str,
    ) -> AppResult<Vec<SessionDayDto>> {
        progress::list_reading_session_days(self, user_id, since_day)
    }

    pub fn upsert_remote_reading_sessions(
        &self,
        rows: &[RemoteReadingSessionRow],
    ) -> AppResult<i64> {
        progress::upsert_remote_reading_sessions(self, rows)
    }

    pub fn index_book_text(&mut self, payload: IndexBookTextInput) -> AppResult<()> {
        search::index_book_text(self, payload)
    }

    pub fn has_book_text_index(&self, book_id: &str) -> AppResult<bool> {
        search::has_book_text_index(self, book_id)
    }

    pub fn search_book_text(
        &self,
        payload: SearchBookTextInput,
    ) -> AppResult<SearchBookTextResponse> {
        search::search_book_text(self, payload)
    }

    pub fn list_highlights(&self, book_id: Option<&str>) -> AppResult<Vec<HighlightDto>> {
        highlights::list_highlights(self, book_id)
    }

    pub fn save_highlight(&self, payload: SaveHighlightInput) -> AppResult<HighlightDto> {
        highlights::save_highlight(self, payload)
    }

    pub fn save_highlight_at(
        &self,
        payload: SaveHighlightInput,
        updated_at_ms: Option<i64>,
    ) -> AppResult<HighlightDto> {
        highlights::save_highlight_at(self, payload, updated_at_ms)
    }

    pub fn update_highlight(&self, input: UpdateHighlightInput) -> AppResult<HighlightDto> {
        highlights::update_highlight(self, input)
    }

    pub fn update_highlight_at(
        &self,
        input: UpdateHighlightInput,
        updated_at_ms: Option<i64>,
    ) -> AppResult<HighlightDto> {
        highlights::update_highlight_at(self, input, updated_at_ms)
    }

    pub fn delete_highlight(&self, id: &str) -> AppResult<()> {
        highlights::delete_highlight(self, id)
    }

    pub fn delete_highlight_at(&self, id: &str, updated_at_ms: Option<i64>) -> AppResult<()> {
        highlights::delete_highlight_at(self, id, updated_at_ms)
    }

    pub fn upsert_remote_highlights(
        &self,
        rows: &[RemoteHighlightRow],
    ) -> AppResult<UpsertRemoteSummary> {
        highlights::upsert_remote_highlights(self, rows)
    }

    pub fn list_tags(&self) -> AppResult<Vec<TagDto>> {
        tags::list_tags(self)
    }

    pub fn create_tag(&self, input: CreateTagInput) -> AppResult<TagDto> {
        tags::create_tag(self, input)
    }

    pub fn list_tags_for_highlight(&self, highlight_id: &str) -> AppResult<Vec<TagDto>> {
        tags::list_tags_for_highlight(self, highlight_id)
    }

    pub fn save_highlight_tags(&mut self, input: SaveHighlightTagsInput) -> AppResult<Vec<TagDto>> {
        tags::save_highlight_tags(self, input)
    }

    pub fn list_dictionary_words(&self) -> AppResult<Vec<DictionaryWordDto>> {
        dictionary::list_dictionary_words(self)
    }

    pub fn add_dictionary_word(
        &self,
        input: AddDictionaryWordInput,
    ) -> AppResult<DictionaryWordDto> {
        dictionary::add_dictionary_word(self, input)
    }

    pub fn remove_dictionary_word(&self, id: &str) -> AppResult<()> {
        dictionary::remove_dictionary_word(self, id)
    }

    pub fn update_dictionary_word(
        &self,
        input: crate::models::UpdateDictionaryWordInput,
    ) -> AppResult<DictionaryWordDto> {
        dictionary::update_dictionary_word(self, input)
    }

    pub fn update_dictionary_evidence(
        &self,
        input: crate::models::UpdateDictionaryEvidenceInput,
    ) -> AppResult<DictionaryWordDto> {
        dictionary::update_dictionary_evidence(self, input)
    }

    pub fn search_dictionary_words(
        &self,
        query: &str,
        limit: i64,
        fuzzy: bool,
        user_id: Option<&str>,
    ) -> AppResult<Vec<DictionaryWordDto>> {
        dictionary::search_dictionary_words(self, query, limit, fuzzy, user_id)
    }

    pub fn export_dictionary(&self, format: &str) -> AppResult<String> {
        dictionary::export_dictionary(self, format)
    }

    pub fn import_dictionary(
        &self,
        payload: &str,
        format: &str,
        user_id: Option<&str>,
    ) -> AppResult<crate::models::ImportDictionaryResult> {
        dictionary::import_dictionary(self, payload, format, user_id)
    }

    pub fn list_bookmarks(&self, book_id: Option<&str>) -> AppResult<Vec<BookmarkDto>> {
        bookmarks::list_bookmarks(self, book_id)
    }

    pub fn save_bookmark(&self, payload: SaveBookmarkInput) -> AppResult<BookmarkDto> {
        bookmarks::save_bookmark(self, payload)
    }

    pub fn save_bookmark_at(
        &self,
        payload: SaveBookmarkInput,
        updated_at_ms: Option<i64>,
    ) -> AppResult<BookmarkDto> {
        bookmarks::save_bookmark_at(self, payload, updated_at_ms)
    }

    pub fn delete_bookmark(&self, id: &str) -> AppResult<()> {
        bookmarks::delete_bookmark(self, id)
    }

    pub fn delete_bookmark_at(&self, id: &str, updated_at_ms: Option<i64>) -> AppResult<()> {
        bookmarks::delete_bookmark_at(self, id, updated_at_ms)
    }

    pub fn create_collection(&self, name: &str, color: Option<&str>) -> AppResult<CollectionDto> {
        collections::create_collection(self, name, color)
    }

    pub fn delete_collection(&self, id: i64, updated_at: Option<&str>) -> AppResult<()> {
        collections::delete_collection(self, id, updated_at)
    }

    pub fn list_collections(&self) -> AppResult<Vec<CollectionDto>> {
        collections::list_collections(self)
    }

    pub fn add_book_to_collection(
        &self,
        book_id: &str,
        collection_id: i64,
        updated_at: Option<&str>,
    ) -> AppResult<()> {
        collections::add_book_to_collection(self, book_id, collection_id, updated_at)
    }

    pub fn remove_book_from_collection(
        &self,
        book_id: &str,
        collection_id: i64,
        updated_at: Option<&str>,
    ) -> AppResult<()> {
        collections::remove_book_from_collection(self, book_id, collection_id, updated_at)
    }

    pub fn get_book_collections(&self, book_id: &str) -> AppResult<Vec<CollectionDto>> {
        collections::get_book_collections(self, book_id)
    }

    pub fn set_reading_status(&self, book_id: &str, status: Option<&str>) -> AppResult<()> {
        reading_status::set_reading_status(self, book_id, status)
    }

    pub fn get_reading_status(&self, book_id: &str) -> AppResult<Option<String>> {
        reading_status::get_reading_status(self, book_id)
    }

    fn validate_setting(setting: &AppSettingDto) -> AppResult<()> {
        settings::validate_setting(setting)
    }

    fn existing_book_filenames_lowercase(&self) -> AppResult<HashSet<String>> {
        library::existing_book_filenames_lowercase(self)
    }

    pub fn has_desktop_parity_schema(&self) -> AppResult<bool> {
        library::has_desktop_parity_schema(self)
    }

    fn validate_percentage(label: &str, value: Option<f64>) -> AppResult<()> {
        if let Some(v) = value {
            if !(0.0..=100.0).contains(&v) {
                return Err(AppError::InvalidInput(format!("{} must be between 0 and 100", label)));
            }
        }

        Ok(())
    }
    pub fn extract_epub_cover(
        &self,
        app: &tauri::AppHandle,
        epub_path: &Path,
        book_id: &str,
    ) -> AppResult<Option<BookCoverDto>> {
        covers::extract_epub_cover(self, app, epub_path, book_id)
    }

    pub fn extract_cbz_cover(
        &self,
        app: &tauri::AppHandle,
        cbz_path: &Path,
        book_id: &str,
    ) -> AppResult<Option<BookCoverDto>> {
        covers::extract_cbz_cover(self, app, cbz_path, book_id)
    }

    pub fn delete_book_cover(&self, app: &tauri::AppHandle, book_id: &str) -> AppResult<()> {
        covers::delete_book_cover(self, app, book_id)
    }

    fn recompute_reading_stats_from_sessions(
        &self,
        book_id: Option<&str>,
        user_id: &str,
    ) -> AppResult<ReadingStatsSummaryDto> {
        reading_stats::recompute_reading_stats_from_sessions(self, book_id, user_id)
    }

    fn reading_stats_drift_over_threshold(
        &self,
        book_id: Option<&str>,
        event_avg_progress: f64,
    ) -> AppResult<bool> {
        reading_stats::reading_stats_drift_over_threshold(self, book_id, event_avg_progress)
    }

    fn build_fts_match_query(query: &str) -> AppResult<String> {
        search::build_fts_match_query(query)
    }

    fn enqueue_cover_cleanup(&self, app: &tauri::AppHandle, storage_path: &str) -> AppResult<()> {
        covers::enqueue_cover_cleanup(self, app, storage_path)
    }

    fn run_deferred_cover_cleanup(&self, app: &tauri::AppHandle) -> AppResult<()> {
        covers::run_deferred_cover_cleanup(self, app)
    }

    fn log_recoverable_cover_error(&self, app: &tauri::AppHandle, message: &str) -> AppResult<()> {
        covers::log_recoverable_cover_error(self, app, message)
    }

    fn find_cover_source_path(book_source_path: &Path) -> Option<PathBuf> {
        covers::find_cover_source_path(book_source_path)
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use chrono::Utc;
    use rusqlite::params;

    use super::*;

    fn apply_test_migrations(connection: &Connection) {
        apply_test_migrations_through_0021(connection);
        connection
            .execute_batch(include_str!("../../migrations/0035_book_provenance.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0037_torrent_transfers.sql"))
            .unwrap();
        connection.execute_batch(include_str!("../../migrations/0038_torrent_import.sql")).unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0039_torrent_failure_isolation.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0040_torrent_improvements.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0041_dictionary_srs_and_translation.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0042_dictionary_images.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0043_audiobook_tracks.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0044_audiobook_links.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0045_audiobook_track_start_ms.sql"))
            .unwrap();
    }

    /// Every migration before addon provenance, so a new migration can be applied
    /// on top of a database that already holds user data.
    fn apply_test_migrations_through_0021(connection: &Connection) {
        connection.execute_batch(include_str!("../../migrations/0001_init.sql")).unwrap();
        connection.execute_batch(include_str!("../../migrations/0002_books.sql")).unwrap();
        connection.execute_batch(include_str!("../../migrations/0003_highlights.sql")).unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0004_desktop_feature_parity.sql"))
            .unwrap();
        connection.execute_batch(include_str!("../../migrations/0005_hidden_books.sql")).unwrap();
        connection.execute_batch(include_str!("../../migrations/0006_collections.sql")).unwrap();
        connection
            .execute_batch(include_str!(
                "../../migrations/0007_highlight_note_and_page_contract.sql"
            ))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0008_queue_and_perf_indexes.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0009_dictionary_tags.sql"))
            .unwrap();
        connection.execute_batch(include_str!("../../migrations/0010_book_genre.sql")).unwrap();
        connection.execute_batch(include_str!("../../migrations/0011_book_metadata.sql")).unwrap();
        connection.execute_batch(include_str!("../../migrations/0012_reading_status.sql")).unwrap();
        connection.execute_batch(include_str!("../../migrations/0013_sync_outbox.sql")).unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0014_reading_sessions_sync.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0015_dictionary_sync.sql"))
            .unwrap();
        connection.execute_batch(include_str!("../../migrations/0017_addon_registry.sql")).unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0019_dictionary_rich_entries.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0020_drop_dictionary_favorite.sql"))
            .unwrap();
        connection.execute_batch(include_str!("../../migrations/0021_notifications.sql")).unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0022_bookmark_locator.sql"))
            .unwrap();
        connection.execute_batch(include_str!("../../migrations/0023_outbox_owner.sql")).unwrap();
        connection
            .execute_batch(include_str!(
                "../../migrations/0024_translation_preferences_and_cache.sql"
            ))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0025_definition_cache.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0026_definition_language.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0027_book_translation_source.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0028_backfill_book_language.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0029_highlight_rect_json.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0030_lookup_cache_lru.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0031_book_user_state_sync.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0032_book_descriptive_metadata.sql"))
            .unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0033_progress_current_chapter.sql"))
            .unwrap();
    }

    pub(crate) fn new_repository() -> LibraryRepository {
        let connection = Connection::open_in_memory().unwrap();
        apply_test_migrations(&connection);
        LibraryRepository::new(connection)
    }

    /// A repository for tests that live outside this module (for example the
    /// command-layer error tests), so the migration set stays defined once.
    pub(crate) fn new_repository_for_tests() -> LibraryRepository {
        new_repository()
    }

    pub(crate) fn insert_book(repository: &LibraryRepository, id: &str, file_path: &str) {
        let now = Utc::now().to_rfc3339();
        repository
            .connection
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version)
                 VALUES (?1, 'Book', 'Author', ?2, 'epub', 'local', 0, 100, ?3, ?3, 1)",
                params![id, file_path, now],
            )
            .unwrap();
    }

    // ─── reading-stats-real: new tests for activity, range, streak ───

    fn book_columns(connection: &Connection) -> Vec<(String, String, bool)> {
        let mut statement = connection.prepare("PRAGMA table_info(books)").unwrap();
        let rows = statement
            .query_map([], |row| {
                Ok((row.get::<_, String>(1)?, row.get::<_, String>(2)?, row.get::<_, i64>(3)? != 0))
            })
            .unwrap();
        rows.map(|row| row.unwrap()).collect()
    }

    fn column<'a>(
        columns: &'a [(String, String, bool)],
        name: &str,
    ) -> Option<&'a (String, String, bool)> {
        columns.iter().find(|(column_name, _, _)| column_name == name)
    }

    #[test]
    fn provenance_migration_adds_nullable_text_columns() {
        let connection = Connection::open_in_memory().unwrap();
        apply_test_migrations_through_0021(&connection);

        let before = book_columns(&connection);
        assert!(column(&before, "source_addon_id").is_none(), "precondition: column absent");

        connection
            .execute_batch(include_str!("../../migrations/0035_book_provenance.sql"))
            .unwrap();

        let after = book_columns(&connection);
        for name in ["source_addon_id", "source_item_id", "isbn13"] {
            let (_, data_type, not_null) =
                column(&after, name).unwrap_or_else(|| panic!("missing column {}", name));
            assert_eq!(data_type, "TEXT", "{} must be TEXT", name);
            assert!(!not_null, "{} must stay nullable; existing rows carry NULL", name);
        }
    }

    #[test]
    fn provenance_migration_preserves_existing_rows_with_null_provenance() {
        let connection = Connection::open_in_memory().unwrap();
        apply_test_migrations_through_0021(&connection);
        let now = Utc::now().to_rfc3339();
        connection
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version)
                 VALUES ('legacy-book', 'Legacy', 'Author', '/tmp/legacy.epub', 'epub', 'local', 3, 100, ?1, ?1, 1)",
                params![now],
            )
            .unwrap();

        connection
            .execute_batch(include_str!("../../migrations/0035_book_provenance.sql"))
            .unwrap();

        let row: (String, Option<String>, Option<String>, Option<String>) = connection
            .query_row(
                "SELECT title, source_addon_id, source_item_id, isbn13 FROM books WHERE id = 'legacy-book'",
                [],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
            )
            .unwrap();
        assert_eq!(row.0, "Legacy", "existing row must survive the migration untouched");
        assert_eq!((row.1, row.2, row.3), (None, None, None), "nothing is backfilled");
    }

    #[test]
    fn provenance_round_trips_and_duplicate_source_items_are_allowed() {
        let connection = Connection::open_in_memory().unwrap();
        apply_test_migrations(&connection);
        let now = Utc::now().to_rfc3339();

        for id in ["book-a", "book-b"] {
            connection
                .execute(
                    "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page, total_pages, created_at, updated_at, version, source_addon_id, source_item_id, isbn13)
                     VALUES (?1, 'Book', 'Author', '/tmp/a.epub', 'epub', 'local', 0, 10, ?2, ?2, 1, 'org.example.gutendex', 'gutenberg:1342', '9780141439518')",
                    params![id, now],
                )
                .unwrap_or_else(|error| panic!("duplicate provenance must be allowed: {}", error));
        }

        let row: (Option<String>, Option<String>, Option<String>) = connection
            .query_row(
                "SELECT source_addon_id, source_item_id, isbn13 FROM books WHERE id = 'book-a'",
                [],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(row.0.as_deref(), Some("org.example.gutendex"));
        assert_eq!(row.1.as_deref(), Some("gutenberg:1342"));
        assert_eq!(row.2.as_deref(), Some("9780141439518"));
    }
}
