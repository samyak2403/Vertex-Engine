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
import okhttp3.FormBody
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

    data class StreamByteProbeResult(
        val finalUrl: String,
        val statusCode: Int?,
        val contentType: String?,
        val contentDisposition: String? = null,
        val sampleBytes: ByteArray = ByteArray(0),
        val effectiveHeaders: Map<String, String> = emptyMap(),
        val reachedServer: Boolean = false,
        val errorMessage: String? = null
    )

    /**
     * Performs a fast, bounded, SSRF-validated byte probe (up to [maxProbeBytes]) on a candidate
     * media stream URL using manual hop-by-hop redirect validation. Never rejects binary video
     * MIME types so callers can verify reachability, detect HTML soft-404s, sniff magic bytes,
     * and parse HLS/DASH manifests safely.
     */
    suspend fun probeStreamHead(
        url: String,
        policy: NetworkSecurityPolicy = NetworkSecurityPolicy(),
        customHeaders: Map<String, String> = emptyMap(),
        maxProbeBytes: Int = 16_384,
        timeoutMs: Long = 4_500L
    ): StreamByteProbeResult = withContext(Dispatchers.IO) {
        val initialValidation = UrlValidator.validate(url, policy)
        val normalizedStart = when (initialValidation) {
            is UrlValidationResult.Invalid -> {
                return@withContext StreamByteProbeResult(
                    finalUrl = url,
                    statusCode = null,
                    contentType = null,
                    reachedServer = false,
                    errorMessage = initialValidation.reason
                )
            }
            is UrlValidationResult.Valid -> initialValidation.normalized.requestUrl
        }

        val probeClient = httpClient.newBuilder()
            .connectTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 1_500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()

        val sanitizedHeaders = sanitizeHeaders(customHeaders)

        fun runSingleProbe(
            headersToUse: Map<String, String>,
            useRangeHeader: Boolean
        ): StreamByteProbeResult {
            var currentUrl = normalizedStart
            for (hop in 0..policy.maxRedirects) {
                val validation = UrlValidator.validate(currentUrl, policy)
                if (validation is UrlValidationResult.Invalid) {
                    return StreamByteProbeResult(
                        finalUrl = currentUrl,
                        statusCode = null,
                        contentType = null,
                        effectiveHeaders = headersToUse,
                        reachedServer = false,
                        errorMessage = validation.reason
                    )
                }

                val builder = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", HttpClientFactory.DEFAULT_USER_AGENT)
                    .header("Accept", "*/*")

                if (useRangeHeader) {
                    builder.header("Range", "bytes=0-${(maxProbeBytes - 1).coerceAtLeast(1023)}")
                }

                headersToUse.forEach { (k, v) ->
                    builder.header(k, v)
                }

                probeClient.newCall(builder.build()).execute().use { response ->
                    val code = response.code
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val location = response.header("Location")
                            ?: return StreamByteProbeResult(
                                finalUrl = currentUrl,
                                statusCode = code,
                                contentType = response.header("Content-Type"),
                                effectiveHeaders = headersToUse,
                                reachedServer = true
                            )
                        val resolvedNext = DomainNormalizer.resolveRelativeUrl(currentUrl, location)
                            ?: return StreamByteProbeResult(
                                finalUrl = currentUrl,
                                statusCode = code,
                                contentType = null,
                                effectiveHeaders = headersToUse,
                                reachedServer = false,
                                errorMessage = "Unsafe redirect target"
                            )
                        if (currentUrl.startsWith("https://") && resolvedNext.startsWith("http://") && !policy.allowHttp) {
                            return StreamByteProbeResult(
                                finalUrl = resolvedNext,
                                statusCode = code,
                                contentType = null,
                                effectiveHeaders = headersToUse,
                                reachedServer = false,
                                errorMessage = "Blocked HTTPS to HTTP redirect"
                            )
                        }
                        if (hop == policy.maxRedirects) {
                            return StreamByteProbeResult(
                                finalUrl = resolvedNext,
                                statusCode = code,
                                contentType = null,
                                effectiveHeaders = headersToUse,
                                reachedServer = true,
                                errorMessage = "Too many redirects"
                            )
                        }
                        currentUrl = resolvedNext
                        return@use
                    }

                    val contentType = response.header("Content-Type")
                    val contentDisposition = response.header("Content-Disposition")
                    val bytes = if (code in 200..299) {
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(4096)
                        response.body?.byteStream()?.use { stream ->
                            var remaining = maxProbeBytes
                            while (remaining > 0) {
                                val read = stream.read(buf, 0, minOf(buf.size, remaining))
                                if (read == -1) break
                                out.write(buf, 0, read)
                                remaining -= read
                            }
                        }
                        out.toByteArray()
                    } else {
                        ByteArray(0)
                    }

                    return StreamByteProbeResult(
                        finalUrl = currentUrl,
                        statusCode = code,
                        contentType = contentType,
                        contentDisposition = contentDisposition,
                        sampleBytes = bytes,
                        effectiveHeaders = headersToUse,
                        reachedServer = true
                    )
                }
            }
            return StreamByteProbeResult(
                finalUrl = currentUrl,
                statusCode = null,
                contentType = null,
                effectiveHeaders = headersToUse,
                reachedServer = false,
                errorMessage = "Redirect loop"
            )
        }

        try {
            var res = runSingleProbe(sanitizedHeaders, useRangeHeader = true)
            // Some HLS/MP4 edge servers reject Range with 416/405/400; retry with capped plain GET
            if (res.statusCode in setOf(400, 405, 416)) {
                res = runSingleProbe(sanitizedHeaders, useRangeHeader = false)
            }
            // If CDN rejected with 401/403, test stripping Origin first, then stripping both Origin & Referer
            if (res.statusCode in setOf(401, 403)) {
                val withoutOrigin = sanitizedHeaders.filterKeys { !it.equals("Origin", ignoreCase = true) }
                if (withoutOrigin.size < sanitizedHeaders.size) {
                    val alt1 = runSingleProbe(withoutOrigin, useRangeHeader = true)
                    if (alt1.statusCode in 200..299) return@withContext alt1
                }
                val bareUaOnly = sanitizedHeaders.filterKeys { it.equals("User-Agent", ignoreCase = true) }
                if (bareUaOnly.size < sanitizedHeaders.size) {
                    val alt2 = runSingleProbe(bareUaOnly, useRangeHeader = true)
                    if (alt2.statusCode in 200..299) return@withContext alt2
                }
            }
            res
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            StreamByteProbeResult(
                finalUrl = normalizedStart,
                statusCode = null,
                contentType = null,
                effectiveHeaders = sanitizedHeaders,
                reachedServer = false,
                errorMessage = e.message
            )
        }
    }

    /**
     * Submits a public, non-authentication URL-encoded HTML form (e.g. intermediate redirector or
     * mirror gateway with hidden token inputs) using hop-by-hop SSRF validation.
     */
    suspend fun postForm(
        url: String,
        formFields: Map<String, String>,
        policy: NetworkSecurityPolicy = NetworkSecurityPolicy(),
        customHeaders: Map<String, String> = emptyMap()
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

        val sanitizedHeaders = sanitizeHeaders(customHeaders)
        try {
            concurrencyLimiter.withPermit {
                var currentUrl = normalizedStart
                val redirects = mutableListOf<String>()
                var usePost = true

                for (hop in 0..policy.maxRedirects) {
                    val validation = UrlValidator.validate(currentUrl, policy)
                    if (validation is UrlValidationResult.Invalid) {
                        return@withPermit ProviderResult.failure(
                            code = if (validation.isSecurityViolation) ErrorCode.SECURITY_BLOCKED else ErrorCode.INVALID_URL,
                            message = "Blocked target on hop $hop: ${validation.reason}",
                            source = currentUrl,
                            url = currentUrl,
                            recoverable = false
                        )
                    }

                    val requestBuilder = Request.Builder()
                        .url(currentUrl)
                        .header("User-Agent", HttpClientFactory.DEFAULT_USER_AGENT)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")

                    sanitizedHeaders.forEach { (k, v) ->
                        if (hop == 0 || !k.equals("Origin", ignoreCase = true)) {
                            requestBuilder.header(k, v)
                        }
                    }

                    if (usePost) {
                        val formBody = FormBody.Builder().apply {
                            formFields.forEach { (k, v) -> add(k, v) }
                        }.build()
                        requestBuilder.post(formBody)
                    }

                    httpClient.newCall(requestBuilder.build()).execute().use { response ->
                        val code = response.code
                        if (code in setOf(301, 302, 303, 307, 308)) {
                            val location = response.header("Location")
                                ?: return@withPermit ProviderResult.failure(
                                    code = ErrorCode.HTTP_ERROR,
                                    message = "Redirect response $code missing Location header.",
                                    source = currentUrl,
                                    httpStatus = code,
                                    url = currentUrl,
                                    recoverable = false
                                )
                            val resolvedNext = DomainNormalizer.resolveRelativeUrl(currentUrl, location)
                                ?: return@withPermit ProviderResult.failure(
                                    code = ErrorCode.SECURITY_BLOCKED,
                                    message = "Blocked unsafe redirect target '$location'.",
                                    source = currentUrl,
                                    httpStatus = code,
                                    url = currentUrl,
                                    recoverable = false
                                )
                            if (currentUrl.startsWith("https://") && resolvedNext.startsWith("http://") && !policy.allowHttp) {
                                return@withPermit ProviderResult.failure(
                                    code = ErrorCode.SECURITY_BLOCKED,
                                    message = "Blocked insecure HTTPS to HTTP redirect to $resolvedNext.",
                                    source = currentUrl,
                                    httpStatus = code,
                                    url = resolvedNext,
                                    recoverable = false
                                )
                            }
                            if (hop == policy.maxRedirects) {
                                return@withPermit ProviderResult.failure(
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
                            if (code in setOf(301, 302, 303)) {
                                usePost = false
                            }
                            return@use
                        }
                        return@withPermit processFinalResponse(response, currentUrl, redirects, policy)
                    }
                }
                ProviderResult.failure(
                    code = ErrorCode.HTTP_ERROR,
                    message = "Form redirect chain did not resolve.",
                    source = currentUrl,
                    url = currentUrl,
                    recoverable = false
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            mapException(e, normalizedStart)
        }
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
