package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.data.remote.addons.AddonFetchErrorCode
import com.nexo.data.remote.addons.AddonFetchException
import com.nexo.data.remote.addons.AddonMoveDirection
import com.nexo.data.remote.addons.AddonRegistryLike
import com.nexo.data.remote.addons.InstalledAddonRow
import com.nexo.data.remote.addons.protocol.AddonTemplates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AddonSettingsUiState(
    val url: String = "",
    val installed: List<InstalledAddonRow> = emptyList(),
    val isBusy: Boolean = false,
    /** Manual manifest refresh/retry is in flight. */
    val isRefreshing: Boolean = false,
    /** U5: addon ids with recorded capability-disclosure consent. */
    val consentedIds: Set<String> = emptySet(),
    /** Addon ids holding the `library_meta` grant (who may see which books are owned). */
    val libraryMetaIds: Set<String> = emptySet(),
    /** Opt-in allowing addons to reach LAN/loopback endpoints; defaults to off. */
    val allowLocalNetwork: Boolean = false,
    /** Configure page URL per installed addon whose manifest is configurable. */
    val configureUrls: Map<String, String> = emptyMap(),
    /** Configure page URL for an install rejected with `CONFIGURATION_REQUIRED`. */
    val configurationRequiredUrl: String? = null,
)

class AddonSettingsViewModel(
    private val registry: AddonRegistryLike,
    private val onError: (message: String) -> Unit = {},
    private val hasConsent: (addonId: String) -> Boolean = { false },
    private val onConsentChange: (addonId: String, granted: Boolean) -> Unit = { _, _ -> },
    private val hasLibraryMetaConsent: (addonId: String) -> Boolean = { false },
    private val onLibraryMetaConsentChange: (addonId: String, granted: Boolean) -> Unit = { _, _ -> },
    private val allowLocalNetwork: () -> Boolean = { false },
    private val onAllowLocalNetworkChange: (enabled: Boolean) -> Unit = {},
    private val openUrl: (url: String) -> Unit = {},
) : ViewModel() {
    private val _uiState = MutableStateFlow(AddonSettingsUiState())
    val uiState: StateFlow<AddonSettingsUiState> = _uiState.asStateFlow()

    fun onUrlChange(value: String) {
        _uiState.value = _uiState.value.copy(url = value)
    }

    private fun configureUrlsFor(installed: List<InstalledAddonRow>): Map<String, String> =
        installed
            .filter { it.manifest.behaviorHints?.configurable == true }
            .associate { it.id to AddonTemplates.resolveConfigureUrl(it.url, it.manifest.nexo?.configure) }

    fun refresh() {
        viewModelScope.launch {
            publishInstalled()
            try {
                registry.refreshManifests(force = false)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Auto-refresh is best effort; failures persist as addon health.
            }
            publishInstalled()
        }
    }

    /** Manual refresh/retry: forces a manifest fetch for every installed addon. */
    fun refreshManifests() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isRefreshing = true)
            try {
                registry.refreshManifests(force = true)
                publishInstalled()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (err: Exception) {
                onError(err.message ?: err.javaClass.simpleName)
            } finally {
                _uiState.value = _uiState.value.copy(isRefreshing = false)
            }
        }
    }

    private suspend fun publishInstalled() {
        val installed = registry.listInstalled()
        _uiState.value =
            _uiState.value.copy(
                installed = installed,
                consentedIds = installed.map { it.id }.filter(hasConsent).toSet(),
                libraryMetaIds = installed.map { it.id }.filter(hasLibraryMetaConsent).toSet(),
                allowLocalNetwork = allowLocalNetwork(),
                configureUrls = configureUrlsFor(installed),
            )
    }

    /**
     * Persists the LAN/loopback opt-in and mirrors it into state. On failure the
     * previous value is kept and [onError] receives the failure message.
     */
    fun setAllowLocalNetwork(enabled: Boolean) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true)
            try {
                onAllowLocalNetworkChange(enabled)
                _uiState.value = _uiState.value.copy(allowLocalNetwork = enabled)
            } catch (err: Throwable) {
                onError(err.message ?: err.javaClass.simpleName)
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }

    fun install() {
        val target = _uiState.value.url.trim()
        if (target.isEmpty()) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true, configurationRequiredUrl = null)
            try {
                registry.install(target)
                val installed = registry.listInstalled()
                _uiState.value =
                    _uiState.value.copy(
                        url = "",
                        installed = installed,
                        configureUrls = configureUrlsFor(installed),
                    )
            } catch (err: AddonFetchException) {
                if (err.code == AddonFetchErrorCode.CONFIGURATION_REQUIRED) {
                    _uiState.value =
                        _uiState.value.copy(
                            configurationRequiredUrl = AddonTemplates.resolveConfigureUrl(target),
                        )
                } else {
                    onError(err.message ?: err.code.name)
                }
            } catch (err: Throwable) {
                onError(err.message ?: err.javaClass.simpleName)
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }

    /** Opens the configure page of a configurable installed addon. */
    fun configure(addonId: String) {
        val url = _uiState.value.configureUrls[addonId] ?: return
        openUrl(url)
    }

    /** Opens the configure page offered for a rejected `CONFIGURATION_REQUIRED` install. */
    fun openConfigurationRequired() {
        val url = _uiState.value.configurationRequiredUrl ?: return
        openUrl(url)
        _uiState.value = _uiState.value.copy(configurationRequiredUrl = null)
    }

    fun dismissConfigurationRequired() {
        _uiState.value = _uiState.value.copy(configurationRequiredUrl = null)
    }

    fun toggle(
        id: String,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true)
            try {
                registry.setEnabled(id, enabled)
                val installed = registry.listInstalled()
                _uiState.value =
                    _uiState.value.copy(installed = installed, configureUrls = configureUrlsFor(installed))
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }

    fun uninstall(id: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true)
            try {
                registry.uninstall(id)
                val installed = registry.listInstalled()
                _uiState.value =
                    _uiState.value.copy(installed = installed, configureUrls = configureUrlsFor(installed))
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }

    /** Moves [id] one slot up in the installed priority list; first row is a no-op. */
    fun moveUp(id: String) = move(id, AddonMoveDirection.UP)

    /** Moves [id] one slot down in the installed priority list; last row is a no-op. */
    fun moveDown(id: String) = move(id, AddonMoveDirection.DOWN)

    private fun move(
        id: String,
        direction: AddonMoveDirection,
    ) {
        val installed = _uiState.value.installed
        val index = installed.indexOfFirst { it.id == id }
        if (index < 0) return
        if (direction == AddonMoveDirection.UP && index == 0) return
        if (direction == AddonMoveDirection.DOWN && index == installed.lastIndex) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true)
            try {
                registry.move(id, direction)
                val installed = registry.listInstalled()
                _uiState.value =
                    _uiState.value.copy(installed = installed, configureUrls = configureUrlsFor(installed))
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }

    /**
     * U5: records or revokes capability-disclosure consent for [id], then
     * refreshes the consented set. Persisted durably by the caller's store.
     */
    fun setConsent(
        id: String,
        granted: Boolean,
    ) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true)
            try {
                onConsentChange(id, granted)
                val installed = registry.listInstalled()
                _uiState.value =
                    _uiState.value.copy(
                        installed = installed,
                        consentedIds = installed.map { it.id }.filter(hasConsent).toSet(),
                        configureUrls = configureUrlsFor(installed),
                    )
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }

    /**
     * Grants or revokes the `library_meta` scope for [id]: permission to tell
     * this addon which books the reader owns. Independent of [setConsent] — one
     * never grants the other.
     */
    fun setLibraryMetaConsent(
        id: String,
        granted: Boolean,
    ) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true)
            try {
                onLibraryMetaConsentChange(id, granted)
                val installed = registry.listInstalled()
                _uiState.value =
                    _uiState.value.copy(
                        installed = installed,
                        consentedIds = installed.map { it.id }.filter(hasConsent).toSet(),
                        libraryMetaIds = installed.map { it.id }.filter(hasLibraryMetaConsent).toSet(),
                        configureUrls = configureUrlsFor(installed),
                    )
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }
}
