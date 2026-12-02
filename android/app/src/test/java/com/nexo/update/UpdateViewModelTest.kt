package com.nexo.update

import com.nexo.data.update.UpdateDownloader
import com.nexo.domain.update.CheckForUpdatesUseCase
import com.nexo.domain.update.UpdateDownloadProgress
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
import kotlinx.coroutines.test.runCurrent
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
        every { downloader.progress(any()) } returns null
        return UpdateViewModel(
            useCase = useCase,
            suppression = suppression,
            networkGate = gate,
            downloader = downloader,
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
    fun updateNow_unmetered_enqueuesDownload() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            every { downloader.fileNameFor(any(), any()) } returns "nexo-update-v0.4.0.apk"
            every { downloader.enqueue(any(), any()) } returns 42L
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)

            vm.checkManually()
            advanceUntilIdle()
            vm.updateNow()

            assertFalse(vm.meteredConsentPending.value)
            verify { downloader.enqueue("0.4.0", "https://example.com/nexo-android-v0.4.0.apk") }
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
    fun updateNow_withoutInstallPermission_asksForItBeforeDownloading() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val vm = viewModel(foundFetch(), dispatcher = dispatcher, canInstall = false)

            vm.checkManually()
            advanceUntilIdle()
            vm.updateNow()

            assertTrue(vm.installPermissionNeeded.value)
            verify(exactly = 0) { downloader.enqueue(any(), any()) }
        }

    @Test
    fun updateNow_showsTheDownloadInTheSheet() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            every { downloader.fileNameFor(any(), any()) } returns "nexo-update-v0.4.0.apk"
            every { downloader.enqueue(any(), any()) } returns 42L
            val vm = viewModel(foundFetch(), dispatcher = dispatcher)
            every { downloader.progress(42L) } returnsMany
                listOf(
                    UpdateDownloadProgress(downloadedBytes = 50, totalBytes = 100),
                    UpdateDownloadProgress(downloadedBytes = 100, totalBytes = 100),
                )

            vm.checkManually()
            advanceUntilIdle()
            vm.updateNow()
            runCurrent()

            assertEquals(50, vm.download.value?.percent)
            vm.dismiss()
            assertFalse(vm.promptVisible.value)
            assertTrue("the download keeps its offer while it runs", vm.uiState.value is UpdateUiState.Available)
            advanceUntilIdle()
            assertEquals(100, vm.download.value?.percent)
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
