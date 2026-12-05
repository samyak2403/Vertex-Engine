package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryError
import com.example.ui.theme.TelemetryVerified
import com.example.viewmodel.ProviderSettingsUiState
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.PaginationStrategy
import com.vertex.providerengine.models.ParsingStrategy
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.models.WebViewMode
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProviderSettingsScreen(
    uiState: ProviderSettingsUiState,
    onNavigateBack: () -> Unit,
    onNameChange: (String) -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onAllowHttpChange: (Boolean) -> Unit,
    onWebViewModeChange: (WebViewMode) -> Unit,
    onUserAgentProfileChange: (UserAgentProfile) -> Unit,
    onDeepDomClusteringChange: (Boolean) -> Unit,
    onParsingStrategyChange: (ParsingStrategy) -> Unit,
    onPaginationStrategyChange: (PaginationStrategy) -> Unit,
    onCustomRulesChange: ((CustomSelectorRules) -> CustomSelectorRules) -> Unit,
    onRunLivePreview: () -> Unit,
    onHeaderKeyChange: (String) -> Unit,
    onHeaderValueChange: (String) -> Unit,
    onAddHeader: () -> Unit,
    onRemoveHeader: (String) -> Unit,
    onSave: () -> Unit,
    onClearCache: () -> Unit,
    onReDiscover: (String, Boolean) -> Unit,
    onDelete: () -> Unit,
    onConsumeFeedback: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.savedFeedback) {
        uiState.savedFeedback?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            onConsumeFeedback()
        }
    }

    LaunchedEffect(uiState.deleted) {
        if (uiState.deleted) {
            onNavigateBack()
        }
    }

    Scaffold(
        topBar = {
            StudioTopBar(
                title = stringResource(R.string.settings_title),
                subtitle = uiState.config?.normalizedDomain,
                onNavigateBack = onNavigateBack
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
            val config = uiState.config
            if (uiState.isLoading && config == null) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            } else if (config != null) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 820.dp),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // 1. Provider Identity & Universal Modes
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
                                StudioSectionHeader(title = "Provider Identity & Runtime", trailing = config.id)

                                OutlinedTextField(
                                    value = uiState.nameInput,
                                    onValueChange = onNameChange,
                                    label = { Text("Display Name") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("settings_name_input")
                                )

                                Text(
                                    text = "Base URL: ${config.baseUrl}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                                    color = MaterialTheme.colorScheme.primary
                                )

                                config.lastSuccessfulDiscovery?.let { ts ->
                                    val formatted = remember(ts) {
                                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ts))
                                    }
                                    Text(
                                        text = "Last successful discovery: $formatted",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                Text("Sandboxed Headless WebView Mode", style = MaterialTheme.typography.titleSmall)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    WebViewMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = uiState.webViewMode == mode,
                                            onClick = { onWebViewModeChange(mode) },
                                            label = { Text(mode.name.replace('_', ' ')) }
                                        )
                                    }
                                }

                                Text("User-Agent Profile", style = MaterialTheme.typography.titleSmall)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    UserAgentProfile.entries.forEach { profile ->
                                        FilterChip(
                                            selected = uiState.userAgentProfile == profile,
                                            onClick = { onUserAgentProfileChange(profile) },
                                            label = { Text(profile.label) }
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Deep DOM Card Clustering", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "Automatically detects repeating visual card containers and content links.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = uiState.enableDeepDomClustering,
                                        onCheckedChange = onDeepDomClusteringChange,
                                        modifier = Modifier.testTag("settings_deep_dom_switch")
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Provider Enabled", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "Disabled providers remain stored locally but are excluded from active routing.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = uiState.enabled,
                                        onCheckedChange = onEnabledChange,
                                        modifier = Modifier.testTag("settings_enabled_switch")
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Permit HTTP Fallback", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            "Keep off unless this specific public host does not serve HTTPS.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Switch(
                                        checked = uiState.allowHttp,
                                        onCheckedChange = onAllowHttpChange,
                                        modifier = Modifier.testTag("settings_http_switch")
                                    )
                                }
                            }
                        }
                    }

                    // 2. Interactive CSS Selector & JSON Path Mapper with Live Preview
                    item {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                StudioSectionHeader(
                                    title = "Interactive CSS & JSON Path Mapper",
                                    trailing = "LIVE PREVIEW"
                                )
                                Text(
                                    text = "Customize extraction rules for websites with non-standard HTML layouts or custom JSON payloads. Leave fields blank to use automatic universal heuristics.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Text("HTML CSS Selectors", style = MaterialTheme.typography.titleSmall)

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = uiState.customRules.itemContainerSelector,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(itemContainerSelector = v) } },
                                        label = { Text("Item Container CSS") },
                                        placeholder = { Text("article, .card-item") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("css_container_input")
                                    )
                                    OutlinedTextField(
                                        value = uiState.customRules.titleSelector,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(titleSelector = v) } },
                                        label = { Text("Title CSS") },
                                        placeholder = { Text("h2, .title") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("css_title_input")
                                    )
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = uiState.customRules.linkSelector,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(linkSelector = v) } },
                                        label = { Text("Content Link CSS") },
                                        placeholder = { Text("a[href]") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("css_link_input")
                                    )
                                    OutlinedTextField(
                                        value = uiState.customRules.imageSelector,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(imageSelector = v) } },
                                        label = { Text("Image CSS") },
                                        placeholder = { Text("img") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("css_image_input")
                                    )
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = uiState.customRules.descriptionSelector,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(descriptionSelector = v) } },
                                        label = { Text("Description CSS") },
                                        placeholder = { Text("p, .synopsis") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = uiState.customRules.nextPageSelector,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(nextPageSelector = v) } },
                                        label = { Text("Next Page CSS") },
                                        placeholder = { Text("a.next, link[rel=next]") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Text("JSON Dot-Path & Key Mapping", style = MaterialTheme.typography.titleSmall)

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = uiState.customRules.jsonItemsPath,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(jsonItemsPath = v) } },
                                        label = { Text("Items Array Path") },
                                        placeholder = { Text("data.items") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("json_items_path_input")
                                    )
                                    OutlinedTextField(
                                        value = uiState.customRules.jsonTitleKey,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(jsonTitleKey = v) } },
                                        label = { Text("Title Field Key") },
                                        placeholder = { Text("title") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = uiState.customRules.jsonUrlKey,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(jsonUrlKey = v) } },
                                        label = { Text("Content URL Key") },
                                        placeholder = { Text("url") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = uiState.customRules.jsonStreamKey,
                                        onValueChange = { v -> onCustomRulesChange { it.copy(jsonStreamKey = v) } },
                                        label = { Text("Stream URL Key") },
                                        placeholder = { Text("hlsUrl") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                FilledTonalButton(
                                    onClick = onRunLivePreview,
                                    enabled = !uiState.isTestingRules,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("test_live_preview_button")
                                ) {
                                    if (uiState.isTestingRules) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    }
                                    Spacer(Modifier.size(8.dp))
                                    Text(if (uiState.isTestingRules) "Testing Against Live Website..." else "Test & Live Preview Extraction")
                                }

                                uiState.livePreviewError?.let { err ->
                                    StudioWarningBanner(message = err, isError = true)
                                }

                                uiState.livePreviewResult?.let { preview ->
                                    Surface(
                                        shape = MaterialTheme.shapes.medium,
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        border = BorderStroke(1.dp, TelemetryVerified.copy(alpha = 0.5f))
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "LIVE PREVIEW RESULTS (${preview.mediaKind})",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = TelemetryVerified
                                                )
                                                StudioTagChip(
                                                    text = "${preview.extractedPosts.size} ITEMS • ${preview.extractedStreams.size} STREAMS",
                                                    contentColor = TelemetryVerified
                                                )
                                            }

                                            preview.matchedContainerSelector?.let { sel ->
                                                Text(
                                                    text = "Matched Cluster / Rule: $sel",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }

                                            if (preview.extractedPosts.isEmpty()) {
                                                Text(
                                                    text = "0 items matched current rules. Try broadening the Item Container CSS selector (e.g., 'a[href]' or 'article').",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            } else {
                                                preview.extractedPosts.take(6).forEachIndexed { idx, post ->
                                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                        Text(
                                                            text = "${idx + 1}. ${post.title}",
                                                            style = MaterialTheme.typography.titleSmall,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Text(
                                                            text = post.contentUrl,
                                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                                            color = MaterialTheme.colorScheme.primary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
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

                    // 3. Parsing & Pagination Strategy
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
                                StudioSectionHeader(title = "Parsing & Pagination Strategy")

                                Text("Parsing Strategy", style = MaterialTheme.typography.titleSmall)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    ParsingStrategy.entries.forEach { strategy ->
                                        FilterChip(
                                            selected = uiState.parsingStrategy == strategy,
                                            onClick = { onParsingStrategyChange(strategy) },
                                            label = { Text(strategy.name.replace('_', ' ')) }
                                        )
                                    }
                                }

                                Text("Pagination Strategy", style = MaterialTheme.typography.titleSmall)
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    PaginationStrategy.entries.forEach { strategy ->
                                        FilterChip(
                                            selected = uiState.paginationStrategy == strategy,
                                            onClick = { onPaginationStrategyChange(strategy) },
                                            label = { Text(strategy.name.replace('_', ' ')) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 4. Permitted Custom Headers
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
                                StudioSectionHeader(title = "Permitted Custom Headers")

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = uiState.newHeaderKey,
                                        onValueChange = onHeaderKeyChange,
                                        label = { Text("Header") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = uiState.newHeaderValue,
                                        onValueChange = onHeaderValueChange,
                                        label = { Text("Value") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = onAddHeader) {
                                        Icon(Icons.Default.Add, contentDescription = "Add header")
                                    }
                                }

                                uiState.customHeaders.forEach { (key, value) ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "$key: $value",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        IconButton(onClick = { onRemoveHeader(key) }) {
                                            Icon(Icons.Default.Close, contentDescription = "Remove header")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 5. Save / Re-Discover / Clear Cache / Delete
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = onSave,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_save_button")
                            ) {
                                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(8.dp))
                                Text("Save Configuration & Custom Rules")
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onReDiscover(config.baseUrl, uiState.allowHttp) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_rediscover_button")
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Re-Discover")
                                }

                                OutlinedButton(
                                    onClick = onClearCache,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_clear_cache_button")
                                ) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(6.dp))
                                    Text("Clear Cache")
                                }
                            }

                            OutlinedButton(
                                onClick = onDelete,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = TelemetryError),
                                border = BorderStroke(1.dp, TelemetryError.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_delete_button")
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(8.dp))
                                Text("Remove Saved Provider")
                            }
                        }
                    }
                }
            }
        }
    }
}
