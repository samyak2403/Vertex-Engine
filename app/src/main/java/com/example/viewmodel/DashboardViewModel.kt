package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProviderRepository
import com.example.data.ThemePreferencesRepository
import com.example.ui.theme.ThemeMode
import com.vertex.providerengine.models.ProviderConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DashboardUiState(
    val providers: List<ProviderConfig> = emptyList(),
    val activeProviderCount: Int = 0,
    val totalDiscoveredSources: Int = 0,
    val totalDiscoveredItems: Int = 0,
    val cachedResponseCount: Int = 0,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val statusMessage: String? = null
)

class DashboardViewModel(
    private val repository: ProviderRepository,
    private val themePreferences: ThemePreferencesRepository
) : ViewModel() {

    private val cacheCount = MutableStateFlow(0)
    private val statusMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<DashboardUiState> = combine(
        repository.observeSavedProviders(),
        themePreferences.themeMode,
        cacheCount,
        statusMessage
    ) { providers, theme, cached, message ->
        DashboardUiState(
            providers = providers,
            activeProviderCount = providers.count { it.enabled },
            totalDiscoveredSources = providers.sumOf { it.discoveredEndpoints.size },
            totalDiscoveredItems = providers.sumOf { it.lastReport?.initialPosts?.size ?: 0 },
            cachedResponseCount = cached,
            themeMode = theme,
            statusMessage = message
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DashboardUiState()
    )

    init {
        refreshCacheCount()
    }

    fun refreshCacheCount() {
        viewModelScope.launch {
            cacheCount.value = repository.cachedItemCount()
        }
    }

    fun toggleProviderEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch {
            repository.setProviderEnabled(providerId, enabled)
        }
    }

    fun deleteProvider(providerId: String) {
        viewModelScope.launch {
            repository.deleteProvider(providerId)
            statusMessage.value = "Removed provider configuration."
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            repository.clearCache()
            cacheCount.value = 0
            statusMessage.value = "Local discovery cache cleared."
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            themePreferences.setThemeMode(mode)
        }
    }

    fun consumeStatusMessage() {
        statusMessage.value = null
    }
}
