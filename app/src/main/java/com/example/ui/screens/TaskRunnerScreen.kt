package com.example.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioMetricTile
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryError
import com.example.ui.theme.TelemetryWarning
import com.example.ui.theme.TelemetryVerified
import com.example.viewmodel.BundleCodeFormat
import com.example.viewmodel.TaskRunnerUiState
import com.example.viewmodel.TaskWorkbenchTab
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.ProviderTaskType
import com.vertex.providerengine.models.TaskExecutionReport

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskRunnerScreen(
    uiState: TaskRunnerUiState,
    onNavigateBack: () -> Unit,
    onSelectTab: (TaskWorkbenchTab) -> Unit,
    onSelectBundleCodeFormat: (BundleCodeFormat) -> Unit,
    onSelectTask: (ProviderTaskType, String?) -> Unit,
    onPrimaryInputChange: (String) -> Unit,
    onPageChange: (Int) -> Unit,
    onRunSelectedTask: () -> Unit,
    onRunFullPipeline: () -> Unit,
    onToggleImportDialog: (Boolean) -> Unit,
    onImportJsonInputChange: (String) -> Unit,
    onImportBundleJson: (String) -> Unit,
    onNotifyFeedback: (String) -> Unit,
    onConsumeFeedback: () -> Unit,
    onOpenMediaDetails: (MediaPost) -> Unit,
    onOpenStreamPlayer: (String, String) -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val config = uiState.providerConfig

    LaunchedEffect(uiState.feedbackMessage) {
        uiState.feedbackMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            onConsumeFeedback()
        }
    }

    // Zero-permission SAF export launcher for .vertex.json
    val saveDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null && uiState.bundleJson.isNotBlank()) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(uiState.bundleJson.toByteArray(Charsets.UTF_8))
                }
                onNotifyFeedback("Saved single-file universal bundle (.vertex.json).")
            } catch (e: Exception) {
                onNotifyFeedback("Could not save file: ${e.message}")
            }
        }
    }

    // Zero-permission SAF import launcher for .vertex.json
    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                if (!content.isNullOrBlank()) {
                    onImportBundleJson(content)
                } else {
                    onNotifyFeedback("Selected file was empty.")
                }
            } catch (e: Exception) {
                onNotifyFeedback("Could not read file: ${e.message}")
            }
        }
    }

    if (uiState.showImportDialog) {
        AlertDialog(
            onDismissRequest = { onToggleImportDialog(false) },
            title = { Text("Import Single-File Provider (.vertex.json)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Paste a .vertex.json universal provider bundle or pick a file from device storage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = {
                            onToggleImportDialog(false)
                            openDocumentLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pick_vertex_json_file_button")
                    ) {
                        Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Choose .vertex.json File from Storage")
                    }
                    OutlinedTextField(
                        value = uiState.importJsonInput,
                        onValueChange = onImportJsonInputChange,
                        label = { Text("Paste .vertex.json Content") },
                        placeholder = { Text("{\n  \"schemaVersion\": \"1.0\",\n  \"bundleFormat\": \"vertex-universal-single-file\"...\n}") },
                        minLines = 6,
                        maxLines = 12,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_vertex_json_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { onImportBundleJson(uiState.importJsonInput) },
                    enabled = uiState.importJsonInput.isNotBlank(),
                    modifier = Modifier.testTag("confirm_import_vertex_json_button")
                ) {
                    Text("Validate & Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { onToggleImportDialog(false) }) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            StudioTopBar(
                title = "Universal Task Workbench",
                subtitle = config?.let { "${it.name} • ${it.normalizedDomain}" } ?: "Single-File Provider Engine",
                onNavigateBack = onNavigateBack,
                actions = {
                    IconButton(
                        onClick = { onToggleImportDialog(true) },
                        modifier = Modifier.testTag("topbar_import_bundle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.FileOpen,
                            contentDescription = "Import .vertex.json bundle"
                        )
                    }
                    if (uiState.bundleJson.isNotBlank()) {
                        IconButton(
                            onClick = {
                                val fileName = "${config?.id ?: "provider"}.vertex.json"
                                saveDocumentLauncher.launch(fileName)
                            },
                            modifier = Modifier.testTag("topbar_export_bundle_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "Save .vertex.json file"
                            )
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            TabRow(
                selectedTabIndex = uiState.activeTab.ordinal,
                containerColor = MaterialTheme.colorScheme.surface,
                modifier = Modifier.widthIn(max = 840.dp)
            ) {
                Tab(
                    selected = uiState.activeTab == TaskWorkbenchTab.LIVE_TASK_RUNNER,
                    onClick = { onSelectTab(TaskWorkbenchTab.LIVE_TASK_RUNNER) },
                    text = { Text("Live Task Runner (6 Tasks)") },
                    icon = { Icon(Icons.Default.Terminal, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("tab_live_task_runner")
                )
                Tab(
                    selected = uiState.activeTab == TaskWorkbenchTab.SINGLE_FILE_BUNDLE,
                    onClick = { onSelectTab(TaskWorkbenchTab.SINGLE_FILE_BUNDLE) },
                    text = { Text("Single-File Bundle (.vertex.json)") },
                    icon = { Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.testTag("tab_single_file_bundle")
                )
            }

            when {
                uiState.isLoadingProvider && config == null -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                config == null -> {
                    Box(modifier = Modifier.padding(16.dp)) {
                        StudioEmptyState(
                            title = "No Provider Selected",
                            body = "Import a .vertex.json single-file bundle or inspect a website URL first.",
                            action = {
                                Button(onClick = { onToggleImportDialog(true) }) {
                                    Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(8.dp))
                                    Text("Import .vertex.json Bundle")
                                }
                            }
                        )
                    }
                }
                uiState.activeTab == TaskWorkbenchTab.LIVE_TASK_RUNNER -> {
                    LiveTaskRunnerContent(
                        uiState = uiState,
                        onSelectTask = onSelectTask,
                        onPrimaryInputChange = onPrimaryInputChange,
                        onPageChange = onPageChange,
                        onRunSelectedTask = onRunSelectedTask,
                        onRunFullPipeline = onRunFullPipeline,
                        onCopyJson = { json ->
                            clipboardManager.setText(AnnotatedString(json))
                            onNotifyFeedback("Copied task output JSON to clipboard.")
                        },
                        onOpenMediaDetails = onOpenMediaDetails,
                        onOpenStreamPlayer = onOpenStreamPlayer
                    )
                }
                else -> {
                    SingleFileBundleContent(
                        uiState = uiState,
                        onSelectFormat = onSelectBundleCodeFormat,
                        onCopyCode = { text, label ->
                            clipboardManager.setText(AnnotatedString(text))
                            onNotifyFeedback("Copied $label to clipboard.")
                        },
                        onSaveFile = {
                            val fileName = "${config.id}.vertex.json"
                            saveDocumentLauncher.launch(fileName)
                        },
                        onShareBundle = {
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "application/json"
                                putExtra(Intent.EXTRA_SUBJECT, "${config.name} (.vertex.json)")
                                putExtra(Intent.EXTRA_TEXT, uiState.bundleJson)
                            }
                            context.startActivity(Intent.createChooser(sendIntent, "Share .vertex.json Bundle"))
                        },
                        onOpenImport = { onToggleImportDialog(true) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveTaskRunnerContent(
    uiState: TaskRunnerUiState,
    onSelectTask: (ProviderTaskType, String?) -> Unit,
    onPrimaryInputChange: (String) -> Unit,
    onPageChange: (Int) -> Unit,
    onRunSelectedTask: () -> Unit,
    onRunFullPipeline: () -> Unit,
    onCopyJson: (String) -> Unit,
    onOpenMediaDetails: (MediaPost) -> Unit,
    onOpenStreamPlayer: (String, String) -> Unit
) {
    val bundle = uiState.bundle
    val selectedTask = uiState.selectedTask
    val descriptor = bundle?.descriptorFor(selectedTask)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 840.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Full Pipeline Banner & Selector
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
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "VERTEX-PROVIDERS UNIFIED TASK ENGINE",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Test each of the 6 provider tasks live or execute the full sequential pipeline.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FilledTonalButton(
                            onClick = onRunFullPipeline,
                            enabled = !uiState.isExecutingTask,
                            modifier = Modifier.testTag("run_full_pipeline_button")
                        ) {
                            if (uiState.isRunningPipeline) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.PlaylistPlay, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.size(6.dp))
                            Text("Run All 6 Tasks")
                        }
                    }

                    // 6 Task Chips
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ProviderTaskType.entries.forEach { task ->
                            val pipelineReportForTask = uiState.pipelineReports.firstOrNull { it.taskType == task }
                            FilterChip(
                                selected = selectedTask == task,
                                onClick = { onSelectTask(task, null) },
                                label = {
                                    Text(
                                        text = task.signature,
                                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily)
                                    )
                                },
                                leadingIcon = if (pipelineReportForTask != null) {
                                    {
                                        Icon(
                                            imageVector = if (pipelineReportForTask.success) Icons.Default.CheckCircle else Icons.Default.Error,
                                            contentDescription = null,
                                            tint = if (pipelineReportForTask.success) TelemetryVerified else TelemetryError,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else null,
                                modifier = Modifier.testTag("task_chip_${task.name}")
                            )
                        }
                    }
                }
            }
        }

        // 2. Selected Task Descriptor & Live Input Console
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selectedTask.title,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = selectedTask.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (descriptor != null) {
                            StudioTagChip(
                                text = descriptor.strategy.name,
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }

                    if (descriptor != null) {
                        Text(
                            text = "Template: ${descriptor.urlTemplate}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    // Dynamic parameter input bar
                    if (selectedTask != ProviderTaskType.GET_CATALOG) {
                        val inputLabel = when (selectedTask) {
                            ProviderTaskType.GET_POSTS -> "Catalog Filter / Section URL"
                            ProviderTaskType.SEARCH -> "Search Query"
                            ProviderTaskType.GET_METADATA -> "Content Detail URL (contentUrl)"
                            ProviderTaskType.GET_EPISODES -> "Series / Season URL (seasonUrl)"
                            ProviderTaskType.GET_STREAMS -> "Stream Page or Manifest URL (contentUrl)"
                            else -> "Input"
                        }
                        OutlinedTextField(
                            value = uiState.primaryInput,
                            onValueChange = onPrimaryInputChange,
                            label = { Text(inputLabel) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFontFamily),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("task_primary_input")
                        )
                    }

                    if (selectedTask == ProviderTaskType.GET_POSTS || selectedTask == ProviderTaskType.SEARCH) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Page:",
                                style = MaterialTheme.typography.labelMedium
                            )
                            IconButton(
                                onClick = { onPageChange(-1) },
                                enabled = uiState.pageInput > 1
                            ) {
                                Icon(Icons.Default.Remove, contentDescription = "Previous page")
                            }
                            Text(
                                text = uiState.pageInput.toString(),
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = MonoFontFamily)
                            )
                            IconButton(onClick = { onPageChange(1) }) {
                                Icon(Icons.Default.Add, contentDescription = "Next page")
                            }
                        }
                    }

                    Button(
                        onClick = onRunSelectedTask,
                        enabled = !uiState.isExecutingTask,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("execute_selected_task_button")
                    ) {
                        if (uiState.isExecutingTask && !uiState.isRunningPipeline) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.size(8.dp))
                        Text("Execute ${selectedTask.signature}")
                    }
                }
            }
        }

        // 3. Pipeline Summary Strip (if Run All 6 Tasks was executed)
        if (uiState.pipelineReports.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StudioSectionHeader(
                        title = "6-Task Pipeline Matrix",
                        trailing = uiState.lastPipelineSummary?.let { "${it.totalDurationMs}ms TOTAL" } ?: "RUNNING"
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        uiState.pipelineReports.forEach { rep ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(
                                    1.dp,
                                    if (rep.taskType == selectedTask) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier.clickable { onSelectTask(rep.taskType, null) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = if (rep.success) Icons.Default.CheckCircle else Icons.Default.Error,
                                        contentDescription = null,
                                        tint = if (rep.success) TelemetryVerified else TelemetryError,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Column {
                                        Text(
                                            text = rep.taskType.signature,
                                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily)
                                        )
                                        Text(
                                            text = "${rep.itemCount} items • ${rep.durationMs}ms",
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

        // 4. Active Task Execution Telemetry & Results
        val report = uiState.activeReport
        if (report != null) {
            item {
                TaskReportTelemetryCard(
                    report = report,
                    onCopyJson = { onCopyJson(report.rawJsonPreview) }
                )
            }

            if (!report.errorMessage.isNullOrBlank()) {
                item {
                    StudioWarningBanner(message = report.errorMessage!!, isError = true)
                }
            }

            if (report.warnings.isNotEmpty()) {
                item {
                    StudioWarningBanner(message = report.warnings.joinToString("\n"), isError = false)
                }
            }

            // Normalized interactive items for each task type
            when (report.taskType) {
                ProviderTaskType.GET_CATALOG -> {
                    if (report.catalogItems.isNotEmpty()) {
                        item {
                            StudioSectionHeader(
                                title = "Normalized Catalog Filters (Tap to run getPosts)",
                                trailing = "${report.catalogItems.size} FILTERS"
                            )
                        }
                        items(report.catalogItems, key = { it.id + it.filter }) { cat ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectTask(ProviderTaskType.GET_POSTS, cat.filter)
                                    },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(text = cat.title, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = cat.filter,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    StudioTagChip(text = "TEST POSTS →")
                                }
                            }
                        }
                    }
                }

                ProviderTaskType.GET_POSTS, ProviderTaskType.SEARCH -> {
                    val posts = report.posts?.items.orEmpty()
                    if (posts.isNotEmpty()) {
                        item {
                            StudioSectionHeader(
                                title = "Normalized MediaPosts (Tap to test getMetadata or view details)",
                                trailing = "${posts.size} ITEMS"
                            )
                        }
                        items(posts.take(25), key = { it.id + it.contentUrl }) { post ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(text = post.title, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = post.contentUrl,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!post.description.isNullOrBlank()) {
                                        Text(
                                            text = post.description!!,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(
                                            onClick = { onSelectTask(ProviderTaskType.GET_METADATA, post.contentUrl) }
                                        ) {
                                            Text("Test getMetadata()")
                                        }
                                        TextButton(
                                            onClick = { onSelectTask(ProviderTaskType.GET_STREAMS, post.contentUrl) }
                                        ) {
                                            Text("Test getStreams()")
                                        }
                                        TextButton(onClick = { onOpenMediaDetails(post) }) {
                                            Text("Open Details")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                ProviderTaskType.GET_METADATA -> {
                    val meta = report.metadata
                    if (meta != null) {
                        item {
                            StudioSectionHeader(title = "Normalized MediaMetadata", trailing = meta.contentType.name)
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(text = meta.title, style = MaterialTheme.typography.titleLarge)
                                    if (!meta.description.isNullOrBlank()) {
                                        Text(
                                            text = meta.description!!,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        meta.releaseDate?.let { StudioTagChip(text = "Release: $it") }
                                        meta.duration?.let { StudioTagChip(text = "Duration: $it") }
                                        meta.director?.let { StudioTagChip(text = "Director: $it") }
                                        meta.genres.forEach { g -> StudioTagChip(text = g) }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilledTonalButton(
                                            onClick = { onSelectTask(ProviderTaskType.GET_STREAMS, report.targetUrl) }
                                        ) {
                                            Text("Test getStreams() on URL")
                                        }
                                        OutlinedButton(
                                            onClick = { onOpenStreamPlayer(report.targetUrl, meta.title) }
                                        ) {
                                            Text("Open Stream Player")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                ProviderTaskType.GET_EPISODES -> {
                    if (report.episodes.isNotEmpty()) {
                        item {
                            StudioSectionHeader(
                                title = "Normalized Episodes",
                                trailing = "${report.episodes.size} EPISODES"
                            )
                        }
                        items(report.episodes.take(30), key = { it.id + it.episodeUrl }) { ep ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectTask(ProviderTaskType.GET_STREAMS, ep.episodeUrl)
                                    },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "S${ep.seasonNumber ?: 1}:E${ep.episodeNumber ?: 1} — ${ep.title}",
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = ep.episodeUrl,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    StudioTagChip(text = "STREAMS →")
                                }
                            }
                        }
                    }
                }

                ProviderTaskType.GET_STREAMS -> {
                    if (report.streams.isNotEmpty()) {
                        item {
                            StudioSectionHeader(
                                title = "Normalized Authorized MediaStreams",
                                trailing = "${report.streams.size} STREAMS"
                            )
                        }
                        items(report.streams, key = { it.id + it.url }) { stream ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(text = stream.server, style = MaterialTheme.typography.titleSmall)
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            StudioTagChip(text = stream.format.name)
                                            stream.quality?.let { StudioTagChip(text = it) }
                                        }
                                    }
                                    Text(
                                        text = stream.url,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Button(
                                        onClick = { onOpenStreamPlayer(report.targetUrl, stream.server) },
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Inspect & Play in Media3")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Raw JSON Preview Console
            if (report.rawJsonPreview.isNotBlank()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StudioSectionHeader(title = "Task Output JSON Payload", trailing = "NORMALIZED")
                            TextButton(onClick = { onCopyJson(report.rawJsonPreview) }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Copy JSON")
                            }
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Text(
                                text = report.rawJsonPreview.take(4_500),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskReportTelemetryCard(
    report: TaskExecutionReport,
    onCopyJson: () -> Unit
) {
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (report.success) Icons.Default.CheckCircle else Icons.Default.Error,
                        contentDescription = null,
                        tint = if (report.success) TelemetryVerified else TelemetryError
                    )
                    Text(
                        text = report.taskType.signature,
                        style = MaterialTheme.typography.titleMedium.copy(fontFamily = MonoFontFamily)
                    )
                }
                IconButton(onClick = onCopyJson) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy JSON output")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StudioMetricTile(
                    label = "STATUS",
                    value = if (report.success) "PASS" else "FAIL",
                    accent = if (report.success) TelemetryVerified else TelemetryError,
                    modifier = Modifier.weight(1f)
                )
                StudioMetricTile(
                    label = "ITEMS",
                    value = report.itemCount.toString(),
                    accent = if (report.itemCount > 0) TelemetryVerified else TelemetryWarning,
                    modifier = Modifier.weight(1f)
                )
                StudioMetricTile(
                    label = "LATENCY",
                    value = "${report.durationMs}ms",
                    modifier = Modifier.weight(1f)
                )
                StudioMetricTile(
                    label = "STRATEGY",
                    value = report.strategyUsed.take(10),
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = "Target: ${report.targetUrl}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun SingleFileBundleContent(
    uiState: TaskRunnerUiState,
    onSelectFormat: (BundleCodeFormat) -> Unit,
    onCopyCode: (String, String) -> Unit,
    onSaveFile: () -> Unit,
    onShareBundle: () -> Unit,
    onOpenImport: () -> Unit
) {
    val activeCode = if (uiState.bundleCodeFormat == BundleCodeFormat.VERTEX_JSON) {
        uiState.bundleJson
    } else {
        uiState.singleFileKotlinCode
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 840.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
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
                    Text(
                        text = "SINGLE-FILE UNIVERSAL PROVIDER BUNDLE",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "All 6 vertex-providers tasks (getCatalog, getPosts, search, getMetadata, getEpisodes, getStreams), extraction strategies, and custom CSS/JSON rules are compiled into a single portable file.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = uiState.bundleCodeFormat == BundleCodeFormat.VERTEX_JSON,
                            onClick = { onSelectFormat(BundleCodeFormat.VERTEX_JSON) },
                            label = { Text(".vertex.json Blueprint") },
                            modifier = Modifier.testTag("format_chip_vertex_json")
                        )
                        FilterChip(
                            selected = uiState.bundleCodeFormat == BundleCodeFormat.UNIVERSAL_KOTLIN,
                            onClick = { onSelectFormat(BundleCodeFormat.UNIVERSAL_KOTLIN) },
                            label = { Text("Single-File Kotlin Task Definition") },
                            modifier = Modifier.testTag("format_chip_universal_kotlin")
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val label = if (uiState.bundleCodeFormat == BundleCodeFormat.VERTEX_JSON) {
                                    ".vertex.json bundle"
                                } else {
                                    "Single-File Kotlin provider definition"
                                }
                                onCopyCode(activeCode, label)
                            },
                            modifier = Modifier.testTag("copy_single_file_bundle_button")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Copy Single-File")
                        }
                        FilledTonalButton(
                            onClick = onSaveFile,
                            modifier = Modifier.testTag("save_vertex_json_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Save .vertex.json")
                        }
                        OutlinedButton(
                            onClick = onShareBundle,
                            modifier = Modifier.testTag("share_vertex_json_button")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Share")
                        }
                        OutlinedButton(
                            onClick = onOpenImport,
                            modifier = Modifier.testTag("import_vertex_json_button")
                        ) {
                            Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("Import .vertex.json")
                        }
                    }
                }
            }
        }

        item {
            StudioSectionHeader(
                title = if (uiState.bundleCodeFormat == BundleCodeFormat.VERTEX_JSON) {
                    "Generated .vertex.json Bundle"
                } else {
                    "Generated Single-File Universal Provider"
                },
                trailing = "${activeCode.lines().size} LINES"
            )
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Text(
                    text = activeCode,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp)
                )
            }
        }
    }
}
