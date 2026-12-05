package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

@Serializable
data class CatalogItem(
    val id: String,
    val title: String,
    val category: String,
    val filter: String,
    val page: Int = 1,
    val sourceUrl: String? = null,
    val itemCount: Int? = null
)
