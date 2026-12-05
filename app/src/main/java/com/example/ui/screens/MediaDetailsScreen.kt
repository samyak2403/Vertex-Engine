package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.theme.MonoFontFamily
import com.example.viewmodel.MediaDetailUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaDetailsScreen(
    uiState: MediaDetailUiState,
    fallbackTitle: String,
    contentUrl: String,
    onNavigateBack: () -> Unit,
    onOpenEpisodes: (seasonUrl: String, title: String) -> Unit,
    onOpenStreams: (contentUrl: String, title: String) -> Unit
) {
    val meta = uiState.metadata

    Scaffold(
        topBar = {
            StudioTopBar(
                title = meta?.title ?: fallbackTitle.ifBlank { stringResource(R.string.details_title) },
                subtitle = meta?.contentType?.name?.takeIf { it != "UNKNOWN" },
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
                uiState.isLoadingMetadata -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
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
                            title = "Metadata Unavailable",
                            body = "The target page did not expose readable Open Graph, JSON-LD, JSON, or HTML metadata."
                        )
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
                                                meta.releaseYear?.toString() ?: meta.releaseDate,
                                                meta.duration,
                                                meta.rating,
                                                meta.language,
                                                meta.country
                                            )
                                            if (badges.isNotEmpty()) {
                                                FlowRow(
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    badges.forEach { StudioTagChip(text = it) }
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
