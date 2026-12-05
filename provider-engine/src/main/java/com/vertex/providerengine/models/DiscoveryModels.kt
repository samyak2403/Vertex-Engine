package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

@Serializable
enum class DiscoveryStage {
    URL_VALIDATION,
    DOMAIN_NORMALIZATION,
    WEBSITE_INSPECTION,
    HTML_AND_METADATA_ANALYSIS,
    HYDRATION_AND_DOM_CLUSTERING,
    FEED_AND_SITEMAP_DISCOVERY,
    JSON_AND_CMS_API_DISCOVERY,
    SANDBOXED_WEBVIEW_SPA_FALLBACK,
    ADAPTER_MATCHING_AND_NORMALIZATION
}

@Serializable
enum class StageStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    PARTIAL,
    FAILED,
    SKIPPED
}

@Serializable
data class DiscoveryStageUpdate(
    val stage: DiscoveryStage,
    val status: StageStatus,
    val detail: String,
    val durationMs: Long = 0L
)

@Serializable
enum class EndpointKind {
    JSON_API,
    WORDPRESS_REST_API,
    OEMBED_API,
    OPENSEARCH_XML,
    RSS_FEED,
    ATOM_FEED,
    SITEMAP,
    SEARCH_FORM,
    HTML_CATALOG,
    M3U_PLAYLIST,
    MEDIA_MANIFEST
}

@Serializable
data class DiscoveredEndpoint(
    val url: String,
    val kind: EndpointKind,
    val label: String,
    val contentType: String? = null,
    val validated: Boolean = false,
    val itemCount: Int = 0,
    val method: String = "GET",
    val queryParam: String? = null
)

@Serializable
data class PaginationInfo(
    val supported: Boolean = false,
    val strategy: PaginationStrategy = PaginationStrategy.NONE,
    val nextPageUrl: String? = null,
    val pageQueryParam: String? = null,
    val detectedPageUrls: List<String> = emptyList()
)

@Serializable
enum class ParsingStrategy {
    AUTO,
    CUSTOM_SELECTORS_FIRST,
    HYDRATION_STATE_FIRST,
    DOM_CLUSTER_HEURISTIC,
    JSON_LD_FIRST,
    JSON_API_FIRST,
    FEED_FIRST,
    HTML_HEURISTIC
}

@Serializable
enum class PaginationStrategy {
    NONE,
    LINK_REL_NEXT,
    QUERY_PARAMETER,
    PATH_SEGMENT,
    JSON_CURSOR,
    CUSTOM_SELECTOR
}

@Serializable
enum class WebViewMode {
    AUTO_SPA_FALLBACK,
    ALWAYS,
    DISABLED
}

@Serializable
enum class UserAgentProfile(val label: String, val headerValue: String) {
    VERTEX_BOT(
        label = "Vertex Engine Standard",
        headerValue = "VertexProviderEngine/1.0 (Android; +https://github.com/vertex2029/vertex-providers)"
    ),
    ANDROID_CHROME(
        label = "Android Mobile Browser",
        headerValue = "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    ),
    DESKTOP_CHROME(
        label = "Desktop Chrome Browser",
        headerValue = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    )
}

@Serializable
data class CustomSelectorRules(
    val itemContainerSelector: String = "",
    val titleSelector: String = "",
    val linkSelector: String = "",
    val imageSelector: String = "",
    val descriptionSelector: String = "",
    val nextPageSelector: String = "",
    val jsonItemsPath: String = "",
    val jsonTitleKey: String = "",
    val jsonUrlKey: String = "",
    val jsonImageKey: String = "",
    val jsonStreamKey: String = ""
) {
    val hasCssRules: Boolean
        get() = itemContainerSelector.isNotBlank() ||
            titleSelector.isNotBlank() ||
            linkSelector.isNotBlank()

    val hasJsonRules: Boolean
        get() = jsonItemsPath.isNotBlank() ||
            jsonTitleKey.isNotBlank() ||
            jsonUrlKey.isNotBlank() ||
            jsonStreamKey.isNotBlank()

    val hasAnyRules: Boolean
        get() = hasCssRules || hasJsonRules
}

@Serializable
data class DiscoveryReport(
    val providerInfo: ProviderInfo,
    val normalizedBaseUrl: String,
    val adapterId: String,
    val endpoints: List<DiscoveredEndpoint> = emptyList(),
    val catalogs: List<CatalogItem> = emptyList(),
    val initialPosts: List<MediaPost> = emptyList(),
    val initialStreams: List<MediaStream> = emptyList(),
    val availableMetadataFields: Set<String> = emptySet(),
    val detectedFormats: Set<String> = emptySet(),
    val paginationInfo: PaginationInfo = PaginationInfo(),
    val stages: List<DiscoveryStageUpdate> = emptyList(),
    val warnings: List<String> = emptyList(),
    val usedWebViewFallback: Boolean = false,
    val isSupported: Boolean = false,
    val unsupportedReason: String? = null,
    val discoveredAt: Long = System.currentTimeMillis()
)

@Serializable
data class ProviderConfig(
    val id: String,
    val name: String,
    val baseUrl: String,
    val normalizedDomain: String,
    val adapterId: String = "generic_dynamic",
    val enabled: Boolean = true,
    val allowHttp: Boolean = false,
    val webViewMode: WebViewMode = WebViewMode.AUTO_SPA_FALLBACK,
    val userAgentProfile: UserAgentProfile = UserAgentProfile.ANDROID_CHROME,
    val enableDeepDomClustering: Boolean = true,
    val parsingStrategy: ParsingStrategy = ParsingStrategy.AUTO,
    val paginationStrategy: PaginationStrategy = PaginationStrategy.NONE,
    val customRules: CustomSelectorRules = CustomSelectorRules(),
    val discoveredEndpoints: List<DiscoveredEndpoint> = emptyList(),
    val metadataMappings: Map<String, String> = emptyMap(),
    val customHeaders: Map<String, String> = emptyMap(),
    val lastSuccessfulDiscovery: Long? = null,
    val lastReport: DiscoveryReport? = null
)
