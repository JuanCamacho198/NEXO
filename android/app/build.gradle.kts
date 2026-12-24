import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("io.gitlab.arturbosch.detekt")

    // Sentry Android Gradle Plugin (declared in the root build.gradle.kts;
    // applied here so it participates in the app module's variant graph
    // and can upload R8 mapping artifacts for release builds).
    id("io.sentry.android.gradle")

    // SDD android-tooling-hygiene WS2a slice 4: Hilt foundation (catalog alias;
    // declared in the root build file, applied here).
    alias(libs.plugins.hilt)

    // SDD android-tooling-hygiene WS5 slice 7: Spotless formatting gate
    // (catalog alias; declared in the root build file, applied here).
    // SDD android-tooling-hygiene WS5 slice 7: ktlint over **/*.kt + **/*.kts.
    // The contract itself lives in build-logic (`nexo.kotlin.formatting`) so
    // :app and the extracted modules cannot drift; this module just opts in.
    id("nexo.kotlin.formatting")

    // SDD android-tooling-hygiene WS4 slice 9: Kover report-only coverage
    // (catalog alias; declared in the root build file, applied here).
    alias(libs.plugins.kover)

    // SDD android-stack-modernization S11: Baseline Profile CONSUMER plugin. This is what
    // makes the shipped profile REGENERABLE instead of hand-maintained: it wires
    // `:app:generateReleaseBaselineProfile` to the :benchmark module's
    // BaselineProfileGenerator and feeds the collected profile back into this module's
    // shipped artifact (see the `baselineProfile { }` block below).
    alias(libs.plugins.androidx.baselineprofile)
}

// Room codegen moved to :core:data with AppDatabase. :app keeps the Room
// runtime and the KSP processor for Hilt, but owns no @Entity, so it exports
// no schema.

// SDD android-tooling-hygiene WS5 slice 7: the ktlint contract (`spotless { kotlin
// { ktlint() } }` over **/*.kt + **/*.kts) is defined ONCE in build-logic as
// `nexo.kotlin.formatting` and applied in the plugins block above. detekt stays
// analysis-authoritative — see android/.editorconfig (ktlint no-wildcard-imports
// defers to detekt's WildcardImport excludeImports) and never enable detekt's
// formatting set.

// SDD android-tooling-hygiene WS4 slice 9: Kover report-only coverage bound
// to the debug variant (`testDebugUnitTest`) ONLY — androidTest is separate
// and must NOT be required. Since Kover 0.8 the aggregate `koverXmlReport`
// / `koverHtmlReport` tasks run tests for ALL variants, so the debug-only
// reports live in `variant("debug")` (`:app:koverXmlReportDebug` +
// `:app:koverHtmlReportDebug`). `onCheck = false` keeps `check` green
// without a report run; NO `verify` block — report-only, the coverage bound
// is explicitly deferred to a later decision. Config-cache compatible.
kover {
    reports {
        variant("debug") {
            xml {
                onCheck = false
            }
            html {
                onCheck = false
            }
        }
    }
}

val localProperties =
    Properties().apply {
        val file = rootProject.file("local.properties")
        if (file.exists()) {
            file.inputStream().use { load(it) }
        }
    }

val releaseMinifyEnabled =
    providers
        .gradleProperty("releaseMinify")
        .map { value ->
            when (value.trim().lowercase()) {
                "true" -> true
                "false" -> false
                else -> throw GradleException("Invalid -PreleaseMinify value '$value'. Use true or false.")
            }
        }.orElse(true)
        .get()

fun String.escapeForBuildConfig(): String = replace("\\", "\\\\").replace("\"", "\\\"")

// Single source of truth for the Android Sentry identity. The organisation is the
// console-side `nexo-app` slug and the project is `nexo-android`; neither can be
// renamed from this repository. `sentryProject` feeds both `sentry.projectName` and
// the `BuildConfig.SENTRY_RELEASE_PREFIX` that composes the cross-platform release
// `nexo-android@<VERSION_NAME>+<sha12>` (consumed by NexoApplication and
// ReleaseFormatTest), so the slug is written once and cannot drift between the
// plugin's uploaded project and the runtime release string.
val sentryProject = "nexo-android"

// Release signing (app-auto-update signing cutover, release 0.4.0). The release
// keystore never lives in the repo: the release workflow exports it as base64
// (ANDROID_KEYSTORE_BASE64 + ANDROID_KEYSTORE_PASSWORD / ANDROID_KEY_ALIAS /
// ANDROID_KEY_PASSWORD). When present it is decoded under build/ (gitignored)
// and the release build type signs with it; when absent (local dev) release
// keeps debug signing so it stays installable with no secrets.
val releaseKeystoreBase64 = System.getenv("ANDROID_KEYSTORE_BASE64") ?: ""
val useReleaseSigning = releaseKeystoreBase64.isNotEmpty()

android {
    namespace = "com.nexo"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nexo"
        minSdk = 26
        targetSdk = 36
        val appVersionName = "0.8.3" // x-release-please-version
        versionName = appVersionName
        // versionCode is derived from versionName so a release never has to bump it by
        // hand (and can never forget to): major*10000 + minor*100 + patch stays monotonic
        // across every normal bump (each patch adds 1, each minor adds 100).
        versionCode =
            appVersionName.split('.').let { (major, minor, patch) ->
                major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt()
            }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        val googleOAuthClientId = (localProperties.getProperty("google.oauth.client.id") ?: "").escapeForBuildConfig()
        buildConfigField("String", "GOOGLE_OAUTH_CLIENT_ID", "\"$googleOAuthClientId\"")

        // Android OAuth client ID for the Drive authorization-code + PKCE flow.
        // Public client identifier (it ships inside the APK). Configured in
        // local.properties (google.oauth.android.client.id) like the web client.
        // OUT-OF-BAND STEP REQUIRED BY THE com.nexo RENAME: the Google Cloud
        // Console OAuth client is bound to the app's package name, so an existing
        // client registered for `com.nextpage` no longer authorizes this build.
        // Register/update an Android OAuth client for `com.nexo` with the
        // debug/release SHA-1 fingerprints and put its id in local.properties,
        // or Google sign-in and the Drive flow fail with DEVELOPER_ERROR.
        val googleOAuthAndroidClientId = (localProperties.getProperty("google.oauth.android.client.id") ?: "").escapeForBuildConfig()
        buildConfigField("String", "GOOGLE_OAUTH_ANDROID_CLIENT_ID", "\"$googleOAuthAndroidClientId\"")

        // Google Books API key (U2) — read from local.properties (gitignored).
        // When absent/blank the Google Books provider is omitted from the DI
        // list (fail-closed) and the app keeps working on Open Library +
        // Gutenberg. The real key has NOT been provided yet.
        val googleBooksKey = (localProperties.getProperty("GOOGLE_BOOKS_KEY") ?: "").escapeForBuildConfig()
        buildConfigField("String", "GOOGLE_BOOKS_KEY", "\"$googleBooksKey\"")

        // Drive OAuth redirect scheme injected into AndroidManifest.xml intent-filter.
        // Derived from the Android client ID (Google's reserved native-app pattern)
        // so the client ID literal never lives in the manifest or in Kotlin code.
        val driveRedirectScheme = "com.googleusercontent.apps.${googleOAuthAndroidClientId.removeSuffix(".apps.googleusercontent.com")}"
        manifestPlaceholders["driveRedirectScheme"] = driveRedirectScheme

        val supabaseUrl = (localProperties.getProperty("SUPABASE_URL") ?: "").escapeForBuildConfig()
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        val supabaseAnonKey = (localProperties.getProperty("SUPABASE_ANON_KEY") ?: "").escapeForBuildConfig()
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")

        // Release update-feed URL (SDD app-auto-update, Android slice).
        // Empty default = disabled (version-display-only, no check attempted).
        // Override per build with -PupdateFeedUrl=<url> or local.properties
        // (update.feed.url); mock/staging fixtures from PR 1 until signing lands.
        val updateFeedUrl =
            (
                providers.gradleProperty("updateFeedUrl").orNull
                    ?: localProperties.getProperty("update.feed.url")
                    ?: ""
            ).escapeForBuildConfig()
        buildConfigField("String", "UPDATE_FEED_URL", "\"$updateFeedUrl\"")

        // Sentry DSN — read from local.properties (gitignored). When empty,
        // SentryAndroid.init becomes a no-op (see NexoApplication.onCreate).
        // Sentry auth token is read at Gradle config time from env vars below;
        // it never enters BuildConfig because it must not be shipped in the APK.
        val sentryDsn = (localProperties.getProperty("SENTRY_DSN") ?: "").escapeForBuildConfig()
        buildConfigField("String", "SENTRY_DSN", "\"$sentryDsn\"")

        // Release prefix for the cross-platform Sentry release scheme, single-sourced
        // from the Gradle-level `sentryProject` above so the runtime string and the
        // plugin's uploaded project cannot drift. Consumers: NexoApplication (release
        // composition) and ReleaseFormatTest.
        buildConfigField("String", "SENTRY_RELEASE_PREFIX", "\"$sentryProject\"")

        // Git SHA (short=12) — injected at build time so every APK has a unique
        // fingerprint and matches the cross-platform release scheme from spec C1
        // (`<SENTRY_RELEASE_PREFIX>@<VERSION_NAME>+<sha12>`). Truncated to 12 chars if a
        // shallow clone returns a shorter SHA; falls back to `unknown` on git
        // failure so debug builds never block.
        val gitSha =
            providers
                .exec {
                    commandLine("git", "rev-parse", "--short=12", "HEAD")
                    workingDir = rootProject.projectDir
                }.standardOutput.asText
                .get()
                .trim()
                .take(12)
                .ifEmpty { "unknown" }

        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        val buildTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }

    signingConfigs {
        // `debug` is AGP-provided. `release` decodes the CI-provided base64
        // keystore at configuration time (only when the env var is present,
        // i.e. release CI — never locally). Passwords default to "" when the
        // env is absent; the config is unused in that case (see buildTypes).
        create("release") {
            if (useReleaseSigning) {
                val keystoreFile =
                    layout.buildDirectory
                        .file("signing/release.keystore")
                        .get()
                        .asFile
                keystoreFile.parentFile.mkdirs()
                keystoreFile.writeBytes(Base64.getDecoder().decode(releaseKeystoreBase64))
                storeFile = keystoreFile
            }
            storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: ""
            keyAlias = System.getenv("ANDROID_KEY_ALIAS") ?: ""
            keyPassword = System.getenv("ANDROID_KEY_PASSWORD") ?: ""
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = releaseMinifyEnabled
            isShrinkResources = releaseMinifyEnabled
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Release-keystore signed in CI (env present), debug-signed locally
            // so release builds stay installable without secrets.
            signingConfig =
                if (useReleaseSigning) {
                    signingConfigs.getByName("release")
                } else {
                    signingConfigs.getByName("debug")
                }
        }

        // SDD android-stack-modernization S9: the macrobenchmark target variant
        // consumed by `:benchmark` (targetProjectPath = ":app"). AGP pairs the
        // test module's build type with the app build type of the SAME name.
        // - isDebuggable = false: S8 established that AGP compiles NO ART profile
        //   for debuggable variants (zero assets/dexopt/*), and macrobenchmark
        //   measures with the shipped baseline profile — so the benchmarked app
        //   must be the non-debuggable shape.
        // - debug signing: the variant is never shipped; debug signing keeps it
        //   installable without a release keystore.
        // - matchingFallbacks: dependencies that only publish `release` resolve
        //   for this build type.
        // - minify stays OFF (a new build type defaults to isMinifyEnabled=false),
        //   so the benchmark variant does not need R8 mapping/Sentry-upload wiring.
        create("benchmark") {
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/DEPENDENCIES"
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    // SDD android-tooling-hygiene WS3 slice 8: lint baseline gate. The
    // baseline freezes the post-reformat findings (see lint-baseline.xml);
    // only NEW findings fail the gate. `verifyStringParity` stays the
    // translation-parity gate (no double-gate on MissingTranslation).
    lint {
        baseline = file("lint-baseline.xml")
        abortOnError = true
        // Suppressions that carry a written reason (currently only the third-party
        // SslUtils$1 TrustAll in google-http-client) live here, path-scoped, instead
        // of being accepted into the baseline. See android/lint.xml.
        lintConfig = rootProject.file("lint.xml")
    }

    // The migration tests live in :app but AppDatabase and its exported schemas
    // moved to :core:data with the module split. MigrationTestHelper resolves
    // schemas through InstrumentationRegistry assets, so :app has to expose that
    // module's schema directory as its own asset source.
    sourceSets {
        getByName("androidTest").assets.srcDirs(rootProject.file("core/data/schemas"))
    }

    tasks.withType(Test::class).configureEach {
        // Konsist parses the whole production source tree in-process. Give the
        // shared unit-test JVM headroom so the architecture rules and the
        // ~1100-test suite coexist without OOM (default Test heap is 512m).
        maxHeapSize = "2g"
    }
}

// SDD android-stack-modernization S11: make the Kotlin source directories explicit BEFORE
// the `androidx.baselineprofile` consumer plugin copies them into its synthetic variants.
//
// On AGP >= 8.5 this module's `main`/`release` Kotlin source sets hold their default
// directories as ONE unresolved PROVIDER until AGP resolves it late in evaluation — read
// early, that entry literally renders as `provider(?)`. The baselineprofile plugin mirrors
// each non-debuggable build type into the synthetic `nonMinifiedRelease` / `benchmarkRelease`
// variants during `onFinalizeDsl` by copying `AndroidSourceDirectorySet.directories`
// verbatim, i.e. BEFORE that resolution, so the destination inherits the raw provider and
// AGP resolves it against the project dir as `<projectDir>/provider(?)`. `?` is illegal in a
// Windows path, so KSP's source-directory filter throws while configuring
// `:app:kspNonMinifiedReleaseKotlin` — a dependency of `:app:generateReleaseBaselineProfile`
// — and the whole S11 generation route fails to configure before any task runs.
//
// Replacing the provider with the two directories it expands to (`src/<sourceSet>/kotlin`
// and `src/<sourceSet>/java`, confirmed identical to the post-resolution value) makes the
// copy carry plain strings, so the synthetic variants configure with the real directories.
// `src/<sourceSet>/kotlin` does not exist in this module; all Kotlin lives under
// `src/<sourceSet>/java`. Behaviour is unchanged on Linux, where `?` is a legal filename
// character and the bogus directory was silently inert — which is why this only ever bit
// local Windows runs.
listOf("main", "release").forEach { sourceSetName ->
    android.sourceSets.findByName(sourceSetName)?.kotlin?.let { kotlinSourceSet ->
        kotlinSourceSet.directories.clear()
        kotlinSourceSet.directories.add("src/$sourceSetName/kotlin")
        kotlinSourceSet.directories.add("src/$sourceSetName/java")
    }
}

// Phones are ARM. Excluded per variant, not via `ndk.abiFilters` on the build type: that would
// be inherited by the nonMinifiedRelease/benchmarkRelease variants the baselineprofile plugin
// derives from release, which run on the x86_64 emulator.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.packaging.jniLibs.excludes
            .addAll("/lib/x86/**", "/lib/x86_64/**")
    }
}

// Sentry Android Gradle Plugin extension. Out-of-android block per plugin docs.
// - autoInstallation: enabled → plugin auto-adds the Sentry Android SDK + a
//   Sentry OkHttp interceptor to the application.
// - org: the console-side Sentry organisation slug, `nexo-app`. It is also a
//   deployed GitHub secret (`SENTRY_ORG`), so the environment is read first and
//   the literal is only the local/fallback value; either way it must stay
//   byte-identical to the console slug or mapping upload fails.
// - projectName: the Sentry project slug `nexo-android`, read from the
//   Gradle-level `sentryProject` above. Like the org it is a console-side
//   identifier that keeps its `nexo-` prefix and cannot be renamed from this
//   repository; single-sourcing it also feeds `BuildConfig.SENTRY_RELEASE_PREFIX`,
//   so the uploaded project and the runtime release string (`nexo-android@...`)
//   cannot diverge.
// - authToken: read ONLY from env vars. The auth token is NEVER committed;
//   users set SENTRY_AUTH_TOKEN locally (or in CI secrets). When unset,
//   release builds will fail `verifySentryMappingUpload` (see below) — this
//   is intentional: silent mapping-upload failures are not acceptable.
// - telemetry=false: do not phone home with build-tool analytics.
//
// `SENTRY_AUTH_TOKEN` MUST be set for release builds. Documented in the
// `verifySentryMappingUpload` task below.
sentry {
    autoInstallation {
        enabled.set(true)
    }
    val sentryAuthToken = System.getenv("SENTRY_AUTH_TOKEN") ?: ""
    org.set(System.getenv("SENTRY_ORG") ?: "nexo-app")
    projectName.set(sentryProject)
    authToken.set(sentryAuthToken)
    // SAGP has NO skip-on-missing-token path: with an empty token the upload
    // task still runs, the extracted sentry-cli rejects the call and the
    // release build fails (observed in a past release run). The only
    // supported knob is the upload switch itself, so gate it on the token:
    // CI (token present) uploads exactly as before; any token-less build
    // takes the plugin's dry-run path and exits 0.
    autoUploadProguardMapping.set(sentryAuthToken.isNotBlank())
    // Disable telemetry to avoid phoning home
    telemetry.set(false)
}

// SDD android-stack-modernization S11: Baseline Profile generation/consumption wiring.
//
// S8 moved the hand-written profile to the path AGP actually consumes
// (`app/src/main/baseline-prof.txt`) and proved consumption by differential APK
// inspection. S11 adds the missing half: the profile is now GENERATABLE from the real
// journeys instead of hand-maintained, because the consumer plugin maps
// `:app:generateReleaseBaselineProfile` onto the :benchmark module's
// BaselineProfileGenerator and merges the collected rules back into this module.
//
// Device-free by construction: collection needs a booted device/emulator, so it is wired
// to the dispatch-only `android-baseline-profile` CI job and never to a normal build.
// `automaticGenerationDuringBuild = false` is already the plugin default, but it is
// stated explicitly because flipping it would silently turn every release build into a
// device run — including `android-checks`, which has no device.
baselineProfile {
    automaticGenerationDuringBuild = false
    // The generator lives in the existing :benchmark module — the same module that owns
    // the S9 macrobenchmark journeys it mirrors (cold start, Library scroll, Discover
    // fling, Reader open).
    from(project(":benchmark"))
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
    val composeBom = platform(libs.compose.bom)

    // SDD modularization M1/M2: extracted pure-JVM core modules. `:core:domain`
    // re-exports `:core:model` (`api`), but the app declares both explicitly so its
    // own dependency set stays readable and independent of `api` propagation.
    implementation(project(":core:model"))
    implementation(project(":core:domain"))
    // SDD M3: debug/telemetry instrumentation (com.nexo.debug). Extracted so that
    // :core:data can log without depending on :app. The package is unchanged, so
    // no import in this module changed.
    implementation(project(":core:debug"))
    // SDD M3: data layer (com.nexo.data.*). Package names are unchanged, so every
    // existing import in this module resolves exactly as before.
    implementation(project(":core:data"))
    implementation(project(":core:ui"))
    // SDD M4: settings feature module. It keeps the
    // com.nexo.presentation.screen.settings package, so no import here changes.
    implementation(project(":feature:settings"))
    // SDD M5: discover feature module. Same package as before the split, so the
    // nav graph and the DiscoverViewModel keep importing it unchanged.
    implementation(project(":feature:discover"))
    implementation(project(":feature:highlights"))
    // SDD M6: auth feature module. Keeps the com.nexo.presentation.feature.auth
    // package, so AuthNavGraph and presentation/screen/AuthScreen keep importing
    // it unchanged. The ViewModel-bound entry points stay in this module.
    implementation(project(":feature:auth"))
    // SDD M7: reader feature module. Keeps the
    // com.nexo.presentation.screen.{readium,reader} and
    // com.nexo.presentation.viewmodel.reader packages, so no import here
    // changes. ReaderViewModel and the ViewModel-bound screen entry points
    // stay in this module.
    implementation(project(":feature:reader"))
    // SDD M8: book-detail feature module. Keeps the
    // com.nexo.presentation.feature.bookdetail and
    // com.nexo.presentation.viewmodel packages, so no import here changes.
    // BookDetailViewModel moves with it: it depends on :core:* alone.
    implementation(project(":feature:bookdetail"))

    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.splash)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.process)

    // Jetpack Media3 — offline audiobook playback (ExoPlayer + MediaSessionService).
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)

    implementation(libs.bundles.compose.ui)
    implementation(libs.compose.material.icons.extended)
    // Lottie for the Home streak widget (REQ-streak-widget-4). 6.6.6 verified
    // against Kotlin 1.9.24 (kotlin-stdlib 1.9.22 metadata); fallback 6.5.2.
    implementation(libs.lottie.compose)
    implementation(libs.coil)
    implementation(libs.coil.compose)
    // Coil 3 unbundles networking from `coil-core`; without this engine every
    // remote cover would silently blank (spec image-loading SC13.1).
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.webkit)

    implementation(libs.androidx.navigation.compose)
    androidTestImplementation(libs.androidx.navigation.testing)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.bundles.room)
    ksp(libs.room.compiler)
    // Bundled SQLite driver (SQLite compiled with FTS5). The platform SQLite has
    // no fts5 module, so MIGRATION_15_16 fails at open time on every real device;
    // this driver is set on the production and test Room builders.
    implementation(libs.androidx.sqlite.bundled)
    // SDD android-tooling-hygiene WS2a slice 4: Hilt compiler via KSP ALONGSIDE
    // (not replacing) the Room compiler — one processor addition per the
    // KSP-ordering rule; both processors must run on assemble.
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)
    // WorkManager (S6): scheduler-only outbox drain + androidx.hilt worker wiring.
    // androidx-hilt-compiler is a SEPARATE KSP processor from Dagger's hilt-compiler
    // above; both must run on assemble.
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    // Home-screen streak widget.
    implementation(libs.androidx.glance.appwidget)
    ksp(libs.androidx.hilt.compiler)
    androidTestImplementation(libs.room.testing)
    // Shared Android-free test fixtures (MainDispatcherRule, account fixtures).
    testImplementation(project(":core:test"))
    testImplementation(libs.room.testing)

    // Paging 3
    implementation(libs.paging.runtime)
    implementation(libs.paging.compose)

    // Google Drive REST API + Credential Manager
    implementation(libs.google.play.services.auth)
    implementation(libs.google.api.client.android)
    implementation(libs.google.api.services.drive)
    implementation(libs.google.http.client.gson)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.google.id)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // Ktor HTTP client (v3.x for supabase-kt compatibility)
    // CIO engine for the dedicated Discover catalog client (PR2: catalog-only,
    // keeps catalog traffic off the shared OkHttp stack used by Drive/Supabase).
    implementation(libs.bundles.ktor.client)

    // supabase-kt v3 — Supabase client for Android
    implementation(platform(libs.supabase.bom))
    implementation(libs.bundles.supabase)
    // kotlinx-datetime — supabase-kt 3.5+ uses its own unix serializer (no
    // InstantIso8601Serializer). Readium 3.2.0 requires 0.7+ (atStartOfDayIn).
    implementation(libs.kotlinx.datetime)

    // Security: encrypted storage (database encryption requires Kotlin 2.0+ upgrade)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.profileinstaller)

    // Readium Kotlin Toolkit (EPUB + PDF rendering)
    implementation(libs.readium.shared)
    implementation(libs.readium.streamer)
    implementation(libs.readium.navigator)
    implementation(libs.readium.adapter.pdfium) {
        exclude(group = "androidx.appcompat")
    }

    // Sentry Android SDK (8.54.0 — latest stable on Maven Central at PR 3
    // landing time). Pinned explicitly so transitive resolution cannot
    // surprise us. The Gradle plugin's autoInstallation also adds this
    // dependency; declaring it here makes the version visible to reviewers.
    implementation(libs.sentry.android)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    coreLibraryDesugaring(libs.desugar.jdk.libs)

    testImplementation(libs.bundles.testing)
    // Turbine — deterministic Flow/StateFlow emission assertions paired with
    // kotlinx-coroutines-test (test-only; never on a production classpath).
    testImplementation(libs.testing.turbine)
    // Konsist — executable architecture rules that run inside
    // :app:testDebugUnitTest (test-only; no CI gate change).
    testImplementation(libs.testing.konsist)
    testImplementation(libs.hilt.testing)
    kspTest(libs.hilt.compiler)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.testing.json)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.testing.robolectric)
    testImplementation(composeBom)
    androidTestImplementation(libs.androidx.test.junit.ext)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.compose.ui.test.junit4)
}

// ---------------------------------------------------------------------------
// Hardcoded user-facing strings gate.
//
// History: this task used to scan exactly one file (presentation/screen/
// AuthScreen.kt). That file is a thin delegate stub — the real UI lives in
// presentation/feature/auth/AuthScreen.kt — so the gate never actually looked
// at any user-facing text. It is now a repo-wide scan over presentation/ and
// debug/ with a frozen baseline (app/hardcoded-strings-baseline.txt), following
// the same convention as app/lint-baseline.xml: legacy findings are frozen and
// only NEW violations fail the build.
//
// The task name is kept because AGENTS.md and docs/ reference it.
// ---------------------------------------------------------------------------

// Scan scope: the UI layer plus the debug tooling that ships in debug builds,
// plus every extracted feature module's own sources. Without the feature roots
// this gate silently stops looking at any code that moved out of :app — the
// exact failure mode that made the original single-file scan check nothing.
// Feature paths are repository-relative (see `featureScanRootDir` below).
val hardcodedStringsScanRoots =
    listOf(
        "src/main/java/com/nexo/presentation",
        "src/main/java/com/nexo/debug",
    )

// Relative to the repository root, not this module.
val hardcodedStringsFeatureScanRoots =
    listOf(
        "feature/settings/src/main/java",
        "feature/discover/src/main/java",
        "feature/highlights/src/main/java",
        "feature/auth/src/main/java",
        "feature/reader/src/main/java",
        "feature/bookdetail/src/main/java",
    )

// Resolve paths at configuration time (java.io.File is configuration-cache
// safe). The scan logic and helpers live inside doLast on purpose: top-level
// script functions capture the script object and break the configuration cache.
val hardcodedStringsProjectDir = layout.projectDirectory.asFile
val hardcodedStringsBaselineFile = layout.projectDirectory.file("hardcoded-strings-baseline.txt")

tasks.register("verifyNoHardcodedStrings") {
    group = "verification"
    description = "Fails if NEW hardcoded user-facing strings appear under presentation/ or debug/"

    val projectDir = hardcodedStringsProjectDir
    val roots = hardcodedStringsScanRoots
    val featureRoots = hardcodedStringsFeatureScanRoots
    val rootDir = layout.projectDirectory.asFile.parentFile
    val baselineFile = hardcodedStringsBaselineFile.asFile

    doLast {
        // Detects a string literal passed as visible text. Five shapes are covered
        // because the old line-based single-file scan missed all of them:
        //   1. Text("...")          — inline first arg
        //   2. text = "..."         — named argument
        //   3. Text(\n "..."\n)     — literal on its own line (the old regex required
        //                             the quote on the same line as `Text(`)
        //   4. ShowSnackbar("...")  — message literal for the in-app snackbar
        //   5. ShowToast("...")     — message literal for the system toast
        // The event variants cover the `onEvent(UiEvent.ShowSnackbar("..."))` shape
        // through the same `ShowSnackbar\(\s*` prefix (the qualifier before it is
        // irrelevant to the match).
        // Applied to the WHOLE file (not per line) so shape 3 matches.
        // The literal body allows escaped quotes (`\"`) so a message that wraps
        // an interpolated value in quotes — `"\"$title\" deleted"` — is captured
        // whole instead of stopping at the first backslash.
        val textLiteralPattern =
            Regex(
                """(?:\bText\(\s*|\btext\s*=\s*|\bShowSnackbar\(\s*|\bShowToast\(\s*)"((?:\\.|[^"\\\n])*)"""",
            )

        // Not translatable prose: blank, symbol/punctuation-only, or a lone
        // interpolation of a value (e.g. "$streakDays") with no surrounding words.
        fun isNonProseLiteral(literal: String): Boolean {
            val value = literal.trim()
            if (value.isEmpty()) return true
            if (value.matches(Regex("""^\$\{[^}]*}$"""))) return true
            if (value.matches(Regex("""^\$[A-Za-z_][A-Za-z0-9_]*$"""))) return true
            // No run of 3+ letters -> symbols, digits, emoji or separators only.
            return !value.contains(Regex("""[A-Za-z]{3,}"""))
        }

        // Doc examples must not fail the build.
        fun stripKotlinComments(source: String): String =
            source
                .replace(Regex("""^\s*\*.*$""", RegexOption.MULTILINE), "")
                .replace(Regex("""//.*$""", RegexOption.MULTILINE), "")

        val findings = mutableListOf<Triple<String, Int, String>>()
        // Each root is paired with the directory its reported path is relative
        // to, so a feature finding reads `feature/bookdetail/...` while an :app
        // finding keeps its historical `src/main/java/...` form the baseline uses.
        val scannedBases =
            roots.map { projectDir.resolve(it) to projectDir } +
                featureRoots.map { rootDir.resolve(it) to rootDir }
        scannedBases.forEach { (base, relativeBase) ->
            if (!base.exists()) return@forEach
            base
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val relative = file.relativeTo(relativeBase).path.replace('\\', '/')
                    val source = stripKotlinComments(file.readText())
                    textLiteralPattern.findAll(source).forEach { match ->
                        val literal = match.groupValues[1]
                        if (!isNonProseLiteral(literal)) {
                            // 1-based line of the literal for a useful message.
                            val line = source.take(match.range.first).count { it == '\n' } + 1
                            findings += Triple(relative, line, literal)
                        }
                    }
                }
        }

        val baseline =
            if (!baselineFile.exists()) {
                emptyList()
            } else {
                baselineFile
                    .readLines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
            }

        fun isBaselined(
            relativePath: String,
            literal: String,
        ): Boolean =
            baseline.any { entry ->
                val separator = entry.indexOf(':')
                if (separator <= 0) return@any false
                entry.substring(0, separator) == relativePath &&
                    entry.substring(separator + 1) == literal
            }

        val newFindings = findings.filterNot { (path, _, literal) -> isBaselined(path, literal) }

        logger.lifecycle(
            "Hardcoded-string scan: ${findings.size} total, " +
                "${findings.size - newFindings.size} baselined, ${newFindings.size} new.",
        )

        if (newFindings.isNotEmpty()) {
            throw GradleException(
                buildString {
                    append("New hardcoded user-facing strings found (${newFindings.size}):\n")
                    newFindings.forEach { (path, line, literal) ->
                        append("  $path:$line  \"$literal\"\n")
                    }
                    append(
                        "\nMove the text to src/main/res/values/strings.xml and " +
                            "src/main/res/values-es/strings.xml, then reference it with " +
                            "stringResource(R.string.<name>).\n" +
                            "If this is deliberate legacy debt, regenerate the baseline with:\n" +
                            "  gradlew.bat updateHardcodedStringsBaseline\n",
                    )
                },
            )
        }
    }
}

// Kept as the public entry point referenced by AGENTS.md and docs/.
// It now delegates to the repo-wide check above.
tasks.register("verifyAuthScreenNoHardcodedStrings") {
    group = "verification"
    description = "Alias of verifyNoHardcodedStrings (kept for backwards compatibility)"
    dependsOn("verifyNoHardcodedStrings")
}

tasks.register("updateHardcodedStringsBaseline") {
    group = "verification"
    description = "Regenerates hardcoded-strings-baseline.txt from the current findings"

    val projectDir = hardcodedStringsProjectDir
    val roots = hardcodedStringsScanRoots
    val featureRoots = hardcodedStringsFeatureScanRoots
    val rootDir = layout.projectDirectory.asFile.parentFile
    val baselineFile = hardcodedStringsBaselineFile.asFile

    doLast {
        // Applied to the WHOLE file so a literal on the line after `Text(` matches.
        // Same five shapes and escaped-quote handling as `verifyNoHardcodedStrings`
        // — keep in sync.
        val textLiteralPattern =
            Regex(
                """(?:\bText\(\s*|\btext\s*=\s*|\bShowSnackbar\(\s*|\bShowToast\(\s*)"((?:\\.|[^"\\\n])*)"""",
            )

        fun isNonProseLiteral(literal: String): Boolean {
            val value = literal.trim()
            if (value.isEmpty()) return true
            if (value.matches(Regex("""^\$\{[^}]*}$"""))) return true
            if (value.matches(Regex("""^\$[A-Za-z_][A-Za-z0-9_]*$"""))) return true
            return !value.contains(Regex("""[A-Za-z]{3,}"""))
        }

        fun stripKotlinComments(source: String): String =
            source
                .replace(Regex("""^\s*\*.*$""", RegexOption.MULTILINE), "")
                .replace(Regex("""//.*$""", RegexOption.MULTILINE), "")

        val entries = mutableListOf<String>()
        val scannedBases =
            roots.map { projectDir.resolve(it) to projectDir } +
                featureRoots.map { rootDir.resolve(it) to rootDir }
        scannedBases.forEach { (base, relativeBase) ->
            if (!base.exists()) return@forEach
            base
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    val relative = file.relativeTo(relativeBase).path.replace('\\', '/')
                    val source = stripKotlinComments(file.readText())
                    textLiteralPattern.findAll(source).forEach { match ->
                        val literal = match.groupValues[1]
                        if (!isNonProseLiteral(literal)) {
                            entries += "$relative:$literal"
                        }
                    }
                }
        }

        val header =
            """
            # Baseline of pre-existing hardcoded user-facing string literals.
            #
            # Convention mirrors app/lint-baseline.xml: these findings are frozen legacy
            # debt so that verifyAuthScreenNoHardcodedStrings only fails on NEW violations.
            # Regenerate with:
            #   gradlew.bat updateHardcodedStringsBaseline
            # Do NOT hand-edit. Remove entries only by fixing the underlying string
            # (move it to res/values/strings.xml + res/values-es/strings.xml).
            #
            # Format: <relative-path>:<literal>
            """.trimIndent()

        val sorted = entries.distinct().sorted()
        baselineFile.writeText(header + "\n" + sorted.joinToString("\n") + "\n")
        logger.lifecycle("Wrote ${sorted.size} entries to hardcoded-strings-baseline.txt")
    }
}

tasks.register("verifyStringParity") {
    group = "verification"
    description = "Fails if a string/plurals/string-array resource is missing from either locale"

    // Resolve at configuration time; RegularFile is configuration-cache safe.
    val defaultStrings = layout.projectDirectory.file("src/main/res/values/strings.xml")
    val spanishStrings = layout.projectDirectory.file("src/main/res/values-es/strings.xml")

    // Extracted feature modules own their own string resources, so a parity
    // check scoped to :app alone would silently pass while checking nothing for
    // every key that moved out. Each module is verified independently: a key
    // must exist in both of THAT module's locale files. Paths are relative to
    // the repository root, matching `readerFeatureRoots` below.
    val rootDir = layout.projectDirectory.asFile.parentFile
    val featureStringModules =
        listOf(
            "feature/settings",
            "feature/discover",
            "feature/highlights",
            "feature/auth",
            "feature/reader",
            "feature/bookdetail",
        )
    val featureStringPairs =
        featureStringModules.map { module ->
            module to
                (
                    rootDir.resolve("$module/src/main/res/values/strings.xml") to
                        rootDir.resolve("$module/src/main/res/values-es/strings.xml")
                )
        }

    doLast {
        // Matches the declared resource name of <string>, <plurals> and
        // <string-array>. <item> children are intentionally excluded: their
        // names differ per locale inside a plural/array and are not resources.
        val namePattern = Regex("<(?:string|plurals|string-array)\\s+name=\"([^\"]+)\"")

        fun namesIn(
            file: java.io.File,
            label: String,
        ): Set<String> {
            if (!file.exists()) throw GradleException("$label not found: ${file.path}")
            return namePattern
                .findAll(file.readText())
                .map { it.groupValues[1] }
                .toSet()
        }

        val english = namesIn(defaultStrings.asFile, "values/strings.xml")
        val spanish = namesIn(spanishStrings.asFile, "values-es/strings.xml")

        val missingInSpanish = (english - spanish).sorted()
        val missingInEnglish = (spanish - english).sorted()

        if (missingInSpanish.isNotEmpty() || missingInEnglish.isNotEmpty()) {
            throw GradleException(
                buildString {
                    append("Locale string parity failed.\n")
                    if (missingInSpanish.isNotEmpty()) {
                        append("Missing from values-es/strings.xml (${missingInSpanish.size}):\n")
                        missingInSpanish.forEach { append("  - $it\n") }
                    }
                    if (missingInEnglish.isNotEmpty()) {
                        append("Missing from values/strings.xml (${missingInEnglish.size}):\n")
                        missingInEnglish.forEach { append("  - $it\n") }
                    }
                },
            )
        }

        // Same parity contract, per extracted feature module. A module with no
        // res/values directory simply owns no strings and is skipped; a module
        // that owns one locale file but not the other is a hard error.
        featureStringPairs.forEach { (module, pair) ->
            val (enFile, esFile) = pair
            if (!enFile.exists() && !esFile.exists()) return@forEach
            if (!enFile.exists() || !esFile.exists()) {
                throw GradleException(
                    "$module declares one locale file but not the other.\n" +
                        "  values:    ${enFile.path} (exists=${enFile.exists()})\n" +
                        "  values-es: ${esFile.path} (exists=${esFile.exists()})\n",
                )
            }
            val moduleEnglish = namesIn(enFile, "$module values/strings.xml")
            val moduleSpanish = namesIn(esFile, "$module values-es/strings.xml")
            val moduleMissingInSpanish = (moduleEnglish - moduleSpanish).sorted()
            val moduleMissingInEnglish = (moduleSpanish - moduleEnglish).sorted()
            if (moduleMissingInSpanish.isNotEmpty() || moduleMissingInEnglish.isNotEmpty()) {
                throw GradleException(
                    buildString {
                        append("Locale string parity failed in $module.\n")
                        if (moduleMissingInSpanish.isNotEmpty()) {
                            append("Missing from values-es/strings.xml (${moduleMissingInSpanish.size}):\n")
                            moduleMissingInSpanish.forEach { append("  - $it\n") }
                        }
                        if (moduleMissingInEnglish.isNotEmpty()) {
                            append("Missing from values/strings.xml (${moduleMissingInEnglish.size}):\n")
                            moduleMissingInEnglish.forEach { append("  - $it\n") }
                        }
                    },
                )
            }
            logger.lifecycle("verifyStringParity: $module OK (${moduleEnglish.size} keys).")
        }
    }
}

tasks.register("verifyNoReaderUiStateResidue") {
    group = "verification"
    description = "Fails if the deleted Reader uiState aggregate resurfaces (SDD reader-uiState-cleanup S7 gate)"

    // S7 deleted ReaderViewModel.uiState + the 5+1-way combine overlay +
    // mutableUiState + the 30 annotation delegates + the ReaderUiState type.
    // This gate fails the build if any of it resurfaces:
    //  - `ReaderUiState` (the deleted type) anywhere under app/src/main;
    //  - `.uiState` member access inside reader-owned sources (the six former
    //    consumers + the VM + holders). Other feature VMs legitimately expose
    //    their own `uiState` (auth, library, …), so the member-access scan is
    //    scoped to reader paths instead of an allowlist. Note:
    //    `presentation/debug/DebugPanel.kt` is intentionally NOT scanned — its
    //    reader half takes a `session: SessionUiState?` param (no member
    //    access possible) and its only `.uiState` read belongs to
    //    AuthViewModel.
    // SDD M7 moved the reader bridges, holders and managers into
    // :feature:reader, so the `.uiState` member scan has to follow them. The
    // reader-owned sources now live in two places:
    //  - the remaining :app reader surface (the ViewModel, the screen entry
    //    points that bind it, and DebugPanel's reader half);
    //  - feature/reader's own sources, scanned from the repository root.
    val readerRoots =
        listOf(
            "src/main/java/com/nexo/presentation/viewmodel/ReaderViewModel.kt",
            "src/main/java/com/nexo/presentation/screen/reader",
            "src/main/java/com/nexo/presentation/screen/ReaderScreen.kt",
            "src/main/java/com/nexo/presentation/screen/ReadiumPdfReaderContent.kt",
            "src/main/java/com/nexo/presentation/screen/ReadiumReaderContent.kt",
            "src/main/java/com/nexo/presentation/screen/ReaderChrome.kt",
            "src/main/java/com/nexo/debug/DebugPanel.kt",
        )
    // Paths are relative to the repository root, not this module.
    val readerFeatureRoots =
        listOf(
            "feature/reader/src/main/java/com/nexo/presentation/viewmodel/reader",
            "feature/reader/src/main/java/com/nexo/presentation/screen/reader",
            "feature/reader/src/main/java/com/nexo/presentation/screen/readium",
        )
    val typeBanPattern = Regex("\\bReaderUiState\\b")
    val memberPattern = Regex("\\.uiState\\b")

    // Resolve plain Files at configuration time (java.io.File is a supported
    // configuration-cache type; touching Project.layout inside doLast is not —
    // same pattern as verifyAuthScreenNoHardcodedStrings above).
    val projectDir = layout.projectDirectory.asFile
    val mainSrcDir = projectDir.resolve("src/main/java")
    val readerBases = readerRoots.map { projectDir.resolve(it) }
    val rootDir = projectDir.parentFile
    val readerFeatureBases = readerFeatureRoots.map { rootDir.resolve(it) }

    doLast {
        val violations = mutableListOf<String>()

        // 1. Global type ban: no ReaderUiState anywhere in main sources.
        mainSrcDir
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    if (typeBanPattern.containsMatchIn(line)) {
                        violations += "${file.relativeTo(projectDir)}:${index + 1}: ${line.trim()}"
                    }
                }
            }

        // 2. Scoped member ban: no `.uiState` access in reader-owned sources.
        //    Covers both the :app reader surface and the extracted
        //    :feature:reader sources.
        (readerBases + readerFeatureBases).forEach { base ->
            if (!base.exists()) return@forEach
            val files =
                if (base.isFile) {
                    listOf(base)
                } else {
                    base
                        .walkTopDown()
                        .filter { it.isFile && it.extension == "kt" }
                        .toList()
                }
            files.forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    if (memberPattern.containsMatchIn(line)) {
                        violations += "${file.relativeTo(projectDir)}:${index + 1}: ${line.trim()}"
                    }
                }
            }
        }

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Deleted Reader uiState aggregate resurfaced (SDD reader-uiState-cleanup S7 gate):\n" +
                    violations.joinToString("\n"),
            )
        }
        logger.lifecycle("verifyNoReaderUiStateResidue: no residue found")
    }
}

tasks.register("verifyLintBaselinePaths") {
    group = "verification"
    description = "Fails if a lint-baseline.xml entry points at a file that no longer exists"

    // The baseline is never regenerated by hand here, and nothing else notices when
    // a file it references moves. When one does, lint silently reports
    // "N entries were listed in the baseline file but not found in the project" and
    // the build stays green — that is exactly how it rotted through the module split.
    //
    // This gate reads every `file="..."` attribute in app/lint-baseline.xml and fails
    // when a SOURCE path does not resolve on disk. Path categories in the baseline:
    //
    //  - `src/...`                 — relative to this module. A missing one means the
    //                                file moved to another module or was deleted, and
    //                                the entry is dead weight. This is the check.
    //  - `$HOME/<abs>/...`         — lint's rendering of an absolute path (a repo-root
    //                                file such as gradle/libs.versions.toml, or another
    //                                module's sources). Resolved against the real home
    //                                dir; a missing one is also dead weight.
    //  - `$GRADLE_USER_HOME/...`   — a dependency jar in the Gradle cache. Checked
    //                                against that cache.
    //  - `build/...`               — generated intermediates (migrated lint-check jars
    //                                under lint-cache/). Deliberately NOT checked: they
    //                                are build output, wiped by `clean`, and their
    //                                presence says nothing about the source tree.
    //
    // Generated paths are counted and reported so the tolerance is visible rather than
    // silent.
    // Line-drift half: a path that exists can still have drifted to a line the file
    // no longer has (a resource block that shrank, a file that was rewritten). Lint
    // matches baselined issues on `id + file + line`, so those entries stop matching
    // and the issue resurfaces as new. Checking the line against the file's length is a
    // cheap, honest signal: it cannot detect drift INSIDE the file, but it catches
    // every entry pointing past the end, which is where a moved resource block lands.
    val baselineFile = layout.projectDirectory.file("lint-baseline.xml")
    val moduleDir = layout.projectDirectory.asFile
    val gradleUserHome = gradle.gradleUserHomeDir
    val userHome = System.getProperty("user.home")

    doLast {
        val file = baselineFile.asFile
        if (!file.exists()) throw GradleException("lint baseline not found: ${file.path}")

        val text = file.readText()
        val declarations = Regex("file=\"([^\"]+)\"").findAll(text).toList()
        if (declarations.isEmpty()) {
            throw GradleException("No file= attributes found in $file; the baseline format changed?")
        }

        // `<location>` may omit `file` for issues with no source location
        // (informational checks). Count <issue> blocks too so a format change that
        // makes every path vanish is caught rather than silently passing.
        val issueCount = Regex("<issue\\b").findAll(text).count()

        val missing = mutableListOf<String>()
        val drifted = mutableListOf<String>()
        var moduleChecked = 0
        var homeChecked = 0
        var cacheChecked = 0
        var generatedSkipped = 0

        declarations.forEach { match ->
            val raw = match.groupValues[1]
            val resolved =
                when {
                    raw.startsWith("build/") -> {
                        generatedSkipped++
                        null
                    }
                    raw.startsWith("\$GRADLE_USER_HOME/") -> {
                        cacheChecked++
                        gradleUserHome.resolve(raw.removePrefix("\$GRADLE_USER_HOME/"))
                    }
                    raw.startsWith("\$HOME/") -> {
                        homeChecked++
                        // Lint renders an absolute path under whatever home the
                        // baseline was generated in. On a CI runner that is neither
                        // this home nor the same OS, so the literal prefix fails on
                        // every entry. Resolve by the repo-root segment instead:
                        // everything after /NEXTPAGE/ is relative to the repository.
                        val afterRepo = raw.substringAfter("/NEXTPAGE/", "")
                        if (afterRepo.isEmpty()) {
                            File(userHome, raw.removePrefix("\$HOME/"))
                        } else {
                            moduleDir.parentFile.parentFile.resolve(afterRepo)
                        }
                    }
                    File(raw).isAbsolute -> {
                        homeChecked++
                        File(raw)
                    }
                    else -> {
                        moduleChecked++
                        moduleDir.resolve(raw)
                    }
                }
            if (resolved != null && !resolved.exists()) missing += raw
        }
        // Second pass: only for entries that resolved to a real, line-addressable file.
        // `location` attributes are read structurally so a multi-line <issue> block is
        // not mistaken for a missing path.
        Regex("""<location\s+([^>]+?)\s*/?>""").findAll(text).forEach { loc ->
            val attrs = loc.groupValues[1]
            val fileAttr = Regex("file=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1) ?: return@forEach
            val lineAttr =
                Regex("line=\"([^\"]+)\"")
                    .find(attrs)
                    ?.groupValues
                    ?.get(1)
                    ?.toIntOrNull()
                    ?: return@forEach
            if (fileAttr.startsWith("build/")) return@forEach
            val path =
                when {
                    fileAttr.startsWith("\$GRADLE_USER_HOME/") ->
                        gradleUserHome.resolve(fileAttr.removePrefix("\$GRADLE_USER_HOME/"))
                    fileAttr.startsWith("\$HOME/") -> {
                        val afterRepo = fileAttr.substringAfter("/NEXTPAGE/", "")
                        if (afterRepo.isEmpty()) {
                            File(userHome, fileAttr.removePrefix("\$HOME/"))
                        } else {
                            moduleDir.parentFile.parentFile.resolve(afterRepo)
                        }
                    }
                    File(fileAttr).isAbsolute -> File(fileAttr)
                    else -> moduleDir.resolve(fileAttr)
                }
            if (!path.isFile) return@forEach
            val lineCount = path.readLines().size
            if (lineAttr < 1 || lineAttr > lineCount) {
                drifted += "$fileAttr:$lineAttr (file has $lineCount lines)"
            }
        }
        if (drifted.isNotEmpty()) {
            throw GradleException(
                buildString {
                    append("lint-baseline.xml references ${drifted.size} location(s) past the end of their file.\n")
                    append("Lint matches baselined issues on id + file + line, so these entries no longer match\n")
                    append("anything and the issue resurfaces as new. Delete them; never regenerate the baseline.\n")
                    drifted.distinct().sorted().forEach { append("  - $it\n") }
                },
            )
        }

        if (missing.isNotEmpty()) {
            throw GradleException(
                buildString {
                    append("lint-baseline.xml references ${missing.size} source path(s) that do not exist.\n")
                    append("Dead entries hide nothing: lint reports them as \"baseline entries not found\"\n")
                    append("while the build stays green — that is how this baseline rotted through the\n")
                    append("module split. Delete these entries; never regenerate the whole baseline.\n")
                    missing.distinct().sorted().forEach { append("  - $it\n") }
                },
            )
        }

        logger.lifecycle(
            "verifyLintBaselinePaths: $moduleChecked module + $homeChecked repo/cache-path + " +
                "$cacheChecked gradle-cache path(s) OK, $generatedSkipped generated skipped, " +
                "across $issueCount baseline entries, all locations within their file.",
        )
    }
}

tasks.register("verifyReleaseMapping") {
    group = "verification"
    description = "Verifies release mapping artifact when minify is enabled"

    // Resolve the provider and capture the logger at configuration time
    // (configuration-cache safe) — the doLast closure must not reference the
    // Gradle script object. Same pattern as `verifySentryMappingUpload`.
    val mappingFileProvider = layout.buildDirectory.file("outputs/mapping/release/mapping.txt")
    val taskLogger = logger
    val minifyEnabled = releaseMinifyEnabled

    doLast {
        if (!minifyEnabled) {
            taskLogger.lifecycle("Skipping mapping verification because -PreleaseMinify=false")
            return@doLast
        }

        val mappingFile = mappingFileProvider.get().asFile
        if (!mappingFile.exists()) {
            throw GradleException("Release mapping file not found: ${mappingFile.path}")
        }
    }
}

// Mirrors verifyReleaseMapping for the Sentry R8 mapping upload step.
// We don't read the SAGP upload log to "prove" the upload succeeded (that
// would be brittle across plugin versions). Instead, we fail release builds
// when SENTRY_AUTH_TOKEN is missing — because without a token, the upload
// cannot succeed. Skipped with -PreleaseMinify=false (same convention as
// verifyReleaseMapping) so debug builds aren't gated by a token requirement.
//
// Configuration-cache safe: capture the script-level `releaseMinifyEnabled`
// provider AND `logger` into task-local vals so the doLast closure doesn't
// reference the Gradle script object. Same pattern as `verifyReleaseMapping`.
tasks.register("verifySentryMappingUpload") {
    group = "verification"
    description = "Fails if Sentry mapping upload is not configured for release builds"

    val taskLogger = logger
    val minifyEnabled = releaseMinifyEnabled

    doLast {
        if (!minifyEnabled) {
            taskLogger.lifecycle("Skipping Sentry mapping verification because -PreleaseMinify=false")
            return@doLast
        }
        val sentryToken = System.getenv("SENTRY_AUTH_TOKEN") ?: ""
        if (sentryToken.isEmpty()) {
            throw GradleException(
                "SENTRY_AUTH_TOKEN is not set. Release builds require Sentry mapping upload. " +
                    "Set it as an env var or in gradle.properties (gitignored).",
            )
        }
    }
}
