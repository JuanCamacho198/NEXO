package com.nexo

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.SingletonImageLoader
import com.nexo.data.local.dao.BookDao
import com.nexo.data.remote.supabase.SupabaseClientProvider
import com.nexo.data.remote.work.WorkManagerRetentionPruneScheduler
import com.nexo.data.sync.LayoutMigrationRunner
import com.nexo.debug.CrashLogStore
import com.nexo.debug.DebugLog
import com.nexo.debug.FeedbackCapture
import com.nexo.debug.FeedbackPersistence
import com.nexo.debug.LogRedaction
import com.nexo.debug.MetricAggregateStore
import com.nexo.debug.SentryCrashLink
import com.nexo.debug.SentryEnvironment
import com.nexo.debug.SentryInitGuard
import com.nexo.debug.SentryMetrics
import com.nexo.debug.SentryPiiScrubber
import com.nexo.debug.SentryPrivacyPrefs
import com.nexo.ui.theme.CoilModule
import dagger.hilt.android.HiltAndroidApp
import io.sentry.SentryLevel
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import javax.inject.Inject

/**
 * Application entry point.
 *
 * - Implements [SingletonImageLoader.Factory] so Coil's singleton uses the tuned
 *   [CoilModule.imageLoader] (15s connect, 30s read, retry-on-connection-failure,
 *   25% memory cache, 64MB disk cache) for every `AsyncImage` call.
 * - Installs an [Thread.UncaughtExceptionHandler] (always active) that
 *   captures the last crash (timestamp, thread, message, stack trace)
 *   to `SharedPreferences` (for notification path) and writes a crash
 *   file with a log snapshot to `cacheDir/crashes/`.
 * - Chains to the previous default handler so the OS still gets the
 *   crash report (and the process still dies as expected).
 *
 * Hilt root: App-scoped bindings live in `com.nexo.di.HiltFoundationModule`,
 * `com.nexo.di.HiltSingletonsModule` and the `com.nexo.di.modules` modules.
 * Every singleton is constructed by the Hilt graph; there is no manual
 * container.
 */
@HiltAndroidApp
class NexoApplication :
    Application(),
    SingletonImageLoader.Factory,
    Configuration.Provider {
    companion object {
        private const val TAG = "NexoApplication"
        const val PREFS_NAME = "nexo_debug_crash"
        const val KEY_LAST_CRASH = "last_crash"

        /** A1 - cold start origin: first line of Application.onCreate. */
        @Volatile
        var appStartElapsedRealtime: Long = 0L
            private set

        // Sentry capture rates (named constants to keep detekt's MagicNumber rule quiet).
        // - TRACES_SAMPLE_RATE: 10% of transactions are sampled for performance traces.
        // - ON_ERROR_REPLAY_RATE: 0.0 (disabled). A non-zero on-error replay rate keeps
        //   Sentry's background screenshot/framebuffer recorder running continuously to
        //   maintain a 30s rolling buffer, burning GPU/CPU/RAM on every screen.
        private const val TRACES_SAMPLE_RATE = 0.1
        private const val ON_ERROR_REPLAY_RATE = 0.0
    }

    private lateinit var debugLogScope: CoroutineScope
    private lateinit var crashLogStore: CrashLogStore
    private lateinit var crashDir: File
    private lateinit var feedbackStore: FeedbackPersistence

    /**
     * WorkManager on-demand configuration (S6). The default
     * `androidx.startup` WorkManagerInitializer is removed in
     * `AndroidManifest.xml`, so this provider is the only configuration
     * WorkManager observes — it supplies the Hilt-backed worker factory used to
     * construct `@HiltWorker` classes (OutboxDrainWorker).
     */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var retentionPruneScheduler: WorkManagerRetentionPruneScheduler

    @Inject
    lateinit var readingReminderScheduler: com.nexo.presentation.notification.ReadingReminderScheduler

    @Inject
    lateinit var bookDao: BookDao

    @Inject
    lateinit var appForegroundSignal: com.nexo.domain.notification.AppForegroundSignal

    @Inject
    lateinit var appDatabase: com.nexo.data.local.AppDatabase

    @Inject
    lateinit var activeUserProvider: com.nexo.domain.session.ActiveUserProvider

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    private val supabaseWarmupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        appStartElapsedRealtime = android.os.SystemClock.elapsedRealtime()
        crashDir = File(cacheDir, "crashes").also { it.mkdirs() }
        val logDir = File(cacheDir, "logs").also { it.mkdirs() }
        debugLogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        crashLogStore = CrashLogStore(logDir)
        feedbackStore = FeedbackPersistence(this)
        DebugLog.init(debugLogScope, crashLogStore)
        // Attach the log snapshot to Sentry feedback envelopes. The store is
        // built here, so this is the one place that can hand it over; the
        // indirection keeps FeedbackCapture free of an Application dependency.
        FeedbackCapture.installLogSource { crashLogStore.snapshot() }

        // Sentry must be initialized BEFORE installCrashHandler so the chained
        // UncaughtExceptionHandler can capture to Sentry before the process dies.
        //
        // An empty DSN disables the SDK explicitly. It was previously assigned
        // through `takeIf { isNotEmpty() }`, which yields null — and Sentry treats
        // a null DSN as a programming error and throws
        // `IllegalArgumentException: DSN is required` from
        // `NexoApplication.onCreate`. That killed the process before it could run
        // anything, including the `profileinstaller` broadcast receiver: the
        // receiver started, the Application crashed on the way up, and the
        // framework answered `result=0` for a broadcast it never handled. The
        // benchmark read that as "the profileinstaller library is missing" and
        // named the wrong cause for a missing DSN. `options.isEnabled = false` is
        // the documented way to run without a DSN.
        // We deliberately do NOT attach screenshots or view hierarchy:
        // this is a reader app and we must not leak book content to Sentry.
        // FIX 4 (NEXTPAGE-ANDROID-3): never initialise the real SDK on a JVM test
        // classpath (JUnit/Robolectric instantiate this Application) — synthetic
        // test failures must not egress to the production project.
        if (SentryInitGuard.shouldInitialize()) {
            SentryAndroid.init(this) { options ->
                val dsn = BuildConfig.SENTRY_DSN
                if (dsn.isEmpty()) {
                    options.isEnabled = false
                } else {
                    options.dsn = dsn
                }
                // Spec C1 — cross-platform release `<prefix>@<version>+<sha12>`, where
                // the prefix is BuildConfig.SENTRY_RELEASE_PREFIX (`nexo-android`,
                // single-sourced from `sentryProject` in app/build.gradle.kts and shared
                // with the Sentry Gradle plugin's projectName, so the release string
                // cannot drift from the uploaded project).
                // GIT_SHA is emitted by `build.gradle.kts` from `git rev-parse --short=12 HEAD`
                // (or `unknown` fallback) and is identical to the TS web build for the same
                // commit. See `sdd/sentry-observability-v2/design` data-flow note C.
                options.release = "${BuildConfig.SENTRY_RELEASE_PREFIX}@${BuildConfig.VERSION_NAME}+${BuildConfig.GIT_SHA}"
                options.environment = SentryEnvironment.resolve(BuildConfig.DEBUG, SentryEnvironment.isEmulator())
                options.tracesSampleRate = TRACES_SAMPLE_RATE
                // Spec C2 — explicit session tracking (web sets autoSessionTracking=true;
                // Android must enable it explicitly to prove sessions flow in review).
                options.isEnableAutoSessionTracking = true
                // No screenshots / view hierarchy: reader app, must not leak book content.
                options.isAttachScreenshot = false
                options.isAttachViewHierarchy = false
                // Replay only on error, with strict PII masking defaults from the SDK.
                options.sessionReplay.sessionSampleRate = 0.0
                options.sessionReplay.onErrorSampleRate = ON_ERROR_REPLAY_RATE
                // PII redaction layer (rule-5 gate) + PP-3 opt-out, THEN the
                // DEBUG-level drop: scrubber runs first, level filter second.
                options.beforeSend =
                    SentryOptions.BeforeSendCallback { event, _ ->
                        if (!SentryPrivacyPrefs.isEnabled(this@NexoApplication)) {
                            return@BeforeSendCallback null
                        }
                        val scrubbed = SentryPiiScrubber.scrubEvent(event)
                        if (scrubbed.level == SentryLevel.DEBUG) {
                            null
                        } else {
                            SentryCrashLink.recordIfCrash(scrubbed) { id -> runCatching { feedbackStore.recordLastEventId(id) } }
                            scrubbed
                        }
                    }
                options.beforeBreadcrumb =
                    SentryOptions.BeforeBreadcrumbCallback { crumb, _ ->
                        if (!SentryPrivacyPrefs.isEnabled(this@NexoApplication)) {
                            return@BeforeBreadcrumbCallback null
                        }
                        SentryPiiScrubber.filterBreadcrumb(crumb)
                    }
            }
        }

        // PP-3 opt-out must also cover metrics: Sentry metric envelope items bypass
        // beforeSend/beforeBreadcrumb, so the veto above never sees them. Send the
        // real supplier to the emitter so the settings switch stops metric egress
        // immediately, mid-session.
        SentryMetrics.install { SentryPrivacyPrefs.isEnabled(this@NexoApplication) }

        // G4: persist the BUCKETED timing aggregates so p50/p95 survive a cold
        // start. Only bucket edges + derived aggregates are written; exact
        // per-request durations never leave memory (see MetricAggregateStore).
        SentryMetrics.installPersistence(
            MetricAggregateStore(File(filesDir, "metric_aggregates.json")),
        )

        installCrashHandler()

        // Rotate old crash files off the main thread. Pure file maintenance with
        // no ordering requirement on onCreate: it only deletes crash_*.txt files
        // beyond the newest 10, and the handler installed above writes new ones
        // independently. Measured at 2.5-6.8ms on the main thread per cold start.
        debugLogScope.launch {
            runCatching { crashLogStore.cleanup(crashDir) }
        }

        // WU6 (FR-02, INV-5): version-gated, idempotent layout migration. Move
        // files, rewrite stored paths, verify, THEN bump layout.json. A failure
        // leaves the marker unbumped and the legacy tree live; a re-run resumes.
        supabaseWarmupScope.launch {
            runCatching { LayoutMigrationRunner.run(bookDao, filesDir, cacheDir) }
        }

        // Warm the Supabase client on a background thread so the first Activity
        // frame never pays the ~2s client-construction cost on the main thread
        // (measured via logcat: the app-scoped graph fully initialized in ~1950ms).
        // The client is created lazily on first use if this warm-up races.
        supabaseWarmupScope.launch {
            runCatching { SupabaseClientProvider.client }
        }

        // FR-14: (re)assert the weekly retention prune. KEEP makes this
        // idempotent across app starts; scheduled off the main thread so
        // Application.onCreate never blocks on WorkManager.
        supabaseWarmupScope.launch {
            runCatching { retentionPruneScheduler.schedule() }
        }

        // Daily update check: a reader who keeps NEXO in the background still
        // hears about a new version. A build with no feed URL checks nothing.
        supabaseWarmupScope.launch {
            runCatching {
                com.nexo.presentation.notification
                    .UpdateCheckScheduler(this@NexoApplication)
                    .schedule(feedConfigured = BuildConfig.UPDATE_FEED_URL.isNotBlank())
            }
        }

        // Daily reading reminder. KEEP: a run already queued at the reader's own
        // time must survive a launch; the default time only seeds a first run.
        supabaseWarmupScope.launch {
            runCatching {
                readingReminderScheduler.schedule(
                    com.nexo.domain.notification.NotificationPreferences.DEFAULT_REMINDER_TIME,
                    androidx.work.ExistingWorkPolicy.KEEP,
                )
            }
        }

        com.nexo.presentation.widget.StreakWidgetRefresh
            .install(this, supabaseWarmupScope, appForegroundSignal)

        com.nexo.data.local
            .OrphanBookAdoption(appDatabase.orphanBookDao(), activeUserProvider)
            .install(supabaseWarmupScope)
    }

    override fun newImageLoader(context: Context): ImageLoader =
        CoilModule.imageLoader(context) {
            add(
                com.nexo.data.cbz
                    .CbzPageKeyer(),
            )
            add(
                com.nexo.data.cbz.CbzPageFetcher
                    .Factory(),
            )
        }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            runCatching { SingletonImageLoader.get(this).memoryCache?.clear() }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { SingletonImageLoader.get(this).memoryCache?.clear() }
    }

    /**
     * Public accessor for the feedback persistence — used by
     * [CrashDetailActivity] (in-memory trigger) and [MainActivity]
     * (next-launch prompt) to read/write the queue + dismissed set.
     */
    val feedbackPersistence: FeedbackPersistence
        get() = feedbackStore

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                // No manual Sentry capture here: Sentry's own handler is `previous`
                // and runs last, reporting the crash as fatal/unhandled and marking
                // the session crashed. Its event id is recorded from beforeSend.
                val stackTrace = Log.getStackTraceString(throwable)
                // G1/G3: scrub the crash envelope AT THE SOURCE, before it reaches
                // prefs, the crash file, the notification, or the detail screen.
                // The exported stack can carry a request path or a `<key>:<value>`
                // secret; LogRedaction is the single boundary for both. Idempotent,
                // so the downstream boundary passes are safe no-ops on this text.
                val crashJson =
                    JSONObject().apply {
                        put("timestamp", System.currentTimeMillis())
                        put("threadName", LogRedaction.redactString(thread.name))
                        put(
                            "message",
                            LogRedaction.redactString(throwable.message ?: throwable::class.java.simpleName),
                        )
                        put("stackTrace", LogRedaction.redactString(stackTrace))
                    }
                // Save to SharedPreferences (existing — for notification)
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_CRASH, crashJson.toString())
                    .apply()

                // Save crash + log snapshot to file
                runCatching {
                    val logs = crashLogStore.snapshot()
                    val crashFile = File(crashDir, "crash_${System.currentTimeMillis()}.txt")
                    crashFile.bufferedWriter().use { out ->
                        out.write("Timestamp: ${crashJson.optLong("timestamp")}\n")
                        out.write("Thread: ${crashJson.optString("threadName")}\n")
                        out.write("Message: ${crashJson.optString("message")}\n")
                        out.write("--- Stack Trace ---\n")
                        out.write(crashJson.optString("stackTrace"))
                        if (logs.isNotEmpty()) {
                            out.write("\n--- Logs ---\n")
                            logs.forEach { out.write("$it\n") }
                        }
                    }
                }

                DebugLog.warn(TAG, "Captured crash on thread ${thread.name}: ${throwable.message}")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to capture crash", t)
            }
            previous?.uncaughtException(thread, throwable)
        }
        DebugLog.info("CrashHandler", "Installed (Sentry + local)")
    }
}
