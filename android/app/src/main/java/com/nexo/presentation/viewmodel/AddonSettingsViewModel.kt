package com.nexo.presentation.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.data.remote.addons.AddonMoveDirection
import com.nexo.data.remote.addons.AddonRegistryLike
import com.nexo.data.remote.addons.InstalledAddonRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AddonSettingsUiState(
    val url: String = "",
    val installed: List<InstalledAddonRow> = emptyList(),
    val isBusy: Boolean = false,
    /** U5: addon ids with recorded capability-disclosure consent. */
    val consentedIds: Set<String> = emptySet(),
    /** Addon ids holding the `library_meta` grant (who may see which books are owned). */
    val libraryMetaIds: Set<String> = emptySet(),
    /** Opt-in allowing addons to reach LAN/loopback endpoints; defaults to off. */
    val allowLocalNetwork: Boolean = false,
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
) : ViewModel() {
    private val _uiState = MutableStateFlow(AddonSettingsUiState())
    val uiState: StateFlow<AddonSettingsUiState> = _uiState.asStateFlow()

    fun onUrlChange(value: String) {
        _uiState.value = _uiState.value.copy(url = value)
    }

    fun refresh() {
        viewModelScope.launch {
            val installed = registry.listInstalled()
            _uiState.value =
                _uiState.value.copy(
                    installed = installed,
                    consentedIds = installed.map { it.id }.filter(hasConsent).toSet(),
                    libraryMetaIds = installed.map { it.id }.filter(hasLibraryMetaConsent).toSet(),
                    allowLocalNetwork = allowLocalNetwork(),
                )
        }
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
            _uiState.value = _uiState.value.copy(isBusy = true)
            try {
                registry.install(target)
                _uiState.value = _uiState.value.copy(url = "", installed = registry.listInstalled())
            } catch (err: Throwable) {
                onError(err.message ?: err.javaClass.simpleName)
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }

    fun toggle(
        id: String,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true)
            try {
                registry.setEnabled(id, enabled)
                _uiState.value = _uiState.value.copy(installed = registry.listInstalled())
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
                _uiState.value = _uiState.value.copy(installed = registry.listInstalled())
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
                _uiState.value = _uiState.value.copy(installed = registry.listInstalled())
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
                    )
            } finally {
                _uiState.value = _uiState.value.copy(isBusy = false)
            }
        }
    }
}
