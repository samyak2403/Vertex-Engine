package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

@Serializable
data class MediaMetadata(
    val title: String,
    val originalTitle: String? = null,
    val description: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val releaseDate: String? = null,
    val releaseYear: Int? = null,
    val rating: String? = null,
    val genres: List<String> = emptyList(),
    val cast: List<String> = emptyList(),
    val director: String? = null,
    val duration: String? = null,
    val language: String? = null,
    val country: String? = null,
    val contentType: ContentType = ContentType.UNKNOWN,
    val sourceUrl: String? = null,
    val seasonUrls: List<SeasonReference> = emptyList(),
    val discoveredStreams: List<MediaStream> = emptyList()
)

@Serializable
data class SeasonReference(
    val seasonNumber: Int,
    val title: String,
    val seasonUrl: String,
    val episodeCount: Int? = null
)
