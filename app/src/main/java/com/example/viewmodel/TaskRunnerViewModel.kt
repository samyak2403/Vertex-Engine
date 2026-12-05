package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProviderRepository
import com.vertex.providerengine.models.PipelineExecutionReport
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderTaskType
import com.vertex.providerengine.models.TaskExecutionReport
import com.vertex.providerengine.models.UniversalProviderBundle
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class TaskWorkbenchTab {
    LIVE_TASK_RUNNER,
    SINGLE_FILE_BUNDLE
}

enum class BundleCodeFormat {
    VERTEX_JSON,
    UNIVERSAL_KOTLIN
}

data class TaskRunnerUiState(
    val isLoadingProvider: Boolean = false,
    val providerConfig: ProviderConfig? = null,
    val bundle: UniversalProviderBundle? = null,
    val bundleJson: String = "",
    val singleFileKotlinCode: String = "",
    val activeTab: TaskWorkbenchTab = TaskWorkbenchTab.LIVE_TASK_RUNNER,
    val bundleCodeFormat: BundleCodeFormat = BundleCodeFormat.VERTEX_JSON,
    val selectedTask: ProviderTaskType = ProviderTaskType.GET_CATALOG,
    val primaryInput: String = "",
    val pageInput: Int = 1,
    val isExecutingTask: Boolean = false,
    val isRunningPipeline: Boolean = false,
    val activeReport: TaskExecutionReport? = null,
    val pipelineReports: List<TaskExecutionReport> = emptyList(),
    val lastPipelineSummary: PipelineExecutionReport? = null,
    val showImportDialog: Boolean = false,
    val importJsonInput: String = "",
    val feedbackMessage: String? = null
)

class TaskRunnerViewModel(
    private val repository: ProviderRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(TaskRunnerUiState())
    val uiState: StateFlow<TaskRunnerUiState> = _uiState.asStateFlow()

    private var executionJob: Job? = null

    fun loadProvider(providerId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingProvider = true) }
            val config = repository.getProviderConfig(providerId)
            val bundle = repository.synthesizeUniversalBundle(providerId)
            val json = if (bundle != null) repository.exportBundleJson(bundle) else ""
            val code = if (bundle != null) repository.exportSingleFileUniversalCode(bundle) else ""
            val defaultTask = _uiState.value.selectedTask
            val sampleInput = bundle?.descriptorFor(defaultTask)?.sampleInput ?: config?.baseUrl.orEmpty()

            _uiState.update {
                it.copy(
                    isLoadingProvider = false,
                    providerConfig = config,
                    bundle = bundle,
                    bundleJson = json,
                    singleFileKotlinCode = code,
                    primaryInput = sampleInput,
                    pageInput = 1,
                    activeReport = null,
                    pipelineReports = emptyList(),
                    lastPipelineSummary = null
                )
            }
        }
    }

    fun selectTab(tab: TaskWorkbenchTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun selectBundleCodeFormat(format: BundleCodeFormat) {
        _uiState.update { it.copy(bundleCodeFormat = format) }
    }

    fun selectTask(taskType: ProviderTaskType, overrideInput: String? = null) {
        val bundle = _uiState.value.bundle
        val defaultSample = overrideInput
            ?: bundle?.descriptorFor(taskType)?.sampleInput
            ?: _uiState.value.providerConfig?.baseUrl.orEmpty()

        val existingFromPipeline = _uiState.value.pipelineReports.firstOrNull { it.taskType == taskType }
        _uiState.update {
            it.copy(
                selectedTask = taskType,
                primaryInput = defaultSample,
                pageInput = 1,
                activeReport = existingFromPipeline ?: it.activeReport?.takeIf { r -> r.taskType == taskType }
            )
        }
    }

    fun onPrimaryInputChange(value: String) {
        _uiState.update { it.copy(primaryInput = value) }
    }

    fun onPageChange(delta: Int) {
        _uiState.update { it.copy(pageInput = (it.pageInput + delta).coerceIn(1, 500)) }
    }

    fun runSelectedTask() {
        val config = _uiState.value.providerConfig ?: return
        val taskType = _uiState.value.selectedTask
        val input = _uiState.value.primaryInput
        val page = _uiState.value.pageInput

        executionJob?.cancel()
        executionJob = viewModelScope.launch {
            _uiState.update { it.copy(isExecutingTask = true) }
            val report = repository.executeProviderTask(
                providerId = config.id,
                taskType = taskType,
                primaryInput = input,
                page = page
            )
            _uiState.update { state ->
                val updatedPipelineList = if (state.pipelineReports.any { it.taskType == taskType }) {
                    state.pipelineReports.map { if (it.taskType == taskType) report else it }
                } else {
                    state.pipelineReports
                }
                state.copy(
                    isExecutingTask = false,
                    activeReport = report,
                    pipelineReports = updatedPipelineList
                )
            }
        }
    }

    fun runFullPipeline() {
        val config = _uiState.value.providerConfig ?: return
        executionJob?.cancel()
        executionJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRunningPipeline = true,
                    isExecutingTask = true,
                    pipelineReports = emptyList(),
                    lastPipelineSummary = null
                )
            }
            val completed = mutableListOf<TaskExecutionReport>()
            val pipelineResult = repository.executeFullTaskPipeline(config.id) { taskReport ->
                completed.add(taskReport)
                _uiState.update {
                    it.copy(
                        selectedTask = taskReport.taskType,
                        activeReport = taskReport,
                        pipelineReports = completed.toList()
                    )
                }
            }
            _uiState.update {
                it.copy(
                    isRunningPipeline = false,
                    isExecutingTask = false,
                    lastPipelineSummary = pipelineResult,
                    feedbackMessage = if (pipelineResult != null) {
                        val passed = pipelineResult.taskReports.count { r -> r.success }
                        "Executed all 6 provider tasks in ${pipelineResult.totalDurationMs}ms ($passed/6 succeeded)."
                    } else {
                        "Could not run full pipeline."
                    }
                )
            }
        }
    }

    fun toggleImportDialog(show: Boolean) {
        _uiState.update { it.copy(showImportDialog = show) }
    }

    fun onImportJsonInputChange(raw: String) {
        _uiState.update { it.copy(importJsonInput = raw) }
    }

    fun importBundleFromJson(rawJson: String, onImported: (String) -> Unit = {}) {
        viewModelScope.launch {
            val res = repository.importAndSaveBundleJson(rawJson)
            val importedConfig = res.data
            if (res.success && importedConfig != null) {
                _uiState.update {
                    it.copy(
                        showImportDialog = false,
                        importJsonInput = "",
                        feedbackMessage = "Imported single-file provider '${importedConfig.name}' (${importedConfig.normalizedDomain})."
                    )
                }
                loadProvider(importedConfig.id)
                onImported(importedConfig.id)
            } else {
                _uiState.update {
                    it.copy(
                        feedbackMessage = res.error?.message ?: "Failed to import .vertex.json bundle."
                    )
                }
            }
        }
    }

    fun notifyFeedback(message: String) {
        _uiState.update { it.copy(feedbackMessage = message) }
    }

    fun consumeFeedback() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }
}
