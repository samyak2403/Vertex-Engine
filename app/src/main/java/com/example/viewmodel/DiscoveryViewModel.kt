package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProviderRepository
import com.vertex.providerengine.models.DiscoveryReport
import com.vertex.providerengine.models.DiscoveryStage
import com.vertex.providerengine.models.DiscoveryStageUpdate
import com.vertex.providerengine.models.ProviderError
import com.vertex.providerengine.models.StageStatus
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import com.vertex.providerengine.provider.DiscoveryOptions
import com.vertex.providerengine.provider.ManifestImportPreview
import com.vertex.providerengine.provider.ManifestProviderEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DiscoveryUiState(
    val inputUrl: String = "",
    val allowHttp: Boolean = false,
    val webViewMode: WebViewMode = WebViewMode.AUTO_SPA_FALLBACK,
    val userAgentProfile: UserAgentProfile = UserAgentProfile.ANDROID_CHROME,
    val enableDeepDomClustering: Boolean = true,
    val inspectSitemap: Boolean = true,
    val inspectFeeds: Boolean = true,
    val customHeaderKey: String = "",
    val customHeaderValue: String = "",
    val customHeaders: Map<String, String> = emptyMap(),
    val validationHint: String? = null,
    val isInputValid: Boolean = false,
    val isRunning: Boolean = false,
    val isCancelled: Boolean = false,
    val activeUrl: String = "",
    val stages: List<DiscoveryStageUpdate> = defaultStages(),
    val completedReport: DiscoveryReport? = null,
    val error: ProviderError? = null,
    val manifestUrlInput: String = "",
    val isLoadingManifest: Boolean = false,
    val manifestPreview: ManifestImportPreview? = null,
    val manifestError: String? = null,
    val manifestStatusMessage: String? = null,
    val importedManifestIds: Set<String> = emptySet()
) {
    companion object {
        fun defaultStages(): List<DiscoveryStageUpdate> = DiscoveryStage.entries.map {
            DiscoveryStageUpdate(stage = it, status = StageStatus.PENDING, detail = "Waiting...")
        }
    }
}

class DiscoveryViewModel(
    private val repository: ProviderRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(DiscoveryUiState())
    val uiState: StateFlow<DiscoveryUiState> = _uiState.asStateFlow()

    private var activeDiscoveryJob: Job? = null

    fun onUrlChange(newUrl: String) {
        _uiState.update { state ->
            val validation = if (newUrl.isBlank()) {
                null
            } else {
                UrlValidator.validate(newUrl, NetworkSecurityPolicy(allowHttp = state.allowHttp))
            }
            state.copy(
                inputUrl = newUrl,
                isInputValid = validation is UrlValidationResult.Valid,
                validationHint = when (validation) {
                    is UrlValidationResult.Invalid -> validation.reason
                    is UrlValidationResult.Valid -> "Ready • ${validation.normalized.normalizedUrl}"
                    null -> null
                }
            )
        }
    }

    fun onAllowHttpChange(allow: Boolean) {
        _uiState.update { it.copy(allowHttp = allow) }
        onUrlChange(_uiState.value.inputUrl)
    }

    fun onWebViewModeChange(mode: WebViewMode) {
        _uiState.update { it.copy(webViewMode = mode) }
    }

    fun onUserAgentProfileChange(profile: UserAgentProfile) {
        _uiState.update { it.copy(userAgentProfile = profile) }
    }

    fun onDeepDomClusteringChange(enabled: Boolean) {
        _uiState.update { it.copy(enableDeepDomClustering = enabled) }
    }

    fun onInspectSitemapChange(enabled: Boolean) {
        _uiState.update { it.copy(inspectSitemap = enabled) }
    }

    fun onInspectFeedsChange(enabled: Boolean) {
        _uiState.update { it.copy(inspectFeeds = enabled) }
    }

    fun onHeaderKeyChange(key: String) {
        _uiState.update { it.copy(customHeaderKey = key) }
    }

    fun onHeaderValueChange(value: String) {
        _uiState.update { it.copy(customHeaderValue = value) }
    }

    fun addCustomHeader() {
        val state = _uiState.value
        val key = state.customHeaderKey.trim()
        val value = state.customHeaderValue.trim()
        if (key.isEmpty() || value.isEmpty()) return
        _uiState.update {
            it.copy(
                customHeaders = it.customHeaders + (key to value),
                customHeaderKey = "",
                customHeaderValue = ""
            )
        }
    }

    fun removeCustomHeader(key: String) {
        _uiState.update { it.copy(customHeaders = it.customHeaders - key) }
    }

    fun startDiscovery(
        targetUrl: String,
        allowHttp: Boolean = _uiState.value.allowHttp,
        inspectSitemap: Boolean = _uiState.value.inspectSitemap,
        inspectFeeds: Boolean = _uiState.value.inspectFeeds,
        customHeaders: Map<String, String> = _uiState.value.customHeaders
    ) {
        activeDiscoveryJob?.cancel()

        val currentState = _uiState.value
        _uiState.update {
            it.copy(
                isRunning = true,
                isCancelled = false,
                activeUrl = targetUrl,
                stages = DiscoveryUiState.defaultStages(),
                completedReport = null,
                error = null
            )
        }

        val options = DiscoveryOptions(
            allowHttp = allowHttp,
            webViewMode = currentState.webViewMode,
            userAgentProfile = currentState.userAgentProfile,
            enableDeepDomClustering = currentState.enableDeepDomClustering,
            customHeaders = customHeaders,
            inspectSitemap = inspectSitemap,
            inspectFeeds = inspectFeeds
        )

        activeDiscoveryJob = viewModelScope.launch {
            try {
                val result = repository.discoverAndSaveProvider(
                    rawUrl = targetUrl,
                    options = options,
                    onStageProgress = { stageSnapshot ->
                        _uiState.update { it.copy(stages = stageSnapshot) }
                    }
                )
                _uiState.update { state ->
                    state.copy(
                        isRunning = false,
                        completedReport = result.data,
                        error = if (result.success) null else result.error
                    )
                }
            } catch (_: CancellationException) {
                _uiState.update { state ->
                    state.copy(
                        isRunning = false,
                        isCancelled = true
                    )
                }
            }
        }
    }

    fun cancelDiscovery() {
        activeDiscoveryJob?.cancel()
        activeDiscoveryJob = null
        _uiState.update { it.copy(isRunning = false, isCancelled = true) }
    }

    fun onManifestUrlChange(newUrl: String) {
        _uiState.update {
            it.copy(
                manifestUrlInput = newUrl,
                manifestError = null,
                manifestStatusMessage = null
            )
        }
    }

    fun fetchManifest() {
        val rawUrl = _uiState.value.manifestUrlInput.trim()
        if (rawUrl.isEmpty()) return
        val allowHttp = _uiState.value.allowHttp
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingManifest = true,
                    manifestError = null,
                    manifestStatusMessage = null,
                    manifestPreview = null
                )
            }
            val result = repository.fetchManifestPreview(rawUrl, allowHttp = allowHttp)
            val preview = result.data
            _uiState.update { state ->
                if (result.success && preview != null) {
                    val count = preview.entries.size
                    state.copy(
                        isLoadingManifest = false,
                        manifestPreview = preview,
                        manifestError = null,
                        manifestStatusMessage = "Found $count provider(s) in manifest."
                    )
                } else {
                    state.copy(
                        isLoadingManifest = false,
                        manifestPreview = null,
                        manifestError = result.error?.message ?: "Failed to load manifest."
                    )
                }
            }
        }
    }

    fun importManifestProvider(entry: ManifestProviderEntry) {
        val allowHttp = _uiState.value.allowHttp
        viewModelScope.launch {
            val result = repository.importManifestEntry(entry, allowHttp = allowHttp)
            _uiState.update { state ->
                if (result.success) {
                    state.copy(
                        importedManifestIds = state.importedManifestIds + entry.id,
                        manifestError = null,
                        manifestStatusMessage = "Imported '${entry.displayName}' into saved providers."
                    )
                } else {
                    state.copy(
                        manifestError = result.error?.message ?: "Could not import '${entry.displayName}'."
                    )
                }
            }
        }
    }

    fun importAllManifestProviders() {
        val entries = _uiState.value.manifestPreview?.entries.orEmpty()
        val ready = entries.filter { !it.baseUrl.isNullOrBlank() || it.bundledConfig != null }
        if (ready.isEmpty()) {
            _uiState.update {
                it.copy(manifestError = "No manifest entries contain a direct baseUrl or bundled config.")
            }
            return
        }
        val allowHttp = _uiState.value.allowHttp
        viewModelScope.launch {
            val importedIds = mutableSetOf<String>()
            for (entry in ready) {
                val res = repository.importManifestEntry(entry, allowHttp = allowHttp)
                if (res.success) {
                    importedIds.add(entry.id)
                }
            }
            _uiState.update { state ->
                state.copy(
                    importedManifestIds = state.importedManifestIds + importedIds,
                    manifestError = null,
                    manifestStatusMessage = "Imported ${importedIds.size} of ${ready.size} provider(s) into saved providers."
                )
            }
        }
    }
}
