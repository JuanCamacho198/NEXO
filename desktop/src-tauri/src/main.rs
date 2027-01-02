#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use nexo_desktop::commands;
use nexo_desktop::db::{open_and_migrate, resolve_db_path};
use nexo_desktop::queue::repository::QueueRepository;
use nexo_desktop::repository::LibraryRepository;
use nexo_desktop::sentry_init;
use nexo_desktop::state::AppState;
use rusqlite::Connection;
use tauri::{AppHandle, Manager};
use tauri_plugin_deep_link::DeepLinkExt;

fn build_state(app: &AppHandle) -> Result<AppState, String> {
    let db_path = resolve_db_path(app).map_err(|err| err.to_string())?;
    let connection = open_and_migrate(&db_path).map_err(|err| err.to_string())?;
    let app_data_dir = app.path().app_data_dir().map_err(|e| e.to_string())?;

    // WU6 (FR-02, INV-5): version-gated, idempotent layout migration. Moves
    // files, rewrites stored paths and verifies BEFORE the marker is bumped; a
    // verification failure leaves the legacy tree live and the app boots on it.
    match nexo_desktop::layout::migrate_layout(&app_data_dir, &connection) {
        Ok(outcome) => eprintln!("[nexo] layout migration: {outcome:?}"),
        Err(err) => eprintln!("[nexo] layout migration failed (legacy tree kept): {err}"),
    }

    let queue_connection = Connection::open(&db_path).map_err(|err| err.to_string())?;
    queue_connection
        .execute_batch(
            "PRAGMA foreign_keys = ON;
             PRAGMA temp_store = MEMORY;
             PRAGMA cache_size = -1000;",
        )
        .map_err(|err| err.to_string())?;
    let repository = LibraryRepository::new(connection);
    let queue_repository = QueueRepository::new(queue_connection);

    // FR-14: startup-idle retention. Runs on its own connection/thread so it
    // never blocks the setup path; prunes tombstones older than 30 days, then
    // vacuums. There is no pg_cron in this repo, so desktop is the executor for
    // both the local SQLite store (here) and the documented Supabase function.
    let retention_db_path = db_path.clone();
    let log_prune_dir = app_data_dir.clone();
    std::thread::spawn(move || {
        if let Ok(connection) = Connection::open(&retention_db_path) {
            // DISC-06: bound the TTL-based discover_cache table. Pruned before
            // the retention pass so its existing VACUUM reclaims the freed
            // pages and no second VACUUM is added. Best-effort, like FR-14.
            if let Ok(since_epoch) =
                std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)
            {
                let _ = nexo_desktop::db::discover_cache_prune(
                    &connection,
                    since_epoch.as_secs() as i64,
                );
            }
            let _ = nexo_desktop::retention::run_retention(
                &connection,
                nexo_desktop::retention::RETENTION_DAYS,
            );
        }
        // L1 observability: prune over-cap log files back to the 2-file /
        // 200 KB rotation caps. Rides this same FR-14 thread — no new thread.
        let _ = nexo_desktop::retention::prune_log_files(&log_prune_dir);
    });

    Ok(AppState::new(repository, queue_repository, app_data_dir, db_path))
}

/// Pure helper: first nexo://, nextpage:// or nextpage-desktop:// argument in argv.
fn extract_install_url(argv: &[String]) -> Option<String> {
    argv.iter().skip(1).find_map(|arg| {
        let lower = arg.to_ascii_lowercase();
        if lower.starts_with("nexo://")
            || lower.starts_with("nextpage://")
            || lower.starts_with("nextpage-desktop://")
        {
            Some(arg.clone())
        } else {
            None
        }
    })
}

/// Pure helper: host component of a scheme://host/... URL.
fn deep_link_host(url: &str) -> String {
    let rest = match url.split_once("://") {
        Some((_, rest)) => rest,
        None => return String::new(),
    };
    rest.split(['/', '?']).next().unwrap_or_default().to_string()
}

/// Deep links forwarded to the open window: the frontend routes both hosts.
fn is_forwarded_deep_link_host(host: &str) -> bool {
    matches!(host, "install" | "collection")
}

#[cfg(test)]
mod deep_link_tests {
    use super::*;

    #[test]
    fn extract_install_url_finds_first_legacy_arg() {
        let argv = vec![
            "nexo-desktop.exe".to_string(),
            "nextpage://install?url=https://example.com/manifest.json".to_string(),
        ];
        assert_eq!(
            extract_install_url(&argv).as_deref(),
            Some("nextpage://install?url=https://example.com/manifest.json")
        );
    }

    #[test]
    fn extract_install_url_accepts_canonical_nexo_scheme() {
        let argv = vec![
            "app.exe".to_string(),
            "nexo://install?url=https://example.com/m.json".to_string(),
        ];
        assert_eq!(
            extract_install_url(&argv).as_deref(),
            Some("nexo://install?url=https://example.com/m.json")
        );
    }

    #[test]
    fn open_link_from_the_oauth_page_resolves_to_the_open_host() {
        let argv = vec!["app.exe".to_string(), "nexo://open".to_string()];
        let url = extract_install_url(&argv).expect("nexo:// argv is a deep link");
        assert_eq!(deep_link_host(&url), "open");
    }

    #[test]
    fn extract_install_url_accepts_legacy_scheme() {
        let argv = vec![
            "app.exe".to_string(),
            "nextpage-desktop://install?url=https://example.com/m.json".to_string(),
        ];
        assert!(extract_install_url(&argv).is_some());
    }

    #[test]
    fn extract_install_url_ignores_plain_args() {
        let argv = vec!["app.exe".to_string(), "--flag".to_string()];
        assert_eq!(extract_install_url(&argv), None);
    }

    #[test]
    fn install_and_collection_links_reach_the_open_window() {
        assert!(is_forwarded_deep_link_host(&deep_link_host(
            "nexo://collection?url=https://example.com/c.json"
        )));
        assert!(is_forwarded_deep_link_host(&deep_link_host("nexo://install?url=https://x")));
        assert!(!is_forwarded_deep_link_host(&deep_link_host("nexo://open")));
        assert!(!is_forwarded_deep_link_host(&deep_link_host("nexo://auth/callback")));
    }

    #[test]
    fn deep_link_host_parses_install_host() {
        assert_eq!(deep_link_host("nextpage://install?url=https://x"), "install");
        assert_eq!(deep_link_host("nextpage://auth/callback"), "auth");
        assert_eq!(deep_link_host("not a url"), "");
    }
}

fn main() {
    // Initialize Sentry BEFORE the Tauri Builder. Init failures are logged
    // and swallowed; the app boots regardless of Sentry availability.
    if sentry_init::init_or_log() {
        eprintln!("[nexo] Sentry initialized for desktop backend");
    } else {
        eprintln!("[nexo] Sentry disabled (no SENTRY_DSN or init failed)");
    }

    // T3: never let the app boot "clean" on a platform that cannot seal
    // secrets. The same decision drives the `protectSecret` rejection, so this
    // line and the per-call error can never disagree.
    match commands::secrets::startup_diagnostic() {
        Some(diagnostic) => eprintln!("[nexo] SECRETS UNAVAILABLE: {diagnostic}"),
        None => eprintln!("[nexo] secret protection: available"),
    }

    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, argv, _cwd| {
            // sdd/addon-deeplink-v1: warm-start forwarding. Must be the FIRST
            // plugin (Tauri docs). Scan argv for a deep-link URL; install and
            // collection URLs are emitted, everything else is logged for QA.
            if let Some(url) = extract_install_url(&argv) {
                match deep_link_host(&url).as_str() {
                    host if is_forwarded_deep_link_host(host) => {
                        use tauri::Emitter;
                        let _ = app.emit("deep-link-install", url);
                    }
                    // `nexo://open`: the OAuth page's "Open NEXO" hand-back.
                    // Bringing the window forward (below) is the whole job.
                    "open" => {}
                    _ => eprintln!("[nexo] unhandled deep-link argv: {argv:?}"),
                }
            } else if argv.iter().skip(1).any(|arg| arg.contains("://")) {
                eprintln!("[nexo] unhandled deep-link argv: {argv:?}");
            }
            if let Some(window) = app.get_webview_window("main") {
                // A minimised or hidden window ignores focus alone.
                let _ = window.unminimize();
                let _ = window.show();
                let _ = window.set_focus();
            }
        }))
        .plugin(tauri_plugin_deep_link::init())
        .plugin(tauri_plugin_oauth::init())
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_process::init())
        .plugin(tauri_plugin_os::init())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_fs::init())
        .plugin(tauri_plugin_notification::init())
        .on_menu_event(|app, event| {
            // Menu rows carry frontend command ids as their menu id (see
            // `menu.rs`). Forwarding the id verbatim keeps a single id registry:
            // the frontend dispatches it through the same path a keyboard
            // shortcut and a command-palette row use.
            use tauri::Emitter;
            let command = event.id().0.clone();
            if let Err(err) = app.emit(nexo_desktop::menu::MENU_EVENT, command) {
                eprintln!("[nexo] menu command dispatch failed: {err}");
            }
        })
        .on_window_event(|window, event| match event {
            tauri::WindowEvent::Focused(focused) => {
                nexo_desktop::memory::sync_window_power_state(window, *focused);
            }
            tauri::WindowEvent::Resized(_) => {
                let focused = window.is_focused().unwrap_or(false);
                nexo_desktop::memory::sync_window_power_state(window, focused);
            }
            _ => {}
        })
        .setup(|app| {
            let state = build_state(app.handle()).map_err(std::io::Error::other)?;
            app.manage(state);
            nexo_desktop::commands::restore_telemetry_consent(&app.state::<AppState>());

            // Native menu bar. Installing it here (not lazily) is what gives
            // macOS its application menu before the first paint.
            if let Err(err) = nexo_desktop::menu::install(app.handle()) {
                // A missing menu must not stop the app from starting: on Linux
                // without a global menu host the call can fail, and the webview
                // shortcuts still work.
                eprintln!("[nexo] native menu unavailable: {err}");
            }

            // Register the scheme(s) declared in `tauri.conf.json`. `nexo` is the
            // canonical NEXO scheme; the `nextpage*` schemes are legacy and are
            // retained for the transition window (already-issued auth callbacks
            // and shared addon links must keep resolving). `deep_link_host`
            // parses by host, so the handler is scheme-agnostic.
            #[cfg(desktop)]
            app.deep_link().register("nexo")?;
            #[cfg(desktop)]
            app.deep_link().register("nextpage-desktop")?;
            #[cfg(desktop)]
            app.deep_link().register("nextpage")?;

            // T11: reconcile registry transfers on startup and resume the
            // bounded poller if any NEXO-started transfer is still active.
            let startup_handle = app.handle().clone();
            tauri::async_runtime::spawn(async move {
                nexo_desktop::commands::reconcile_torrent_transfers_on_startup(startup_handle)
                    .await;
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            commands::listBooks,
            commands::upsertBook,
            commands::getSettings,
            commands::upsertSettings,
            commands::listNotifications,
            commands::saveNotification,
            commands::markNotificationRead,
            commands::markAllNotificationsRead,
            commands::clearNotifications,
            commands::pruneNotifications,
            commands::listLibraryBooks,
            commands::scanFolder,
            commands::getProgress,
            commands::saveProgress,
            commands::upsertProgress,
            commands::saveReadingSession,
            commands::getReadingStats,
            commands::getReadingActivity,
            commands::getReadingStatsForRange,
            commands::getReadingStreak,
            commands::listReadingSessionDays,
            commands::upsertRemoteReadingSessions,
            commands::upsertRemoteHighlights,
            commands::indexBookText,
            commands::searchBookText,
            commands::hasBookTextIndex,
            commands::importBook,
            commands::importWebArticle,
            commands::fetchRssFeed,
            commands::deleteBook,
            commands::saveAudiobookTracks,
            commands::getAudiobookTracks,
            commands::deleteAudiobookTracks,
            commands::link_audiobook_to_epub,
            commands::unlink_audiobook_epub,
            commands::get_linked_epub_for_audiobook,
            commands::get_linked_audiobook_for_epub,
            commands::downloadAudiobook,
            commands::downloadAudiobookChapter,
            commands::removeOfflineAudio,
            commands::deleteChapterDownload,
            commands::cancelAudiobookDownload,
            commands::list_transcription_models,
            commands::download_transcription_model,
            commands::cancel_transcription_model_download,
            commands::delete_transcription_model,
            commands::transcribe_audiobook_chapter,
            commands::cancel_audiobook_transcription,
            commands::save_audiobook_transcript,
            commands::get_transcription_runtime_status,
            commands::download_transcription_runtime,
            commands::cancel_transcription_runtime_download,
            commands::hideBookFromLibrary,
            commands::getFileBytes,
            commands::getFileSize,
            commands::readFileRange,
            commands::updateBookProgress,
            commands::fileExists,
            commands::saveBookFile,
            commands::findLibraryBookForDownload,
            commands::upsertBookCover,
            commands::extractEpubCover,
            commands::deleteBookCover,
            commands::listHighlights,
            commands::saveHighlight,
            commands::updateHighlight,
            commands::deleteHighlight,
            commands::listTags,
            commands::listTagsForHighlight,
            commands::createTag,
            commands::saveHighlightTags,
            commands::listDictionaryWords,
            commands::addDictionaryWord,
            commands::removeDictionaryWord,
            commands::updateDictionaryWord,
            commands::updateDictionaryEvidence,
            commands::searchDictionaryWords,
            commands::searchDictionaryImages,
            commands::exportDictionary,
            commands::importDictionary,
            commands::listBookmarks,
            commands::saveBookmark,
            commands::deleteBookmark,
            commands::createCollection,
            commands::deleteCollection,
            commands::listCollections,
            commands::addBookToCollection,
            commands::removeBookFromCollection,
            commands::getBookCollections,
            commands::updateCollection,
            commands::applyRemoteCollections,
            commands::listCollectionMemberships,
            commands::setBookRating,
            commands::setBookStatus,
            commands::setBookFavorite,
            commands::getBookUserState,
            commands::listStampedBookUserStates,
            commands::applyRemoteBookUserStates,
            commands::updateBookDescriptiveMetadata,
            commands::applyRemoteBookMetadata,
            commands::backfillBookDescriptiveMetadata,
            commands::setReadingStatus,
            commands::addSyncOutboxItem,
            commands::addCoalescedSyncOutboxItem,
            commands::listSyncOutboxReady,
            commands::countSyncOutboxPending,
            commands::markSyncOutboxFailed,
            commands::deleteSyncOutboxItem,
            commands::pruneSyncOutbox,
            commands::reportErrorEvent,
            commands::setTelemetryConsent,
            commands::logEvent,
            commands::logEvents,
            commands::open_devtools,
            commands::diagnose,
            commands::collectDiagnosticsBundle,
            commands::getLogs,
            commands::parse_epub,
            commands::get_epub_chapter,
            commands::get_epub_resource,
            commands::is_epub_cached,
            commands::clear_epub_cache,
            commands::index_epub_text,
            commands::openCbz,
            commands::getCbzPage,
            commands::closeCbz,
            commands::getStorageStats,
            commands::clearCache,
            commands::getPerBookSizes,
            commands::deleteBookData,
            commands::cleanupOrphans,
            commands::getDailyGoalMinutes,
            commands::saveDailyGoalMinutes,
            commands::getTodayMinutes,
            commands::fetchAddonResource,
            commands::listInstalledAddons,
            commands::upsertInstalledAddon,
            commands::setAddonEnabled,
            commands::reorderAddon,
            commands::setAddonPositions,
            commands::applyAddonManifestRefresh,
            commands::markAddonChecked,
            commands::recordAddonHealth,
            commands::applyRemoteAddon,
            commands::deleteInstalledAddon,
            commands::listAddonConsents,
            commands::setAddonConsent,
            commands::discoverCacheRead,
            commands::discoverCachePut,
            commands::downloadRemoteBook,
            commands::downloadCustomOpdsBook,
            commands::cancelRemoteDownload,
            commands::discardRemoteDownload,
            commands::protectSecret,
            commands::unprotectSecret,
            commands::secretProtectionAvailable,
            commands::fetchUpdateFeed,
            commands::fetchCatalogFeed,
            commands::fetchRemoteCover,
            commands::fetchCustomOpdsFeed,
            commands::translateSelection,
            commands::defineSelection,
            commands::getTranslationPreferences,
            commands::saveTranslationPreferences,
            commands::saveDefinitionLanguage,
            commands::getBookTranslationSource,
            commands::getBookTranslationSourceChoice,
            commands::saveBookTranslationSource,
            commands::listTranslationHistory,
            commands::clearTranslationHistory,
            commands::setActiveUser,
            commands::clearActiveUser,
            commands::getTorrentSettings,
            commands::saveTorrentSettings,
            commands::saveTorrentCredentials,
            commands::clearTorrentCredentials,
            commands::testTorrentConnection,
            commands::startTorrentTransfer,
            commands::getTorrentTransfers,
            commands::pollTorrentTransfers,
            commands::pauseTorrentTransfer,
            commands::resumeTorrentTransfer,
            commands::cancelTorrentTransfer,
            commands::removeTorrentTransferWithData,
            commands::retryTorrentTransfer,
            commands::getTorrentFiles,
            commands::selectTorrentFiles,
            commands::getTorrentDownloadDirSize,
            commands::stopAddonTorrentTransfers,
            commands::stopAllTorrentTransfers,
            commands::importFinishedTorrentTransfer,
            commands::getAddonHealth,
            commands::tts_list_voice_packs,
            commands::tts_download_voice_pack,
            commands::tts_cancel_voice_download,
            commands::tts_delete_voice_pack,
            commands::tts_get_storage_usage,
            commands::tts_runtime_status,
            commands::tts_ensure_runtime,
            commands::tts_synthesize_sentence
        ])
        .build(tauri::generate_context!())
        .expect("error while building tauri application")
        .run(|app_handle, event| {
            if matches!(event, tauri::RunEvent::Exit) {
                sentry_init::flush_on_exit();
                // T6: stop the embedded torrent engine on app exit so its listener
                // and session files are released; bounded and best effort.
                let state = app_handle.state::<AppState>();
                let _ = tauri::async_runtime::block_on(async {
                    tokio::time::timeout(
                        std::time::Duration::from_secs(3),
                        commands::shutdown_embedded_engine(&state),
                    )
                    .await
                });
            }
        });
}
