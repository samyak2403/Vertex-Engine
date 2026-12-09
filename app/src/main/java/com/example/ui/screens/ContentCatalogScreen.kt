package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.AllCategoriesBottomSheet
import com.example.ui.components.EndpointFallbackCard
import com.example.ui.components.HomeCategoryRailsList
import com.example.ui.components.MediaPosterCard
import com.example.ui.components.OpenLiveCategoryBrowserButton
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.components.SubCategoryFilterRow
import com.example.viewmodel.CatalogLayoutMode
import com.example.viewmodel.ProviderBrowserUiState
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.MediaPost

@Composable
fun ContentCatalogScreen(
    uiState: ProviderBrowserUiState,
    onNavigateBack: () -> Unit,
    onSelectCatalog: (CatalogItem) -> Unit,
    onSelectSubCategory: (CatalogItem?) -> Unit,
    onRefreshCatalog: () -> Unit,
    onSetLayoutMode: (CatalogLayoutMode) -> Unit,
    onCategorySearchQueryChange: (String) -> Unit,
    onLoadNextPage: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMediaDetails: (MediaPost) -> Unit,
    onQuickPlay: (MediaPost) -> Unit,
    onOpenCategoryInLiveBrowser: (url: String, title: String) -> Unit,
    onOpenCategoryPost: (MediaPost) -> Unit = onOpenMediaDetails,
    onNavigateUpCategoryDrill: () -> Boolean = { false }
) {
    BackHandler(enabled = uiState.categoryDrillStack.isNotEmpty()) {
        onNavigateUpCategoryDrill()
    }
    var selectedType by remember(uiState.activeCatalogItem?.id) { mutableStateOf<ContentType?>(null) }
    var showAllCategoriesSheet by remember { mutableStateOf(false) }

    val catalogTabs = remember(uiState.catalogs) {
        uiState.catalogs.filter { !it.isGenreBucket || it.isHome }
    }
    val genreTabs = remember(uiState.catalogs) {
        uiState.catalogs.filter { it.isGenreBucket && !it.isHome }
    }
    var showGenresTab by remember(uiState.providerConfig?.id) { mutableStateOf(false) }
    val activeShowGenres = showGenresTab && genreTabs.isNotEmpty()
    val visibleChipItems = if (activeShowGenres) genreTabs else catalogTabs.ifEmpty { uiState.catalogs }

    val filteredPosts = remember(uiState.posts, selectedType) {
        if (selectedType == null) uiState.posts else uiState.posts.filter { it.contentType == selectedType }
    }
    val availableTypes = remember(uiState.posts) {
        uiState.posts.map { it.contentType }.distinct().filter { it != ContentType.UNKNOWN }
    }

    val activeTitle = uiState.activeCatalogItem?.title ?: "Home"
    val showHomeRails = uiState.isViewingHome &&
        uiState.layoutMode == CatalogLayoutMode.RAILS &&
        selectedType == null &&
        uiState.homeRails.isNotEmpty()

    if (showAllCategoriesSheet) {
        AllCategoriesBottomSheet(
            catalogs = uiState.catalogs,
            selectedCatalog = uiState.selectedCatalog,
            searchQuery = uiState.categorySearchQuery,
            onSearchQueryChange = onCategorySearchQueryChange,
            onSelectCatalog = { chosen ->
                showGenresTab = chosen.isGenreBucket && !chosen.isHome && genreTabs.isNotEmpty()
                onSelectCatalog(chosen)
            },
            onDismiss = { showAllCategoriesSheet = false }
        )
    }

    Scaffold(
        topBar = {
            StudioTopBar(
                title = uiState.providerConfig?.name ?: stringResource(R.string.content_catalog_title),
                subtitle = "$activeTitle • ${filteredPosts.size} items • Page ${uiState.currentPage}",
                onNavigateBack = {
                    if (!onNavigateUpCategoryDrill()) {
                        onNavigateBack()
                    }
                },
                actions = {
                    if (uiState.isViewingHome && uiState.homeRails.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                val next = if (uiState.layoutMode == CatalogLayoutMode.RAILS) {
                                    CatalogLayoutMode.GRID
                                } else {
                                    CatalogLayoutMode.RAILS
                                }
                                onSetLayoutMode(next)
                            },
                            modifier = Modifier.testTag("catalog_layout_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (uiState.layoutMode == CatalogLayoutMode.RAILS) {
                                    Icons.Default.GridView
                                } else {
                                    Icons.Default.ViewCarousel
                                },
                                contentDescription = stringResource(
                                    if (uiState.layoutMode == CatalogLayoutMode.RAILS) {
                                        R.string.catalog_layout_grid
                                    } else {
                                        R.string.catalog_layout_rails
                                    }
                                )
                            )
                        }
                    }

                    if (uiState.catalogs.isNotEmpty()) {
                        IconButton(
                            onClick = { showAllCategoriesSheet = true },
                            modifier = Modifier.testTag("catalog_all_categories_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Category,
                                contentDescription = stringResource(R.string.catalog_all_categories)
                            )
                        }
                    }

                    IconButton(
                        onClick = onRefreshCatalog,
                        enabled = !uiState.isLoadingCatalog && !uiState.isRefreshingCatalog,
                        modifier = Modifier.testTag("catalog_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.catalog_refresh)
                        )
                    }

                    IconButton(
                        onClick = onOpenSearch,
                        modifier = Modifier.testTag("catalog_search_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = stringResource(R.string.search_title)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Separate Catalog vs. Genres tab switcher (Vertex provider parity)
            if (genreTabs.isNotEmpty() && catalogTabs.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = !activeShowGenres,
                        onClick = { showGenresTab = false },
                        label = {
                            Text("${stringResource(R.string.catalog_tab_catalog)} (${catalogTabs.size})")
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.testTag("catalog_mode_catalog")
                    )
                    FilterChip(
                        selected = activeShowGenres,
                        onClick = { showGenresTab = true },
                        label = {
                            Text("${stringResource(R.string.catalog_tab_genres)} (${genreTabs.size})")
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.LocalOffer,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.testTag("catalog_mode_genres")
                    )
                }
            }

            // Primary category or genre chips bar with quick "All Categories" trigger
            if (uiState.catalogs.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (uiState.catalogs.size > 3) {
                        item(key = "all_categories_chip") {
                            AssistChip(
                                onClick = { showAllCategoriesSheet = true },
                                label = {
                                    Text("${stringResource(R.string.catalog_all_categories)} (${uiState.catalogs.size})")
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Category,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("catalog_all_categories_chip")
                            )
                        }
                    }

                    items(visibleChipItems, key = { it.id }) { catalog ->
                        FilterChip(
                            selected = uiState.selectedCatalog?.id == catalog.id,
                            onClick = { onSelectCatalog(catalog) },
                            label = {
                                Text(
                                    text = catalog.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier.testTag("catalog_chip_${catalog.id}")
                        )
                    }

                    uiState.activeBrowseUrl?.let { liveUrl ->
                        item(key = "live_browser_chip") {
                            AssistChip(
                                onClick = { onOpenCategoryInLiveBrowser(liveUrl, activeTitle) },
                                label = { Text(stringResource(R.string.catalog_live_browser_short)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Public,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("catalog_live_browser_chip")
                            )
                        }
                    }
                }
            }

            // Category Drill-Down Breadcrumb Bar (shown when user drills into a category card)
            AnimatedVisibility(visible = uiState.categoryDrillStack.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("category_drill_breadcrumb"),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TextButton(
                            onClick = { onNavigateUpCategoryDrill() },
                            modifier = Modifier.testTag("category_drill_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.catalog_back_to_parent, uiState.parentDrillTitle),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.size(6.dp))
                            Text(
                                text = stringResource(R.string.catalog_back_to_parent, uiState.parentDrillTitle),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = uiState.categoryDrillStack.lastOrNull()?.title.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                    }
                }
            }

            // Auto-discovered sub-categories row when clicking any category
            SubCategoryFilterRow(
                parentTitle = uiState.activeCatalogItem?.title ?: "Category",
                subCategories = uiState.subCategories,
                selectedSubCategory = uiState.selectedSubCategory,
                onSelectSubCategory = onSelectSubCategory
            )

            // Secondary content-type filter when multiple media types exist in grid mode
            if (!showHomeRails && availableTypes.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        FilterChip(
                            selected = selectedType == null,
                            onClick = { selectedType = null },
                            label = { Text("All Types") }
                        )
                    }
                    items(availableTypes) { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = { selectedType = type },
                            label = { Text(type.name) }
                        )
                    }
                }
            }

            if (uiState.catalogWarnings.isNotEmpty()) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    StudioWarningBanner(message = uiState.catalogWarnings.joinToString("\n"))
                }
            }

            if (uiState.catalogError != null && filteredPosts.isNotEmpty()) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    StudioWarningBanner(message = uiState.catalogError, isError = true)
                }
            }

            when {
                uiState.isLoadingCatalog -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.catalog_loading),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                showHomeRails -> {
                    HomeCategoryRailsList(
                        rails = uiState.homeRails,
                        allPosts = uiState.posts,
                        totalCategoryCount = uiState.catalogs.size,
                        isLoadingRails = uiState.isLoadingHomeRails,
                        hasNextPage = uiState.hasNextPage,
                        isLoadingMore = uiState.isLoadingMore,
                        onSeeAllCategory = onSelectCatalog,
                        onOpenAllCategories = { showAllCategoriesSheet = true },
                        onSwitchToGrid = { onSetLayoutMode(CatalogLayoutMode.GRID) },
                        onLoadNextPage = onLoadNextPage,
                        onOpenMediaDetails = onOpenMediaDetails,
                        onQuickPlay = onQuickPlay,
                        onOpenCategoryPost = onOpenCategoryPost
                    )
                }

                filteredPosts.isEmpty() && uiState.catalogError != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        val liveUrl = uiState.activeBrowseUrl
                        EndpointFallbackCard(
                            errorMessage = uiState.catalogError,
                            targetUrl = liveUrl,
                            title = stringResource(R.string.fallback_catalog_unavailable_title),
                            onOpenLiveBrowser = liveUrl?.let { url ->
                                { onOpenCategoryInLiveBrowser(url, activeTitle) }
                            },
                            onSearchProvider = onOpenSearch,
                            onRetry = onRefreshCatalog,
                            testTagPrefix = "catalog_fallback"
                        )
                    }
                }

                filteredPosts.isEmpty() -> {
                    Box(modifier = Modifier.padding(16.dp)) {
                        StudioEmptyState(
                            icon = Icons.Default.GridView,
                            title = stringResource(R.string.catalog_empty_title),
                            body = stringResource(R.string.catalog_empty_body),
                            action = uiState.activeBrowseUrl?.let { liveUrl ->
                                {
                                    OpenLiveCategoryBrowserButton(
                                        onClick = { onOpenCategoryInLiveBrowser(liveUrl, activeTitle) }
                                    )
                                }
                            }
                        )
                    }
                }

                else -> {
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val columns = when {
                            maxWidth >= 900.dp -> 4
                            maxWidth >= 600.dp -> 3
                            else -> 2
                        }
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(columns),
                            contentPadding = PaddingValues(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(filteredPosts, key = { it.id }) { post ->
                                MediaPosterCard(
                                    post = post,
                                    onClick = {
                                        if (post.isCategoryCard) {
                                            onOpenCategoryPost(post)
                                        } else {
                                            onOpenMediaDetails(post)
                                        }
                                    },
                                    onQuickPlay = if (post.isCategoryCard) null else ({ onQuickPlay(post) })
                                )
                            }

                            if (uiState.hasNextPage) {
                                item(span = { GridItemSpan(columns) }) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (uiState.isLoadingMore) {
                                            CircularProgressIndicator(modifier = Modifier.size(28.dp))
                                        } else {
                                            OutlinedButton(
                                                onClick = onLoadNextPage,
                                                modifier = Modifier.testTag("load_next_page_button")
                                            ) {
                                                Text("Load Page ${uiState.currentPage + 1}")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
