package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProviderRepository
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.provider.DynamicWebsiteProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProviderBrowserUiState(
    val providerConfig: ProviderConfig? = null,
    val catalogs: List<CatalogItem> = emptyList(),
    val selectedCatalog: CatalogItem? = null,
    val posts: List<MediaPost> = emptyList(),
    val currentPage: Int = 1,
    val hasNextPage: Boolean = false,
    val isLoadingCatalog: Boolean = false,
    val isLoadingMore: Boolean = false,
    val catalogError: String? = null,
    val catalogWarnings: List<String> = emptyList(),
    // Search state
    val searchQuery: String = "",
    val searchResults: List<MediaPost> = emptyList(),
    val searchPage: Int = 1,
    val searchHasNextPage: Boolean = false,
    val isSearching: Boolean = false,
    val hasSearched: Boolean = false,
    val searchError: String? = null,
    val searchWarnings: List<String> = emptyList()
)

class CatalogBrowserViewModel(
    private val repository: ProviderRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProviderBrowserUiState())
    val uiState: StateFlow<ProviderBrowserUiState> = _uiState.asStateFlow()

    private var loadedProviderId: String? = null
    private var postsJob: Job? = null
    private var searchJob: Job? = null

    fun loadProvider(providerId: String, forceRefresh: Boolean = false) {
        if (!forceRefresh && loadedProviderId == providerId && _uiState.value.providerConfig != null) {
            return
        }
        loadedProviderId = providerId

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingCatalog = true,
                    catalogError = null,
                    catalogWarnings = emptyList()
                )
            }
            val config = repository.getProviderConfig(providerId)
            if (config == null) {
                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        catalogError = "Saved provider configuration could not be found."
                    )
                }
                return@launch
            }

            val catalogResult = repository.getCatalog(providerId)
            val catalogs = catalogResult.data.orEmpty()
            val initialPosts = config.lastReport?.initialPosts.orEmpty()
            val selected = catalogs.firstOrNull()

            _uiState.update {
                it.copy(
                    providerConfig = config,
                    catalogs = catalogs,
                    selectedCatalog = selected,
                    posts = initialPosts,
                    currentPage = 1,
                    hasNextPage = config.lastReport?.paginationInfo?.supported == true,
                    isLoadingCatalog = false
                )
            }

            if (initialPosts.isEmpty() && selected != null) {
                loadPostsForCatalog(providerId, selected, page = 1, append = false)
            }
        }
    }

    fun selectCatalog(providerId: String, item: CatalogItem) {
        _uiState.update { it.copy(selectedCatalog = item) }
        loadPostsForCatalog(providerId, item, page = 1, append = false)
    }

    fun loadNextPage(providerId: String) {
        val state = _uiState.value
        val selected = state.selectedCatalog ?: return
        if (state.isLoadingMore || !state.hasNextPage) return
        loadPostsForCatalog(providerId, selected, page = state.currentPage + 1, append = true)
    }

    private fun loadPostsForCatalog(
        providerId: String,
        catalog: CatalogItem,
        page: Int,
        append: Boolean
    ) {
        postsJob?.cancel()
        postsJob = viewModelScope.launch {
            _uiState.update {
                if (append) {
                    it.copy(isLoadingMore = true, catalogError = null)
                } else {
                    it.copy(isLoadingCatalog = true, catalogError = null, catalogWarnings = emptyList())
                }
            }

            val result = repository.getPosts(providerId, catalog.filter, page)
            if (result.success && result.data != null) {
                val pageData = result.data!!
                _uiState.update { state ->
                    val merged = if (append) {
                        DynamicWebsiteProvider.deduplicatePosts(state.posts + pageData.items)
                    } else {
                        pageData.items
                    }
                    state.copy(
                        posts = merged,
                        currentPage = page,
                        hasNextPage = pageData.hasNextPage,
                        isLoadingCatalog = false,
                        isLoadingMore = false,
                        catalogWarnings = result.warnings
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        isLoadingMore = false,
                        catalogError = result.error?.message ?: "Unable to fetch catalog items."
                    )
                }
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun executeSearch(providerId: String, page: Int = 1, append: Boolean = false) {
        val query = _uiState.value.searchQuery.trim()
        if (query.isEmpty()) return

        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSearching = true,
                    hasSearched = true,
                    searchError = null,
                    searchWarnings = emptyList()
                )
            }
            val result = repository.search(providerId, query, page)
            if (result.success && result.data != null) {
                val pageData = result.data!!
                _uiState.update { state ->
                    val merged = if (append) {
                        DynamicWebsiteProvider.deduplicatePosts(state.searchResults + pageData.items)
                    } else {
                        pageData.items
                    }
                    state.copy(
                        searchResults = merged,
                        searchPage = page,
                        searchHasNextPage = pageData.hasNextPage,
                        isSearching = false,
                        searchWarnings = result.warnings
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        searchError = result.error?.message ?: "Search failed."
                    )
                }
            }
        }
    }
}
