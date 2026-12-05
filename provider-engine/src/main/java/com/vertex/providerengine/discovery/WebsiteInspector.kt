package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.network.HttpFetchResponse
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager

data class WebsiteInspectionResult(
    val response: HttpFetchResponse,
    val serverFingerprint: List<String>
)

class WebsiteInspector(
    private val requestManager: RequestManager
) {
    suspend fun inspect(
        url: String,
        policy: NetworkSecurityPolicy,
        customHeaders: Map<String, String> = emptyMap(),
        useCache: Boolean = false
    ): ProviderResult<WebsiteInspectionResult> {
        val fetchResult = requestManager.get(
            url = url,
            policy = policy,
            customHeaders = customHeaders,
            useCache = useCache
        )
        if (!fetchResult.success || fetchResult.data == null) {
            return ProviderResult(
                success = false,
                data = null,
                error = fetchResult.error,
                source = fetchResult.source,
                timestamp = fetchResult.timestamp,
                warnings = fetchResult.warnings
            )
        }

        val response = fetchResult.data
        val hints = linkedSetOf<String>()
        response.headers.forEach { (key, value) ->
            when {
                key.equals("x-powered-by", ignoreCase = true) && value.isNotBlank() -> hints.add(value)
                key.equals("server", ignoreCase = true) && value.isNotBlank() -> {
                    val lower = value.lowercase()
                    when {
                        lower.contains("cloudflare") -> hints.add("Cloudflare Edge")
                        lower.contains("cloudfront") -> hints.add("CloudFront CDN")
                        lower.contains("akamai") -> hints.add("Akamai Edge")
                        lower.contains("nginx") -> hints.add("Nginx")
                    }
                }
            }
        }

        return ProviderResult.ok(
            data = WebsiteInspectionResult(
                response = response,
                serverFingerprint = hints.toList()
            ),
            source = response.finalUrl
        )
    }
}
