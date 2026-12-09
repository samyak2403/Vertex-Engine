package com.vertex.providerengine.provider

import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.PaginatedPosts
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderInfo
import com.vertex.providerengine.models.ProviderResult

/**
 * Core universal interface implemented by every dynamic or site-specific provider adapter.
 */
interface Provider {
    val info: ProviderInfo
    val config: ProviderConfig
    val capabilities: ProviderCapabilities

    suspend fun getCatalog(): ProviderResult<List<CatalogItem>>

    suspend fun refreshCatalog(): ProviderResult<List<CatalogItem>> = getCatalog()

    suspend fun getPosts(filter: String, page: Int = 1): ProviderResult<PaginatedPosts>

    suspend fun getPosts(filter: String, page: Int = 1, forceRefresh: Boolean): ProviderResult<PaginatedPosts> =
        getPosts(filter, page)

    suspend fun search(query: String, page: Int = 1): ProviderResult<PaginatedPosts>

    suspend fun getMetadata(contentUrl: String): ProviderResult<MediaMetadata>

    suspend fun getMetadata(contentUrl: String, fallbackTitle: String?): ProviderResult<MediaMetadata> =
        getMetadata(contentUrl)

    suspend fun getEpisodes(seasonUrl: String): ProviderResult<List<Episode>>

    suspend fun getStreams(contentUrl: String): ProviderResult<List<MediaStream>>

    suspend fun getStreams(contentUrl: String, fallbackTitle: String?): ProviderResult<List<MediaStream>> =
        getStreams(contentUrl)
}
