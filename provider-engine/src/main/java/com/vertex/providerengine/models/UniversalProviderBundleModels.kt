package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

/**
 * The 6 core data-fetching tasks inspired by https://github.com/vertex2029/vertex-providers
 * unified into a single-file universal provider engine.
 */
@Serializable
enum class ProviderTaskType(
    val signature: String,
    val title: String,
    val description: String
) {
    GET_CATALOG(
        signature = "getCatalog()",
        title = "Catalog & Categories",
        description = "Fetches navigation categories, feed channels, and content filters."
    ),
    GET_POSTS(
        signature = "getPosts(filter, page)",
        title = "Content Posts",
        description = "Fetches paginated media items for a catalog filter or landing URL."
    ),
    SEARCH(
        signature = "search(query, page)",
        title = "Search Query",
        description = "Executes live search via OpenSearch XML, HTML form, REST API, or local index."
    ),
    GET_METADATA(
        signature = "getMetadata(contentUrl)",
        title = "Media Metadata",
        description = "Extracts normalized title, poster, genres, cast, director, and synopsis."
    ),
    GET_EPISODES(
        signature = "getEpisodes(seasonUrl)",
        title = "Seasons & Episodes",
        description = "Extracts episodic lists from series pages, JSON-LD, or playlists."
    ),
    GET_STREAMS(
        signature = "getStreams(contentUrl)",
        title = "Authorized Streams",
        description = "Resolves playable HLS (.m3u8), DASH (.mpd), M3U, or direct MP4/WebM streams."
    )
}

@Serializable
enum class TaskExtractionStrategy {
    AUTO_UNIVERSAL,
    JSON_API,
    HTML_DOM,
    HYDRATION_STATE,
    FEED_OR_M3U,
    WEBVIEW_SPA
}

@Serializable
data class UniversalTaskDescriptor(
    val taskType: ProviderTaskType,
    val strategy: TaskExtractionStrategy = TaskExtractionStrategy.AUTO_UNIVERSAL,
    val urlTemplate: String,
    val queryParam: String? = null,
    val paginationParam: String? = "page",
    val customRules: CustomSelectorRules = CustomSelectorRules(),
    val fallbackChain: List<TaskExtractionStrategy> = listOf(
        TaskExtractionStrategy.HYDRATION_STATE,
        TaskExtractionStrategy.JSON_API,
        TaskExtractionStrategy.HTML_DOM,
        TaskExtractionStrategy.FEED_OR_M3U,
        TaskExtractionStrategy.WEBVIEW_SPA
    ),
    val sampleInput: String = "",
    val notes: String = ""
)

/**
 * Self-contained single-file universal provider definition (.vertex.json).
 * Encapsulates manifest metadata, network security policy, universal extraction rules,
 * and all 6 vertex-providers tasks in one portable file.
 */
@Serializable
data class UniversalProviderBundle(
    val schemaVersion: String = "1.0",
    val bundleFormat: String = "vertex-universal-single-file",
    val generatedAt: Long = System.currentTimeMillis(),
    val providerInfo: ProviderInfo,
    val allowHttp: Boolean = false,
    val webViewMode: WebViewMode = WebViewMode.AUTO_SPA_FALLBACK,
    val userAgentProfile: UserAgentProfile = UserAgentProfile.ANDROID_CHROME,
    val enableDeepDomClustering: Boolean = true,
    val customHeaders: Map<String, String> = emptyMap(),
    val globalCustomRules: CustomSelectorRules = CustomSelectorRules(),
    val catalogs: List<CatalogItem> = emptyList(),
    val discoveredEndpoints: List<DiscoveredEndpoint> = emptyList(),
    val catalogTask: UniversalTaskDescriptor,
    val postsTask: UniversalTaskDescriptor,
    val searchTask: UniversalTaskDescriptor,
    val metadataTask: UniversalTaskDescriptor,
    val episodesTask: UniversalTaskDescriptor,
    val streamsTask: UniversalTaskDescriptor
) {
    fun descriptorFor(type: ProviderTaskType): UniversalTaskDescriptor = when (type) {
        ProviderTaskType.GET_CATALOG -> catalogTask
        ProviderTaskType.GET_POSTS -> postsTask
        ProviderTaskType.SEARCH -> searchTask
        ProviderTaskType.GET_METADATA -> metadataTask
        ProviderTaskType.GET_EPISODES -> episodesTask
        ProviderTaskType.GET_STREAMS -> streamsTask
    }
}

@Serializable
data class TaskExecutionReport(
    val taskType: ProviderTaskType,
    val success: Boolean,
    val inputSummary: String,
    val targetUrl: String,
    val strategyUsed: String,
    val durationMs: Long,
    val itemCount: Int,
    val catalogItems: List<CatalogItem> = emptyList(),
    val posts: PaginatedPosts? = null,
    val metadata: MediaMetadata? = null,
    val episodes: List<Episode> = emptyList(),
    val streams: List<MediaStream> = emptyList(),
    val warnings: List<String> = emptyList(),
    val errorMessage: String? = null,
    val rawJsonPreview: String = ""
)

@Serializable
data class PipelineExecutionReport(
    val providerId: String,
    val providerName: String,
    val totalDurationMs: Long,
    val taskReports: List<TaskExecutionReport>,
    val overallSuccess: Boolean
)
