pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "NexoAndroid"
include(":app")
// SDD modularization M1/M2: pure-JVM core modules extracted from :app. Packages
// and file contents are unchanged; only the Gradle module boundary moved.
include(":core:model")
include(":core:domain")
// SDD M3: cross-cutting debug/telemetry instrumentation (com.nexo.debug). It is an
// Android library because it egresses through the Sentry Android SDK and reads
// android.util.Log. Both :app and :core:data depend on it; :core:domain does not.
include(":core:debug")
// SDD M3: data layer extracted from :app (com.nexo.data.*). An Android library
// because it uses Context, Room, OkHttp/Ktor, Supabase and Android file APIs.
// Direction: core:data -> core:domain -> core:model; core:data -> core:debug.
include(":core:data")
include(":core:ui")
// Shared test fixtures across the module graph (com.nexo.testutil). A plain
// Kotlin/JVM module so both the pure-JVM cores and the Android modules can add
// it as `testImplementation`. Nothing Android-bound may live here: :core:model,
// :core:domain and the features that skip :core:data cannot afford the
// dependency. See core/test/build.gradle.kts.
include(":core:test")
// SDD M4: first feature module. Depends on :core:* only and keeps the
// com.nexo.presentation.screen.settings package so :app imports stay unchanged.
include(":feature:settings")
// SDD M5: second feature module. Same dependency rule as :feature:settings —
// :core:* only, never :app — and the same package policy, so :app imports of
// com.nexo.presentation.feature.discover keep resolving.
include(":feature:discover")
// SDD M6: third feature module. Same rules as :feature:settings and :feature:discover —
// :core:* only, never :app — and the same package policy, so :app imports of
// com.nexo.presentation.feature.highlights keep resolving.
include(":feature:highlights")
// SDD android-stack-modernization S9: macrobenchmark test module. It is a
// self-instrumenting `com.android.test` module targeting `:app` (see
// benchmark/build.gradle.kts) and is NOT part of the normal build graph — every
// variant except `benchmark` is disabled.
include(":benchmark")
// SDD M6: third feature module. Same dependency rule as :feature:settings and
// :feature:discover -- :core:* only, never :app -- and the same package policy,
// so :app imports of com.nexo.presentation.feature.auth keep resolving. The
// three ViewModel-bound AuthScreen/RegisterScreen/ForgotScreen entry points stay
// in :app because AuthViewModel is a :app Hilt type.
include(":feature:auth")

// SDD M7: reader feature module. Same rules as the other feature modules --
// :core:* only, never :app -- and the same package policy, so :app imports of
// com.nexo.presentation.screen.readium, com.nexo.presentation.screen.reader and
// com.nexo.presentation.viewmodel.reader keep resolving.
//
// This is the product core: the Readium bridges, the selection/tap-zone
// plumbing, the reader state holders and managers, the reader settings
// sections, and the screen-level hosts. ReaderViewModel stays in :app (it needs
// com.nexo.R) and so do the screen entry points that bind it.
include(":feature:reader")

// SDD M8: book-detail feature module. Same rules as the other feature modules --
// :core:* only, never :app -- and the same package policy, so :app imports of
// com.nexo.presentation.feature.bookdetail and
// com.nexo.presentation.viewmodel.BookDetailViewModel keep resolving.
//
// This is the last Android feature extraction. Unlike the reader, the ViewModel
// cluster moves with the screens: BookDetailViewModel depends on :core:* alone
// (LibraryRepository, ActiveUserProvider) and carries a plain
// ViewModelProvider.Factory, so no :app Hilt type blocks it.
//
// `editmetadata` and `library` were evaluated and deliberately left in :app.
// See feature/bookdetail/build.gradle.kts for the measurement.
include(":feature:bookdetail")

// NEXO ASR Plugin APK (Phase 1): AIDL IPC contract shared between :app and
// :asr-plugin, plus the standalone arm64-v8a ASR plugin APK backed by sherpa-onnx.
include(":core:asr-contract")
include(":asr-plugin")
