package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.MediaPosterCard
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.viewmodel.ProviderBrowserUiState
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.MediaPost

@Composable
fun ContentCatalogScreen(
    uiState: ProviderBrowserUiState,
    onNavigateBack: () -> Unit,
    onSelectCatalog: (CatalogItem) -> Unit,
    onLoadNextPage: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenMediaDetails: (MediaPost) -> Unit
) {
    var selectedType by remember { mutableStateOf<ContentType?>(null) }
    val filteredPosts = remember(uiState.posts, selectedType) {
        if (selectedType == null) uiState.posts else uiState.posts.filter { it.contentType == selectedType }
    }
    val availableTypes = remember(uiState.posts) {
        uiState.posts.map { it.contentType }.distinct().filter { it != ContentType.UNKNOWN }
    }

    Scaffold(
        topBar = {
            StudioTopBar(
                title = uiState.providerConfig?.name ?: stringResource(R.string.content_catalog_title),
                subtitle = "${filteredPosts.size} items • Page ${uiState.currentPage}",
                onNavigateBack = onNavigateBack,
                actions = {
                    IconButton(
                        onClick = onOpenSearch,
                        modifier = Modifier.testTag("catalog_search_button")
                    ) {
                        Icon(Icons.Default.Search, contentDescription = "Search provider")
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
            if (uiState.catalogs.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.catalogs, key = { it.id }) { catalog ->
                        FilterChip(
                            selected = uiState.selectedCatalog?.id == catalog.id,
                            onClick = { onSelectCatalog(catalog) },
                            label = { Text(catalog.title) },
                            modifier = Modifier.testTag("catalog_chip_${catalog.id}")
                        )
                    }
                }
            }

            if (availableTypes.size > 1) {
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

            uiState.catalogError?.let { err ->
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    StudioWarningBanner(message = err, isError = true)
                }
            }

            when {
                uiState.isLoadingCatalog -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(12.dp))
                            Text("Loading public catalog...", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                filteredPosts.isEmpty() -> {
                    Box(modifier = Modifier.padding(16.dp)) {
                        StudioEmptyState(
                            icon = Icons.Default.GridView,
                            title = "No Content Items Extracted",
                            body = "No publicly accessible media items were found for this category. Some websites load catalog rows dynamically behind client scripts or authenticated APIs."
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
                                    onClick = { onOpenMediaDetails(post) }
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
