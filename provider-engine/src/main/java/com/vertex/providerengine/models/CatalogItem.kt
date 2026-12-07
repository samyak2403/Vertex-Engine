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
    val itemCount: Int? = null,
    val group: String? = null,
    val isHome: Boolean = false,
    val isGenre: Boolean = false
) {
    val isGenreBucket: Boolean
        get() = isGenre || group.equals("Genres", ignoreCase = true) ||
            group.equals("Tags", ignoreCase = true) ||
            group.equals("Countries", ignoreCase = true) ||
            group.equals("Languages", ignoreCase = true) ||
            group.equals("Years", ignoreCase = true)
}
