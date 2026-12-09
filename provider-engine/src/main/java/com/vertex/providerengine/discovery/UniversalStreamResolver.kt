package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.network.ResponseMediaKind
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import com.vertex.providerengine.parser.DeepStreamExtractor
import com.vertex.providerengine.parser.EmbedCandidate
import org.jsoup.Jsoup

/**
 * 5-Stage Universal Stream Resolution Pipeline:
 * 1. Direct media / playlist URL check
 * 2. Deep HTML5, script unescape, player config, Base64/URL-decode, JSON-LD & hydration extraction
 * 3. Recursive SSRF-validated iframe & server-link resolver (max depth 2, max 6 hops)
 * 4. Headless WebView active network sniffer (page + top discovered player embeds)
 * 5. Rank, deduplicate, attach Referer/Origin/User-Agent headers, and append EMBED fallbacks
 */
class UniversalStreamResolver(
    private val requestManager: RequestManager,
    private val metadataExtractor: MetadataExtractor,
    private val spaRenderer: SpaPageRenderer? = null,
    private val streamHealthProber: StreamHealthProber = StreamHealthProber(requestManager)
) {

    suspend fun resolveStreams(
        contentUrl: String,
        config: ProviderConfig,
        policy: NetworkSecurityPolicy,
        baseHeaders: Map<String, String>
    ): ProviderResult<List<MediaStream>> {
        val userAgent = config.userAgentProfile.headerValue

        // Stage 1: Direct playable stream URL shortcut
        if (DeepStreamExtractor.looksLikePlayableStream(contentUrl)) {
            val direct = metadataExtractor.extractFromDirectStreamUrl(contentUrl).streams.map { stream ->
                stream.copy(
                    headers = DeepStreamExtractor.buildPlaybackHeaders(
                        sourcePageUrl = config.baseUrl,
                        userAgent = userAgent,
                        existingHeaders = stream.headers
                    ),
                    sourceOrigin = "DIRECT"
                )
            }
            return ProviderResult.ok(data = direct, source = contentUrl)
        }

        val trace = mutableListOf<String>()

        // Stage 2: Fetch primary content page (with UA fallback, HTML/JS redirects & WebView recovery on 403/503/JS challenge)
        val rawStreams = mutableListOf<MediaStream>()
        val allEmbedCandidates = linkedMapOf<String, EmbedCandidate>()
        val extensionlessCandidates = linkedSetOf<String>()
        var res = fetchWithUaAndRedirectFallback(
            url = contentUrl,
            config = config,
            policy = policy,
            headers = baseHeaders,
            useCache = true
        )

        val stage2Blocked = (
            (!res.success || res.data == null) &&
                RequestManager.isRecoverableHttpBlock(res.error?.httpStatus)
            ) || (
            res.success &&
                res.data?.mediaKind == ResponseMediaKind.HTML &&
                RequestManager.isLikelyChallengePage(res.data.body)
            )

        if (stage2Blocked && config.webViewMode != WebViewMode.DISABLED && spaRenderer != null) {
            val spaRecovery = spaRenderer.renderPage(
                url = contentUrl,
                policy = policy,
                userAgent = userAgent
            )
            if (spaRecovery != null && (spaRecovery.renderedHtml.isNotBlank() || spaRecovery.observedMediaRequests.isNotEmpty() || spaRecovery.observedManifestUrls.isNotEmpty())) {
                val finalUrl = spaRecovery.finalUrl ?: contentUrl
                requestManager.syncWebViewCookies(finalUrl, spaRecovery.cookieHeader)
                // Preserve any network-intercepted streams and embeds captured during Stage-2 WebView recovery!
                collectFromSpaRender(
                    spaRes = spaRecovery,
                    targetUrl = finalUrl,
                    config = config,
                    userAgent = userAgent,
                    outputStreams = rawStreams,
                    allEmbedCandidates = allEmbedCandidates
                )
                res = ProviderResult.ok(
                    data = com.vertex.providerengine.network.HttpFetchResponse(
                        finalUrl = finalUrl,
                        statusCode = 200,
                        contentType = "text/html; charset=utf-8",
                        mediaKind = ResponseMediaKind.HTML,
                        body = spaRecovery.renderedHtml,
                        headers = emptyMap()
                    ),
                    source = finalUrl
                )
                trace.add("Stage 2 recovered via WebView fallback after HTTP block/challenge (${countPlayable(rawStreams)} stream(s) sniffed).")
            }
        }

        if (!res.success || res.data == null) {
            return ProviderResult(
                success = false,
                data = null,
                error = res.error,
                source = contentUrl
            )
        }

        if (res.data.mediaKind == ResponseMediaKind.HTML &&
            countPlayable(rawStreams) == 0 &&
            com.vertex.providerengine.provider.DynamicWebsiteProvider.isSoft404HtmlBody(res.data.body)
        ) {
            return ProviderResult.failure(
                code = com.vertex.providerengine.models.ErrorCode.HTTP_ERROR,
                message = "Endpoint not found (HTTP 404).",
                source = res.data.finalUrl,
                httpStatus = 404,
                url = res.data.finalUrl
            )
        }

        val pageUrl = res.data.finalUrl

        val extracted = metadataExtractor.extractFromResponse(res.data, config.customRules)
        if (extracted != null) {
            rawStreams.addAll(
                extracted.streams.map { s ->
                    s.copy(
                        headers = DeepStreamExtractor.buildPlaybackHeaders(pageUrl, userAgent, s.headers),
                        sourceOrigin = s.sourceOrigin ?: "DIRECT"
                    )
                }
            )
            extracted.embedCandidates.forEach { allEmbedCandidates.putIfAbsent(it.url, it) }
            extensionlessCandidates.addAll(extracted.extensionlessStreamCandidates)
        } else if (res.data.mediaKind == ResponseMediaKind.HTML || res.data.mediaKind == ResponseMediaKind.TEXT) {
            // Even bare embed pages without <title>/<h1> must still be scanned for scripts & iframes
            val doc = Jsoup.parse(res.data.body, pageUrl)
            val deep = DeepStreamExtractor.extractFromHtmlAndScripts(
                document = doc,
                rawHtml = res.data.body,
                baseUrl = pageUrl,
                userAgent = userAgent,
                customRules = config.customRules,
                originTag = "SCRIPT"
            )
            rawStreams.addAll(deep.streams)
            deep.embedCandidates.forEach { allEmbedCandidates.putIfAbsent(it.url, it) }
            extensionlessCandidates.addAll(deep.extensionlessCandidates)
        }

        val stage2Playable = countPlayable(rawStreams)
        trace.add("Stage 1-2 (Page & Scripts): $stage2Playable stream(s), ${allEmbedCandidates.size} embed candidate(s).")

        // Stage 3: Recursive iframe & server-link resolver (when no direct playable stream found yet)
        val visitedEmbeds = hashSetOf(pageUrl)
        var embedsFetched = 0

        if (countPlayable(rawStreams) == 0 && allEmbedCandidates.isNotEmpty()) {
            embedsFetched = resolveEmbedsRecursively(
                initialCandidates = allEmbedCandidates.values.sortedByDescending { it.priority },
                visitedUrls = visitedEmbeds,
                allEmbedCandidates = allEmbedCandidates,
                outputStreams = rawStreams,
                extensionlessCandidates = extensionlessCandidates,
                config = config,
                policy = policy,
                baseHeaders = baseHeaders,
                userAgent = userAgent
            )
            trace.add("Stage 3 (Recursive Iframes): checked $embedsFetched embed(s), total ${countPlayable(rawStreams)} stream(s).")
        }

        // Stage 4: Active Headless WebView Network Sniffer Fallback
        if (countPlayable(rawStreams) == 0 &&
            res.data.mediaKind == ResponseMediaKind.HTML &&
            config.webViewMode != WebViewMode.DISABLED &&
            spaRenderer != null
        ) {
            val sniffTargets = mutableListOf(pageUrl)
            // Also sniff top discovered player embed iframes if main page didn't expose streams
            allEmbedCandidates.values
                .sortedByDescending { it.priority }
                .take(MAX_HEADLESS_EMBED_SNIFFS)
                .forEach { sniffTargets.add(it.url) }

            var sniffedCount = 0
            for (targetUrl in sniffTargets.distinct()) {
                if (countPlayable(rawStreams) > 0) break
                val spaRes = spaRenderer.renderPage(
                    url = targetUrl,
                    policy = policy,
                    userAgent = userAgent
                ) ?: continue
                requestManager.syncWebViewCookies(spaRes.finalUrl ?: targetUrl, spaRes.cookieHeader)
                sniffedCount++

                val newlyDiscoveredFromSpa = collectFromSpaRender(
                    spaRes = spaRes,
                    targetUrl = targetUrl,
                    config = config,
                    userAgent = userAgent,
                    outputStreams = rawStreams,
                    allEmbedCandidates = allEmbedCandidates
                )

                // If the headless render revealed brand-new iframe embeds, try fetching up to 2 of them
                if (countPlayable(rawStreams) == 0 && newlyDiscoveredFromSpa.isNotEmpty() && embedsFetched < MAX_EMBED_FETCHES) {
                    embedsFetched += resolveEmbedsRecursively(
                        initialCandidates = newlyDiscoveredFromSpa.take(2),
                        visitedUrls = visitedEmbeds,
                        allEmbedCandidates = allEmbedCandidates,
                        outputStreams = rawStreams,
                        extensionlessCandidates = extensionlessCandidates,
                        config = config,
                        policy = policy,
                        baseHeaders = baseHeaders,
                        userAgent = userAgent,
                        maxFetchesRemaining = (MAX_EMBED_FETCHES - embedsFetched).coerceAtLeast(0)
                    )
                }
            }
            trace.add("Stage 4 (Headless WebView Sniffer): sniffed $sniffedCount target(s), total ${countPlayable(rawStreams)} stream(s).")
        }

        // Stage 5: Validate, pre-flight probe (reachability + extensionless CDN sniffing + HLS/DASH enrichment), rank, and append EMBED fallbacks
        val validatedPlayable = rawStreams
            .filter { DeepStreamExtractor.isPlayableDirectFormat(it.format) }
            .filter { stream ->
                UrlValidator.validate(stream.url, policy) is UrlValidationResult.Valid
            }
            .map { stream ->
                stream.copy(
                    headers = DeepStreamExtractor.buildPlaybackHeaders(
                        sourcePageUrl = stream.headers["Referer"] ?: pageUrl,
                        userAgent = userAgent,
                        existingHeaders = stream.headers
                    )
                )
            }

        val validExtensionless = extensionlessCandidates.filter { candidate ->
            UrlValidator.validate(candidate, policy) is UrlValidationResult.Valid
        }

        val (probedPlayable, probeTrace) = if (validatedPlayable.isNotEmpty() || validExtensionless.isNotEmpty()) {
            streamHealthProber.probeAndEnrichStreams(
                streams = validatedPlayable,
                extensionlessCandidates = validExtensionless,
                sourcePageUrl = pageUrl,
                userAgent = userAgent,
                policy = policy
            )
        } else {
            validatedPlayable to emptyList()
        }
        trace.addAll(probeTrace)

        val rankedPlayable = DeepStreamExtractor.rankStreams(probedPlayable)

        val embedFallbacks = allEmbedCandidates.values
            .sortedByDescending { it.priority }
            .filter { candidate ->
                UrlValidator.validate(candidate.url, policy) is UrlValidationResult.Valid
            }
            .take(MAX_EMBED_FALLBACKS)
            .mapIndexed { idx, candidate ->
                MediaStream(
                    id = "embed_${candidate.url.hashCode()}_$idx",
                    server = candidate.label,
                    url = candidate.url,
                    quality = "Web Player",
                    format = StreamFormat.EMBED,
                    headers = DeepStreamExtractor.buildPlaybackHeaders(
                        sourcePageUrl = candidate.parentUrl,
                        userAgent = userAgent
                    ),
                    sourceOrigin = "EMBED"
                )
            }

        val finalStreams = (rankedPlayable + embedFallbacks).distinctBy { it.url }

        val warnings = when {
            rankedPlayable.isNotEmpty() -> emptyList()
            embedFallbacks.isNotEmpty() -> listOf(
                "No direct HLS/DASH/MP4 manifest was exposed before playback; ${embedFallbacks.size} embedded player(s) ready for Live Sniffer capture."
            ) + trace
            else -> listOf(
                "No direct stream was exposed statically. Use the Live WebView Stream Sniffer to press Play and capture streams in real time."
            ) + trace
        }

        return ProviderResult.ok(
            data = finalStreams,
            source = pageUrl,
            warnings = warnings
        )
    }

    private suspend fun resolveEmbedsRecursively(
        initialCandidates: List<EmbedCandidate>,
        visitedUrls: MutableSet<String>,
        allEmbedCandidates: MutableMap<String, EmbedCandidate>,
        outputStreams: MutableList<MediaStream>,
        extensionlessCandidates: MutableSet<String>,
        config: ProviderConfig,
        policy: NetworkSecurityPolicy,
        baseHeaders: Map<String, String>,
        userAgent: String,
        maxFetchesRemaining: Int = MAX_EMBED_FETCHES
    ): Int {
        val queue = ArrayDeque<Pair<EmbedCandidate, Int>>()
        initialCandidates.take(MAX_EMBED_FETCHES).forEach { queue.addLast(it to 1) }

        var fetchedCount = 0
        while (queue.isNotEmpty() && fetchedCount < maxFetchesRemaining) {
            val (candidate, depth) = queue.removeFirst()
            if (!visitedUrls.add(candidate.url)) continue

            val validation = UrlValidator.validate(candidate.url, policy)
            if (validation !is UrlValidationResult.Valid) continue

            val embedHeaders = buildMap {
                putAll(baseHeaders)
                put("Referer", candidate.parentUrl)
                DeepStreamExtractor.extractOrigin(candidate.parentUrl)?.let { put("Origin", it) }
            }

            fetchedCount++
            val embedRes = fetchWithUaAndRedirectFallback(
                url = candidate.url,
                config = config,
                policy = policy,
                headers = embedHeaders,
                useCache = true
            )
            if (!embedRes.success || embedRes.data == null) continue

            val embedFinalUrl = embedRes.data.finalUrl
            visitedUrls.add(embedFinalUrl)

            when (embedRes.data.mediaKind) {
                ResponseMediaKind.M3U_PLAYLIST,
                ResponseMediaKind.HLS_MANIFEST,
                ResponseMediaKind.DASH_MANIFEST,
                ResponseMediaKind.JSON -> {
                    val bundle = metadataExtractor.extractFromResponse(embedRes.data, config.customRules)
                    bundle?.streams.orEmpty().forEach { s ->
                        outputStreams.add(
                            s.copy(
                                server = if (s.server.contains("Embed", ignoreCase = true)) s.server else "${candidate.label} (${s.format.name})",
                                headers = DeepStreamExtractor.buildPlaybackHeaders(embedFinalUrl, userAgent, s.headers),
                                sourceOrigin = "IFRAME"
                            )
                        )
                    }
                }
                else -> {
                    val doc = Jsoup.parse(embedRes.data.body, embedFinalUrl)
                    val deep = DeepStreamExtractor.extractFromHtmlAndScripts(
                        document = doc,
                        rawHtml = embedRes.data.body,
                        baseUrl = embedFinalUrl,
                        userAgent = userAgent,
                        customRules = config.customRules,
                        originTag = "IFRAME"
                    )
                    deep.streams.forEach { s ->
                        outputStreams.add(
                            s.copy(
                                server = "${candidate.label} (${s.format.name})",
                                headers = DeepStreamExtractor.buildPlaybackHeaders(embedFinalUrl, userAgent, s.headers),
                                sourceOrigin = "IFRAME"
                            )
                        )
                    }
                    extensionlessCandidates.addAll(deep.extensionlessCandidates)
                    deep.embedCandidates.forEach { nested ->
                        allEmbedCandidates.putIfAbsent(nested.url, nested)
                        if (depth < MAX_EMBED_DEPTH && nested.url !in visitedUrls) {
                            queue.addLast(nested to (depth + 1))
                        }
                    }
                }
            }

            if (countPlayable(outputStreams) >= 3) break
        }

        return fetchedCount
    }

    private fun collectFromSpaRender(
        spaRes: SpaRenderResult,
        targetUrl: String,
        config: ProviderConfig,
        userAgent: String,
        outputStreams: MutableList<MediaStream>,
        allEmbedCandidates: MutableMap<String, EmbedCandidate>
    ): List<EmbedCandidate> {
        val newlyFoundEmbeds = mutableListOf<EmbedCandidate>()

        val spaSubtitles = spaRes.observedSubtitleTracks

        // 1. Sniffed network media requests (highest accuracy, includes real captured headers)
        spaRes.observedMediaRequests.forEachIndexed { idx, req ->
            val format = DeepStreamExtractor.classifyStreamFormat(req.url, req.mimeHint)
            if (DeepStreamExtractor.isPlayableDirectFormat(format)) {
                outputStreams.add(
                    MediaStream(
                        id = "headless_req_${req.url.hashCode()}_$idx",
                        server = "Sniffed ${format.name} Stream",
                        url = req.url,
                        quality = DeepStreamExtractor.inferQualityFromUrl(req.url),
                        format = format,
                        headers = DeepStreamExtractor.buildPlaybackHeaders(
                            sourcePageUrl = req.sourcePageUrl ?: targetUrl,
                            userAgent = userAgent,
                            existingHeaders = req.headers
                        ),
                        subtitles = spaSubtitles,
                        sourceOrigin = "HEADLESS_SNIFF"
                    )
                )
            }
        }

        // 2. Legacy observedManifestUrls compatibility (e.g. from unit test mocks)
        spaRes.observedManifestUrls.forEachIndexed { idx, manifestUrl ->
            val format = DeepStreamExtractor.classifyStreamFormat(manifestUrl)
            if (DeepStreamExtractor.isPlayableDirectFormat(format)) {
                outputStreams.add(
                    MediaStream(
                        id = "spa_manifest_${manifestUrl.hashCode()}_$idx",
                        server = "SPA Network ${format.name}",
                        url = manifestUrl,
                        quality = DeepStreamExtractor.inferQualityFromUrl(manifestUrl),
                        format = format,
                        headers = DeepStreamExtractor.buildPlaybackHeaders(targetUrl, userAgent),
                        subtitles = spaSubtitles,
                        sourceOrigin = "HEADLESS_SNIFF"
                    )
                )
            }
        }

        // 3. Rendered DOM & injected scripts
        if (spaRes.renderedHtml.isNotBlank()) {
            val doc = Jsoup.parse(spaRes.renderedHtml, targetUrl)
            val deep = DeepStreamExtractor.extractFromHtmlAndScripts(
                document = doc,
                rawHtml = spaRes.renderedHtml,
                baseUrl = targetUrl,
                userAgent = userAgent,
                customRules = config.customRules,
                originTag = "HEADLESS_SNIFF"
            )
            outputStreams.addAll(deep.streams)
            deep.embedCandidates.forEach { candidate ->
                if (allEmbedCandidates.putIfAbsent(candidate.url, candidate) == null) {
                    newlyFoundEmbeds.add(candidate)
                }
            }
        }

        // 4. Iframes probed dynamically via JS inside the headless WebView
        spaRes.discoveredEmbedUrls.forEachIndexed { idx, embedUrl ->
            if (!DeepStreamExtractor.looksLikePlayableStream(embedUrl) && embedUrl != targetUrl) {
                val candidate = EmbedCandidate(
                    url = embedUrl,
                    label = "Dynamic Embed ${idx + 1}",
                    parentUrl = targetUrl,
                    priority = 8
                )
                if (allEmbedCandidates.putIfAbsent(embedUrl, candidate) == null) {
                    newlyFoundEmbeds.add(candidate)
                }
            }
        }

        return newlyFoundEmbeds
    }

    private suspend fun fetchWithUaAndRedirectFallback(
        url: String,
        config: ProviderConfig,
        policy: NetworkSecurityPolicy,
        headers: Map<String, String>,
        useCache: Boolean,
        redirectDepth: Int = 0
    ): ProviderResult<com.vertex.providerengine.network.HttpFetchResponse> {
        var res = requestManager.get(
            url = url,
            policy = policy,
            customHeaders = headers,
            useCache = useCache
        )
        if ((!res.success || res.data == null) && res.error?.httpStatus in setOf(403, 406)) {
            val altProfile = if (config.userAgentProfile == com.vertex.providerengine.models.UserAgentProfile.DESKTOP_CHROME) {
                com.vertex.providerengine.models.UserAgentProfile.ANDROID_CHROME
            } else {
                com.vertex.providerengine.models.UserAgentProfile.DESKTOP_CHROME
            }
            val altHeaders = headers.toMutableMap().apply {
                put("User-Agent", altProfile.headerValue)
            }
            val altRes = requestManager.get(
                url = url,
                policy = policy,
                customHeaders = altHeaders,
                useCache = false
            )
            if (altRes.success && altRes.data != null) {
                res = altRes
            }
        }
        if (redirectDepth < 2 && res.success && res.data != null && res.data.mediaKind == ResponseMediaKind.HTML) {
            val htmlRedirect = RequestManager.extractHtmlRedirectTarget(res.data.body, res.data.finalUrl)
            if (htmlRedirect != null && !htmlRedirect.equals(res.data.finalUrl, ignoreCase = true)) {
                val hopped = fetchWithUaAndRedirectFallback(
                    url = htmlRedirect,
                    config = config,
                    policy = policy,
                    headers = headers,
                    useCache = useCache,
                    redirectDepth = redirectDepth + 1
                )
                if (hopped.success && hopped.data != null) {
                    return hopped
                }
            }
        }
        return res
    }

    private fun countPlayable(streams: List<MediaStream>): Int {
        return streams.count { DeepStreamExtractor.isPlayableDirectFormat(it.format) }
    }

    companion object {
        private const val MAX_EMBED_DEPTH = 3
        private const val MAX_EMBED_FETCHES = 8
        private const val MAX_HEADLESS_EMBED_SNIFFS = 2
        private const val MAX_EMBED_FALLBACKS = 6
    }
}
