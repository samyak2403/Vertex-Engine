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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryError
import com.example.ui.theme.TelemetryVerified
import com.example.viewmodel.DiscoveryUiState
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.provider.ManifestProviderEntry

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddProviderScreen(
    uiState: DiscoveryUiState,
    onNavigateBack: () -> Unit,
    onUrlChange: (String) -> Unit,
    onAllowHttpChange: (Boolean) -> Unit,
    onWebViewModeChange: (WebViewMode) -> Unit,
    onUserAgentProfileChange: (UserAgentProfile) -> Unit,
    onDeepDomClusteringChange: (Boolean) -> Unit,
    onInspectSitemapChange: (Boolean) -> Unit,
    onInspectFeedsChange: (Boolean) -> Unit,
    onHeaderKeyChange: (String) -> Unit,
    onHeaderValueChange: (String) -> Unit,
    onAddHeader: () -> Unit,
    onRemoveHeader: (String) -> Unit,
    onStartDiscovery: () -> Unit,
    onManifestUrlChange: (String) -> Unit = {},
    onFetchManifest: () -> Unit = {},
    onImportManifestEntry: (ManifestProviderEntry) -> Unit = {},
    onImportAllManifestEntries: () -> Unit = {}
) {
    Scaffold(
        topBar = {
            StudioTopBar(
                title = stringResource(R.string.add_provider_title),
                subtitle = "Universal Website, SPA, CMS, Feed & M3U Inspector",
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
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
                            StudioSectionHeader(title = "Universal Website or Stream URL", trailing = "ALL FORMATS")

                            OutlinedTextField(
                                value = uiState.inputUrl,
                                onValueChange = onUrlChange,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("provider_url_input"),
                                label = { Text("Website, SPA, RSS, or M3U/M3U8 URL") },
                                placeholder = { Text("https://www.mxplayer.in") },
                                leadingIcon = { Icon(Icons.Default.Public, contentDescription = null) },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = MonoFontFamily),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Go
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = { if (uiState.isInputValid) onStartDiscovery() }
                                ),
                                isError = uiState.inputUrl.isNotBlank() && !uiState.isInputValid,
                                supportingText = {
                                    uiState.validationHint?.let { hint ->
                                        Text(
                                            text = hint,
                                            color = if (uiState.isInputValid) TelemetryVerified else TelemetryError,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            )

                            Text(
                                text = "Quick example inputs (engine inspects any website, SPA, CMS, feed, or M3U):",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    "https://www.mxplayer.in",
                                    "https://archive.org",
                                    "https://vimeo.com",
                                    "https://blender.org"
                                ).forEach { sampleUrl ->
                                    AssistChip(
                                        onClick = { onUrlChange(sampleUrl) },
                                        label = {
                                            Text(
                                                text = sampleUrl.removePrefix("https://"),
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        },
                                        modifier = Modifier.testTag("example_url_${sampleUrl.hashCode()}")
                                    )
                                }
                            }

                            Button(
                                onClick = onStartDiscovery,
                                enabled = uiState.isInputValid,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("start_discovery_button")
                            ) {
                                Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(8.dp))
                                Text("Run Universal Discovery")
                            }
                        }
                    }
                }

                // Vertex / GitHub Manifest URL Importer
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
                            StudioSectionHeader(
                                title = stringResource(R.string.manifest_import_title),
                                trailing = "JSON / GITHUB"
                            )

                            OutlinedTextField(
                                value = uiState.manifestUrlInput,
                                onValueChange = onManifestUrlChange,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("manifest_url_input"),
                                label = { Text("Manifest or GitHub Repo URL") },
                                placeholder = { Text(stringResource(R.string.manifest_import_hint)) },
                                leadingIcon = { Icon(Icons.Default.CloudDownload, contentDescription = null) },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Go
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = { if (uiState.manifestUrlInput.isNotBlank()) onFetchManifest() }
                                )
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = onFetchManifest,
                                    enabled = uiState.manifestUrlInput.isNotBlank() && !uiState.isLoadingManifest,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("fetch_manifest_button")
                                ) {
                                    if (uiState.isLoadingManifest) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.CloudDownload,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.size(8.dp))
                                    Text(stringResource(R.string.manifest_fetch_action))
                                }

                                val readyCount = uiState.manifestPreview?.entries?.count {
                                    !it.baseUrl.isNullOrBlank() || it.bundledConfig != null
                                } ?: 0
                                if (readyCount > 1) {
                                    Button(
                                        onClick = onImportAllManifestEntries,
                                        modifier = Modifier.testTag("import_all_manifest_button")
                                    ) {
                                        Icon(
                                            Icons.Default.DownloadDone,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.size(6.dp))
                                        Text(stringResource(R.string.manifest_import_all, readyCount))
                                    }
                                }
                            }

                            uiState.manifestError?.let { err ->
                                StudioWarningBanner(message = err, isError = true)
                            }

                            uiState.manifestStatusMessage?.let { status ->
                                Text(
                                    text = status,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TelemetryVerified
                                )
                            }

                            uiState.manifestPreview?.let { preview ->
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "Source: ${preview.resolvedManifestUrl}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    preview.entries.take(20).forEach { entry ->
                                        val isImported = entry.id in uiState.importedManifestIds
                                        val hasDirectTarget = !entry.baseUrl.isNullOrBlank() || entry.bundledConfig != null
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(end = 8.dp),
                                                verticalArrangement = Arrangement.spacedBy(2.dp)
                                            ) {
                                                Text(
                                                    text = entry.displayName,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = entry.baseUrl ?: "${entry.type} • ${entry.value}",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (isImported) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.CheckCircle,
                                                        contentDescription = "Imported",
                                                        tint = TelemetryVerified,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                    Text(
                                                        text = "Added",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = TelemetryVerified
                                                    )
                                                }
                                            } else if (hasDirectTarget) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    entry.baseUrl?.let { url ->
                                                        TextButton(
                                                            onClick = { onUrlChange(url) },
                                                            modifier = Modifier.testTag("use_manifest_url_${entry.id}")
                                                        ) {
                                                            Text("Inspect")
                                                        }
                                                    }
                                                    OutlinedButton(
                                                        onClick = { onImportManifestEntry(entry) },
                                                        modifier = Modifier.testTag("import_manifest_${entry.id}")
                                                    ) {
                                                        Text(stringResource(R.string.manifest_import_provider))
                                                    }
                                                }
                                            } else {
                                                Text(
                                                    text = "Metadata only",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Universal SPA & Extraction Mode Options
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
                            StudioSectionHeader(title = "Universal Engine Options", trailing = "SPA + DOM + API")

                            Text("Sandboxed Headless WebView (Client-Rendered SPAs)", style = MaterialTheme.typography.titleSmall)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                WebViewMode.entries.forEach { mode ->
                                    val label = when (mode) {
                                        WebViewMode.AUTO_SPA_FALLBACK -> "Auto SPA Fallback"
                                        WebViewMode.ALWAYS -> "Always Render DOM"
                                        WebViewMode.DISABLED -> "Static HTTP Only"
                                    }
                                    FilterChip(
                                        selected = uiState.webViewMode == mode,
                                        onClick = { onWebViewModeChange(mode) },
                                        label = { Text(label) },
                                        modifier = Modifier.testTag("webview_mode_${mode.name}")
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
                                        label = { Text(profile.label) },
                                        modifier = Modifier.testTag("ua_profile_${profile.name}")
                                    )
                                }
                            }

                            SecurityToggleRow(
                                title = "Deep HTML DOM Card & Link-Cluster Heuristics",
                                subtitle = "Detects repeating visual cards, lazy-loaded images, and content links on any website.",
                                checked = uiState.enableDeepDomClustering,
                                onCheckedChange = onDeepDomClusteringChange,
                                tag = "toggle_deep_dom"
                            )

                            SecurityToggleRow(
                                title = "Inspect Public Feeds & OpenSearch XML",
                                subtitle = "Parses RSS/Atom, Podcast enclosures, and OpenSearch XML search templates.",
                                checked = uiState.inspectFeeds,
                                onCheckedChange = onInspectFeedsChange,
                                tag = "toggle_inspect_feeds"
                            )

                            SecurityToggleRow(
                                title = "Inspect Public Sitemaps",
                                subtitle = "Reads robots.txt Sitemap directives, sitemap.xml, and video sitemap tags.",
                                checked = uiState.inspectSitemap,
                                onCheckedChange = onInspectSitemapChange,
                                tag = "toggle_inspect_sitemap"
                            )

                            SecurityToggleRow(
                                title = "Allow Explicit HTTP Fallback",
                                subtitle = "Disabled by default. Keeps private/loopback IP blocking active.",
                                checked = uiState.allowHttp,
                                onCheckedChange = onAllowHttpChange,
                                tag = "toggle_allow_http"
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "Security policy active",
                                    tint = TelemetryVerified,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Private IPs, loopback hosts, redirect downgrades, and third-party cookies are always blocked.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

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
                            StudioSectionHeader(title = "Permitted Custom Headers", trailing = "OPTIONAL")
                            Text(
                                text = "Sensitive auth/cookie headers are stripped automatically. Use only for safe public headers such as Accept-Language.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = uiState.customHeaderKey,
                                    onValueChange = onHeaderKeyChange,
                                    label = { Text("Header") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("custom_header_key_input")
                                )
                                OutlinedTextField(
                                    value = uiState.customHeaderValue,
                                    onValueChange = onHeaderValueChange,
                                    label = { Text("Value") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("custom_header_value_input")
                                )
                                IconButton(
                                    onClick = onAddHeader,
                                    modifier = Modifier.testTag("add_custom_header_button")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Add custom header")
                                }
                            }

                            uiState.customHeaders.forEach { (key, value) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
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
            }
        }
    }
}

@Composable
private fun SecurityToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}
