package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.DiscoveredEndpoint
import com.vertex.providerengine.models.EndpointKind
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.network.ResponseMediaKind
import com.vertex.providerengine.parser.JsonParser

data class JsonApiDiscoveryResult(
    val validatedEndpoints: List<DiscoveredEndpoint> = emptyList(),
    val posts: List<MediaPost> = emptyList(),
    val streams: List<MediaStream> = emptyList(),
    val metadataFields: Set<String> = emptySet(),
    val warnings: List<String> = emptyList()
)

class JsonApiDiscovery(
    private val requestManager: RequestManager
) {
    /**
     * Validates advertised public JSON / WordPress / oEmbed endpoints and XHR JSON URLs
     * observed during sandboxed SPA rendering.
     */
    suspend fun validateEndpoints(
        candidateUrls: List<String>,
        baseUrl: String,
        policy: NetworkSecurityPolicy,
        customHeaders: Map<String, String> = emptyMap(),
        customRules: CustomSelectorRules = CustomSelectorRules()
    ): JsonApiDiscoveryResult {
        if (candidateUrls.isEmpty()) return JsonApiDiscoveryResult()

        val endpoints = mutableListOf<DiscoveredEndpoint>()
        val posts = mutableListOf<MediaPost>()
        val streams = mutableListOf<MediaStream>()
        val fields = linkedSetOf<String>()
        val warnings = mutableListOf<String>()

        for (candidateUrl in candidateUrls.distinct().take(6)) {
            val res = requestManager.get(
                url = candidateUrl,
                policy = policy,
                customHeaders = customHeaders,
                useCache = true
            )
            if (!res.success || res.data == null) {
                warnings.add("JSON endpoint $candidateUrl unavailable: ${res.error?.message ?: "failed"}")
                continue
            }

            if (res.data.mediaKind != ResponseMediaKind.JSON) {
                warnings.add("Candidate $candidateUrl returned non-JSON content (${res.data.contentType ?: "unknown"}).")
                continue
            }

            val extraction = JsonParser.parsePayload(res.data.body, baseUrl, customRules)
            if (!extraction.validJson) {
                warnings.add("Candidate $candidateUrl contained invalid JSON.")
                continue
            }

            val usableCount = extraction.posts.size + extraction.streams.size
            val endpointKind = when {
                candidateUrl.contains("/wp-json/", ignoreCase = true) -> EndpointKind.WORDPRESS_REST_API
                candidateUrl.contains("oembed", ignoreCase = true) -> EndpointKind.OEMBED_API
                else -> EndpointKind.JSON_API
            }
            val labelPrefix = when (endpointKind) {
                EndpointKind.WORDPRESS_REST_API -> "WordPress REST API"
                EndpointKind.OEMBED_API -> "oEmbed JSON API"
                else -> "Validated JSON API"
            }

            endpoints.add(
                DiscoveredEndpoint(
                    url = res.data.finalUrl,
                    kind = endpointKind,
                    label = if (usableCount > 0) "$labelPrefix ($usableCount items)" else labelPrefix,
                    contentType = res.data.contentType ?: "application/json",
                    validated = usableCount > 0,
                    itemCount = usableCount
                )
            )
            posts.addAll(extraction.posts)
            streams.addAll(extraction.streams)
            fields.addAll(extraction.metadataFieldsFound)
        }

        return JsonApiDiscoveryResult(
            validatedEndpoints = endpoints,
            posts = posts.distinctBy { it.contentUrl },
            streams = streams.distinctBy { it.url },
            metadataFields = fields,
            warnings = warnings
        )
    }
}
