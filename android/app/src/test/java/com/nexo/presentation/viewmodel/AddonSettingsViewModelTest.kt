package com.nexo.presentation.viewmodel

import com.nexo.data.remote.addons.AddonMoveDirection
import com.nexo.data.remote.addons.AddonRegistryLike
import com.nexo.data.remote.addons.InstalledAddonRow
import com.nexo.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AddonSettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val manifest =
        com.nexo.data.remote.addons.protocol
            .AddonManifestV3(
                id = "my-addon",
                name = "My Addon",
                version = "3.0.0",
                types = listOf("book"),
                catalogs =
                    listOf(
                        com.nexo.data.remote.addons.protocol
                            .AddonCatalogEntryV3("book", "main", "Main catalog"),
                    ),
                resources =
                    listOf(
                        com.nexo.data.remote.addons.protocol
                            .AddonResourceV3("catalog"),
                    ),
            )

    private val preview =
        com.nexo.data.remote.addons
            .AddonManifestPreview(manifest = manifest, rawJson = """{"id":"my-addon"}""")

    private class FakeAddonRegistry(
        private val manifest: com.nexo.data.remote.addons.protocol.AddonManifestV3,
        private val preview: com.nexo.data.remote.addons.AddonManifestPreview,
    ) : com.nexo.data.remote.addons.AddonRegistryLike {
        var rows = mutableListOf<InstalledAddonRow>()
        val installedUrls = mutableListOf<String>()
        val toggles = mutableListOf<Pair<String, Boolean>>()
        val uninstalled = mutableListOf<String>()
        val moves = mutableListOf<Pair<String, AddonMoveDirection>>()
        val refreshCalls = mutableListOf<Boolean>()
        var installError: Exception? = null

        override suspend fun listInstalled(): List<InstalledAddonRow> = rows.toList()

        override suspend fun refreshManifests(force: Boolean): com.nexo.data.remote.addons.AddonRefreshSummary {
            refreshCalls.add(force)
            return com.nexo.data.remote.addons
                .AddonRefreshSummary()
        }

        override suspend fun fetchManifest(url: String): com.nexo.data.remote.addons.AddonManifestPreview = preview

        override suspend fun installManifest(
            url: String,
            preview: com.nexo.data.remote.addons.AddonManifestPreview,
        ): com.nexo.data.remote.addons.protocol.AddonManifestV3 {
            installedUrls.add(url)
            rows.add(InstalledAddonRow("id-${rows.size + 1}", url, manifest, true, rows.size.toLong()))
            return manifest
        }

        override suspend fun install(url: String): com.nexo.data.remote.addons.protocol.AddonManifestV3 {
            installError?.let { throw it }
            installedUrls.add(url)
            rows.add(InstalledAddonRow("id-${rows.size + 1}", url, manifest, true, rows.size.toLong()))
            return manifest
        }

        override suspend fun setEnabled(
            id: String,
            enabled: Boolean,
        ) {
            toggles.add(id to enabled)
            rows = rows.map { if (it.id == id) it.copy(enabled = enabled) else it }.toMutableList()
        }

        override suspend fun uninstall(id: String) {
            uninstalled.add(id)
            rows = rows.filter { it.id != id }.toMutableList()
        }

        override suspend fun move(
            id: String,
            direction: AddonMoveDirection,
        ) {
            moves.add(id to direction)
            val index = rows.indexOfFirst { it.id == id }
            if (index < 0) return
            val target = if (direction == AddonMoveDirection.UP) index - 1 else index + 1
            if (target !in rows.indices) return
            val reordered = rows.toMutableList().apply { add(target, removeAt(index)) }
            rows = reordered.mapIndexed { position, row -> row.copy(position = position) }.toMutableList()
        }
    }

    @Test
    fun `refresh loads installed addons into state`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.rows.add(InstalledAddonRow("id-1", "https://example.com/m.json", manifest, true, 1))
            val vm = AddonSettingsViewModel(registry)
            vm.refresh()
            advanceUntilIdle()
            assertEquals(1, vm.uiState.value.installed.size)
            assertEquals(
                "My Addon",
                vm.uiState.value.installed[0]
                    .manifest.name,
            )
            assertFalse(vm.uiState.value.isBusy)
        }

    @Test
    fun `refresh triggers non-forced manifest refresh and exposes health state`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.rows.add(
                InstalledAddonRow(
                    "id-1",
                    "https://example.com/m.json",
                    manifest,
                    true,
                    1,
                    lastErrorCode = "ADDON_STATUS",
                    lastErrorAt = 456L,
                    lastOkAt = 123L,
                ),
            )
            val vm = AddonSettingsViewModel(registry)

            vm.refresh()
            advanceUntilIdle()

            assertEquals(listOf(false), registry.refreshCalls)
            val row =
                vm.uiState.value.installed
                    .single()
            assertEquals("ADDON_STATUS", row.lastErrorCode)
            assertEquals(456L, row.lastErrorAt)
            assertEquals(123L, row.lastOkAt)
            assertEquals(com.nexo.data.remote.addons.AddonHealth.ERROR, row.health)
            assertFalse(vm.uiState.value.isRefreshing)
        }

    @Test
    fun `manual refreshManifests forces refresh and reloads installed state`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.rows.add(
                InstalledAddonRow(
                    "id-1",
                    "https://example.com/m.json",
                    manifest,
                    true,
                    1,
                    lastOkAt = 999L,
                ),
            )
            val vm = AddonSettingsViewModel(registry)

            vm.refreshManifests()
            advanceUntilIdle()

            assertEquals(listOf(true), registry.refreshCalls)
            val row =
                vm.uiState.value.installed
                    .single()
            assertTrue(row.isHealthy)
            assertEquals(999L, row.lastOkAt)
            assertFalse(vm.uiState.value.isRefreshing)
        }

    @Test
    fun `install stores by url, clears input, refreshes`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            val vm = AddonSettingsViewModel(registry)
            vm.onUrlChange("https://example.com/m.json")
            vm.install()
            advanceUntilIdle()
            assertEquals(listOf("https://example.com/m.json"), registry.installedUrls)
            assertEquals("", vm.uiState.value.url)
            assertEquals(1, vm.uiState.value.installed.size)
            assertFalse(vm.uiState.value.isBusy)
        }

    @Test
    fun `install failure keeps url and reports via callback`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.installError =
                com.nexo.data.remote.addons.AddonFetchException(
                    com.nexo.data.remote.addons.AddonFetchErrorCode.HTTPS_REQUIRED,
                    "install URL must be https",
                )
            var reported: String? = null
            val vm = AddonSettingsViewModel(registry, onError = { reported = it })
            vm.onUrlChange("http://example.com/m.json")
            vm.install()
            advanceUntilIdle()
            assertEquals("http://example.com/m.json", vm.uiState.value.url)
            assertTrue(reported!!.contains("HTTPS_REQUIRED"))
            assertFalse(vm.uiState.value.isBusy)
        }

    @Test
    fun `install with blank url is a no-op`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            val vm = AddonSettingsViewModel(registry)
            vm.onUrlChange("   ")
            vm.install()
            advanceUntilIdle()
            assertEquals(0, registry.installedUrls.size)
        }

    @Test
    fun `moveUp and moveDown reorder through the registry and refresh state`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.rows.add(InstalledAddonRow("id-1", "https://example.com/m1.json", manifest, true, 1, position = 0))
            registry.rows.add(InstalledAddonRow("id-2", "https://example.com/m2.json", manifest, true, 2, position = 1))
            val vm = AddonSettingsViewModel(registry)
            vm.refresh()
            advanceUntilIdle()

            vm.moveDown("id-1")
            advanceUntilIdle()

            assertEquals(listOf("id-1" to AddonMoveDirection.DOWN), registry.moves)
            assertEquals(
                listOf("id-2", "id-1"),
                vm.uiState.value.installed
                    .map { it.id },
            )
            assertFalse(vm.uiState.value.isBusy)

            vm.moveUp("id-1")
            advanceUntilIdle()

            assertEquals(
                listOf("id-1" to AddonMoveDirection.DOWN, "id-1" to AddonMoveDirection.UP),
                registry.moves,
            )
            assertEquals(
                listOf("id-1", "id-2"),
                vm.uiState.value.installed
                    .map { it.id },
            )
        }

    @Test
    fun `move at the bounds is a no-op and never calls the registry`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.rows.add(InstalledAddonRow("id-1", "https://example.com/m1.json", manifest, true, 1, position = 0))
            registry.rows.add(InstalledAddonRow("id-2", "https://example.com/m2.json", manifest, true, 2, position = 1))
            val vm = AddonSettingsViewModel(registry)
            vm.refresh()
            advanceUntilIdle()

            vm.moveUp("id-1")
            vm.moveDown("id-2")
            vm.moveUp("missing")
            vm.moveDown("missing")
            advanceUntilIdle()

            assertTrue(registry.moves.isEmpty())
            assertEquals(
                listOf("id-1", "id-2"),
                vm.uiState.value.installed
                    .map { it.id },
            )
            assertFalse(vm.uiState.value.isBusy)
        }

    @Test
    fun `toggle and uninstall mutate the registry and refresh state`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.rows.add(InstalledAddonRow("id-1", "https://example.com/m.json", manifest, true, 1))
            val vm = AddonSettingsViewModel(registry)
            vm.refresh()
            advanceUntilIdle()
            vm.toggle("id-1", false)
            advanceUntilIdle()
            assertEquals(listOf("id-1" to false), registry.toggles)
            assertFalse(
                vm.uiState.value.installed[0]
                    .enabled,
            )
            vm.uninstall("id-1")
            advanceUntilIdle()
            assertEquals(listOf("id-1"), registry.uninstalled)
            assertEquals(0, vm.uiState.value.installed.size)
        }

    @Test
    fun `refresh reads persisted local network policy into state`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            var persisted = true
            val vm =
                AddonSettingsViewModel(
                    registry,
                    allowLocalNetwork = { persisted },
                )
            vm.refresh()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.allowLocalNetwork)
            persisted = false
            vm.refresh()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.allowLocalNetwork)
        }

    @Test
    fun `setAllowLocalNetwork persists and flips state`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            var persisted = false
            val changes = mutableListOf<Boolean>()
            val vm =
                AddonSettingsViewModel(
                    registry,
                    allowLocalNetwork = { persisted },
                    onAllowLocalNetworkChange = { enabled ->
                        changes.add(enabled)
                        persisted = enabled
                    },
                )
            vm.setAllowLocalNetwork(true)
            advanceUntilIdle()
            assertEquals(listOf(true), changes)
            assertTrue(persisted)
            assertTrue(vm.uiState.value.allowLocalNetwork)
            assertFalse(vm.uiState.value.isBusy)
        }

    @Test
    fun `setAllowLocalNetwork failure reports via onError and keeps previous value`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            var reported: String? = null
            val vm =
                AddonSettingsViewModel(
                    registry,
                    onError = { reported = it },
                    allowLocalNetwork = { false },
                    onAllowLocalNetworkChange = { throw IllegalStateException("disk full") },
                )
            vm.setAllowLocalNetwork(true)
            advanceUntilIdle()
            assertEquals("disk full", reported)
            assertFalse(vm.uiState.value.allowLocalNetwork)
            assertFalse(vm.uiState.value.isBusy)
        }

    // ── MockK surface: busy transitions + captured onError ────────────────

    @Test
    fun `install wraps the registry call in busy transitions`() =
        runTest {
            val registry = mockk<AddonRegistryLike>()
            val gate = CompletableDeferred<Unit>()
            coEvery { registry.install("https://example.com/m.json") } coAnswers {
                gate.await()
                manifest
            }
            coEvery { registry.listInstalled() } returns
                listOf(
                    InstalledAddonRow("id-1", "https://example.com/m.json", manifest, true, 1),
                )
            var reported: String? = null
            val vm = AddonSettingsViewModel(registry, onError = { reported = it })

            vm.onUrlChange("https://example.com/m.json")
            vm.install()
            assertTrue("busy while the install is in flight", vm.uiState.value.isBusy)

            gate.complete(Unit)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isBusy)
            assertEquals("", vm.uiState.value.url)
            assertEquals(1, vm.uiState.value.installed.size)
            assertNull(reported)
        }

    @Test
    fun `install failure reports onError and preserves the url`() =
        runTest {
            val registry = mockk<AddonRegistryLike>()
            coEvery { registry.install(any()) } throws
                com.nexo.data.remote.addons.AddonFetchException(
                    com.nexo.data.remote.addons.AddonFetchErrorCode.HTTPS_REQUIRED,
                    "install URL must be https",
                )
            var reported: String? = null
            val vm = AddonSettingsViewModel(registry, onError = { reported = it })

            vm.onUrlChange("http://example.com/m.json")
            vm.install()
            advanceUntilIdle()

            assertTrue(reported!!.contains("HTTPS_REQUIRED"))
            assertEquals("http://example.com/m.json", vm.uiState.value.url)
            assertFalse(vm.uiState.value.isBusy)
        }

    @Test
    fun `refresh exposes configure urls only for configurable addons`() =
        runTest {
            val configuredManifest =
                manifest.copy(
                    behaviorHints =
                        com.nexo.data.remote.addons.protocol
                            .AddonBehaviorHints(configurable = true),
                    nexo =
                        com.nexo.data.remote.addons.protocol
                            .AddonNexo(configure = "https://settings.example.org/custom"),
                )
            val defaultConfigureManifest =
                manifest.copy(
                    behaviorHints =
                        com.nexo.data.remote.addons.protocol
                            .AddonBehaviorHints(configurable = true),
                )
            val registry = FakeAddonRegistry(manifest, preview)
            registry.rows.add(
                InstalledAddonRow(
                    "id-1",
                    "https://example.com/addons/x/config123/manifest.json",
                    configuredManifest,
                    true,
                    1,
                ),
            )
            registry.rows.add(
                InstalledAddonRow(
                    "id-2",
                    "https://example.com/addons/x/config456/manifest.json",
                    defaultConfigureManifest,
                    true,
                    2,
                ),
            )
            registry.rows.add(InstalledAddonRow("id-3", "https://example.com/manifest.json", manifest, true, 3))
            val vm = AddonSettingsViewModel(registry)

            vm.refresh()
            advanceUntilIdle()

            assertEquals(
                mapOf(
                    "id-1" to "https://settings.example.org/custom",
                    "id-2" to "https://example.com/addons/x/config456/configure",
                ),
                vm.uiState.value.configureUrls,
            )
            assertNull(vm.uiState.value.configureUrls["id-3"])
        }

    @Test
    fun `configure opens the configure url via the injected opener without mutating the registry`() =
        runTest {
            val configuredManifest =
                manifest.copy(
                    behaviorHints =
                        com.nexo.data.remote.addons.protocol
                            .AddonBehaviorHints(configurable = true),
                )
            val registry = FakeAddonRegistry(manifest, preview)
            registry.rows.add(
                InstalledAddonRow(
                    "id-1",
                    "https://example.com/addons/x/config123/manifest.json",
                    configuredManifest,
                    true,
                    1,
                ),
            )
            val opened = mutableListOf<String>()
            val vm = AddonSettingsViewModel(registry, openUrl = { opened.add(it) })
            vm.refresh()
            advanceUntilIdle()

            vm.configure("id-1")
            vm.configure("missing")

            assertEquals(listOf("https://example.com/addons/x/config123/configure"), opened)
            assertTrue(registry.installedUrls.isEmpty())
            assertTrue(registry.toggles.isEmpty())
            assertTrue(registry.uninstalled.isEmpty())
            assertTrue(registry.moves.isEmpty())
            assertEquals(1, vm.uiState.value.installed.size)
        }

    @Test
    fun `install configuration required exposes configure url and clears busy without onError`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.installError =
                com.nexo.data.remote.addons.AddonFetchException(
                    com.nexo.data.remote.addons.AddonFetchErrorCode.CONFIGURATION_REQUIRED,
                    "needs configure",
                )
            var reported: String? = null
            val opened = mutableListOf<String>()
            val vm =
                AddonSettingsViewModel(
                    registry,
                    onError = { reported = it },
                    openUrl = { opened.add(it) },
                )
            val attempted = "https://example.com/addons/x/config123/manifest.json"
            vm.onUrlChange(attempted)
            vm.install()
            advanceUntilIdle()

            assertEquals("https://example.com/addons/x/config123/configure", vm.uiState.value.configurationRequiredUrl)
            assertEquals(attempted, vm.uiState.value.url)
            assertNull(reported)
            assertFalse(vm.uiState.value.isBusy)

            vm.openConfigurationRequired()
            advanceUntilIdle()
            assertEquals(listOf("https://example.com/addons/x/config123/configure"), opened)
            assertNull(vm.uiState.value.configurationRequiredUrl)
            assertTrue(registry.installedUrls.isEmpty())
        }

    @Test
    fun `dismiss configuration required clears the dialog without opening a url`() =
        runTest {
            val registry = FakeAddonRegistry(manifest, preview)
            registry.installError =
                com.nexo.data.remote.addons.AddonFetchException(
                    com.nexo.data.remote.addons.AddonFetchErrorCode.CONFIGURATION_REQUIRED,
                    "needs configure",
                )
            val opened = mutableListOf<String>()
            val vm = AddonSettingsViewModel(registry, openUrl = { opened.add(it) })
            vm.onUrlChange("https://example.com/manifest.json")
            vm.install()
            advanceUntilIdle()

            vm.dismissConfigurationRequired()

            assertNull(vm.uiState.value.configurationRequiredUrl)
            assertTrue(opened.isEmpty())
            assertFalse(vm.uiState.value.isBusy)
        }
}
