package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocalOffer
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SubdirectoryArrowRight
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.viewmodel.HomeCategoryRail
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.MediaPost
import java.util.Locale

@Composable
fun SubCategoryFilterRow(
    parentTitle: String,
    subCategories: List<CatalogItem>,
    selectedSubCategory: CatalogItem?,
    onSelectSubCategory: (CatalogItem?) -> Unit
) {
    AnimatedVisibility(
        visible = subCategories.isNotEmpty(),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.SubdirectoryArrowRight,
                    contentDescription = stringResource(R.string.catalog_subcategories_label),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "${stringResource(R.string.catalog_subcategories_label)} (${subCategories.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "sub_all_reset") {
                    FilterChip(
                        selected = selectedSubCategory == null,
                        onClick = { onSelectSubCategory(null) },
                        label = {
                            Text(
                                text = stringResource(R.string.catalog_all_in_category, parentTitle),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.testTag("subcategory_chip_all")
                    )
                }
                items(subCategories, key = { it.id }) { sub ->
                    FilterChip(
                        selected = selectedSubCategory?.id == sub.id,
                        onClick = { onSelectSubCategory(sub) },
                        label = {
                            Text(
                                text = sub.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.testTag("subcategory_chip_${sub.id}")
                    )
                }
            }
        }
    }
}

@Composable
fun HomeCategoryRailsList(
    rails: List<HomeCategoryRail>,
    allPosts: List<MediaPost>,
    totalCategoryCount: Int,
    isLoadingRails: Boolean,
    hasNextPage: Boolean,
    isLoadingMore: Boolean,
    onSeeAllCategory: (CatalogItem) -> Unit,
    onOpenAllCategories: () -> Unit,
    onSwitchToGrid: () -> Unit,
    onLoadNextPage: () -> Unit,
    onOpenMediaDetails: (MediaPost) -> Unit,
    onQuickPlay: (MediaPost) -> Unit,
    onOpenCategoryPost: (MediaPost) -> Unit = onOpenMediaDetails
) {
    LazyColumn(
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_category_rails_list")
    ) {
        if (isLoadingRails) {
            item(key = "rails_loading_bar") {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                )
            }
        }

        // Quick browse banner when multiple categories exist
        if (totalCategoryCount > 1) {
            item(key = "browse_all_categories_banner") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clickable(onClick = onOpenAllCategories)
                        .testTag("browse_all_categories_banner"),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Category,
                                contentDescription = stringResource(R.string.catalog_all_categories),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.catalog_browse_categories_cta, totalCategoryCount),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = stringResource(R.string.catalog_all_categories),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        items(rails, key = { it.id }) { rail ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = rail.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (rail.catalog != null) {
                        TextButton(
                            onClick = { onSeeAllCategory(rail.catalog) },
                            modifier = Modifier.testTag("rail_see_all_${rail.id}")
                        ) {
                            Text(stringResource(R.string.catalog_see_all))
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.catalog_see_all),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(rail.posts, key = { "${rail.id}_${it.id}" }) { post ->
                        MediaPosterCard(
                            post = post,
                            onClick = {
                                if (post.isCategoryCard) onOpenCategoryPost(post) else onOpenMediaDetails(post)
                            },
                            onQuickPlay = if (post.isCategoryCard) null else ({ onQuickPlay(post) }),
                            modifier = Modifier.width(210.dp)
                        )
                    }
                }
            }
        }

        // Always include the full All Discovered rail so no homepage video is missed
        if (allPosts.isNotEmpty()) {
            item(key = "all_discovered_rail") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${stringResource(R.string.catalog_all_discovered_section)} (${allPosts.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        TextButton(
                            onClick = onSwitchToGrid,
                            modifier = Modifier.testTag("switch_to_full_grid_button")
                        ) {
                            Text(stringResource(R.string.catalog_see_all))
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.catalog_layout_grid),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(allPosts.take(20), key = { "all_rail_${it.id}" }) { post ->
                            MediaPosterCard(
                                post = post,
                                onClick = {
                                    if (post.isCategoryCard) onOpenCategoryPost(post) else onOpenMediaDetails(post)
                                },
                                onQuickPlay = if (post.isCategoryCard) null else ({ onQuickPlay(post) }),
                                modifier = Modifier.width(210.dp)
                            )
                        }
                    }
                }
            }
        }

        if (hasNextPage) {
            item(key = "rails_load_more") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    OutlinedButton(
                        onClick = onLoadNextPage,
                        enabled = !isLoadingMore,
                        modifier = Modifier.testTag("rails_load_next_page_button")
                    ) {
                        Text(if (isLoadingMore) "Loading…" else "Load More Videos")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllCategoriesBottomSheet(
    catalogs: List<CatalogItem>,
    selectedCatalog: CatalogItem?,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSelectCatalog: (CatalogItem) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var bucketFilter by remember { mutableStateOf(0) } // 0 = All, 1 = Catalog, 2 = Genres
    val hasGenres = remember(catalogs) { catalogs.any { it.isGenreBucket && !it.isHome } }
    val filteredCatalogs = remember(catalogs, searchQuery, bucketFilter) {
        val bucketed = when (bucketFilter) {
            1 -> catalogs.filter { !it.isGenreBucket || it.isHome }
            2 -> catalogs.filter { it.isGenreBucket && !it.isHome }
            else -> catalogs
        }
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) {
            bucketed
        } else {
            bucketed.filter { cat ->
                cat.title.lowercase(Locale.ROOT).contains(q) ||
                    cat.group?.lowercase(Locale.ROOT)?.contains(q) == true ||
                    cat.category.lowercase(Locale.ROOT).contains(q)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Category,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "${stringResource(R.string.catalog_all_categories)} (${catalogs.size})",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("category_sheet_search_input"),
                placeholder = { Text(stringResource(R.string.catalog_filter_categories_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear filter")
                        }
                    }
                },
                singleLine = true
            )

            if (hasGenres) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = bucketFilter == 0,
                        onClick = { bucketFilter = 0 },
                        label = { Text("All (${catalogs.size})") },
                        modifier = Modifier.testTag("category_sheet_filter_all")
                    )
                    FilterChip(
                        selected = bucketFilter == 1,
                        onClick = { bucketFilter = 1 },
                        label = {
                            Text("${stringResource(R.string.catalog_tab_catalog)} (${catalogs.count { !it.isGenreBucket || it.isHome }})")
                        },
                        modifier = Modifier.testTag("category_sheet_filter_catalog")
                    )
                    FilterChip(
                        selected = bucketFilter == 2,
                        onClick = { bucketFilter = 2 },
                        label = {
                            Text("${stringResource(R.string.catalog_tab_genres)} (${catalogs.count { it.isGenreBucket && !it.isHome }})")
                        },
                        modifier = Modifier.testTag("category_sheet_filter_genres")
                    )
                }
            }

            if (filteredCatalogs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.catalog_no_matching_categories),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 152.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .testTag("category_sheet_grid")
                ) {
                    items(filteredCatalogs, key = { it.id }) { cat ->
                        val isSelected = selectedCatalog?.id == cat.id
                        val borderColor = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                        val bgColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        }

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectCatalog(cat)
                                    onDismiss()
                                }
                                .testTag("category_sheet_card_${cat.id}"),
                            shape = RoundedCornerShape(12.dp),
                            color = bgColor,
                            border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = when {
                                            cat.isHome -> Icons.Default.Home
                                            cat.isGenreBucket -> Icons.Default.LocalOffer
                                            else -> Icons.Default.FolderOpen
                                        },
                                        contentDescription = null,
                                        tint = if (isSelected) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = cat.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = cat.group ?: "Category",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    cat.itemCount?.takeIf { it > 0 }?.let { count ->
                                        Text(
                                            text = "$count",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.SemiBold
                                        )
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

@Composable
fun OpenLiveCategoryBrowserButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.primary
        ),
        modifier = modifier.testTag("open_category_live_browser_button")
    ) {
        Icon(
            imageVector = Icons.Default.Public,
            contentDescription = stringResource(R.string.catalog_open_live_browser),
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.catalog_open_live_browser))
    }
}
