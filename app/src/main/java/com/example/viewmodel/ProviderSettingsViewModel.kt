package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProviderRepository
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.PaginationStrategy
import com.vertex.providerengine.models.ParsingStrategy
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.provider.LiveRulePreviewResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProviderSettingsUiState(
    val config: ProviderConfig? = null,
    val nameInput: String = "",
    val enabled: Boolean = true,
    val allowHttp: Boolean = false,
    val webViewMode: WebViewMode = WebViewMode.AUTO_SPA_FALLBACK,
    val userAgentProfile: UserAgentProfile = UserAgentProfile.ANDROID_CHROME,
    val enableDeepDomClustering: Boolean = true,
    val parsingStrategy: ParsingStrategy = ParsingStrategy.AUTO,
    val paginationStrategy: PaginationStrategy = PaginationStrategy.NONE,
    val customRules: CustomSelectorRules = CustomSelectorRules(),
    val customHeaders: Map<String, String> = emptyMap(),
    val metadataMappings: Map<String, String> = emptyMap(),
    val newHeaderKey: String = "",
    val newHeaderValue: String = "",
    val isLoading: Boolean = false,
    val isTestingRules: Boolean = false,
    val livePreviewResult: LiveRulePreviewResult? = null,
    val livePreviewError: String? = null,
    val savedFeedback: String? = null,
    val deleted: Boolean = false
)

class ProviderSettingsViewModel(
    private val repository: ProviderRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProviderSettingsUiState())
    val uiState: StateFlow<ProviderSettingsUiState> = _uiState.asStateFlow()

    fun load(providerId: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    deleted = false,
                    savedFeedback = null,
                    livePreviewResult = null,
                    livePreviewError = null
                )
            }
            val cfg = repository.getProviderConfig(providerId)
            if (cfg != null) {
                _uiState.update {
                    it.copy(
                        config = cfg,
                        nameInput = cfg.name,
                        enabled = cfg.enabled,
                        allowHttp = cfg.allowHttp,
                        webViewMode = cfg.webViewMode,
                        userAgentProfile = cfg.userAgentProfile,
                        enableDeepDomClustering = cfg.enableDeepDomClustering,
                        parsingStrategy = cfg.parsingStrategy,
                        paginationStrategy = cfg.paginationStrategy,
                        customRules = cfg.customRules,
                        customHeaders = cfg.customHeaders,
                        metadataMappings = cfg.metadataMappings,
                        isLoading = false
                    )
                }
            } else {
                _uiState.update { it.copy(isLoading = false, savedFeedback = "Provider configuration not found.") }
            }
        }
    }

    fun onNameChange(value: String) = _uiState.update { it.copy(nameInput = value) }
    fun onEnabledChange(value: Boolean) = _uiState.update { it.copy(enabled = value) }
    fun onAllowHttpChange(value: Boolean) = _uiState.update { it.copy(allowHttp = value) }
    fun onWebViewModeChange(value: WebViewMode) = _uiState.update { it.copy(webViewMode = value) }
    fun onUserAgentProfileChange(value: UserAgentProfile) = _uiState.update { it.copy(userAgentProfile = value) }
    fun onDeepDomClusteringChange(value: Boolean) = _uiState.update { it.copy(enableDeepDomClustering = value) }
    fun onParsingStrategyChange(value: ParsingStrategy) = _uiState.update { it.copy(parsingStrategy = value) }
    fun onPaginationStrategyChange(value: PaginationStrategy) = _uiState.update { it.copy(paginationStrategy = value) }

    fun onCustomRulesChange(updater: (CustomSelectorRules) -> CustomSelectorRules) {
        _uiState.update { it.copy(customRules = updater(it.customRules)) }
    }

    fun onHeaderKeyChange(value: String) = _uiState.update { it.copy(newHeaderKey = value) }
    fun onHeaderValueChange(value: String) = _uiState.update { it.copy(newHeaderValue = value) }

    fun addHeader() {
        val state = _uiState.value
        val k = state.newHeaderKey.trim()
        val v = state.newHeaderValue.trim()
        if (k.isEmpty() || v.isEmpty()) return
        _uiState.update {
            it.copy(
                customHeaders = it.customHeaders + (k to v),
                newHeaderKey = "",
                newHeaderValue = ""
            )
        }
    }

    fun removeHeader(key: String) {
        _uiState.update { it.copy(customHeaders = it.customHeaders - key) }
    }

    fun runLiveRulePreview() {
        val current = _uiState.value.config ?: return
        val state = _uiState.value
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isTestingRules = true,
                    livePreviewResult = null,
                    livePreviewError = null
                )
            }
            val result = repository.previewCustomRules(
                targetUrl = current.baseUrl,
                rules = state.customRules,
                allowHttp = state.allowHttp,
                userAgentProfile = state.userAgentProfile,
                customHeaders = state.customHeaders
            )
            if (result.success && result.data != null) {
                _uiState.update {
                    it.copy(
                        isTestingRules = false,
                        livePreviewResult = result.data,
                        livePreviewError = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isTestingRules = false,
                        livePreviewError = result.error?.message ?: "Live preview failed."
                    )
                }
            }
        }
    }

    fun saveChanges() {
        val current = _uiState.value.config ?: return
        val state = _uiState.value
        val previewPosts = state.livePreviewResult?.extractedPosts.orEmpty()
        val updatedReport = if (previewPosts.isNotEmpty() && current.lastReport != null) {
            current.lastReport!!.copy(
                initialPosts = previewPosts
            )
        } else {
            current.lastReport
        }

        val updated = current.copy(
            name = state.nameInput.trim().ifEmpty { current.name },
            enabled = state.enabled,
            allowHttp = state.allowHttp,
            webViewMode = state.webViewMode,
            userAgentProfile = state.userAgentProfile,
            enableDeepDomClustering = state.enableDeepDomClustering,
            parsingStrategy = if (state.customRules.hasAnyRules) ParsingStrategy.CUSTOM_SELECTORS_FIRST else state.parsingStrategy,
            paginationStrategy = state.paginationStrategy,
            customRules = state.customRules,
            customHeaders = state.customHeaders,
            metadataMappings = state.metadataMappings,
            lastReport = updatedReport
        )
        viewModelScope.launch {
            repository.updateProviderConfig(updated)
            _uiState.update { it.copy(config = updated, savedFeedback = "Configuration and custom rules saved locally.") }
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            repository.clearCache()
            _uiState.update { it.copy(savedFeedback = "Provider response cache cleared.") }
        }
    }

    fun deleteProvider() {
        val id = _uiState.value.config?.id ?: return
        viewModelScope.launch {
            repository.deleteProvider(id)
            _uiState.update { it.copy(deleted = true) }
        }
    }

    fun consumeFeedback() {
        _uiState.update { it.copy(savedFeedback = null) }
    }
}
