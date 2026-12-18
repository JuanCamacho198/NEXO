//! Sentry initialization for the Tauri backend.
//!
//! Init is defensive: failure MUST NOT prevent the app from booting.
//! Gated by the DSN (`SENTRY_DSN` at runtime, else baked in at compile time) —
//! if absent, init is a silent no-op.
//!
//! The global [`SENTRY_GUARD`] is kept alive for the program's lifetime and
//! dropped at process exit. Panics on any thread are captured by the
//! `PanicIntegration` that ships in our default integrations (the
//! `sentry` crate's `panic` feature pulls it in).

use std::sync::atomic::{AtomicU8, Ordering};
use std::sync::OnceLock;
use std::time::Duration;

use crate::logger::Logger;

const CONSENT_UNSET: u8 = 0;
const CONSENT_GRANTED: u8 = 1;
const CONSENT_DENIED: u8 = 2;

/// Telemetry consent, as last reported by the frontend (or restored from the
/// settings store at startup). Starts unset and stays closed until a value is
/// recorded, so nothing leaves the device before the user's choice is known.
static CONSENT: AtomicU8 = AtomicU8::new(CONSENT_UNSET);

/// How long the exit flush may block the process.
const EXIT_FLUSH_TIMEOUT: Duration = Duration::from_secs(2);

pub fn set_consent(granted: bool) {
    CONSENT.store(if granted { CONSENT_GRANTED } else { CONSENT_DENIED }, Ordering::SeqCst);
}

fn consent_granted() -> bool {
    CONSENT.load(Ordering::SeqCst) == CONSENT_GRANTED
}

fn configured_dsn() -> Option<String> {
    std::env::var("SENTRY_DSN")
        .ok()
        .filter(|v| !v.is_empty())
        .or_else(|| option_env!("SENTRY_DSN").filter(|v| !v.is_empty()).map(str::to_string))
}

fn default_environment() -> &'static str {
    if cfg!(debug_assertions) {
        "development"
    } else {
        "production"
    }
}

fn redact_opt(value: &mut Option<String>) {
    if let Some(text) = value.as_mut() {
        *text = Logger::redact_text(text);
    }
}

fn file_name_only(path: &str) -> String {
    path.rsplit(['/', '\\']).next().unwrap_or(path).to_string()
}

/// Loaded-image paths embed the OS user name (`C:\Users\<name>\...`). Sentry
/// matches symbols by debug id, so the file name alone is enough.
fn strip_image_paths(meta: &mut sentry::protocol::DebugMeta) {
    use sentry::protocol::DebugImage;
    for image in meta.images.iter_mut() {
        match image {
            DebugImage::Apple(img) => img.name = file_name_only(&img.name),
            DebugImage::Symbolic(img) => {
                img.name = file_name_only(&img.name);
                img.debug_file = img.debug_file.as_deref().map(file_name_only);
            }
            DebugImage::Wasm(img) => {
                img.name = file_name_only(&img.name);
                img.debug_file = img.debug_file.as_deref().map(file_name_only);
            }
            _ => {}
        }
    }
}

/// Single egress gate: drops the event unless consent was granted, otherwise
/// scrubs every free-text field before it can leave the device.
fn scrub_event(
    mut event: sentry::protocol::Event<'static>,
    consent: bool,
) -> Option<sentry::protocol::Event<'static>> {
    if !consent {
        return None;
    }

    redact_opt(&mut event.message);
    if let Some(entry) = event.logentry.as_mut() {
        entry.message = Logger::redact_text(&entry.message);
    }
    for exception in event.exception.values.iter_mut() {
        redact_opt(&mut exception.value);
    }
    for breadcrumb in event.breadcrumbs.values.iter_mut() {
        redact_opt(&mut breadcrumb.message);
        let mut data = serde_json::Value::Object(
            std::mem::take(&mut breadcrumb.data).into_iter().collect::<serde_json::Map<_, _>>(),
        );
        Logger::redact_json_value(&mut data);
        if let serde_json::Value::Object(map) = data {
            breadcrumb.data = map.into_iter().collect();
        }
    }

    // `event.extra` is a `BTreeMap<String, Value>`; lift it into a
    // `Value::Object` for the scrubber, then drop back into the map.
    let mut as_value = serde_json::Value::Object(
        std::mem::take(&mut event.extra)
            .into_iter()
            .collect::<serde_json::Map<String, serde_json::Value>>(),
    );
    Logger::redact_json_value(&mut as_value);
    if let serde_json::Value::Object(map) = as_value {
        event.extra = map.into_iter().collect();
    }
    strip_image_paths(event.debug_meta.to_mut());
    Some(event)
}

/// Global guard — dropped at process exit. `None` when Sentry is disabled
/// (no DSN provided or init failed).
static SENTRY_GUARD: OnceLock<Option<sentry::ClientInitGuard>> = OnceLock::new();

/// Sentry release prefix — MUST match the Sentry project slug (`nexo-desktop`).
///
/// The composed release is `"<prefix>@<CARGO_PKG_VERSION>+<sha12>"`, the same
/// shape the Android and web builds emit for the same commit (spec C1).
const SENTRY_RELEASE_PREFIX: &str = "nexo-desktop";

/// Build a [`sentry::ClientOptions`] from the DSN.
///
/// Returns `None` when no DSN is configured — callers treat that as a
/// deliberate opt-out and skip initialization entirely.
fn build_options() -> Option<sentry::ClientOptions> {
    let dsn = configured_dsn()?;
    // Release scheme per spec C1: `nexo-desktop@<semver>+<sha12>`.
    // `NEXO_GIT_SHA` is emitted by `build.rs` from `git rev-parse --short=12 HEAD`,
    // falling back to `unknown` when git is unavailable. Identical suffix to the
    // TS web build for the same commit — see `sdd/sentry-observability-v2/design`.
    let release =
        format!("{}@{}+{}", SENTRY_RELEASE_PREFIX, env!("CARGO_PKG_VERSION"), env!("NEXO_GIT_SHA"));
    let environment = std::env::var("SENTRY_ENVIRONMENT")
        .ok()
        .filter(|v| !v.is_empty())
        .unwrap_or_else(|| default_environment().to_string());

    Some(
        sentry::ClientOptions::new()
            .dsn(dsn.as_str())
            .release(release)
            .environment(environment)
            .traces_sample_rate(0.0)
            .before_send(|event| scrub_event(event, consent_granted())),
    )
}

/// Initialize Sentry. Safe to call multiple times (subsequent calls no-op).
///
/// Returns `true` if init produced a live client. The app MUST keep booting
/// even when this returns `false` — the function is the panic hook's safety
/// net, not a precondition for app start.
pub fn init_or_log() -> bool {
    let opts = match build_options() {
        Some(o) => o,
        None => {
            // No DSN — deliberate opt-out. Stay silent; no log spam.
            return false;
        }
    };

    // Panic-safe: a broken Sentry init MUST NOT prevent the app from booting.
    // `sentry::init` returns a `ClientInitGuard` directly in 0.49 — no Result.
    // `ClientOptions` contains trait objects + `Arc`s which are not `UnwindSafe`
    // by default, so we wrap with `AssertUnwindSafe`. Init is bounded and
    // synchronous; this is the documented pattern for sentry-rust init safety.
    let guard = match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| sentry::init(opts)))
    {
        Ok(g) => g,
        Err(_) => {
            eprintln!("[sentry] init panicked — continuing without Sentry");
            let _ = SENTRY_GUARD.set(None);
            return false;
        }
    };

    let _ = SENTRY_GUARD.set(Some(guard));
    true
}

/// Flush pending events with a bounded wait. The static guard never drops, so
/// this is what delivers a last event on normal app exit.
pub fn flush_on_exit() {
    if let Some(client) = sentry::Hub::current().client() {
        client.close(Some(EXIT_FLUSH_TIMEOUT));
    }
}

/// Returns `true` if Sentry was successfully initialized.
pub fn is_enabled() -> bool {
    matches!(SENTRY_GUARD.get(), Some(Some(_)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    // Serialize env-var touching tests so they don't clobber each other when
    // cargo runs them in parallel. `std::env::set_var` / `remove_var` are
    // documented as not thread-safe — race conditions produce flaky failures.
    static ENV_LOCK: Mutex<()> = Mutex::new(());

    #[test]
    fn build_options_returns_none_without_dsn() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        // SAFETY: env access is serialized via `ENV_LOCK`.
        unsafe {
            std::env::remove_var("SENTRY_DSN");
        }
        assert!(build_options().is_none());
    }

    #[test]
    fn build_options_returns_some_with_dsn() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        // SAFETY: see above.
        unsafe {
            std::env::set_var("SENTRY_DSN", "https://public@example.com/1");
        }
        let opts = build_options();
        unsafe {
            std::env::remove_var("SENTRY_DSN");
        }
        assert!(opts.is_some());
    }

    #[test]
    fn init_or_log_is_safe_without_dsn() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        unsafe {
            std::env::remove_var("SENTRY_DSN");
        }
        // First call returns false (no DSN). State stays None — subsequent
        // calls don't re-init because the OnceLock is already populated.
        assert!(!init_or_log());
        assert!(!is_enabled());
    }

    #[test]
    fn build_options_returns_none_when_dsn_is_empty() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        unsafe {
            std::env::set_var("SENTRY_DSN", "");
        }
        let opts = build_options();
        unsafe {
            std::env::remove_var("SENTRY_DSN");
        }
        assert!(opts.is_none(), "empty DSN MUST be treated as opt-out");
    }

    /// Spec C1 — cross-platform release format `<prefix>@<semver>+<sha12>`,
    /// where the prefix is [`SENTRY_RELEASE_PREFIX`] (`nexo-desktop`) and MUST
    /// match the Sentry project slug.
    /// The sha segment MUST be exactly 12 chars or the literal `unknown` fallback.
    /// Validates against the env var emitted by `build.rs`.
    #[test]
    fn release_format_matches_spec_c1() {
        let sha = env!("NEXO_GIT_SHA");
        let version = env!("CARGO_PKG_VERSION");
        let expected = format!("{}@{}+{}", SENTRY_RELEASE_PREFIX, version, sha);

        assert!(
            sha == "unknown" || sha.len() == 12,
            "NEXO_GIT_SHA must be `unknown` fallback or exactly 12 chars, got {:?}",
            sha
        );
        assert!(
            sha.chars().all(|c| c.is_ascii_hexdigit() || sha == "unknown"),
            "NEXO_GIT_SHA must be lowercase hex (or `unknown`), got {:?}",
            sha
        );
        assert!(
            expected.starts_with(&format!("{}@{}+", SENTRY_RELEASE_PREFIX, version)),
            "release `{}` must start with `{}@<version>+`",
            expected,
            SENTRY_RELEASE_PREFIX
        );
    }

    /// Defensive: `build_options` MUST produce a release string of the same shape
    /// when a DSN is present — proves the format is wired end-to-end (sha env var
    /// → release string) without needing to actually initialize the SDK.
    #[test]
    fn build_options_release_matches_spec_c1() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        unsafe {
            std::env::set_var("SENTRY_DSN", "https://public@example.com/1");
        }
        let opts = build_options().expect("DSN set → opts present");
        unsafe {
            std::env::remove_var("SENTRY_DSN");
        }

        let release = opts.release.expect("release always set");
        let version = env!("CARGO_PKG_VERSION");
        let sha = env!("NEXO_GIT_SHA");

        assert_eq!(release, format!("{}@{}+{}", SENTRY_RELEASE_PREFIX, version, sha));
    }

    /// Regression: with default features off, no HTTP transport was compiled
    /// in and a configured DSN could not produce a working client. A valid
    /// dummy DSN on an unroutable host must init without panicking and yield a
    /// client that has a transport.
    #[test]
    fn init_with_dummy_dsn_builds_client_with_transport() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        unsafe {
            std::env::set_var("SENTRY_DSN", "https://public@localhost.invalid/1");
        }
        let opts = build_options().expect("DSN set → opts present");
        unsafe {
            std::env::remove_var("SENTRY_DSN");
        }

        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| sentry::init(opts)));
        let guard = result.expect("sentry::init must not panic with a valid DSN");
        assert!(guard.is_enabled(), "client must be enabled: DSN set and transport present");
        guard.close(Some(Duration::from_millis(200)));
    }

    #[test]
    fn default_environment_follows_build_profile() {
        let expected = if cfg!(debug_assertions) { "development" } else { "production" };
        assert_eq!(default_environment(), expected);
    }

    #[test]
    fn consent_fails_closed_then_follows_the_flag() {
        let _guard = ENV_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        CONSENT.store(CONSENT_UNSET, Ordering::SeqCst);
        assert!(!consent_granted(), "unset consent must not send");
        set_consent(true);
        assert!(consent_granted());
        set_consent(false);
        assert!(!consent_granted(), "turning the switch off applies immediately");
        CONSENT.store(CONSENT_UNSET, Ordering::SeqCst);
    }

    fn sample_event() -> sentry::protocol::Event<'static> {
        let mut event = sentry::protocol::Event::new();
        event.message = Some("open failed C:\\Users\\jane\\Books\\a.epub token:abc123".to_string());
        event.exception.values.push(sentry::protocol::Exception {
            ty: "IoError".to_string(),
            value: Some("cannot read /home/jane/library/b.epub".to_string()),
            ..Default::default()
        });
        let mut crumb = sentry::protocol::Breadcrumb {
            message: Some("opened C:\\Users\\jane\\Books\\c.epub".to_string()),
            ..Default::default()
        };
        crumb.data.insert("path".to_string(), serde_json::json!("/home/jane/library/d.epub"));
        crumb.data.insert("apiToken".to_string(), serde_json::json!("secret-value"));
        event.breadcrumbs.values.push(crumb);
        event
    }

    #[test]
    fn scrub_event_drops_everything_without_consent() {
        assert!(scrub_event(sample_event(), false).is_none());
    }

    #[test]
    fn scrub_event_redacts_message_exception_and_breadcrumbs() {
        let event = scrub_event(sample_event(), true).expect("consent granted");
        let flat = serde_json::to_string(&event).expect("serializable");
        for leaked in ["jane", "abc123", "secret-value", "a.epub", "b.epub", "c.epub", "d.epub"] {
            assert!(!flat.contains(leaked), "`{leaked}` leaked: {flat}");
        }
        assert!(flat.contains("[REDACTED"));
    }

    #[test]
    fn scrub_event_keeps_debug_images_but_only_their_file_names() {
        use sentry::protocol::{Addr, DebugImage, SymbolicDebugImage};
        let mut event = sample_event();
        event.debug_meta.to_mut().images.push(DebugImage::Symbolic(SymbolicDebugImage {
            name: "C:\\Users\\jane\\AppData\\Local\\NEXO\\nexo-desktop.exe".to_string(),
            arch: None,
            image_addr: Addr(0x1000),
            image_size: 0x2000,
            image_vmaddr: Addr(0),
            id: Default::default(),
            code_id: None,
            debug_file: Some("C:\\build\\jane\\nexo_desktop.pdb".to_string()),
        }));
        let event = scrub_event(event, true).expect("consent granted");
        let images = &event.debug_meta.images;
        assert_eq!(images.len(), 1, "images must survive: Sentry needs them to symbolicate");
        match &images[0] {
            DebugImage::Symbolic(img) => {
                assert_eq!(img.name, "nexo-desktop.exe");
                assert_eq!(img.debug_file.as_deref(), Some("nexo_desktop.pdb"));
            }
            other => panic!("unexpected image kind: {other:?}"),
        }
    }
}
