package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.ProviderStatusBadge
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryError
import com.example.ui.theme.TelemetryVerified
import com.example.ui.theme.TelemetryWarning
import com.example.viewmodel.DiscoveryUiState
import com.vertex.providerengine.models.DiscoveryStage
import com.vertex.providerengine.models.DiscoveryStageUpdate
import com.vertex.providerengine.models.StageStatus

@Composable
fun DiscoveryProgressScreen(
    uiState: DiscoveryUiState,
    onNavigateBack: () -> Unit,
    onCancelDiscovery: () -> Unit,
    onRetryDiscovery: () -> Unit,
    onOpenProviderInfo: (String) -> Unit,
    onOpenDiscoveredSources: (String) -> Unit,
    onOpenCatalog: (String) -> Unit,
    onOpenTaskRunner: (String) -> Unit
) {
    Scaffold(
        topBar = {
            StudioTopBar(
                title = stringResource(R.string.discovery_progress_title),
                subtitle = uiState.activeUrl,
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
                    .widthIn(max = 780.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = when {
                                        uiState.isRunning -> "PIPELINE EXECUTING"
                                        uiState.isCancelled -> "DISCOVERY CANCELLED"
                                        uiState.completedReport?.isSupported == true -> "DISCOVERY COMPLETE"
                                        uiState.error != null -> "INSPECTION BLOCKED / FAILED"
                                        else -> "DISCOVERY FINISHED"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = when {
                                        uiState.isRunning -> MaterialTheme.colorScheme.primary
                                        uiState.completedReport?.isSupported == true -> TelemetryVerified
                                        uiState.error != null -> TelemetryError
                                        else -> TelemetryWarning
                                    }
                                )

                                uiState.completedReport?.let { report ->
                                    ProviderStatusBadge(status = report.providerInfo.status)
                                }
                            }

                            Text(
                                text = uiState.activeUrl,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurface
                            )

                            if (uiState.isRunning) {
                                OutlinedButton(
                                    onClick = onCancelDiscovery,
                                    modifier = Modifier.testTag("cancel_discovery_button")
                                ) {
                                    Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(8.dp))
                                    Text("Cancel Discovery")
                                }
                            } else if (uiState.isCancelled || uiState.error != null) {
                                FilledTonalButton(
                                    onClick = onRetryDiscovery,
                                    modifier = Modifier.testTag("retry_discovery_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(8.dp))
                                    Text("Retry Inspection")
                                }
                            }
                        }
                    }
                }

                item {
                    StudioSectionHeader(title = "Real-Time Pipeline Stages", trailing = "${uiState.stages.size} STAGES")
                }

                items(uiState.stages, key = { it.stage.name }) { stageUpdate ->
                    DiscoveryStageCard(update = stageUpdate)
                }

                uiState.error?.let { err ->
                    item {
                        StudioWarningBanner(
                            message = "${err.code.name}: ${err.message}",
                            isError = true
                        )
                    }
                }

                uiState.completedReport?.unsupportedReason?.let { reason ->
                    item {
                        StudioWarningBanner(
                            message = reason,
                            isError = false
                        )
                    }
                }

                val report = uiState.completedReport
                if (report != null && !uiState.isRunning) {
                    if (report.warnings.isNotEmpty()) {
                        item {
                            StudioWarningBanner(
                                message = "Partial source notices:\n" + report.warnings.joinToString("\n• ", prefix = "• "),
                                isError = false
                            )
                        }
                    }

                    item {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Inspect Discovered Provider",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "${report.providerInfo.name} • ${report.catalogs.size} categories • ${report.initialPosts.size} items • ${report.endpoints.size} sources",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = { onOpenProviderInfo(report.providerInfo.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("open_discovered_info_button")
                                    ) {
                                        Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Provider Info")
                                    }
                                    FilledTonalButton(
                                        onClick = { onOpenTaskRunner(report.providerInfo.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("open_discovered_task_runner_button")
                                    ) {
                                        Icon(Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("6-Task Runner & Bundle")
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { onOpenDiscoveredSources(report.providerInfo.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("open_discovered_sources_button")
                                    ) {
                                        Icon(Icons.Default.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("API & Sources")
                                    }
                                    if (report.initialPosts.isNotEmpty() || report.catalogs.isNotEmpty()) {
                                        OutlinedButton(
                                            onClick = { onOpenCatalog(report.providerInfo.id) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("open_discovered_catalog_button")
                                        ) {
                                            Icon(Icons.Default.GridView, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.size(6.dp))
                                            Text("Browse Catalog")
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
private fun DiscoveryStageCard(update: DiscoveryStageUpdate) {
    val accent = when (update.status) {
        StageStatus.COMPLETED -> TelemetryVerified
        StageStatus.RUNNING -> MaterialTheme.colorScheme.primary
        StageStatus.PARTIAL -> TelemetryWarning
        StageStatus.FAILED -> TelemetryError
        StageStatus.SKIPPED, StageStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (update.status == StageStatus.RUNNING) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (update.status) {
                StageStatus.RUNNING -> CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
                StageStatus.COMPLETED -> Icon(Icons.Default.CheckCircle, contentDescription = "Completed", tint = accent)
                StageStatus.PARTIAL -> Icon(Icons.Default.Warning, contentDescription = "Partial", tint = accent)
                StageStatus.FAILED -> Icon(Icons.Default.Error, contentDescription = "Failed", tint = accent)
                StageStatus.SKIPPED -> Icon(Icons.Default.SkipNext, contentDescription = "Skipped", tint = accent)
                StageStatus.PENDING -> Icon(Icons.Default.HourglassTop, contentDescription = "Pending", tint = accent)
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = formatStageLabel(update.stage),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = update.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (update.durationMs > 0L) {
                Text(
                    text = "${update.durationMs}ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
            }
        }
    }
}

private fun formatStageLabel(stage: DiscoveryStage): String = when (stage) {
    DiscoveryStage.URL_VALIDATION -> "1. URL Validation & Security Check"
    DiscoveryStage.DOMAIN_NORMALIZATION -> "2. Domain Normalization"
    DiscoveryStage.WEBSITE_INSPECTION -> "3. HTTP Website Inspection"
    DiscoveryStage.HTML_AND_METADATA_ANALYSIS -> "4. HTML, Open Graph, JSON-LD & M3U Analysis"
    DiscoveryStage.HYDRATION_AND_DOM_CLUSTERING -> "5. SPA Hydration State & Deep DOM Card Clustering"
    DiscoveryStage.FEED_AND_SITEMAP_DISCOVERY -> "6. Public Feeds, OpenSearch XML & Sitemaps"
    DiscoveryStage.SANDBOXED_WEBVIEW_SPA_FALLBACK -> "7. Sandboxed Headless WebView SPA Fallback"
    DiscoveryStage.JSON_AND_CMS_API_DISCOVERY -> "8. Public JSON, WordPress & CMS API Validation"
    DiscoveryStage.ADAPTER_MATCHING_AND_NORMALIZATION -> "9. Adapter Matching & Model Normalization"
}
