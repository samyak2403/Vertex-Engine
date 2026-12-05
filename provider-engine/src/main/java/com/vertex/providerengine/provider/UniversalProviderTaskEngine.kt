package com.vertex.providerengine.provider

import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.DiscoveryReport
import com.vertex.providerengine.models.EndpointKind
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.ErrorCode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.PaginatedPosts
import com.vertex.providerengine.models.PaginationInfo
import com.vertex.providerengine.models.ParsingStrategy
import com.vertex.providerengine.models.PipelineExecutionReport
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderFeature
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.models.ProviderTaskType
import com.vertex.providerengine.models.TaskExecutionReport
import com.vertex.providerengine.models.TaskExtractionStrategy
import com.vertex.providerengine.models.UniversalProviderBundle
import com.vertex.providerengine.models.UniversalTaskDescriptor
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * Single-File Universal Provider Task Engine inspired by https://github.com/vertex2029/vertex-providers.
 *
 * Consolidates all 6 provider tasks (getCatalog, getPosts, search, getMetadata, getEpisodes, getStreams)
 * into a single universal engine that operates across any website, synthesizes portable single-file
 * `.vertex.json` provider bundles, generates single-file Kotlin task definitions, and executes
 * interactive or pipelined task runs with full telemetry.
 */
class UniversalProviderTaskEngine(
    private val prettyJson: Json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) {

    /**
     * Auto-generates a complete single-file [UniversalProviderBundle] from any [ProviderConfig].
     */
    fun synthesizeBundle(config: ProviderConfig): UniversalProviderBundle {
        val report = config.lastReport
        val info = report?.providerInfo ?: com.vertex.providerengine.models.ProviderInfo(
            id = config.id,
            name = config.name,
            baseUrl = config.baseUrl,
            normalizedDomain = config.normalizedDomain
        )
        val features = info.supportedFeatures
        val endpoints = config.discoveredEndpoints

        val primaryStrategy = when {
            ProviderFeature.M3U_PLAYLIST in features -> TaskExtractionStrategy.FEED_OR_M3U
            ProviderFeature.WORDPRESS_API in features || ProviderFeature.JSON_API in features ->
                TaskExtractionStrategy.JSON_API
            ProviderFeature.HYDRATION_STATE in features -> TaskExtractionStrategy.HYDRATION_STATE
            ProviderFeature.WEBVIEW_SPA in features -> TaskExtractionStrategy.WEBVIEW_SPA
            ProviderFeature.DOM_CLUSTERING in features || ProviderFeature.CUSTOM_SELECTORS in features ->
                TaskExtractionStrategy.HTML_DOM
            else -> TaskExtractionStrategy.AUTO_UNIVERSAL
        }

        val samplePostUrl = report?.initialPosts?.firstOrNull()?.contentUrl ?: config.baseUrl
        val sampleCatalogFilter = report?.catalogs?.firstOrNull()?.filter ?: config.baseUrl

        val searchEndpoint = endpoints.firstOrNull {
            it.kind == EndpointKind.OPENSEARCH_XML || it.kind == EndpointKind.SEARCH_FORM
        } ?: endpoints.firstOrNull { it.kind == EndpointKind.WORDPRESS_REST_API }

        val searchTemplate = when {
            searchEndpoint == null -> "${config.baseUrl}/?q={query}&page={page}"
            searchEndpoint.kind == EndpointKind.WORDPRESS_REST_API ->
                "${searchEndpoint.url}?search={query}&page={page}"
            searchEndpoint.url.contains("{query}") -> searchEndpoint.url
            !searchEndpoint.queryParam.isNullOrBlank() ->
                "${searchEndpoint.url}?${searchEndpoint.queryParam}={query}&page={page}"
            else -> "${searchEndpoint.url}?q={query}&page={page}"
        }

        val postsEndpoint = endpoints.firstOrNull {
            it.kind == EndpointKind.WORDPRESS_REST_API ||
                it.kind == EndpointKind.JSON_API ||
                it.kind == EndpointKind.M3U_PLAYLIST ||
                it.kind == EndpointKind.RSS_FEED
        }?.url ?: config.baseUrl

        val pageParam = report?.paginationInfo?.pageQueryParam ?: "page"

        return UniversalProviderBundle(
            providerInfo = info,
            allowHttp = config.allowHttp,
            webViewMode = config.webViewMode,
            userAgentProfile = config.userAgentProfile,
            enableDeepDomClustering = config.enableDeepDomClustering,
            customHeaders = config.customHeaders,
            globalCustomRules = config.customRules,
            catalogs = report?.catalogs.orEmpty(),
            discoveredEndpoints = endpoints,
            catalogTask = UniversalTaskDescriptor(
                taskType = ProviderTaskType.GET_CATALOG,
                strategy = primaryStrategy,
                urlTemplate = config.baseUrl,
                sampleInput = config.baseUrl,
                notes = "Discovers navigation tabs, feed channels, and M3U groups from ${config.normalizedDomain}."
            ),
            postsTask = UniversalTaskDescriptor(
                taskType = ProviderTaskType.GET_POSTS,
                strategy = primaryStrategy,
                urlTemplate = postsEndpoint,
                paginationParam = pageParam,
                customRules = config.customRules,
                sampleInput = sampleCatalogFilter,
                notes = "Extracts paginated media cards via JSON-LD, hydration state, REST/WP API, feeds, or DOM clusters."
            ),
            searchTask = UniversalTaskDescriptor(
                taskType = ProviderTaskType.SEARCH,
                strategy = if (searchEndpoint != null) primaryStrategy else TaskExtractionStrategy.AUTO_UNIVERSAL,
                urlTemplate = searchTemplate,
                queryParam = searchEndpoint?.queryParam ?: "q",
                paginationParam = pageParam,
                customRules = config.customRules,
                sampleInput = deriveDefaultSearchSample(report),
                notes = if (searchEndpoint != null) {
                    "Uses discovered ${searchEndpoint.kind.name} search endpoint."
                } else {
                    "Falls back to universal query template and local catalog index."
                }
            ),
            metadataTask = UniversalTaskDescriptor(
                taskType = ProviderTaskType.GET_METADATA,
                strategy = primaryStrategy,
                urlTemplate = "{contentUrl}",
                customRules = config.customRules,
                sampleInput = samplePostUrl,
                notes = "Extracts OpenGraph, Schema.org Movie/TVSeries/VideoObject, oEmbed, and DOM detail fields."
            ),
            episodesTask = UniversalTaskDescriptor(
                taskType = ProviderTaskType.GET_EPISODES,
                strategy = primaryStrategy,
                urlTemplate = "{seasonUrl}",
                customRules = config.customRules,
                sampleInput = samplePostUrl,
                notes = "Extracts TVEpisode lists from JSON-LD containsSeason, hydration state, or episodic DOM rows."
            ),
            streamsTask = UniversalTaskDescriptor(
                taskType = ProviderTaskType.GET_STREAMS,
                strategy = primaryStrategy,
                urlTemplate = "{contentUrl}",
                customRules = config.customRules,
                sampleInput = samplePostUrl,
                notes = "Resolves authorized HLS (.m3u8), DASH (.mpd), M3U playlists, and direct HTML5 video sources."
            )
        )
    }

    /**
     * Exports a [UniversalProviderBundle] to a formatted single-file `.vertex.json` string.
     */
    fun exportBundleJson(bundle: UniversalProviderBundle): String {
        return prettyJson.encodeToString(bundle)
    }

    /**
     * Generates a self-contained single-file universal provider definition in vertex-providers style
     * so developers can inspect or copy the unified 6-task provider code for any website.
     */
    fun exportSingleFileUniversalCode(bundle: UniversalProviderBundle): String {
        val info = bundle.providerInfo
        val rules = bundle.globalCustomRules
        return buildString {
            appendLine("// ============================================================================")
            appendLine("// VERTEX ENGINE — SINGLE-FILE UNIVERSAL PROVIDER DEFINITION")
            appendLine("// Provider : ${info.name} (${info.normalizedDomain})")
            appendLine("// Base URL : ${info.baseUrl}")
            appendLine("// Strategy : ${bundle.postsTask.strategy.name} + Universal Fallback Chain")
            appendLine("// ============================================================================")
            appendLine()
            appendLine("val UniversalProviderManifest = ProviderBundle(")
            appendLine("    id = \"${info.id}\",")
            appendLine("    name = \"${info.name.replace("\"", "\\\"")}\",")
            appendLine("    baseUrl = \"${info.baseUrl}\",")
            appendLine("    webViewMode = WebViewMode.${bundle.webViewMode.name},")
            appendLine("    userAgent = UserAgentProfile.${bundle.userAgentProfile.name},")
            if (rules.hasAnyRules) {
                appendLine("    customRules = CustomSelectorRules(")
                if (rules.itemContainerSelector.isNotBlank()) appendLine("        itemContainerSelector = \"${rules.itemContainerSelector}\",")
                if (rules.titleSelector.isNotBlank()) appendLine("        titleSelector = \"${rules.titleSelector}\",")
                if (rules.linkSelector.isNotBlank()) appendLine("        linkSelector = \"${rules.linkSelector}\",")
                if (rules.imageSelector.isNotBlank()) appendLine("        imageSelector = \"${rules.imageSelector}\",")
                if (rules.jsonItemsPath.isNotBlank()) appendLine("        jsonItemsPath = \"${rules.jsonItemsPath}\"")
                appendLine("    ),")
            }
            appendLine("    tasks = listOf(")
            appendLine("        // 1. getCatalog() -> ${bundle.catalogTask.urlTemplate}")
            appendLine("        task(GET_CATALOG, strategy = ${bundle.catalogTask.strategy.name}),")
            appendLine("        // 2. getPosts(filter, page) -> ${bundle.postsTask.urlTemplate}")
            appendLine("        task(GET_POSTS, strategy = ${bundle.postsTask.strategy.name}, pageParam = \"${bundle.postsTask.paginationParam ?: "page"}\"),")
            appendLine("        // 3. search(query, page) -> ${bundle.searchTask.urlTemplate}")
            appendLine("        task(SEARCH, template = \"${bundle.searchTask.urlTemplate}\"),")
            appendLine("        // 4. getMetadata(contentUrl)")
            appendLine("        task(GET_METADATA, strategy = ${bundle.metadataTask.strategy.name}),")
            appendLine("        // 5. getEpisodes(seasonUrl)")
            appendLine("        task(GET_EPISODES, strategy = ${bundle.episodesTask.strategy.name}),")
            appendLine("        // 6. getStreams(contentUrl)")
            appendLine("        task(GET_STREAMS, strategy = ${bundle.streamsTask.strategy.name})")
            appendLine("    )")
            appendLine(")")
        }
    }

    /**
     * Validates and imports a `.vertex.json` single-file bundle into a [ProviderConfig].
     * Enforces strict SSRF validation on the base URL and all embedded endpoint URLs.
     */
    fun importBundleJson(
        rawJson: String,
        allowLoopbackForTesting: Boolean = false
    ): ProviderResult<ProviderConfig> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return ProviderResult.failure(
                code = ErrorCode.PARSE_ERROR,
                message = "Bundle JSON cannot be empty.",
                source = "import"
            )
        }

        val bundle = try {
            prettyJson.decodeFromString<UniversalProviderBundle>(trimmed)
        } catch (e: Exception) {
            return ProviderResult.failure(
                code = ErrorCode.PARSE_ERROR,
                message = "Invalid .vertex.json bundle format: ${e.message ?: "JSON syntax error"}",
                source = "import"
            )
        }

        val policy = NetworkSecurityPolicy(
            allowHttp = bundle.allowHttp,
            allowLoopbackForTesting = allowLoopbackForTesting
        )

        val baseCheck = UrlValidator.validate(bundle.providerInfo.baseUrl, policy)
        if (baseCheck !is UrlValidationResult.Valid) {
            val inv = baseCheck as UrlValidationResult.Invalid
            return ProviderResult.failure(
                code = if (inv.isSecurityViolation) ErrorCode.SECURITY_BLOCKED else ErrorCode.INVALID_URL,
                message = "Rejected bundle baseUrl (${bundle.providerInfo.baseUrl}): ${inv.reason}",
                source = bundle.providerInfo.baseUrl
            )
        }

        val safeEndpoints = bundle.discoveredEndpoints.filter { ep ->
            UrlValidator.validate(ep.url, policy) is UrlValidationResult.Valid
        }
        val safeCatalogs = bundle.catalogs.filter { cat ->
            val target = cat.filter.substringBefore("#group=")
            UrlValidator.validate(target, policy) is UrlValidationResult.Valid
        }
        val sanitizedHeaders = sanitizeHeadersMap(bundle.customHeaders)

        val norm = baseCheck.normalized
        val mergedRules = if (bundle.globalCustomRules.hasAnyRules) {
            bundle.globalCustomRules
        } else {
            bundle.postsTask.customRules
        }

        val syntheticReport = DiscoveryReport(
            providerInfo = bundle.providerInfo.copy(
                id = norm.providerId,
                baseUrl = norm.baseOrigin,
                normalizedDomain = norm.canonicalDomain
            ),
            normalizedBaseUrl = norm.baseOrigin,
            adapterId = "generic_dynamic",
            endpoints = safeEndpoints,
            catalogs = safeCatalogs,
            initialPosts = emptyList(),
            initialStreams = emptyList(),
            availableMetadataFields = setOf("title", "description", "poster", "genres", "streams"),
            detectedFormats = setOf("Universal Single-File Bundle (.vertex.json)"),
            paginationInfo = PaginationInfo(
                supported = true,
                pageQueryParam = bundle.postsTask.paginationParam ?: "page"
            ),
            isSupported = true
        )

        val config = ProviderConfig(
            id = norm.providerId,
            name = bundle.providerInfo.name.ifBlank { norm.canonicalDomain },
            baseUrl = norm.baseOrigin,
            normalizedDomain = norm.canonicalDomain,
            adapterId = "generic_dynamic",
            enabled = true,
            allowHttp = bundle.allowHttp,
            webViewMode = bundle.webViewMode,
            userAgentProfile = bundle.userAgentProfile,
            enableDeepDomClustering = bundle.enableDeepDomClustering,
            parsingStrategy = ParsingStrategy.AUTO,
            customHeaders = sanitizedHeaders,
            customRules = mergedRules,
            discoveredEndpoints = safeEndpoints,
            lastSuccessfulDiscovery = System.currentTimeMillis(),
            lastReport = syntheticReport
        )

        return ProviderResult.ok(data = config, source = norm.baseOrigin)
    }

    private fun sanitizeHeadersMap(raw: Map<String, String>): Map<String, String> {
        val restricted = setOf("host", "content-length", "transfer-encoding", "connection")
        val out = linkedMapOf<String, String>()
        for ((k, v) in raw) {
            val cleanKey = k.replace("\r", "").replace("\n", "").trim()
            val cleanVal = v.replace("\r", "").replace("\n", "").trim()
            if (cleanKey.isNotEmpty() && cleanKey.lowercase(Locale.ROOT) !in restricted) {
                out[cleanKey] = cleanVal
            }
        }
        return out
    }

    /**
     * Executes any one of the 6 provider tasks (`getCatalog`, `getPosts`, `search`,
     * `getMetadata`, `getEpisodes`, `getStreams`) against a [Provider] and returns a
     * detailed [TaskExecutionReport] with JSON output preview.
     */
    suspend fun executeTask(
        provider: Provider,
        taskType: ProviderTaskType,
        primaryInput: String = "",
        page: Int = 1
    ): TaskExecutionReport {
        val start = System.currentTimeMillis()
        val bundle = synthesizeBundle(provider.config)
        val descriptor = bundle.descriptorFor(taskType)

        return when (taskType) {
            ProviderTaskType.GET_CATALOG -> {
                val res = provider.getCatalog()
                val elapsed = System.currentTimeMillis() - start
                val items = res.data.orEmpty()
                TaskExecutionReport(
                    taskType = taskType,
                    success = res.success,
                    inputSummary = "baseUrl=${provider.config.baseUrl}",
                    targetUrl = res.source.ifBlank { provider.config.baseUrl },
                    strategyUsed = descriptor.strategy.name,
                    durationMs = elapsed,
                    itemCount = items.size,
                    catalogItems = items,
                    warnings = res.warnings,
                    errorMessage = res.error?.message,
                    rawJsonPreview = prettyJson.encodeToString(items)
                )
            }

            ProviderTaskType.GET_POSTS -> {
                val filter = primaryInput.ifBlank { descriptor.sampleInput.ifBlank { provider.config.baseUrl } }
                val res = provider.getPosts(filter = filter, page = page.coerceAtLeast(1))
                val elapsed = System.currentTimeMillis() - start
                val paginated = res.data
                val count = paginated?.items?.size ?: 0
                TaskExecutionReport(
                    taskType = taskType,
                    success = res.success,
                    inputSummary = "filter=$filter, page=$page",
                    targetUrl = res.source.ifBlank { filter },
                    strategyUsed = descriptor.strategy.name,
                    durationMs = elapsed,
                    itemCount = count,
                    posts = paginated,
                    warnings = res.warnings,
                    errorMessage = res.error?.message,
                    rawJsonPreview = if (paginated != null) prettyJson.encodeToString(paginated) else "{}"
                )
            }

            ProviderTaskType.SEARCH -> {
                val query = primaryInput.ifBlank { descriptor.sampleInput.ifBlank { "a" } }
                val res = provider.search(query = query, page = page.coerceAtLeast(1))
                val elapsed = System.currentTimeMillis() - start
                val paginated = res.data
                val count = paginated?.items?.size ?: 0
                TaskExecutionReport(
                    taskType = taskType,
                    success = res.success,
                    inputSummary = "query=\"$query\", page=$page",
                    targetUrl = res.source.ifBlank { provider.config.baseUrl },
                    strategyUsed = descriptor.strategy.name,
                    durationMs = elapsed,
                    itemCount = count,
                    posts = paginated,
                    warnings = res.warnings,
                    errorMessage = res.error?.message,
                    rawJsonPreview = if (paginated != null) prettyJson.encodeToString(paginated) else "{}"
                )
            }

            ProviderTaskType.GET_METADATA -> {
                val targetUrl = resolveInputUrl(primaryInput, descriptor.sampleInput, provider.config.baseUrl)
                val res = provider.getMetadata(contentUrl = targetUrl)
                val elapsed = System.currentTimeMillis() - start
                val meta = res.data
                TaskExecutionReport(
                    taskType = taskType,
                    success = res.success,
                    inputSummary = "contentUrl=$targetUrl",
                    targetUrl = res.source.ifBlank { targetUrl },
                    strategyUsed = descriptor.strategy.name,
                    durationMs = elapsed,
                    itemCount = if (meta != null) 1 else 0,
                    metadata = meta,
                    warnings = res.warnings,
                    errorMessage = res.error?.message,
                    rawJsonPreview = if (meta != null) prettyJson.encodeToString(meta) else "{}"
                )
            }

            ProviderTaskType.GET_EPISODES -> {
                val targetUrl = resolveInputUrl(primaryInput, descriptor.sampleInput, provider.config.baseUrl)
                val res = provider.getEpisodes(seasonUrl = targetUrl)
                val elapsed = System.currentTimeMillis() - start
                val episodes = res.data.orEmpty()
                TaskExecutionReport(
                    taskType = taskType,
                    success = res.success,
                    inputSummary = "seasonUrl=$targetUrl",
                    targetUrl = res.source.ifBlank { targetUrl },
                    strategyUsed = descriptor.strategy.name,
                    durationMs = elapsed,
                    itemCount = episodes.size,
                    episodes = episodes,
                    warnings = res.warnings,
                    errorMessage = res.error?.message,
                    rawJsonPreview = prettyJson.encodeToString(episodes)
                )
            }

            ProviderTaskType.GET_STREAMS -> {
                val targetUrl = resolveInputUrl(primaryInput, descriptor.sampleInput, provider.config.baseUrl)
                val res = provider.getStreams(contentUrl = targetUrl)
                val elapsed = System.currentTimeMillis() - start
                val streams = res.data.orEmpty()
                TaskExecutionReport(
                    taskType = taskType,
                    success = res.success,
                    inputSummary = "contentUrl=$targetUrl",
                    targetUrl = res.source.ifBlank { targetUrl },
                    strategyUsed = descriptor.strategy.name,
                    durationMs = elapsed,
                    itemCount = streams.size,
                    streams = streams,
                    warnings = res.warnings,
                    errorMessage = res.error?.message,
                    rawJsonPreview = prettyJson.encodeToString(streams)
                )
            }
        }
    }

    /**
     * Runs all 6 provider tasks sequentially as a complete end-to-end verification pipeline,
     * chaining the discovered catalog filter into `getPosts` and the first discovered item URL
     * into `getMetadata`, `getEpisodes`, and `getStreams`.
     */
    suspend fun executeFullPipeline(
        provider: Provider,
        onTaskCompleted: (TaskExecutionReport) -> Unit = {}
    ): PipelineExecutionReport {
        val pipelineStart = System.currentTimeMillis()
        val reports = mutableListOf<TaskExecutionReport>()

        // 1. getCatalog()
        val catalogReport = executeTask(provider, ProviderTaskType.GET_CATALOG)
        reports.add(catalogReport)
        onTaskCompleted(catalogReport)

        val selectedFilter = catalogReport.catalogItems.firstOrNull()?.filter ?: provider.config.baseUrl

        // 2. getPosts(filter, page = 1)
        val postsReport = executeTask(provider, ProviderTaskType.GET_POSTS, primaryInput = selectedFilter, page = 1)
        reports.add(postsReport)
        onTaskCompleted(postsReport)

        val firstPost = postsReport.posts?.items?.firstOrNull()
            ?: provider.config.lastReport?.initialPosts?.firstOrNull()
        val sampleContentUrl = firstPost?.contentUrl ?: provider.config.baseUrl
        val sampleSearchWord = firstPost?.title
            ?.split(" ")
            ?.firstOrNull { it.length >= 3 }
            ?.filter { it.isLetterOrDigit() }
            ?: provider.config.name.split(" ").firstOrNull()?.ifBlank { "live" } ?: "live"

        // 3. search(query, page = 1)
        val searchReport = executeTask(provider, ProviderTaskType.SEARCH, primaryInput = sampleSearchWord, page = 1)
        reports.add(searchReport)
        onTaskCompleted(searchReport)

        // 4. getMetadata(contentUrl)
        val metadataReport = executeTask(provider, ProviderTaskType.GET_METADATA, primaryInput = sampleContentUrl)
        reports.add(metadataReport)
        onTaskCompleted(metadataReport)

        // 5. getEpisodes(seasonUrl)
        val episodesReport = executeTask(provider, ProviderTaskType.GET_EPISODES, primaryInput = sampleContentUrl)
        reports.add(episodesReport)
        onTaskCompleted(episodesReport)

        // 6. getStreams(contentUrl)
        val streamTargetUrl = episodesReport.episodes.firstOrNull()?.episodeUrl ?: sampleContentUrl
        val streamsReport = executeTask(provider, ProviderTaskType.GET_STREAMS, primaryInput = streamTargetUrl)
        reports.add(streamsReport)
        onTaskCompleted(streamsReport)

        return PipelineExecutionReport(
            providerId = provider.config.id,
            providerName = provider.config.name,
            totalDurationMs = System.currentTimeMillis() - pipelineStart,
            taskReports = reports,
            overallSuccess = reports.count { it.success } >= 4
        )
    }

    private fun resolveInputUrl(primaryInput: String, sampleInput: String, baseUrl: String): String {
        val candidate = primaryInput.trim().ifBlank { sampleInput.trim() }.ifBlank { baseUrl }
        return DomainNormalizer.resolveRelativeUrl(baseUrl, candidate) ?: candidate
    }

    private fun deriveDefaultSearchSample(report: DiscoveryReport?): String {
        val firstTitle = report?.initialPosts?.firstOrNull()?.title.orEmpty()
        val token = firstTitle.split(" ").firstOrNull { it.length >= 3 }?.filter { it.isLetterOrDigit() }
        return token?.ifBlank { "movie" } ?: "movie"
    }
}
