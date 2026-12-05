package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

@Serializable
data class Episode(
    val id: String,
    val title: String,
    val episodeNumber: Int? = null,
    val seasonNumber: Int? = null,
    val description: String? = null,
    val thumbnail: String? = null,
    val episodeUrl: String,
    val duration: String? = null
)
