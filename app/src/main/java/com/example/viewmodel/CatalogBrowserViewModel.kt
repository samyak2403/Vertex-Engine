package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProviderRepository
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.provider.DynamicWebsiteProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

data class HomeCategoryRail(
    val id: String,
    val title: String,
    val catalog: CatalogItem?,
    val posts: List<MediaPost>
)

enum class CatalogLayoutMode {
    RAILS,
    GRID
}

data class ProviderBrowserUiState(
    val providerConfig: ProviderConfig? = null,
    val catalogs: List<CatalogItem> = emptyList(),
    val selectedCatalog: CatalogItem? = null,
    val subCategories: List<CatalogItem> = emptyList(),
    val selectedSubCategory: CatalogItem? = null,
    val categoryDrillStack: List<CatalogItem> = emptyList(),
    val posts: List<MediaPost> = emptyList(),
    val homeRails: List<HomeCategoryRail> = emptyList(),
    val isLoadingHomeRails: Boolean = false,
    val layoutMode: CatalogLayoutMode = CatalogLayoutMode.RAILS,
    val categorySearchQuery: String = "",
    val currentPage: Int = 1,
    val hasNextPage: Boolean = false,
    val isLoadingCatalog: Boolean = false,
    val isRefreshingCatalog: Boolean = false,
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
) {
    val activeCatalogItem: CatalogItem?
        get() = categoryDrillStack.lastOrNull() ?: selectedSubCategory ?: selectedCatalog

    val activeBrowseUrl: String?
        get() = activeCatalogItem?.sourceUrl
            ?: activeCatalogItem?.filter?.substringBefore("#")
            ?: providerConfig?.baseUrl

    val isViewingHome: Boolean
        get() = categoryDrillStack.isEmpty() &&
            selectedSubCategory == null &&
            (selectedCatalog == null || selectedCatalog.isHome || selectedCatalog.id == "all_items")

    val parentDrillTitle: String
        get() = when {
            categoryDrillStack.size >= 2 -> categoryDrillStack[categoryDrillStack.size - 2].title
            selectedSubCategory != null -> selectedSubCategory.title
            else -> selectedCatalog?.title ?: "Categories"
        }
}

class CatalogBrowserViewModel(
    private val repository: ProviderRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProviderBrowserUiState())
    val uiState: StateFlow<ProviderBrowserUiState> = _uiState.asStateFlow()

    private var loadedProviderId: String? = null
    private var postsJob: Job? = null
    private var railsJob: Job? = null
    private var searchJob: Job? = null

    fun loadProvider(providerId: String, forceRefresh: Boolean = false) {
        if (!forceRefresh && loadedProviderId == providerId && _uiState.value.providerConfig != null) {
            return
        }
        loadedProviderId = providerId
        postsJob?.cancel()
        railsJob?.cancel()

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingCatalog = true,
                    isRefreshingCatalog = forceRefresh,
                    catalogError = null,
                    catalogWarnings = emptyList(),
                    subCategories = emptyList(),
                    selectedSubCategory = null,
                    categoryDrillStack = emptyList()
                )
            }
            val config = repository.getProviderConfig(providerId)
            if (config == null) {
                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        isRefreshingCatalog = false,
                        catalogError = "Saved provider configuration could not be found."
                    )
                }
                return@launch
            }

            val catalogResult = repository.getCatalog(providerId, forceRefresh = forceRefresh)
            val catalogs = catalogResult.data.orEmpty()
            val initialPosts = if (forceRefresh) emptyList() else config.lastReport?.initialPosts.orEmpty()
            val homeCatalog = catalogs.firstOrNull { it.isHome || it.id == "all_items" } ?: catalogs.firstOrNull()
            val inlineRails = buildInlineRails(initialPosts, catalogs)

            _uiState.update {
                it.copy(
                    providerConfig = config,
                    catalogs = catalogs,
                    selectedCatalog = homeCatalog,
                    subCategories = emptyList(),
                    selectedSubCategory = null,
                    posts = initialPosts,
                    homeRails = inlineRails,
                    layoutMode = if (inlineRails.size >= 2 || catalogs.count { !it.isHome } >= 2) {
                        CatalogLayoutMode.RAILS
                    } else {
                        CatalogLayoutMode.GRID
                    },
                    currentPage = 1,
                    hasNextPage = config.lastReport?.paginationInfo?.supported == true,
                    isLoadingCatalog = false,
                    isRefreshingCatalog = false,
                    catalogWarnings = catalogResult.warnings
                )
            }

            if ((initialPosts.isEmpty() || forceRefresh) && homeCatalog != null) {
                loadPostsForCatalog(
                    providerId = providerId,
                    catalog = homeCatalog,
                    page = 1,
                    append = false,
                    forceRefresh = forceRefresh,
                    isSubCategory = false
                )
            } else {
                ensureHomeRailsPopulated(providerId, catalogs, initialPosts)
            }
        }
    }

    fun refreshCurrentView(providerId: String) {
        val state = _uiState.value
        val active = state.activeCatalogItem
        if (state.isViewingHome || active == null) {
            loadProvider(providerId, forceRefresh = true)
        } else {
            viewModelScope.launch {
                _uiState.update { it.copy(isRefreshingCatalog = true) }
                val catalogRes = repository.getCatalog(providerId, forceRefresh = true)
                if (catalogRes.success && !catalogRes.data.isNullOrEmpty()) {
                    _uiState.update { it.copy(catalogs = catalogRes.data!!) }
                }
                loadPostsForCatalog(
                    providerId = providerId,
                    catalog = active,
                    page = 1,
                    append = false,
                    forceRefresh = true,
                    isSubCategory = state.selectedSubCategory != null
                )
            }
        }
    }

    fun selectCatalog(providerId: String, item: CatalogItem) {
        val isHome = item.isHome || item.id == "all_items"
        _uiState.update { state ->
            state.copy(
                selectedCatalog = item,
                selectedSubCategory = null,
                categoryDrillStack = emptyList(),
                subCategories = if (isHome) emptyList() else state.subCategories,
                layoutMode = if (isHome && (state.homeRails.isNotEmpty() || state.catalogs.count { !it.isHome } >= 2)) {
                    CatalogLayoutMode.RAILS
                } else {
                    CatalogLayoutMode.GRID
                }
            )
        }
        loadPostsForCatalog(
            providerId = providerId,
            catalog = item,
            page = 1,
            append = false,
            forceRefresh = false,
            isSubCategory = false
        )
    }

    fun selectSubCategory(providerId: String, subCategory: CatalogItem?) {
        val parent = _uiState.value.selectedCatalog ?: return
        _uiState.update {
            it.copy(
                selectedSubCategory = subCategory,
                categoryDrillStack = emptyList(),
                layoutMode = CatalogLayoutMode.GRID
            )
        }
        val target = subCategory ?: parent
        loadPostsForCatalog(
            providerId = providerId,
            catalog = target,
            page = 1,
            append = false,
            forceRefresh = false,
            isSubCategory = subCategory != null
        )
    }

    /**
     * Drills into a clicked category/directory card (e.g., `/cat/30`, `/movies/action`, `/genre/comedy`)
     * directly inside the catalog browser so its video list loads immediately.
     */
    fun drillIntoCategory(providerId: String, post: MediaPost) {
        val drillItem = CatalogItem(
            id = "drill_${post.contentUrl.hashCode()}",
            title = post.title,
            category = post.title,
            filter = post.contentUrl,
            page = 1,
            sourceUrl = post.contentUrl,
            itemCount = post.itemCount,
            group = "Categories",
            isHome = false
        )
        _uiState.update { state ->
            val dedupedStack = state.categoryDrillStack.filterNot {
                it.filter.trimEnd('/').equals(drillItem.filter.trimEnd('/'), ignoreCase = true)
            }
            state.copy(
                categoryDrillStack = (dedupedStack + drillItem).takeLast(8),
                layoutMode = CatalogLayoutMode.GRID
            )
        }
        loadPostsForCatalog(
            providerId = providerId,
            catalog = drillItem,
            page = 1,
            append = false,
            forceRefresh = false,
            isSubCategory = false
        )
    }

    /**
     * Steps back one level in the category drill-down trail. Returns true if handled.
     */
    fun navigateUpCategoryDrill(providerId: String): Boolean {
        val currentStack = _uiState.value.categoryDrillStack
        if (currentStack.isEmpty()) return false
        val nextStack = currentStack.dropLast(1)
        _uiState.update { it.copy(categoryDrillStack = nextStack) }
        val target = nextStack.lastOrNull()
            ?: _uiState.value.selectedSubCategory
            ?: _uiState.value.selectedCatalog
            ?: return true
        loadPostsForCatalog(
            providerId = providerId,
            catalog = target,
            page = 1,
            append = false,
            forceRefresh = false,
            isSubCategory = nextStack.isEmpty() && _uiState.value.selectedSubCategory != null
        )
        return true
    }

    fun setLayoutMode(mode: CatalogLayoutMode) {
        _uiState.update { it.copy(layoutMode = mode) }
    }

    fun onCategorySearchQueryChange(query: String) {
        _uiState.update { it.copy(categorySearchQuery = query) }
    }

    fun loadNextPage(providerId: String) {
        val state = _uiState.value
        val active = state.activeCatalogItem ?: return
        if (state.isLoadingMore || !state.hasNextPage) return
        loadPostsForCatalog(
            providerId = providerId,
            catalog = active,
            page = state.currentPage + 1,
            append = true,
            forceRefresh = false,
            isSubCategory = state.selectedSubCategory != null
        )
    }

    private fun loadPostsForCatalog(
        providerId: String,
        catalog: CatalogItem,
        page: Int,
        append: Boolean,
        forceRefresh: Boolean,
        isSubCategory: Boolean
    ) {
        postsJob?.cancel()
        postsJob = viewModelScope.launch {
            _uiState.update {
                if (append) {
                    it.copy(isLoadingMore = true, catalogError = null)
                } else {
                    it.copy(
                        isLoadingCatalog = true,
                        catalogError = null,
                        catalogWarnings = emptyList()
                    )
                }
            }

            val result = repository.getPosts(
                providerId = providerId,
                filter = catalog.filter,
                page = page,
                forceRefresh = forceRefresh
            )
            if (result.success && result.data != null) {
                val pageData = result.data!!
                _uiState.update { state ->
                    val merged = if (append) {
                        DynamicWebsiteProvider.deduplicatePosts(state.posts + pageData.items)
                    } else {
                        pageData.items
                    }
                    val updatedSubCategories = when {
                        catalog.isHome || catalog.id == "all_items" -> emptyList()
                        isSubCategory -> if (pageData.subCategories.isNotEmpty() && state.subCategories.isEmpty()) {
                            pageData.subCategories
                        } else {
                            state.subCategories
                        }
                        append -> state.subCategories
                        else -> pageData.subCategories
                    }
                    val updatedInlineRails = if (catalog.isHome || catalog.id == "all_items") {
                        val inline = buildInlineRails(merged, state.catalogs)
                        if (inline.isNotEmpty()) inline else state.homeRails
                    } else {
                        state.homeRails
                    }
                    state.copy(
                        posts = merged,
                        subCategories = updatedSubCategories,
                        homeRails = updatedInlineRails,
                        currentPage = page,
                        hasNextPage = pageData.hasNextPage && (!append || merged.size > state.posts.size),
                        isLoadingCatalog = false,
                        isRefreshingCatalog = false,
                        isLoadingMore = false,
                        catalogWarnings = result.warnings
                    )
                }
                if (!append && (catalog.isHome || catalog.id == "all_items")) {
                    ensureHomeRailsPopulated(providerId, _uiState.value.catalogs, pageData.items)
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        isRefreshingCatalog = false,
                        isLoadingMore = false,
                        catalogError = result.error?.message ?: "Unable to fetch catalog items.",
                        catalogWarnings = result.warnings
                    )
                }
            }
        }
    }

    private fun ensureHomeRailsPopulated(
        providerId: String,
        catalogs: List<CatalogItem>,
        homePosts: List<MediaPost>
    ) {
        val inlineRails = buildInlineRails(homePosts, catalogs)
        val nonHomeCatalogs = catalogs
            .filterNot { it.isHome || it.id == "all_items" || it.filter.contains("#section=") }
            .take(4)

        if (inlineRails.size >= 2 || nonHomeCatalogs.isEmpty()) {
            _uiState.update { it.copy(homeRails = inlineRails, isLoadingHomeRails = false) }
            return
        }

        railsJob?.cancel()
        railsJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingHomeRails = true) }
            val fetchedRails = coroutineScope {
                nonHomeCatalogs.take(3).map { cat ->
                    async {
                        val res = repository.getPosts(providerId, cat.filter, page = 1, forceRefresh = false)
                        val items = res.data?.items.orEmpty()
                        if (items.isNotEmpty()) {
                            HomeCategoryRail(
                                id = "rail_${cat.id}",
                                title = cat.title,
                                catalog = cat,
                                posts = items.take(12)
                            )
                        } else {
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
            }

            val combined = (inlineRails + fetchedRails)
                .distinctBy { it.title.lowercase(Locale.ROOT) }

            _uiState.update { state ->
                state.copy(
                    homeRails = combined,
                    isLoadingHomeRails = false
                )
            }
        }
    }

    private fun buildInlineRails(
        posts: List<MediaPost>,
        catalogs: List<CatalogItem>
    ): List<HomeCategoryRail> {
        if (posts.isEmpty()) return emptyList()
        val catalogByTitle = catalogs.associateBy { it.title.trim().lowercase(Locale.ROOT) }

        val grouped = linkedMapOf<String, MutableList<MediaPost>>()
        for (post in posts) {
            val bucket = post.category?.trim()?.takeIf { it.length in 2..36 }
                ?: post.genres.firstOrNull()?.trim()?.takeIf { it.length in 2..36 }
                ?: continue
            grouped.getOrPut(bucket) { mutableListOf() }.add(post)
        }

        return grouped.entries
            .filter { it.value.size >= 2 }
            .sortedByDescending { it.value.size }
            .take(6)
            .map { (sectionTitle, sectionPosts) ->
                val matchedCatalog = catalogByTitle[sectionTitle.lowercase(Locale.ROOT)]
                HomeCategoryRail(
                    id = "inline_${sectionTitle.lowercase(Locale.ROOT).hashCode()}",
                    title = sectionTitle,
                    catalog = matchedCatalog,
                    posts = sectionPosts.take(12)
                )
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
