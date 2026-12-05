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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.ui.components.ProviderStatusBadge
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioMetricTile
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryVerified
import com.example.viewmodel.ProviderBrowserUiState
import com.vertex.providerengine.models.EndpointKind
import com.vertex.providerengine.models.ProviderStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProviderInfoScreen(
    uiState: ProviderBrowserUiState,
    onNavigateBack: () -> Unit,
    onOpenSources: (String) -> Unit,
    onOpenCatalog: (String) -> Unit,
    onOpenSearch: (String) -> Unit,
    onOpenTaskRunner: (String, Int) -> Unit,
    onOpenSettings: (String) -> Unit,
    onReDiscover: (String, Boolean) -> Unit
) {
    val config = uiState.providerConfig
    val report = config?.lastReport
    val info = report?.providerInfo

    Scaffold(
        topBar = {
            StudioTopBar(
                title = config?.name ?: stringResource(R.string.provider_info_title),
                subtitle = config?.normalizedDomain,
                onNavigateBack = onNavigateBack,
                actions = {
                    if (config != null) {
                        IconButton(
                            onClick = { onOpenTaskRunner(config.id, 1) },
                            modifier = Modifier.testTag("info_open_bundle_button")
                        ) {
                            Icon(Icons.Default.Code, contentDescription = "Single-File .vertex.json Bundle")
                        }
                        IconButton(
                            onClick = { onReDiscover(config.baseUrl, config.allowHttp) },
                            modifier = Modifier.testTag("rediscover_provider_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Re-run discovery")
                        }
                        IconButton(
                            onClick = { onOpenSettings(config.id) },
                            modifier = Modifier.testTag("info_open_settings_button")
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = "Provider Settings")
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
                uiState.isLoadingCatalog && config == null -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }
                config == null -> {
                    Box(modifier = Modifier.padding(16.dp)) {
                        StudioEmptyState(
                            title = "Provider Not Found",
                            body = uiState.catalogError ?: "This provider configuration is no longer saved locally."
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 840.dp),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        // Provider Identity Header
                        item {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .clip(RoundedCornerShape(12.dp))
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
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(28.dp)
                                                )
                                            }
                                        }

                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(text = config.name, style = MaterialTheme.typography.headlineSmall)
                                            Text(
                                                text = config.baseUrl,
                                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                ProviderStatusBadge(
                                                    status = info?.status ?: ProviderStatus.ACTIVE,
                                                    enabled = config.enabled
                                                )
                                                info?.httpStatusCode?.let { code ->
                                                    StudioTagChip(text = "HTTP $code")
                                                }
                                                StudioTagChip(text = config.adapterId.uppercase())
                                            }
                                        }
                                    }

                                    if (!info?.websiteTitle.isNullOrBlank()) {
                                        KeyValueRow(label = "Website Title", value = info!!.websiteTitle!!)
                                    }
                                    if (!info?.description.isNullOrBlank()) {
                                        KeyValueRow(label = "Description", value = info!!.description!!)
                                    }
                                    KeyValueRow(label = "Normalized Domain", value = config.normalizedDomain, mono = true)

                                    if (!info?.detectedFrameworks.isNullOrEmpty()) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            info!!.detectedFrameworks.forEach { fw ->
                                                StudioTagChip(text = fw)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (!report?.unsupportedReason.isNullOrBlank()) {
                            item {
                                StudioWarningBanner(
                                    message = report!!.unsupportedReason!!,
                                    isError = info?.status == ProviderStatus.BLOCKED || info?.status == ProviderStatus.ERROR
                                )
                            }
                        }

                        // Discovery Telemetry Metrics
                        item {
                            val feedCount = config.discoveredEndpoints.count {
                                it.kind == EndpointKind.RSS_FEED || it.kind == EndpointKind.ATOM_FEED
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                StudioSectionHeader(title = "Discovery Information", trailing = "INSPECTED")
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    StudioMetricTile(
                                        label = "CATEGORIES",
                                        value = (report?.catalogs?.size ?: 0).toString(),
                                        modifier = Modifier.weight(1f)
                                    )
                                    StudioMetricTile(
                                        label = "ITEMS",
                                        value = (report?.initialPosts?.size ?: 0).toString(),
                                        accent = TelemetryVerified,
                                        modifier = Modifier.weight(1f)
                                    )
                                    StudioMetricTile(
                                        label = "FEEDS",
                                        value = feedCount.toString(),
                                        modifier = Modifier.weight(1f)
                                    )
                                    StudioMetricTile(
                                        label = "SOURCES",
                                        value = config.discoveredEndpoints.size.toString(),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        // Primary Navigation Actions + Task Runner & Single-File Bundle
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = { onOpenCatalog(config.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("info_open_catalog_button")
                                    ) {
                                        Icon(Icons.Default.GridView, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Catalog")
                                    }
                                    FilledTonalButton(
                                        onClick = { onOpenSources(config.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("info_open_sources_button")
                                    ) {
                                        Icon(Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("API & Sources")
                                    }
                                    OutlinedButton(
                                        onClick = { onOpenSearch(config.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("info_open_search_button")
                                    ) {
                                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Search")
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilledTonalButton(
                                        onClick = { onOpenTaskRunner(config.id, 0) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("info_open_task_runner_button")
                                    ) {
                                        Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("6-Task Runner")
                                    }
                                    OutlinedButton(
                                        onClick = { onOpenTaskRunner(config.id, 1) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("info_open_single_file_bundle_button")
                                    ) {
                                        Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Single-File .vertex.json")
                                    }
                                }
                            }
                        }

                        // Capabilities, Formats, Metadata Fields, Pagination
                        item {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    KeyValueRow(
                                        label = "Pagination Support",
                                        value = if (report?.paginationInfo?.supported == true) {
                                            "Supported (${report.paginationInfo.strategy.name})"
                                        } else {
                                            "Not detected on landing page"
                                        }
                                    )

                                    if (!report?.detectedFormats.isNullOrEmpty()) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("Discovered Content Formats", style = MaterialTheme.typography.titleSmall)
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                report!!.detectedFormats.forEach { fmt ->
                                                    StudioTagChip(
                                                        text = fmt,
                                                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (!info?.supportedFeatures.isNullOrEmpty()) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("Supported Provider Capabilities", style = MaterialTheme.typography.titleSmall)
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                info!!.supportedFeatures.forEach { feat ->
                                                    StudioTagChip(text = feat.name.replace('_', ' '))
                                                }
                                            }
                                        }
                                    }

                                    if (!report?.availableMetadataFields.isNullOrEmpty()) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("Available Metadata Fields", style = MaterialTheme.typography.titleSmall)
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                report!!.availableMetadataFields.forEach { field ->
                                                    StudioTagChip(text = field)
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
}

@Composable
private fun KeyValueRow(
    label: String,
    value: String,
    mono: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = if (mono) {
                MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily)
            } else {
                MaterialTheme.typography.bodyMedium
            },
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
