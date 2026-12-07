package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.MediaPosterCard
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.viewmodel.ProviderBrowserUiState
import com.vertex.providerengine.models.MediaPost

@Composable
fun SearchScreen(
    uiState: ProviderBrowserUiState,
    onNavigateBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onLoadNextPage: () -> Unit,
    onOpenMediaDetails: (MediaPost) -> Unit,
    onQuickPlay: (MediaPost) -> Unit = {},
    onOpenCategoryPost: (MediaPost) -> Unit = onOpenMediaDetails
) {
    Scaffold(
        topBar = {
            StudioTopBar(
                title = stringResource(R.string.search_title),
                subtitle = uiState.providerConfig?.name,
                onNavigateBack = onNavigateBack
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("search_query_input"),
                    placeholder = { Text("Search movies, series, videos...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onQueryChange("") }) {
                                Icon(Icons.Default.Clear, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() })
                )

                Button(
                    onClick = onSubmitSearch,
                    enabled = uiState.searchQuery.isNotBlank() && !uiState.isSearching,
                    modifier = Modifier.testTag("search_submit_button")
                ) {
                    Text("Search")
                }
            }

            if (uiState.searchWarnings.isNotEmpty()) {
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    StudioWarningBanner(message = uiState.searchWarnings.joinToString("\n"))
                }
            }

            uiState.searchError?.let { err ->
                Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    StudioWarningBanner(message = err, isError = true)
                }
            }

            when {
                uiState.isSearching -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }

                !uiState.hasSearched -> {
                    Box(modifier = Modifier.padding(16.dp)) {
                        StudioEmptyState(
                            icon = Icons.Default.Search,
                            title = "Search This Provider",
                            body = "Uses discovered public search forms or Schema.org SearchAction templates when exposed, or searches normalized catalog items when no live search endpoint exists."
                        )
                    }
                }

                uiState.searchResults.isEmpty() -> {
                    Box(modifier = Modifier.padding(16.dp)) {
                        StudioEmptyState(
                            icon = Icons.Default.Search,
                            title = "No Matches Found",
                            body = "No public content matched \"${uiState.searchQuery}\"."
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
                            items(uiState.searchResults, key = { it.id }) { post ->
                                MediaPosterCard(
                                    post = post,
                                    onClick = {
                                        if (post.isCategoryCard) onOpenCategoryPost(post) else onOpenMediaDetails(post)
                                    },
                                    onQuickPlay = if (post.isCategoryCard) null else ({ onQuickPlay(post) })
                                )
                            }

                            if (uiState.searchHasNextPage) {
                                item(span = { GridItemSpan(columns) }) {
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        OutlinedButton(
                                            onClick = onLoadNextPage,
                                            modifier = Modifier.testTag("search_next_page_button")
                                        ) {
                                            Text("Load More Results")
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
