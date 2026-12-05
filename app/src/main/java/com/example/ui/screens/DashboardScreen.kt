package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.ui.components.ProviderStatusBadge
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioMetricTile
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryVerified
import com.example.ui.theme.ThemeMode
import com.example.viewmodel.DashboardUiState
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    uiState: DashboardUiState,
    onAddProviderClick: () -> Unit,
    onInspectProvider: (String) -> Unit,
    onBrowseCatalog: (String) -> Unit,
    onSearchProvider: (String) -> Unit,
    onOpenTaskRunner: (String, Int) -> Unit,
    onOpenSettings: (String) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onToggleTheme: () -> Unit,
    onClearCache: () -> Unit,
    onConsumeMessage: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.statusMessage) {
        uiState.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            onConsumeMessage()
        }
    }

    Scaffold(
        topBar = {
            StudioTopBar(
                title = stringResource(R.string.dashboard_title),
                subtitle = stringResource(R.string.dashboard_subtitle),
                actions = {
                    IconButton(
                        onClick = { onOpenTaskRunner(uiState.providers.firstOrNull()?.id.orEmpty(), 1) },
                        modifier = Modifier.testTag("dashboard_bundle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Code,
                            contentDescription = "Single-File .vertex.json Bundle"
                        )
                    }
                    IconButton(
                        onClick = onClearCache,
                        modifier = Modifier.testTag("clear_cache_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear local cache"
                        )
                    }
                    IconButton(
                        onClick = onToggleTheme,
                        modifier = Modifier.testTag("toggle_theme_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.themeMode == ThemeMode.LIGHT) Icons.Default.DarkMode else Icons.Default.LightMode,
                            contentDescription = "Switch color theme"
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAddProviderClick,
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.add_provider_action)) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("add_provider_fab")
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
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
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    EngineHeroBanner(
                        uiState = uiState,
                        onAddProviderClick = onAddProviderClick,
                        onOpenBundleHub = {
                            onOpenTaskRunner(uiState.providers.firstOrNull()?.id.orEmpty(), 1)
                        }
                    )
                }

                item {
                    StudioSectionHeader(
                        title = "Registered Providers",
                        trailing = "${uiState.providers.size} LOCAL"
                    )
                }

                if (uiState.providers.isEmpty()) {
                    item {
                        StudioEmptyState(
                            icon = Icons.Default.Explore,
                            title = stringResource(R.string.empty_providers_title),
                            body = stringResource(R.string.empty_providers_body),
                            action = {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = onAddProviderClick,
                                        modifier = Modifier.testTag("empty_add_provider_button")
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(8.dp))
                                        Text("Inspect Website")
                                    }
                                    OutlinedButton(
                                        onClick = { onOpenTaskRunner("", 1) },
                                        modifier = Modifier.testTag("empty_import_bundle_button")
                                    ) {
                                        Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(8.dp))
                                        Text("Import .vertex.json")
                                    }
                                }
                            }
                        )
                    }
                } else {
                    items(uiState.providers, key = { it.id }) { config ->
                        ProviderDashboardCard(
                            config = config,
                            onInspect = { onInspectProvider(config.id) },
                            onBrowse = { onBrowseCatalog(config.id) },
                            onSearch = { onSearchProvider(config.id) },
                            onTaskRunner = { onOpenTaskRunner(config.id, 0) },
                            onSettings = { onOpenSettings(config.id) },
                            onToggleEnabled = { enabled -> onToggleEnabled(config.id, enabled) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineHeroBanner(
    uiState: DashboardUiState,
    onAddProviderClick: () -> Unit,
    onOpenBundleHub: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                            MaterialTheme.colorScheme.surface,
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.08f)
                        )
                    )
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "UNIVERSAL SINGLE-FILE PROVIDER ENGINE",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Inspect any website, run all 6 vertex-providers tasks live, or export/import single-file .vertex.json bundles.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StudioMetricTile(
                    label = "ACTIVE",
                    value = uiState.activeProviderCount.toString(),
                    accent = TelemetryVerified,
                    modifier = Modifier.weight(1f)
                )
                StudioMetricTile(
                    label = "SOURCES",
                    value = uiState.totalDiscoveredSources.toString(),
                    accent = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                StudioMetricTile(
                    label = "ITEMS",
                    value = uiState.totalDiscoveredItems.toString(),
                    accent = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f)
                )
                StudioMetricTile(
                    label = "CACHED",
                    value = uiState.cachedResponseCount.toString(),
                    accent = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                OutlinedButton(
                    onClick = onOpenBundleHub,
                    modifier = Modifier.testTag("hero_single_file_bundle_button")
                ) {
                    Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("Single-File .vertex.json")
                }
                FilledTonalButton(
                    onClick = onAddProviderClick,
                    modifier = Modifier.testTag("hero_add_provider_button")
                ) {
                    Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Inspect New URL")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderDashboardCard(
    config: ProviderConfig,
    onInspect: () -> Unit,
    onBrowse: () -> Unit,
    onSearch: () -> Unit,
    onTaskRunner: () -> Unit,
    onSettings: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit
) {
    val report = config.lastReport
    val info = report?.providerInfo
    val status = info?.status ?: ProviderStatus.ACTIVE
    val itemCount = report?.initialPosts?.size ?: 0
    val sourceCount = config.discoveredEndpoints.size

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onInspect)
            .testTag("provider_card_${config.id}"),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center
                ) {
                    if (!info?.logo.isNullOrBlank()) {
                        AsyncImage(
                            model = info?.logo,
                            contentDescription = config.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Public,
                            contentDescription = config.name,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = config.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = config.normalizedDomain,
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Switch(
                    checked = config.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("provider_switch_${config.id}")
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ProviderStatusBadge(status = status, enabled = config.enabled)
                StudioTagChip(text = "$sourceCount SOURCES")
                StudioTagChip(text = "$itemCount ITEMS")
                StudioTagChip(text = "6 TASKS")
            }

            if (!info?.description.isNullOrBlank()) {
                Text(
                    text = info?.description.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!info?.supportedFeatures.isNullOrEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    info!!.supportedFeatures.take(6).forEach { feature ->
                        StudioTagChip(
                            text = feature.name.replace('_', ' '),
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(
                        onClick = onInspect,
                        modifier = Modifier.testTag("inspect_provider_${config.id}")
                    ) {
                        Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Inspect")
                    }
                    TextButton(
                        onClick = onBrowse,
                        enabled = config.enabled,
                        modifier = Modifier.testTag("browse_provider_${config.id}")
                    ) {
                        Icon(Icons.Default.GridView, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Catalog")
                    }
                    TextButton(
                        onClick = onTaskRunner,
                        modifier = Modifier.testTag("tasks_provider_${config.id}")
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Tasks")
                    }
                    TextButton(
                        onClick = onSearch,
                        enabled = config.enabled,
                        modifier = Modifier.testTag("search_provider_${config.id}")
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Search")
                    }
                }

                IconButton(
                    onClick = onSettings,
                    modifier = Modifier.testTag("settings_provider_${config.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Provider Settings"
                    )
                }
            }
        }
    }
}
