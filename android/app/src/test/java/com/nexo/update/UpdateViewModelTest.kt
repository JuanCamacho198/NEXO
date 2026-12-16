package com.nexo.update

import com.nexo.data.update.UpdateDownloadCoordinator
import com.nexo.data.update.UpdateDownloader
import com.nexo.domain.update.CheckForUpdatesUseCase
import com.nexo.domain.update.UpdateDownloadState
import com.nexo.domain.update.UpdateErrorKind
import com.nexo.domain.update.UpdateFeedFailure
import com.nexo.domain.update.UpdateFeedFetch
import com.nexo.domain.update.UpdateUiState
import com.nexo.presentation.viewmodel.UpdateViewModel
import com.nexo.testutil.MainDispatcherRule
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private const val INSTALLED = 300

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val downloader: UpdateDownloader = mockk(relaxed = true)
    private val coordinator = UpdateDownloadCoordinator()
    private val settings = FakeSettings()

    @After
    fun tearDown() = unmockkAll()

    private fun viewModel(
        fetch: UpdateFeedFetch,
        gate: FakeGate = FakeGate(),
        suppression: FakeSuppression = FakeSuppression(),
        dispatcher: CoroutineDispatcher,
        configured: Boolean = true,
        canInstall: Boolean = true,
    ): UpdateViewModel {
        val useCase =
            CheckForUpdatesUseCase(FakeFetcher(fetch, configured), suppression, gate) { 1_000L }
        every { downloader.canInstallPackages() } returns canInstall
        every { downloader.existingDownload(any(), any(), any()) } returns null
        every { downloader.start(any(), any(), any(), any(), any()) } returns true
        every { downloader.installDownloadedApk(any()) } returns true
        return UpdateViewModel(
            useCase = useCase,
            suppression = suppression,
            networkGate = gate,
            downloader = downloader,
            coordinator = coordinator,
            settings = settings,
            installedVersionCode = INSTALLED,
            mainDispatcher = dispatcher,
            nowEpochMs = { 1_000L },
        )
    }

    @Test
    fun manualCheck_newerFeed_showsAvailableDialogFlow() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)

            vm.checkManually()
            advanceUntilIdle()

            val state = vm.uiState.value
            assertTrue(state is UpdateUiState.Available)
            assertEquals("0.4.0", (state as UpdateUiState.Available).candidate.version)
        }

    @Test
    fun manualCheck_currentBuild_showsUpToDate() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val current =
                foundFetch().copy(version = "0.3.0", versionCode = INSTALLED)
            val vm = viewModel(current, dispatcher = dispatcher)

            vm.checkManually()
            advanceUntilIdle()

            assertEquals(UpdateUiState.UpToDate, vm.uiState.value)
        }

    @Test
    fun manualCheck_offline_showsErrorNeverUpToDate() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm =
                viewModel(
                    UpdateFeedFetch.Failed(UpdateFeedFailure.UNREACHABLE),
                    gate = FakeGate(online = false),
                    dispatcher = dispatcher,
                )

            vm.checkManually()
            advanceUntilIdle()

            assertEquals(UpdateUiState.Error(UpdateErrorKind.OFFLINE), vm.uiState.value)
        }

    @Test
    fun startupCheck_runsOncePerLaunch() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)

            vm.checkAtStartup()
            advanceUntilIdle()
            assertTrue(vm.uiState.value is UpdateUiState.Available)

            vm.dismiss()
            vm.checkAtStartup()
            advanceUntilIdle()

            assertEquals(UpdateUiState.Idle, vm.uiState.value)
        }

    @Test
    fun remindLater_suppressesVersionAndDismisses() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val suppression = FakeSuppression()
            val vm = viewModel(foundFetch(), suppression = suppression, dispatcher = dispatcher)

            vm.checkManually()
            advanceUntilIdle()
            vm.remindLater()

            assertEquals(UpdateUiState.Idle, vm.uiState.value)
            assertTrue(suppression.dismissed.containsKey("0.4.0"))
        }

    @Test
    fun updateNow_onMetered_requestsConsentFirst() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), gate = FakeGate(metered = true), dispatcher = dispatcher)

            vm.checkManually()
            advanceUntilIdle()
            vm.updateNow()

            assertTrue(vm.meteredConsentPending.value)
        }

    @Test
    fun updateNow_unmetered_startsTheDownload() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)

            vm.checkManually()
            advanceUntilIdle()
            vm.updateNow()

            assertFalse(vm.meteredConsentPending.value)
            verify { downloader.start("0.4.0", "https://example.com/nexo-android-v0.4.0.apk", 0L, "", false) }
        }

    @Test
    fun startupCheck_announcesWithoutOpeningTheSheet() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)
            val announced = mutableListOf<String>()

            vm.checkAtStartup()
            advanceUntilIdle()
            // The UI subscribes only after the check finished: the announcement waited.
            val collector = launch(dispatcher) { vm.announcements.collect { announced += it.version } }
            advanceUntilIdle()

            assertEquals(listOf("0.4.0"), announced)
            assertFalse(vm.promptVisible.value)
            vm.showPrompt()
            assertTrue(vm.promptVisible.value)
            collector.cancel()
        }

    @Test
    fun manualCheck_opensTheSheetAtOnce() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)

            vm.checkManually()
            advanceUntilIdle()

            assertTrue(vm.promptVisible.value)
        }

    @Test
    fun readyDownload_withoutPermission_asksForIt_thenResumeInstallsWithoutASecondTap() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher, canInstall = false)
            vm.checkManually()
            advanceUntilIdle()

            vm.updateNow()
            verify { downloader.start(any(), any(), any(), any(), any()) }
            coordinator.publish(UpdateDownloadState.Ready("nexo.apk"))
            advanceUntilIdle()

            assertTrue(vm.installPermissionNeeded.value)
            verify(exactly = 0) { downloader.installDownloadedApk(any()) }

            every { downloader.canInstallPackages() } returns true
            vm.onResume()

            assertFalse(vm.installPermissionNeeded.value)
            assertTrue(vm.installPermissionGranted.value)
            verify(exactly = 1) { downloader.installDownloadedApk("nexo.apk") }
        }

    @Test
    fun readyDownload_withPermission_installsRightAway() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)
            vm.checkManually()
            advanceUntilIdle()

            vm.updateNow()
            coordinator.publish(UpdateDownloadState.Ready("nexo.apk"))
            advanceUntilIdle()

            verify(exactly = 1) { downloader.installDownloadedApk("nexo.apk") }
        }

    @Test
    fun resumeWithoutAPendingInstall_doesNotInstallAnything() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)
            coordinator.publish(UpdateDownloadState.Ready("nexo.apk"))

            vm.onResume()

            verify(exactly = 0) { downloader.installDownloadedApk(any()) }
        }

    @Test
    fun wifiOnly_onMetered_blocksTheDownloadWithoutAsking() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            settings.wifiOnlyDownloads = true
            val vm = viewModel(foundFetch(), gate = FakeGate(metered = true), dispatcher = dispatcher)
            vm.checkManually()
            advanceUntilIdle()

            vm.updateNow()

            assertTrue(vm.wifiBlocked.value)
            assertFalse(vm.meteredConsentPending.value)
            verify(exactly = 0) { downloader.start(any(), any(), any(), any(), any()) }
        }

    @Test
    fun wifiOnly_onUnmetered_startsAndTellsTheWorkToRequireWifi() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            settings.wifiOnlyDownloads = true
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)
            vm.checkManually()
            advanceUntilIdle()

            vm.updateNow()

            assertFalse(vm.wifiBlocked.value)
            verify { downloader.start(any(), any(), any(), any(), true) }
        }

    @Test
    fun stalledDownload_retryStartsItAgain() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)
            vm.checkManually()
            advanceUntilIdle()
            vm.updateNow()
            coordinator.publish(UpdateDownloadState.Stalled(500, 1_000))

            vm.retryDownload()

            verify(exactly = 2) { downloader.start(any(), any(), any(), any(), any()) }
        }

    @Test
    fun cancelDownload_cancelsTheWork() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)

            vm.cancelDownload()

            verify { downloader.cancel() }
        }

    @Test
    fun dismissWhileDownloading_keepsTheOffer() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)
            vm.checkManually()
            advanceUntilIdle()
            vm.updateNow()
            coordinator.publish(UpdateDownloadState.Downloading(50, 100))

            vm.dismiss()

            assertFalse(vm.promptVisible.value)
            assertTrue(vm.uiState.value is UpdateUiState.Available)
        }

    @Test
    fun settingsToggles_persistAndGateTheStartupCheck() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)

            vm.setAutoCheck(false)
            vm.setWifiOnly(true)
            vm.checkAtStartup()
            advanceUntilIdle()

            assertFalse(settings.autoCheckEnabled)
            assertTrue(settings.wifiOnlyDownloads)
            assertEquals(UpdateUiState.Idle, vm.uiState.value)
        }

    @Test
    fun aFinishedDownloadOnDisk_isOfferedAsReady() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)
            every { downloader.existingDownload(any(), any(), any()) } returns UpdateDownloadState.Ready("nexo.apk")

            vm.checkManually()
            advanceUntilIdle()

            assertEquals(UpdateDownloadState.Ready("nexo.apk"), vm.download.value)
        }

    @Test
    fun aNotificationTap_beforeTheLaunchCheckFoundIt_looksNowAndOpensTheSheet() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)

            vm.requestPrompt()
            advanceUntilIdle()

            assertTrue(vm.uiState.value is UpdateUiState.Available)
            assertTrue(vm.promptVisible.value)
        }

    @Test
    fun disabledFeed_manualCheck_staysIdle() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm =
                viewModel(
                    UpdateFeedFetch.Failed(UpdateFeedFailure.DISABLED),
                    dispatcher = dispatcher,
                    configured = false,
                )

            assertFalse(vm.isFeedEnabled())
            vm.checkManually()
            advanceUntilIdle()

            assertEquals(UpdateUiState.Idle, vm.uiState.value)
        }
}
