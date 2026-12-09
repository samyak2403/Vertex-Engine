package com.example.data

import com.vertex.providerengine.VertexProviderEngine
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.DiscoveryReport
import com.vertex.providerengine.models.DiscoveryStageUpdate
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.ErrorCode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.PaginatedPosts
import com.vertex.providerengine.models.PipelineExecutionReport
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.models.ProviderTaskType
import com.vertex.providerengine.models.TaskExecutionReport
import com.vertex.providerengine.models.UniversalProviderBundle
import com.vertex.providerengine.provider.DiscoveryOptions
import com.vertex.providerengine.provider.Provider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

class ProviderRepository(
    private val engine: VertexProviderEngine
) {
    fun observeSavedProviders(): Flow<List<ProviderConfig>> {
        return engine.configStore.observeAll().onEach { configs ->
            engine.registry.syncConfigs(configs)
        }
    }

    suspend fun getProviderConfig(providerId: String): ProviderConfig? {
        return engine.configStore.getById(providerId)
    }

    suspend fun getOrRegisterProvider(providerId: String): Provider? {
        engine.registry.getById(providerId)?.let { return it }
        val config = engine.configStore.getById(providerId) ?: return null
        return engine.registry.registerFromConfig(config)
    }

    suspend fun discoverAndSaveProvider(
        rawUrl: String,
        options: DiscoveryOptions,
        onStageProgress: (List<DiscoveryStageUpdate>) -> Unit
    ): ProviderResult<DiscoveryReport> {
        val result = engine.discoveryEngine.discover(
            rawUrl = rawUrl,
            options = options,
            onStageProgress = onStageProgress
        )

        val reportToPersist = result.data
        if (reportToPersist != null) {
            val existing = engine.configStore.getById(reportToPersist.providerInfo.id)
            val newConfig = engine.discoveryEngine.toProviderConfig(reportToPersist, options).let { base ->
                if (existing != null) {
                    base.copy(
                        name = existing.name.ifBlank { base.name },
                        customRules = if (options.customRules.hasAnyRules) options.customRules else existing.customRules,
                        customHeaders = if (options.customHeaders.isNotEmpty()) options.customHeaders else existing.customHeaders,
                        metadataMappings = existing.metadataMappings
                    )
                } else {
                    base
                }
            }
            engine.configStore.save(newConfig)
            engine.registry.registerFromConfig(newConfig)
        }

        return result
    }

    suspend fun previewCustomRules(
        targetUrl: String,
        rules: com.vertex.providerengine.models.CustomSelectorRules,
        allowHttp: Boolean,
        userAgentProfile: com.vertex.providerengine.models.UserAgentProfile,
        customHeaders: Map<String, String>
    ): ProviderResult<com.vertex.providerengine.provider.LiveRulePreviewResult> {
        return engine.discoveryEngine.previewCustomRules(
            targetUrl = targetUrl,
            rules = rules,
            allowHttp = allowHttp,
            userAgentProfile = userAgentProfile,
            customHeaders = customHeaders
        )
    }

    suspend fun synthesizeUniversalBundle(providerId: String): UniversalProviderBundle? {
        val config = engine.configStore.getById(providerId) ?: return null
        return engine.taskEngine.synthesizeBundle(config)
    }

    fun exportBundleJson(bundle: UniversalProviderBundle): String {
        return engine.taskEngine.exportBundleJson(bundle)
    }

    fun exportSingleFileUniversalCode(bundle: UniversalProviderBundle): String {
        return engine.taskEngine.exportSingleFileUniversalCode(bundle)
    }

    suspend fun importAndSaveBundleJson(rawJson: String): ProviderResult<ProviderConfig> {
        val imported = engine.taskEngine.importBundleJson(rawJson)
        val config = imported.data
        if (imported.success && config != null) {
            engine.configStore.save(config)
            engine.registry.registerFromConfig(config)
        }
        return imported
    }

    suspend fun fetchManifestPreview(
        manifestUrl: String,
        allowHttp: Boolean = false
    ): ProviderResult<com.vertex.providerengine.provider.ManifestImportPreview> {
        return engine.manifestImporter.fetchManifestPreview(manifestUrl, allowHttp = allowHttp)
    }

    suspend fun importManifestEntry(
        entry: com.vertex.providerengine.provider.ManifestProviderEntry,
        allowHttp: Boolean = false
    ): ProviderResult<ProviderConfig> {
        val config = engine.manifestImporter.toProviderConfig(entry, allowHttp = allowHttp)
            ?: return ProviderResult.failure(
                code = ErrorCode.INVALID_URL,
                message = "Provider '${entry.displayName}' does not declare a valid baseUrl in the manifest.",
                source = entry.sourceManifestUrl
            )
        engine.configStore.save(config)
        engine.registry.registerFromConfig(config)
        return ProviderResult.ok(data = config, source = entry.sourceManifestUrl)
    }

    suspend fun executeProviderTask(
        providerId: String,
        taskType: ProviderTaskType,
        primaryInput: String,
        page: Int
    ): TaskExecutionReport {
        val provider = getOrRegisterProvider(providerId)
            ?: return TaskExecutionReport(
                taskType = taskType,
                success = false,
                inputSummary = primaryInput,
                targetUrl = providerId,
                strategyUsed = "NONE",
                durationMs = 0L,
                itemCount = 0,
                errorMessage = "Provider '$providerId' not found."
            )
        return engine.taskEngine.executeTask(
            provider = provider,
            taskType = taskType,
            primaryInput = primaryInput,
            page = page
        )
    }

    suspend fun executeFullTaskPipeline(
        providerId: String,
        onTaskCompleted: (TaskExecutionReport) -> Unit = {}
    ): PipelineExecutionReport? {
        val provider = getOrRegisterProvider(providerId) ?: return null
        return engine.taskEngine.executeFullPipeline(provider, onTaskCompleted)
    }

    suspend fun updateProviderConfig(config: ProviderConfig) {
        engine.configStore.save(config)
        engine.registry.registerFromConfig(config)
    }

    suspend fun setProviderEnabled(providerId: String, enabled: Boolean) {
        engine.configStore.setEnabled(providerId, enabled)
        engine.configStore.getById(providerId)?.let { engine.registry.registerFromConfig(it) }
    }

    suspend fun deleteProvider(providerId: String) {
        engine.configStore.delete(providerId)
        engine.registry.unregister(providerId)
    }

    suspend fun getCatalog(providerId: String, forceRefresh: Boolean = false): ProviderResult<List<CatalogItem>> {
        val provider = getOrRegisterProvider(providerId)
            ?: return ProviderResult.failure(ErrorCode.UNSUPPORTED_PROVIDER, "Provider '$providerId' not found.", providerId)
        return if (forceRefresh) provider.refreshCatalog() else provider.getCatalog()
    }

    suspend fun getPosts(
        providerId: String,
        filter: String,
        page: Int,
        forceRefresh: Boolean = false
    ): ProviderResult<PaginatedPosts> {
        val provider = getOrRegisterProvider(providerId)
            ?: return ProviderResult.failure(ErrorCode.UNSUPPORTED_PROVIDER, "Provider '$providerId' not found.", providerId)
        return provider.getPosts(filter, page, forceRefresh)
    }

    suspend fun search(providerId: String, query: String, page: Int): ProviderResult<PaginatedPosts> {
        val provider = getOrRegisterProvider(providerId)
            ?: return ProviderResult.failure(ErrorCode.UNSUPPORTED_PROVIDER, "Provider '$providerId' not found.", providerId)
        return provider.search(query, page)
    }

    suspend fun getMetadata(
        providerId: String,
        contentUrl: String,
        fallbackTitle: String? = null
    ): ProviderResult<MediaMetadata> {
        val provider = getOrRegisterProvider(providerId)
            ?: return ProviderResult.failure(ErrorCode.UNSUPPORTED_PROVIDER, "Provider '$providerId' not found.", contentUrl)
        return provider.getMetadata(contentUrl, fallbackTitle)
    }

    suspend fun getEpisodes(providerId: String, seasonUrl: String): ProviderResult<List<Episode>> {
        val provider = getOrRegisterProvider(providerId)
            ?: return ProviderResult.failure(ErrorCode.UNSUPPORTED_PROVIDER, "Provider '$providerId' not found.", seasonUrl)
        return provider.getEpisodes(seasonUrl)
    }

    suspend fun getStreams(
        providerId: String,
        contentUrl: String,
        fallbackTitle: String? = null
    ): ProviderResult<List<MediaStream>> {
        val provider = getOrRegisterProvider(providerId)
            ?: return ProviderResult.failure(ErrorCode.UNSUPPORTED_PROVIDER, "Provider '$providerId' not found.", contentUrl)
        return provider.getStreams(contentUrl, fallbackTitle)
    }

    suspend fun clearCache() {
        engine.cache.clearAll()
    }

    suspend fun cachedItemCount(): Int {
        return engine.cache.count()
    }

    fun okHttpClient() = engine.playbackHttpClient

    fun syncWebViewCookies(url: String, cookieHeader: String?) {
        engine.requestManager.syncWebViewCookies(url, cookieHeader)
    }
}
