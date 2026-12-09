package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.ui.components.EndpointFallbackCard
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.viewmodel.MediaDetailUiState
import com.vertex.providerengine.models.Episode

@Composable
fun SeasonsEpisodesScreen(
    uiState: MediaDetailUiState,
    seriesTitle: String,
    seasonUrl: String = "",
    onNavigateBack: () -> Unit,
    onSelectSeason: (Int?) -> Unit,
    onEpisodeClick: (Episode) -> Unit,
    onRetry: () -> Unit = {},
    onOpenLiveBrowser: (url: String, title: String) -> Unit = { _, _ -> },
    onSearchSeries: (String) -> Unit = {}
) {
    val seasons = remember(uiState.episodes) {
        uiState.episodes.mapNotNull { it.seasonNumber }.distinct().sorted()
    }
    val visibleEpisodes = remember(uiState.episodes, uiState.selectedSeasonNumber) {
        val sel = uiState.selectedSeasonNumber
        if (sel == null) uiState.episodes else uiState.episodes.filter { it.seasonNumber == sel }
    }

    Scaffold(
        topBar = {
            StudioTopBar(
                title = stringResource(R.string.episodes_title),
                subtitle = seriesTitle.ifBlank { null },
                onNavigateBack = onNavigateBack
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
                uiState.isLoadingEpisodes -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (seasons.size > 1) {
                            item {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        FilterChip(
                                            selected = uiState.selectedSeasonNumber == null,
                                            onClick = { onSelectSeason(null) },
                                            label = { Text("All Seasons") }
                                        )
                                    }
                                    items(seasons) { sNum ->
                                        FilterChip(
                                            selected = uiState.selectedSeasonNumber == sNum,
                                            onClick = { onSelectSeason(sNum) },
                                            label = { Text("Season $sNum") },
                                            modifier = Modifier.testTag("season_chip_$sNum")
                                        )
                                    }
                                }
                            }
                        }

                        if (uiState.episodesWarnings.isNotEmpty()) {
                            item {
                                StudioWarningBanner(message = uiState.episodesWarnings.joinToString("\n"))
                            }
                        }

                        if (uiState.episodesError != null && visibleEpisodes.isNotEmpty()) {
                            item {
                                StudioWarningBanner(message = uiState.episodesError, isError = true)
                            }
                        }

                        if (visibleEpisodes.isEmpty() && uiState.episodesError != null) {
                            item {
                                EndpointFallbackCard(
                                    errorMessage = uiState.episodesError,
                                    targetUrl = seasonUrl.takeIf { it.isNotBlank() },
                                    title = stringResource(R.string.fallback_episodes_unavailable_title),
                                    onOpenLiveBrowser = if (seasonUrl.isNotBlank()) {
                                        { onOpenLiveBrowser(seasonUrl, seriesTitle.ifBlank { seasonUrl }) }
                                    } else {
                                        null
                                    },
                                    onSearchProvider = { onSearchSeries(seriesTitle) },
                                    onRetry = onRetry,
                                    testTagPrefix = "episodes_fallback"
                                )
                            }
                        } else if (visibleEpisodes.isEmpty()) {
                            item {
                                StudioEmptyState(
                                    icon = Icons.Default.ListAlt,
                                    title = "No Public Episodes Discovered",
                                    body = "This title did not expose structured season or episode entries in its public HTML or JSON-LD."
                                )
                            }
                        } else {
                            items(visibleEpisodes, key = { it.id }) { ep ->
                                EpisodeRowCard(
                                    episode = ep,
                                    onClick = { onEpisodeClick(ep) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeRowCard(
    episode: Episode,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("episode_card_${episode.id}"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(104.dp)
                    .height(64.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                if (!episode.thumbnail.isNullOrBlank()) {
                    AsyncImage(
                        model = episode.thumbnail,
                        contentDescription = episode.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.PlayCircleOutline,
                        contentDescription = episode.title,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val code = buildString {
                        episode.seasonNumber?.let { append("S$it") }
                        episode.episodeNumber?.let { append("E$it") }
                    }
                    if (code.isNotEmpty()) {
                        StudioTagChip(
                            text = code,
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    episode.duration?.let { StudioTagChip(text = it) }
                }
                Text(
                    text = episode.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!episode.description.isNullOrBlank()) {
                    Text(
                        text = episode.description!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
