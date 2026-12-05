package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryVerified
import com.example.ui.theme.TelemetryWarning
import com.example.viewmodel.ProviderBrowserUiState
import com.vertex.providerengine.models.DiscoveredEndpoint
import com.vertex.providerengine.models.EndpointKind

@Composable
fun DiscoveredSourcesScreen(
    uiState: ProviderBrowserUiState,
    onNavigateBack: () -> Unit
) {
    val config = uiState.providerConfig
    val endpoints = config?.discoveredEndpoints.orEmpty()
    var selectedKind by remember { mutableStateOf<EndpointKind?>(null) }
    val filtered = remember(endpoints, selectedKind) {
        if (selectedKind == null) endpoints else endpoints.filter { it.kind == selectedKind }
    }

    Scaffold(
        topBar = {
            StudioTopBar(
                title = stringResource(R.string.discovered_sources_title),
                subtitle = config?.normalizedDomain,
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
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 840.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (endpoints.isNotEmpty()) {
                    item {
                        val kinds = endpoints.map { it.kind }.distinct()
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                FilterChip(
                                    selected = selectedKind == null,
                                    onClick = { selectedKind = null },
                                    label = { Text("All (${endpoints.size})") },
                                    modifier = Modifier.testTag("source_filter_all")
                                )
                            }
                            items(kinds) { kind ->
                                FilterChip(
                                    selected = selectedKind == kind,
                                    onClick = { selectedKind = kind },
                                    label = { Text(kind.name.replace('_', ' ')) },
                                    modifier = Modifier.testTag("source_filter_${kind.name}")
                                )
                            }
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    item {
                        StudioEmptyState(
                            icon = Icons.Default.Hub,
                            title = "No Public Endpoints Discovered",
                            body = "This website did not expose public JSON APIs, RSS/Atom feeds, sitemaps, search forms, or manifest links in its accessible responses."
                        )
                    }
                } else {
                    items(filtered, key = { "${it.kind}_${it.url}" }) { endpoint ->
                        DiscoveredEndpointCard(endpoint = endpoint)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveredEndpointCard(endpoint: DiscoveredEndpoint) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = endpoint.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                StudioTagChip(
                    text = if (endpoint.validated) "VALIDATED" else "DISCOVERED",
                    contentColor = if (endpoint.validated) TelemetryVerified else TelemetryWarning
                )
            }

            Text(
                text = endpoint.url,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                color = MaterialTheme.colorScheme.primary
            )

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StudioTagChip(text = endpoint.kind.name.replace('_', ' '))
                StudioTagChip(text = endpoint.method)
                endpoint.contentType?.let { ct ->
                    StudioTagChip(text = ct.substringBefore(';'))
                }
                if (endpoint.itemCount > 0) {
                    StudioTagChip(text = "${endpoint.itemCount} ITEMS")
                }
                endpoint.queryParam?.let { q ->
                    StudioTagChip(text = "?$q=")
                }
            }
        }
    }
}
