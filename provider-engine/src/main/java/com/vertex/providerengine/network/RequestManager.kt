package com.vertex.providerengine.network

import com.vertex.providerengine.models.ErrorCode
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.storage.ProviderCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale

class RequestManager(
    private val httpClient: OkHttpClient = HttpClientFactory.create(),
    private val cache: ProviderCache? = null,
    private val maxConcurrentRequests: Int = 4,
    private val maxRetries: Int = 2,
    private val defaultCacheTtlMs: Long = 5 * 60 * 1000L
) {
    private val concurrencyLimiter = Semaphore(maxConcurrentRequests)

    companion object {
        private val FORBIDDEN_CUSTOM_HEADERS = setOf(
            "cookie",
            "set-cookie",
            "authorization",
            "proxy-authorization",
            "host",
            "x-forwarded-for",
            "x-real-ip",
            "content-length",
            "transfer-encoding"
        )

        private val CHALLENGE_MARKERS = listOf(
            "just a moment...",
            "checking your browser",
            "cf-browser-verification",
            "challenge-platform",
            "attention required! | cloudflare",
            "ddos-guard",
            "enable javascript and cookies to continue",
            "verifying you are human",
            "please wait while we verify"
        )

        fun isLikelyChallengePage(body: String): Boolean {
            if (body.length > 60_000) return false
            val lower = body.lowercase(Locale.ROOT)
            return CHALLENGE_MARKERS.any { lower.contains(it) }
        }

        fun isRecoverableHttpBlock(httpStatus: Int?): Boolean {
            return httpStatus in setOf(401, 403, 406, 429, 503, 520, 521, 522, 525)
        }

        private val META_REFRESH_REGEX = Regex(
            """<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]+content\s*=\s*["'][^"']*url\s*=\s*([^"';\s>]+)""",
            RegexOption.IGNORE_CASE
        )

        private val JS_LOCATION_REDIRECT_REGEX = Regex(
            """(?:window\.|top\.|self\.)?location(?:\.href)?\s*=\s*["']([^"'\s<>]{4,800})["']|(?:window\.|top\.|self\.)?location\.(?:replace|assign)\s*\(\s*["']([^"'\s<>]{4,800})["']\s*\)""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Detects HTML `<meta http-equiv="refresh">` or short-page JS `window.location` redirects
         * frequently used by streaming mirrors and domain-hopping sites.
         */
        fun extractHtmlRedirectTarget(html: String, baseUrl: String): String? {
            if (html.isBlank()) return null
            val head = html.take(6_000)
            val metaRaw = META_REFRESH_REGEX.find(head)?.groupValues?.getOrNull(1)?.trim()
            if (!metaRaw.isNullOrBlank()) {
                val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, metaRaw.trim('\'', '"'))
                if (resolved != null && !resolved.equals(baseUrl, ignoreCase = true)) {
                    return resolved
                }
            }
            // Only treat JS location assignment as a page redirect when the page is a lightweight stub (< 8 KB)
            if (html.length <= 8_192 && !head.contains("<article", ignoreCase = true) && !head.contains("<video", ignoreCase = true)) {
                val jsMatch = JS_LOCATION_REDIRECT_REGEX.find(head)
                val jsRaw = jsMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                    ?: jsMatch?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
                if (!jsRaw.isNullOrBlank()) {
                    val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, jsRaw.trim())
                    if (resolved != null && !resolved.equals(baseUrl, ignoreCase = true)) {
                        return resolved
                    }
                }
            }
            return null
        }
    }

    fun syncWebViewCookies(pageUrl: String, cookieHeader: String?) {
        (httpClient.cookieJar as? SessionCookieJar)?.syncFromWebView(pageUrl, cookieHeader)
    }

    suspend fun get(
        url: String,
        policy: NetworkSecurityPolicy = NetworkSecurityPolicy(),
        customHeaders: Map<String, String> = emptyMap(),
        useCache: Boolean = true,
        cacheTtlMs: Long = defaultCacheTtlMs
    ): ProviderResult<HttpFetchResponse> = withContext(Dispatchers.IO) {
        val initialValidation = UrlValidator.validate(url, policy)
        val normalizedStart = when (initialValidation) {
            is UrlValidationResult.Invalid -> {
                return@withContext ProviderResult.failure(
                    code = if (initialValidation.isSecurityViolation) ErrorCode.SECURITY_BLOCKED else ErrorCode.INVALID_URL,
                    message = initialValidation.reason,
                    source = url,
                    url = url,
                    recoverable = false
                )
            }
            is UrlValidationResult.Valid -> initialValidation.normalized.requestUrl
        }

        if (useCache && cache != null) {
            val cached = cache.get(normalizedStart)
            if (cached != null) {
                return@withContext ProviderResult.ok(
                    data = cached.copy(fromCache = true),
                    source = normalizedStart
                )
            }
        }

        val sanitizedHeaders = sanitizeHeaders(customHeaders)
        var lastError: ProviderResult<HttpFetchResponse>? = null

        for (attempt in 0..maxRetries) {
            try {
                val result = concurrencyLimiter.withPermit {
                    executeWithManualRedirects(normalizedStart, policy, sanitizedHeaders)
                }

                if (result.success) {
                    val fetched = result.data
                    if (useCache && cache != null && fetched != null && fetched.statusCode in 200..299) {
                        cache.put(normalizedStart, fetched, cacheTtlMs)
                    }
                    return@withContext result
                }

                lastError = result
                val retryable = result.error?.recoverable == true &&
                    (result.error.code == ErrorCode.TIMEOUT ||
                        result.error.code == ErrorCode.NETWORK_ERROR ||
                        (result.error.httpStatus != null && result.error.httpStatus in setOf(429, 500, 502, 503, 504)))

                if (!retryable || attempt == maxRetries) {
                    return@withContext result
                }

                delay(350L * (attempt + 1))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = mapException(e, normalizedStart)
                if (e is SecurityBlockedException ||
                    e is PayloadTooLargeException ||
                    e is UnsupportedContentTypeException ||
                    attempt == maxRetries
                ) {
                    return@withContext lastError
                }
                delay(350L * (attempt + 1))
            }
        }

        lastError ?: ProviderResult.failure(
            code = ErrorCode.UNKNOWN,
            message = "Request failed after retries.",
            source = normalizedStart,
            url = normalizedStart
        )
    }

    private fun executeWithManualRedirects(
        startUrl: String,
        policy: NetworkSecurityPolicy,
        headers: Map<String, String>
    ): ProviderResult<HttpFetchResponse> {
        var currentUrl = startUrl
        val redirects = mutableListOf<String>()

        for (hop in 0..policy.maxRedirects) {
            val validation = UrlValidator.validate(currentUrl, policy)
            if (validation is UrlValidationResult.Invalid) {
                return ProviderResult.failure(
                    code = if (validation.isSecurityViolation) ErrorCode.SECURITY_BLOCKED else ErrorCode.INVALID_URL,
                    message = "Blocked target on hop $hop: ${validation.reason}",
                    source = currentUrl,
                    url = currentUrl,
                    recoverable = false
                )
            }

            val refererValue = headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
            val currentOrigin = try {
                DomainNormalizer.normalize(currentUrl).baseOrigin
            } catch (_: Exception) {
                null
            }
            val refererOrigin = refererValue?.let {
                try {
                    DomainNormalizer.normalize(it).baseOrigin
                } catch (_: Exception) {
                    null
                }
            }
            val secFetchSite = when {
                refererOrigin == null -> "none"
                currentOrigin != null && refererOrigin.equals(currentOrigin, ignoreCase = true) -> "same-origin"
                else -> "cross-site"
            }

            val requestBuilder = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", HttpClientFactory.DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Upgrade-Insecure-Requests", "1")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", secFetchSite)
                .header("Sec-Fetch-User", "?1")

            headers.forEach { (key, value) ->
                // On cross-origin redirects, avoid forwarding a stale Origin header from a prior host
                if (hop > 0 && key.equals("Origin", ignoreCase = true) && currentOrigin != null && !value.equals(currentOrigin, ignoreCase = true)) {
                    return@forEach
                }
                requestBuilder.header(key, value)
            }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                val code = response.code

                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = response.header("Location")
                        ?: return ProviderResult.failure(
                            code = ErrorCode.HTTP_ERROR,
                            message = "Redirect response $code missing Location header.",
                            source = currentUrl,
                            httpStatus = code,
                            url = currentUrl,
                            recoverable = false
                        )
                    val resolvedNext = DomainNormalizer.resolveRelativeUrl(currentUrl, location)
                        ?: return ProviderResult.failure(
                            code = ErrorCode.SECURITY_BLOCKED,
                            message = "Blocked unsafe redirect target '$location'.",
                            source = currentUrl,
                            httpStatus = code,
                            url = currentUrl,
                            recoverable = false
                        )

                    // Prevent HTTPS -> HTTP downgrade on redirects unless explicitly permitted
                    if (currentUrl.startsWith("https://") && resolvedNext.startsWith("http://") && !policy.allowHttp) {
                        return ProviderResult.failure(
                            code = ErrorCode.SECURITY_BLOCKED,
                            message = "Blocked insecure HTTPS to HTTP redirect to $resolvedNext.",
                            source = currentUrl,
                            httpStatus = code,
                            url = resolvedNext,
                            recoverable = false
                        )
                    }

                    if (hop == policy.maxRedirects) {
                        return ProviderResult.failure(
                            code = ErrorCode.HTTP_ERROR,
                            message = "Exceeded maximum redirect limit (${policy.maxRedirects}).",
                            source = currentUrl,
                            httpStatus = code,
                            url = resolvedNext,
                            recoverable = false
                        )
                    }

                    redirects.add(currentUrl)
                    currentUrl = resolvedNext
                    return@use
                }

                return processFinalResponse(response, currentUrl, redirects, policy)
            }
        }

        return ProviderResult.failure(
            code = ErrorCode.HTTP_ERROR,
            message = "Redirect chain did not resolve.",
            source = currentUrl,
            url = currentUrl,
            recoverable = false
        )
    }

    private fun processFinalResponse(
        response: Response,
        finalUrl: String,
        redirects: List<String>,
        policy: NetworkSecurityPolicy
    ): ProviderResult<HttpFetchResponse> {
        val statusCode = response.code
        val contentType = response.header("Content-Type")
        val initialKind = ResponseParser.classifyContentType(contentType, finalUrl)

        if (statusCode !in 200..299) {
            val statusMessage = when (statusCode) {
                401, 403 -> "Access denied by website (HTTP $statusCode). Public inspection is not permitted on this endpoint."
                404 -> "Endpoint not found (HTTP 404)."
                429 -> "Rate limited by website (HTTP 429). Retry later."
                in 500..599 -> "Upstream website error (HTTP $statusCode)."
                else -> "Unexpected HTTP status $statusCode."
            }
            return ProviderResult.failure(
                code = ErrorCode.HTTP_ERROR,
                message = statusMessage,
                source = finalUrl,
                httpStatus = statusCode,
                url = finalUrl,
                recoverable = statusCode in setOf(429, 500, 502, 503, 504)
            )
        }

        val sniffableOctet = initialKind == ResponseMediaKind.UNSUPPORTED &&
            ResponseParser.isSniffableOctetStream(contentType)

        if (initialKind == ResponseMediaKind.UNSUPPORTED && !sniffableOctet) {
            return ProviderResult.failure(
                code = ErrorCode.UNSUPPORTED_CONTENT_TYPE,
                message = "Blocked unsupported or binary content type: ${contentType ?: "unknown"}.",
                source = finalUrl,
                httpStatus = statusCode,
                url = finalUrl,
                recoverable = false
            )
        }

        val maxBytes = if (sniffableOctet) {
            minOf(policy.maxResponseBytes, 2_097_152L)
        } else {
            minOf(policy.maxResponseBytes, ResponseParser.maxBytesFor(initialKind, policy))
        }
        val contentLength = response.header("Content-Length")?.toLongOrNull()
        if (contentLength != null && contentLength > maxBytes) {
            return ProviderResult.failure(
                code = ErrorCode.PAYLOAD_TOO_LARGE,
                message = "Response size ($contentLength bytes) exceeds safe limit ($maxBytes bytes).",
                source = finalUrl,
                httpStatus = statusCode,
                url = finalUrl,
                recoverable = false
            )
        }

        val bodyStream = response.body?.byteStream()
            ?: return ProviderResult.failure(
                code = ErrorCode.PARSE_ERROR,
                message = "Empty response body.",
                source = finalUrl,
                httpStatus = statusCode,
                url = finalUrl,
                recoverable = false
            )

        val buffer = ByteArray(8192)
        val output = ByteArrayOutputStream()
        var totalRead = 0L

        bodyStream.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                totalRead += read
                if (totalRead > maxBytes) {
                    return ProviderResult.failure(
                        code = ErrorCode.PAYLOAD_TOO_LARGE,
                        message = "Streamed response exceeded safe payload limit ($maxBytes bytes).",
                        source = finalUrl,
                        httpStatus = statusCode,
                        url = finalUrl,
                        recoverable = false
                    )
                }
                output.write(buffer, 0, read)
            }
        }

        val headerMap = mutableMapOf<String, String>()
        for (name in response.headers.names()) {
            val lower = name.lowercase(Locale.ROOT)
            if (lower !in setOf("set-cookie", "authorization")) {
                headerMap[name] = response.headers.values(name).joinToString(", ")
            }
        }

        val rawBytes = output.toByteArray()
        val bodyText = ResponseParser.decodeBody(rawBytes, contentType)
        val refinedKind = ResponseParser.classifyContentType(contentType, finalUrl, bodyText.take(512))
        val effectiveKind = if (refinedKind != ResponseMediaKind.UNSUPPORTED) refinedKind else initialKind
        if (effectiveKind == ResponseMediaKind.UNSUPPORTED) {
            return ProviderResult.failure(
                code = ErrorCode.UNSUPPORTED_CONTENT_TYPE,
                message = "Blocked unsupported or binary content type: ${contentType ?: "unknown"}.",
                source = finalUrl,
                httpStatus = statusCode,
                url = finalUrl,
                recoverable = false
            )
        }
        return ProviderResult.ok(
            data = HttpFetchResponse(
                finalUrl = finalUrl,
                statusCode = statusCode,
                contentType = contentType,
                mediaKind = effectiveKind,
                body = bodyText,
                headers = headerMap,
                redirectChain = redirects,
                byteSize = totalRead.toInt(),
                fromCache = false
            ),
            source = finalUrl
        )
    }

    fun sanitizeHeaders(raw: Map<String, String>): Map<String, String> {
        val safe = linkedMapOf<String, String>()
        for ((k, v) in raw) {
            val cleanKey = k.trim()
            val cleanValue = v.trim()
            if (cleanKey.isEmpty() || cleanValue.isEmpty()) continue
            if (cleanKey.lowercase(Locale.ROOT) in FORBIDDEN_CUSTOM_HEADERS) continue
            if (cleanKey.any { it == '\r' || it == '\n' } || cleanValue.any { it == '\r' || it == '\n' }) continue
            if (!Regex("^[A-Za-z0-9-]+$").matches(cleanKey)) continue
            safe[cleanKey] = cleanValue
        }
        return safe
    }

    private fun mapException(e: Exception, url: String): ProviderResult<HttpFetchResponse> {
        return when (e) {
            is SecurityBlockedException -> ProviderResult.failure(
                code = ErrorCode.SECURITY_BLOCKED,
                message = e.message ?: "Blocked by network security policy.",
                source = url,
                url = url,
                recoverable = false
            )
            is PayloadTooLargeException -> ProviderResult.failure(
                code = ErrorCode.PAYLOAD_TOO_LARGE,
                message = e.message ?: "Response exceeded payload limit.",
                source = url,
                url = url,
                recoverable = false
            )
            is UnsupportedContentTypeException -> ProviderResult.failure(
                code = ErrorCode.UNSUPPORTED_CONTENT_TYPE,
                message = e.message ?: "Unsupported content type.",
                source = url,
                url = url,
                recoverable = false
            )
            is SocketTimeoutException -> ProviderResult.failure(
                code = ErrorCode.TIMEOUT,
                message = "Connection timed out while contacting $url.",
                source = url,
                url = url,
                recoverable = true
            )
            is IOException -> ProviderResult.failure(
                code = ErrorCode.NETWORK_ERROR,
                message = e.message ?: "Network error while contacting $url.",
                source = url,
                url = url,
                recoverable = true
            )
            else -> ProviderResult.failure(
                code = ErrorCode.UNKNOWN,
                message = e.message ?: "Unexpected error while fetching $url.",
                source = url,
                url = url,
                recoverable = false
            )
        }
    }
}
