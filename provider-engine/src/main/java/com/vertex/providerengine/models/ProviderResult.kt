package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

@Serializable
enum class ErrorCode {
    INVALID_URL,
    SECURITY_BLOCKED,
    NETWORK_ERROR,
    HTTP_ERROR,
    TIMEOUT,
    UNSUPPORTED_CONTENT_TYPE,
    PAYLOAD_TOO_LARGE,
    PARSE_ERROR,
    UNSUPPORTED_PROVIDER,
    CANCELLED,
    UNKNOWN
}

@Serializable
data class ProviderError(
    val code: ErrorCode,
    val message: String,
    val httpStatus: Int? = null,
    val url: String? = null,
    val recoverable: Boolean = true
)

@Serializable
data class ProviderResult<T>(
    val success: Boolean,
    val data: T? = null,
    val error: ProviderError? = null,
    val source: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val warnings: List<String> = emptyList()
) {
    companion object {
        fun <T> ok(
            data: T,
            source: String,
            warnings: List<String> = emptyList()
        ): ProviderResult<T> = ProviderResult(
            success = true,
            data = data,
            error = null,
            source = source,
            timestamp = System.currentTimeMillis(),
            warnings = warnings
        )

        fun <T> failure(
            code: ErrorCode,
            message: String,
            source: String,
            httpStatus: Int? = null,
            url: String? = null,
            recoverable: Boolean = true,
            partialData: T? = null,
            warnings: List<String> = emptyList()
        ): ProviderResult<T> = ProviderResult(
            success = false,
            data = partialData,
            error = ProviderError(
                code = code,
                message = message,
                httpStatus = httpStatus,
                url = url,
                recoverable = recoverable
            ),
            source = source,
            timestamp = System.currentTimeMillis(),
            warnings = warnings
        )
    }
}

@Serializable
data class PaginatedPosts(
    val items: List<MediaPost> = emptyList(),
    val currentPage: Int = 1,
    val nextPageUrl: String? = null,
    val hasNextPage: Boolean = false,
    val totalDiscovered: Int = items.size,
    val subCategories: List<CatalogItem> = emptyList()
)
