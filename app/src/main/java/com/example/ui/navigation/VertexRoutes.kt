package com.example.ui.navigation

import kotlinx.serialization.Serializable

/**
 * Type-safe Navigation Compose routes covering all 11 Vertex Engine screens.
 */
@Serializable
data object DashboardRoute

@Serializable
data object AddProviderRoute

@Serializable
data class DiscoveryProgressRoute(
    val targetUrl: String,
    val allowHttp: Boolean = false,
    val inspectSitemap: Boolean = true,
    val inspectFeeds: Boolean = true
)

@Serializable
data class ProviderInfoRoute(
    val providerId: String
)

@Serializable
data class DiscoveredSourcesRoute(
    val providerId: String
)

@Serializable
data class ContentCatalogRoute(
    val providerId: String
)

@Serializable
data class SearchRoute(
    val providerId: String
)

@Serializable
data class MediaDetailsRoute(
    val providerId: String,
    val contentUrl: String,
    val fallbackTitle: String = ""
)

@Serializable
data class SeasonsEpisodesRoute(
    val providerId: String,
    val seasonUrl: String,
    val seriesTitle: String = ""
)

@Serializable
data class StreamInfoRoute(
    val providerId: String,
    val contentUrl: String,
    val mediaTitle: String = ""
)

@Serializable
data class ProviderSettingsRoute(
    val providerId: String
)

@Serializable
data class TaskRunnerRoute(
    val providerId: String = "",
    val initialTabIndex: Int = 0
)
