package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

@Serializable
enum class ContentType {
    MOVIE,
    SERIES,
    EPISODE,
    VIDEO,
    LIVE,
    ARTICLE,
    CATEGORY,
    UNKNOWN
}

@Serializable
data class MediaPost(
    val id: String,
    val title: String,
    val description: String? = null,
    val imageUrl: String? = null,
    val contentUrl: String,
    val releaseYear: Int? = null,
    val rating: String? = null,
    val language: String? = null,
    val contentType: ContentType = ContentType.UNKNOWN,
    val category: String? = null,
    val genres: List<String> = emptyList(),
    val isCategory: Boolean = false,
    val itemCount: Int? = null
) {
    val isCategoryCard: Boolean
        get() = isCategory || contentType == ContentType.CATEGORY
}
