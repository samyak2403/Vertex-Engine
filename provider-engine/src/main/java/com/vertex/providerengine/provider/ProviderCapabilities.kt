package com.vertex.providerengine.provider

import com.vertex.providerengine.models.ProviderFeature

data class ProviderCapabilities(
    val features: Set<ProviderFeature> = emptySet(),
    val supportsPagination: Boolean = false,
    val supportsSearch: Boolean = false,
    val supportsEpisodes: Boolean = false,
    val supportsDirectStreams: Boolean = false,
    val supportedFormats: Set<String> = emptySet()
) {
    fun has(feature: ProviderFeature): Boolean = feature in features
}
