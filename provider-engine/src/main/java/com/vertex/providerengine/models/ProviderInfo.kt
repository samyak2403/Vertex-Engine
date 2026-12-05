package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

@Serializable
enum class ProviderStatus {
    ACTIVE,
    PARTIAL,
    UNSUPPORTED,
    BLOCKED,
    ERROR,
    DISABLED
}

@Serializable
enum class ProviderFeature {
    CATALOG,
    PAGINATION,
    SEARCH,
    METADATA,
    EPISODES,
    STREAMS,
    RSS_FEED,
    SITEMAP,
    JSON_API,
    JSON_LD,
    OPEN_GRAPH,
    HLS_MANIFEST,
    DASH_MANIFEST,
    M3U_PLAYLIST,
    HYDRATION_STATE,
    DOM_CLUSTERING,
    OPENSEARCH,
    WORDPRESS_API,
    WEBVIEW_SPA,
    CUSTOM_SELECTORS
}

@Serializable
data class ProviderInfo(
    val id: String,
    val name: String,
    val baseUrl: String,
    val normalizedDomain: String = "",
    val logo: String? = null,
    val description: String? = null,
    val websiteTitle: String? = null,
    val httpStatusCode: Int? = null,
    val status: ProviderStatus = ProviderStatus.ACTIVE,
    val supportedFeatures: Set<ProviderFeature> = emptySet(),
    val detectedFrameworks: List<String> = emptyList(),
    val lastInspectedAt: Long = System.currentTimeMillis()
)
