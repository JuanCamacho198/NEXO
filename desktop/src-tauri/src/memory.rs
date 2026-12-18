//! Platform memory and power management for the desktop shell.
//!
//! On Windows, WebView2 defaults to `COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL`
//! and never voluntarily trims its V8/Blink/GPU caches when the app sits in the
//! background. Switching the target level to `LOW` and enabling Windows
//! Efficiency Mode (EcoQoS) while the window is unfocused or minimized lets
//! WebView2 release idle caches without suspending active JS or downloads.

use std::sync::atomic::{AtomicBool, Ordering};
use tauri::{Manager, WebviewWindow};

static IS_LOW_POWER: AtomicBool = AtomicBool::new(false);

/// Pure decision helper: enter low-power/low-memory mode whenever the window is
/// minimized or has lost focus.
pub fn should_enter_low_power(focused: bool, minimized: bool) -> bool {
    minimized || !focused
}

/// Apply low-memory / Efficiency Mode state transitions for the main window.
/// Deduplicates transitions so resize drags do not spam Win32/COM calls.
pub fn sync_window_power_state(window: &tauri::Window, focused: bool) {
    let minimized = window.is_minimized().unwrap_or(false);
    let low_power = should_enter_low_power(focused, minimized);

    if IS_LOW_POWER.swap(low_power, Ordering::AcqRel) == low_power {
        return;
    }

    set_process_efficiency_mode(low_power);
    if let Some(webview_window) = window.app_handle().get_webview_window(window.label()) {
        set_webview_memory_low(&webview_window, low_power);
    }
}

#[cfg(target_os = "windows")]
fn set_webview_memory_low(window: &WebviewWindow, low: bool) {
    use webview2_com::Microsoft::Web::WebView2::Win32::{
        ICoreWebView2_19, COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW,
        COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL,
    };
    use windows::core::Interface;

    let _ = window.with_webview(move |webview| unsafe {
        let Ok(core) = webview.controller().CoreWebView2() else {
            return;
        };
        let Ok(core19) = core.cast::<ICoreWebView2_19>() else {
            return;
        };
        let level = if low {
            COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_LOW
        } else {
            COREWEBVIEW2_MEMORY_USAGE_TARGET_LEVEL_NORMAL
        };
        let _ = core19.SetMemoryUsageTargetLevel(level);
    });
}

#[cfg(not(target_os = "windows"))]
fn set_webview_memory_low(_window: &WebviewWindow, _low: bool) {}

#[cfg(target_os = "windows")]
fn set_process_efficiency_mode(enabled: bool) {
    use std::ffi::c_void;
    use windows::Win32::System::Threading::{
        GetCurrentProcess, ProcessPowerThrottling, SetProcessInformation,
        PROCESS_POWER_THROTTLING_CURRENT_VERSION, PROCESS_POWER_THROTTLING_EXECUTION_SPEED,
        PROCESS_POWER_THROTTLING_STATE,
    };

    let state = PROCESS_POWER_THROTTLING_STATE {
        Version: PROCESS_POWER_THROTTLING_CURRENT_VERSION,
        ControlMask: PROCESS_POWER_THROTTLING_EXECUTION_SPEED,
        StateMask: if enabled { PROCESS_POWER_THROTTLING_EXECUTION_SPEED } else { 0 },
    };

    unsafe {
        let _ = SetProcessInformation(
            GetCurrentProcess(),
            ProcessPowerThrottling,
            (&state as *const PROCESS_POWER_THROTTLING_STATE).cast::<c_void>(),
            std::mem::size_of::<PROCESS_POWER_THROTTLING_STATE>() as u32,
        );
    }
}

#[cfg(not(target_os = "windows"))]
fn set_process_efficiency_mode(_enabled: bool) {}

#[cfg(test)]
mod tests {
    use super::should_enter_low_power;

    #[test]
    fn active_focused_window_stays_in_normal_mode() {
        assert!(!should_enter_low_power(true, false));
    }

    #[test]
    fn unfocused_window_enters_low_power_mode() {
        assert!(should_enter_low_power(false, false));
    }

    #[test]
    fn minimized_window_always_enters_low_power_mode() {
        assert!(should_enter_low_power(true, true));
        assert!(should_enter_low_power(false, true));
    }
}
