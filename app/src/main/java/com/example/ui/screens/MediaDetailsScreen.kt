package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.ui.components.MediaPosterCard
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.components.VertexLinkListCard
import com.example.ui.theme.MonoFontFamily
import com.example.viewmodel.MediaDetailUiState
import com.vertex.providerengine.models.MediaPost

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaDetailsScreen(
    uiState: MediaDetailUiState,
    fallbackTitle: String,
    contentUrl: String,
    onNavigateBack: () -> Unit,
    onOpenEpisodes: (seasonUrl: String, title: String) -> Unit,
    onOpenStreams: (contentUrl: String, title: String) -> Unit,
    onOpenListingPost: (MediaPost) -> Unit = {},
    onQuickPlayListingPost: (MediaPost) -> Unit = {},
    onToggleRawDetails: () -> Unit = {},
    onRetry: () -> Unit = {},
    onSearchTitle: (String) -> Unit = {}
) {
    val meta = uiState.metadata
    val showAutoDetectedListing = uiState.isCategoryListing &&
        uiState.listingPosts.isNotEmpty() &&
        !uiState.showRawMetadataOverride

    Scaffold(
        topBar = {
            StudioTopBar(
                title = meta?.title ?: fallbackTitle.ifBlank { stringResource(R.string.details_title) },
                subtitle = if (showAutoDetectedListing) {
                    stringResource(R.string.details_category_detected_subtitle, uiState.listingPosts.size)
                } else {
                    meta?.contentType?.name?.takeIf { it != "UNKNOWN" }
                },
                onNavigateBack = onNavigateBack,
                actions = {
                    if (uiState.isCategoryListing && uiState.listingPosts.isNotEmpty()) {
                        TextButton(
                            onClick = onToggleRawDetails,
                            modifier = Modifier.testTag("details_toggle_raw_button")
                        ) {
                            Text(
                                text = if (showAutoDetectedListing) {
                                    stringResource(R.string.details_view_raw_details)
                                } else {
                                    stringResource(R.string.details_view_listing_videos, uiState.listingPosts.size)
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            when {
                uiState.isLoadingMetadata -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                showAutoDetectedListing -> {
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
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("details_auto_listing_grid")
                        ) {
                            item(span = { GridItemSpan(columns) }) {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.FolderOpen,
                                            contentDescription = stringResource(R.string.details_category_detected_title),
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.details_category_detected_title),
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            Text(
                                                text = stringResource(
                                                    R.string.details_category_detected_subtitle,
                                                    uiState.listingPosts.size
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }

                            items(uiState.listingPosts, key = { it.id }) { post ->
                                MediaPosterCard(
                                    post = post,
                                    onClick = { onOpenListingPost(post) },
                                    onQuickPlay = if (post.isCategoryCard) null else ({ onQuickPlayListingPost(post) })
                                )
                            }
                        }
                    }
                }

                uiState.metadataError != null && meta == null -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 760.dp)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StudioWarningBanner(message = uiState.metadataError, isError = true)
                        StudioEmptyState(
                            icon = Icons.Default.Movie,
                            title = stringResource(R.string.details_metadata_unavailable_title),
                            body = stringResource(R.string.details_metadata_unavailable_body)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = onRetry,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("details_retry_button")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text(stringResource(R.string.details_retry_action))
                            }
                            FilledTonalButton(
                                onClick = {
                                    onOpenStreams(
                                        contentUrl,
                                        fallbackTitle.ifBlank { contentUrl }
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("details_open_sniffer_fallback_button")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text(stringResource(R.string.details_open_live_browser))
                            }
                        }
                        if (fallbackTitle.isNotBlank()) {
                            OutlinedButton(
                                onClick = { onSearchTitle(fallbackTitle) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("details_search_fallback_button")
                            ) {
                                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text(stringResource(R.string.details_search_provider))
                            }
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.details_source_url_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = contentUrl,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                meta != null -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // Backdrop & Poster Hero
                        item {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(16f / 9f)
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(
                                                        MaterialTheme.colorScheme.surfaceContainer,
                                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                                    )
                                                )
                                            )
                                    ) {
                                        val heroUrl = meta.backdrop ?: meta.poster
                                        if (!heroUrl.isNullOrBlank()) {
                                            AsyncImage(
                                                model = heroUrl,
                                                contentDescription = meta.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.Movie,
                                                contentDescription = meta.title,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .align(Alignment.Center)
                                            )
                                        }
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        if (!meta.poster.isNullOrBlank()) {
                                            AsyncImage(
                                                model = meta.poster,
                                                contentDescription = "${meta.title} poster",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .width(88.dp)
                                                    .height(126.dp)
                                                    .clip(RoundedCornerShape(10.dp))
                                            )
                                        }

                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(text = meta.title, style = MaterialTheme.typography.headlineSmall)
                                            if (!meta.originalTitle.isNullOrBlank() && meta.originalTitle != meta.title) {
                                                Text(
                                                    text = meta.originalTitle!!,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }

                                            val badges = listOfNotNull(
                                                meta.imdbId?.let { stringResource(R.string.details_imdb_label, it) },
                                                meta.releaseYear?.toString() ?: meta.releaseDate,
                                                meta.duration,
                                                meta.rating,
                                                meta.language,
                                                meta.country
                                            )
                                            if (badges.isNotEmpty() || meta.tags.isNotEmpty()) {
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    badges.forEach { badge ->
                                                        val isImdb = badge.startsWith("IMDb")
                                                        StudioTagChip(
                                                            text = badge,
                                                            containerColor = if (isImdb) {
                                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                                            } else {
                                                                MaterialTheme.colorScheme.surfaceContainerHigh
                                                            },
                                                            contentColor = if (isImdb) {
                                                                MaterialTheme.colorScheme.primary
                                                            } else {
                                                                MaterialTheme.colorScheme.onSurface
                                                            }
                                                        )
                                                    }
                                                    meta.tags.take(4).forEach { tag ->
                                                        StudioTagChip(
                                                            text = tag,
                                                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                                                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Action Buttons: Streams & Episodes
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = { onOpenStreams(meta.sourceUrl ?: contentUrl, meta.title) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("open_streams_button")
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Inspect Streams")
                                }
                                FilledTonalButton(
                                    onClick = {
                                        val seasonTarget = meta.seasonUrls.firstOrNull()?.seasonUrl ?: meta.sourceUrl ?: contentUrl
                                        onOpenEpisodes(seasonTarget, meta.title)
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("open_episodes_button")
                                ) {
                                    Icon(Icons.Default.ListAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Seasons & Episodes")
                                }
                            }
                        }

                        // Expandable Vertex Quality, Season & Server Link Groups
                        if (meta.linkList.isNotEmpty()) {
                            item {
                                StudioSectionHeader(
                                    title = stringResource(R.string.details_link_list_title),
                                    trailing = "${meta.linkList.size} GROUPS"
                                )
                            }
                            itemsIndexed(meta.linkList, key = { _, g -> g.id }) { index, group ->
                                VertexLinkListCard(
                                    group = group,
                                    initiallyExpanded = index == 0,
                                    mediaTitle = meta.title,
                                    onPlayLink = { linkUrl, linkTitle ->
                                        onOpenStreams(linkUrl, linkTitle)
                                    },
                                    onOpenEpisodes = { epUrl, epTitle ->
                                        onOpenEpisodes(epUrl, epTitle)
                                    }
                                )
                            }
                        }

                        if (!meta.description.isNullOrBlank()) {
                            item {
                                Surface(
                                    shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        StudioSectionHeader(title = "Synopsis")
                                        Text(
                                            text = meta.description!!,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }

                        // Discovered Credits & Genres (only shown if actually present!)
                        val hasCredits = meta.genres.isNotEmpty() || !meta.director.isNullOrBlank() || meta.cast.isNotEmpty()
                        if (hasCredits) {
                            item {
                                Surface(
                                    shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        StudioSectionHeader(title = "Discovered Metadata")

                                        if (meta.genres.isNotEmpty()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("GENRES", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    meta.genres.forEach { genre ->
                                                        StudioTagChip(
                                                            text = genre,
                                                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        if (!meta.director.isNullOrBlank()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text("DIRECTOR", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                Text(meta.director!!, style = MaterialTheme.typography.bodyMedium)
                                            }
                                        }

                                        if (meta.cast.isNotEmpty()) {
                                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("CAST", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    meta.cast.forEach { actor ->
                                                        StudioTagChip(text = actor)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Source Reference
                        item {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "SOURCE URL",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = meta.sourceUrl ?: contentUrl,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                        color = MaterialTheme.colorScheme.primary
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
