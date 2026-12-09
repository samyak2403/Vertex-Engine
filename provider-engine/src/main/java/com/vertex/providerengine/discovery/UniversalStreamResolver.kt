package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.ErrorCode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.network.ResponseMediaKind
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import com.vertex.providerengine.parser.DeepStreamExtractor
import com.vertex.providerengine.parser.EmbedCandidate
import com.vertex.providerengine.parser.PackedJsUnpacker
import org.jsoup.Jsoup

/**
 * 5-Stage Universal Stream Resolution Pipeline:
 * 1. Direct media / playlist URL & query-redirect unwrap check
 * 2. Deep HTML5, script unescape, player config, Base64/URL-decode, JSON-LD, hydration & quality linkList extraction
 *    (plus binary MKV/MP4/WebM redirect promotion when the endpoint redirects directly to a video file)
 * 3. Recursive SSRF-validated multi-hop iframe, redirector, safe public form gateway & mirror resolver (max depth 5, max 14 hops)
 * 4. Headless WebView active network sniffer (page + top discovered player/mirror embeds)
 * 5. Pre-flight byte probe, ranking, Referer/Origin/User-Agent header binding, and labeled EMBED mirror fallbacks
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

        // Stage 1: Direct playable stream URL shortcut (including query-encoded redirector links to direct files)
        val stage1DirectUrl = when {
            DeepStreamExtractor.looksLikePlayableStream(contentUrl) -> contentUrl
            else -> PackedJsUnpacker.extractQueryRedirectTarget(contentUrl)?.takeIf { decoded ->
                DeepStreamExtractor.looksLikePlayableStream(decoded) &&
                    UrlValidator.validate(decoded, policy) is UrlValidationResult.Valid
            }
        }
        if (stage1DirectUrl != null) {
            val direct = metadataExtractor.extractFromDirectStreamUrl(stage1DirectUrl).streams.map { stream ->
                stream.copy(
                    headers = DeepStreamExtractor.buildPlaybackHeaders(
                        sourcePageUrl = config.baseUrl,
                        userAgent = userAgent,
                        existingHeaders = stream.headers
                    ),
                    sourceOrigin = "DIRECT"
                )
            }
            return ProviderResult.ok(data = direct, source = stage1DirectUrl)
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
            // Stage 2 Binary Video Redirect Recovery: URL redirected straight to a video/MKV/MP4/octet-stream file
            if (isPotentialBinaryVideoError(res.error?.code)) {
                val binaryTargetUrl = res.error?.url?.takeIf { it.isNotBlank() } ?: contentUrl
                val binaryStream = streamHealthProber.probeDirectBinaryStream(
                    candidateUrl = binaryTargetUrl,
                    serverLabel = "Direct Media Stream",
                    sourcePageUrl = config.baseUrl,
                    userAgent = userAgent,
                    policy = policy,
                    existingHeaders = baseHeaders,
                    originTag = "DIRECT"
                )
                if (binaryStream != null) {
                    return ProviderResult.ok(
                        data = listOf(binaryStream),
                        source = binaryStream.url
                    )
                }
            }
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
                code = ErrorCode.HTTP_ERROR,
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
            extracted.embedCandidates.forEach { allEmbedCandidates.putIfAbsent(candidateKey(it), it) }
            extensionlessCandidates.addAll(extracted.extensionlessStreamCandidates)
            // Bridge quality/mirror link groups (480p/720p/1080p/4K, Watch Online, Direct Download, etc.)
            bridgeMetadataLinkList(
                metadata = extracted.metadata,
                pageUrl = pageUrl,
                userAgent = userAgent,
                rawStreams = rawStreams,
                allEmbedCandidates = allEmbedCandidates
            )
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
            deep.embedCandidates.forEach { allEmbedCandidates.putIfAbsent(candidateKey(it), it) }
            extensionlessCandidates.addAll(deep.extensionlessCandidates)
        }

        val stage2Playable = countPlayable(rawStreams)
        trace.add("Stage 1-2 (Page & Scripts): $stage2Playable stream(s), ${allEmbedCandidates.size} embed/mirror candidate(s).")

        // Stage 3: Recursive multi-hop iframe, redirector, safe form gateway & mirror resolver
        val visitedKeys = hashSetOf(pageUrl)
        var embedsFetched = 0

        if (countPlayable(rawStreams) == 0 && allEmbedCandidates.isNotEmpty()) {
            embedsFetched = resolveEmbedsRecursively(
                initialCandidates = allEmbedCandidates.values.sortedByDescending { it.priority },
                visitedKeys = visitedKeys,
                allEmbedCandidates = allEmbedCandidates,
                outputStreams = rawStreams,
                extensionlessCandidates = extensionlessCandidates,
                config = config,
                policy = policy,
                baseHeaders = baseHeaders,
                userAgent = userAgent
            )
            trace.add("Stage 3 (Multi-Hop & Mirrors): checked $embedsFetched hop(s), total ${countPlayable(rawStreams)} stream(s).")
        }

        // Stage 4: Active Headless WebView Network Sniffer Fallback
        if (countPlayable(rawStreams) == 0 &&
            res.data.mediaKind == ResponseMediaKind.HTML &&
            config.webViewMode != WebViewMode.DISABLED &&
            spaRenderer != null
        ) {
            val sniffTargets = mutableListOf(pageUrl)
            // Also sniff top discovered player/mirror embeds if main page didn't expose streams
            allEmbedCandidates.values
                .filter { it.formPostFields.isNullOrEmpty() }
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

                // If the headless render revealed brand-new embeds/hops, try following up to 3 of them
                if (countPlayable(rawStreams) == 0 && newlyDiscoveredFromSpa.isNotEmpty() && embedsFetched < MAX_EMBED_FETCHES) {
                    embedsFetched += resolveEmbedsRecursively(
                        initialCandidates = newlyDiscoveredFromSpa.take(3),
                        visitedKeys = visitedKeys,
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
            .filter { it.formPostFields.isNullOrEmpty() }
            .sortedByDescending { it.priority }
            .distinctBy { it.url }
            .filter { candidate ->
                UrlValidator.validate(candidate.url, policy) is UrlValidationResult.Valid
            }
            .take(MAX_EMBED_FALLBACKS)
            .mapIndexed { idx, candidate ->
                val inferredQuality = DeepStreamExtractor.inferQualityFromUrl(candidate.label)
                    ?: DeepStreamExtractor.inferQualityFromUrl(candidate.url)
                    ?: "Mirror / Web Player"
                MediaStream(
                    id = "embed_${candidate.url.hashCode()}_$idx",
                    server = candidate.label,
                    url = candidate.url,
                    quality = inferredQuality,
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
                "No direct HLS/DASH/MP4 manifest was exposed statically; ${embedFallbacks.size} mirror/player link(s) ready in Live Sniffer."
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

    private fun bridgeMetadataLinkList(
        metadata: MediaMetadata,
        pageUrl: String,
        userAgent: String,
        rawStreams: MutableList<MediaStream>,
        allEmbedCandidates: MutableMap<String, EmbedCandidate>
    ) {
        if (metadata.linkList.isEmpty()) return
        val defaultHeaders = DeepStreamExtractor.buildPlaybackHeaders(pageUrl, userAgent)

        metadata.linkList.forEach { group ->
            val groupQuality = group.quality?.takeIf { it.isNotBlank() }
            val linksToBridge = buildList {
                group.directLinks.forEach { dl ->
                    val baseTitle = dl.title.trim().ifBlank { group.title.trim() }
                    val q = dl.quality?.takeIf { it.isNotBlank() } ?: groupQuality
                    val label = if (q != null && !baseTitle.contains(q, ignoreCase = true)) {
                        "$q • $baseTitle"
                    } else {
                        baseTitle
                    }.take(46)
                    add(dl.link to label)
                }
                if (group.directLinks.isEmpty() && !group.episodesLink.isNullOrBlank()) {
                    val label = group.title.trim().ifBlank { groupQuality ?: "Server Mirror" }.take(46)
                    add(group.episodesLink to label)
                }
            }

            linksToBridge.forEach { (rawLink, label) ->
                val resolved = DomainNormalizer.resolveRelativeUrl(pageUrl, rawLink) ?: return@forEach
                if (resolved.equals(pageUrl, ignoreCase = true) || DeepStreamExtractor.isBlockedEmbedUrl(resolved)) {
                    return@forEach
                }

                // Check direct playable link first
                val directFormat = DeepStreamExtractor.classifyStreamFormat(resolved)
                if (DeepStreamExtractor.isPlayableDirectFormat(directFormat)) {
                    rawStreams.add(
                        MediaStream(
                            id = "linklist_${resolved.hashCode()}",
                            server = label.ifBlank { "Direct ${directFormat.name}" },
                            url = resolved,
                            quality = DeepStreamExtractor.inferQualityFromUrl(label)
                                ?: DeepStreamExtractor.inferQualityFromUrl(resolved),
                            format = directFormat,
                            headers = defaultHeaders,
                            sourceOrigin = "DIRECT"
                        )
                    )
                    return@forEach
                }

                // Unwrap query-parameter redirects (?r=aHR0c..., ?url=https%3A...) immediately
                val decodedTarget = PackedJsUnpacker.extractQueryRedirectTarget(resolved)
                if (decodedTarget != null && !decodedTarget.equals(pageUrl, ignoreCase = true)) {
                    val decodedFmt = DeepStreamExtractor.classifyStreamFormat(decodedTarget)
                    if (DeepStreamExtractor.isPlayableDirectFormat(decodedFmt)) {
                        rawStreams.add(
                            MediaStream(
                                id = "linklist_dec_${decodedTarget.hashCode()}",
                                server = label.ifBlank { "Decoded ${decodedFmt.name}" },
                                url = decodedTarget,
                                quality = DeepStreamExtractor.inferQualityFromUrl(label)
                                    ?: DeepStreamExtractor.inferQualityFromUrl(decodedTarget),
                                format = decodedFmt,
                                headers = defaultHeaders,
                                sourceOrigin = "DECODED"
                            )
                        )
                        return@forEach
                    } else if (!DeepStreamExtractor.isBlockedEmbedUrl(decodedTarget)) {
                        val decodedCandidate = EmbedCandidate(
                            url = decodedTarget,
                            label = label,
                            parentUrl = pageUrl,
                            priority = 9
                        )
                        allEmbedCandidates.putIfAbsent(candidateKey(decodedCandidate), decodedCandidate)
                    }
                }

                val candidate = EmbedCandidate(
                    url = resolved,
                    label = label,
                    parentUrl = pageUrl,
                    priority = 7
                )
                allEmbedCandidates.putIfAbsent(candidateKey(candidate), candidate)
            }
        }
    }

    private suspend fun resolveEmbedsRecursively(
        initialCandidates: List<EmbedCandidate>,
        visitedKeys: MutableSet<String>,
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
            val visitKey = candidateKey(candidate)
            if (!visitedKeys.add(visitKey)) continue

            val validation = UrlValidator.validate(candidate.url, policy)
            if (validation !is UrlValidationResult.Valid) continue

            val embedHeaders = buildMap {
                putAll(baseHeaders)
                put("Referer", candidate.parentUrl)
                DeepStreamExtractor.extractOrigin(candidate.parentUrl)?.let { put("Origin", it) }
            }

            fetchedCount++
            val embedRes = if (candidate.formPostFields != null) {
                requestManager.postForm(
                    url = candidate.url,
                    formFields = candidate.formPostFields,
                    policy = policy,
                    customHeaders = embedHeaders
                )
            } else {
                fetchWithUaAndRedirectFallback(
                    url = candidate.url,
                    config = config,
                    policy = policy,
                    headers = embedHeaders,
                    useCache = true
                )
            }

            if (!embedRes.success || embedRes.data == null) {
                // Binary Video Redirect Recovery: hop redirected straight to MKV/MP4/WebM/octet-stream video!
                if (isPotentialBinaryVideoError(embedRes.error?.code)) {
                    val binaryTargetUrl = embedRes.error?.url?.takeIf { it.isNotBlank() } ?: candidate.url
                    val binaryStream = streamHealthProber.probeDirectBinaryStream(
                        candidateUrl = binaryTargetUrl,
                        serverLabel = candidate.label,
                        sourcePageUrl = candidate.parentUrl,
                        userAgent = userAgent,
                        policy = policy,
                        existingHeaders = embedHeaders,
                        originTag = "IFRAME"
                    )
                    if (binaryStream != null) {
                        outputStreams.add(binaryStream)
                    }
                }
                continue
            }

            val embedFinalUrl = embedRes.data.finalUrl
            if (candidate.formPostFields.isNullOrEmpty()) {
                visitedKeys.add(embedFinalUrl)
            }

            // If HTTP redirect landed on a direct playable URL, capture it immediately
            val finalUrlFormat = DeepStreamExtractor.classifyStreamFormat(embedFinalUrl)
            if (DeepStreamExtractor.isPlayableDirectFormat(finalUrlFormat)) {
                outputStreams.add(
                    MediaStream(
                        id = "hop_final_${embedFinalUrl.hashCode()}",
                        server = "${candidate.label} (${finalUrlFormat.name})",
                        url = embedFinalUrl,
                        quality = DeepStreamExtractor.inferQualityFromUrl(candidate.label)
                            ?: DeepStreamExtractor.inferQualityFromUrl(embedFinalUrl),
                        format = finalUrlFormat,
                        headers = DeepStreamExtractor.buildPlaybackHeaders(candidate.parentUrl, userAgent, embedHeaders),
                        sourceOrigin = "IFRAME"
                    )
                )
            }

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
                    if (embedRes.data.mediaKind == ResponseMediaKind.JSON) {
                        extractJsonMirrorHopUrls(embedRes.data.body, embedFinalUrl).forEach { jsonUrl ->
                            val fmt = DeepStreamExtractor.classifyStreamFormat(jsonUrl)
                            if (DeepStreamExtractor.isPlayableDirectFormat(fmt)) {
                                outputStreams.add(
                                    MediaStream(
                                        id = "json_hop_${jsonUrl.hashCode()}",
                                        server = "${candidate.label} (${fmt.name})",
                                        url = jsonUrl,
                                        quality = DeepStreamExtractor.inferQualityFromUrl(candidate.label)
                                            ?: DeepStreamExtractor.inferQualityFromUrl(jsonUrl),
                                        format = fmt,
                                        headers = DeepStreamExtractor.buildPlaybackHeaders(embedFinalUrl, userAgent),
                                        sourceOrigin = "IFRAME"
                                    )
                                )
                            } else if (depth < MAX_EMBED_DEPTH && !DeepStreamExtractor.isBlockedEmbedUrl(jsonUrl)) {
                                val nextCand = EmbedCandidate(
                                    url = jsonUrl,
                                    label = candidate.label,
                                    parentUrl = embedFinalUrl,
                                    priority = 9
                                )
                                allEmbedCandidates.putIfAbsent(candidateKey(nextCand), nextCand)
                                if (candidateKey(nextCand) !in visitedKeys) {
                                    queue.addLast(nextCand to (depth + 1))
                                }
                            }
                        }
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
                                quality = s.quality ?: DeepStreamExtractor.inferQualityFromUrl(candidate.label),
                                headers = DeepStreamExtractor.buildPlaybackHeaders(embedFinalUrl, userAgent, s.headers),
                                sourceOrigin = "IFRAME"
                            )
                        )
                    }
                    extensionlessCandidates.addAll(deep.extensionlessCandidates)
                    deep.embedCandidates.forEach { nested ->
                        val enrichedNested = propagateQualityLabel(parentLabel = candidate.label, nested = nested)
                        val nestedKey = candidateKey(enrichedNested)
                        allEmbedCandidates.putIfAbsent(nestedKey, enrichedNested)
                        if (depth < MAX_EMBED_DEPTH && nestedKey !in visitedKeys) {
                            queue.addLast(enrichedNested to (depth + 1))
                        }
                    }
                }
            }

            if (countPlayable(outputStreams) >= 3) break
        }

        return fetchedCount
    }

    private fun extractJsonMirrorHopUrls(jsonBody: String, baseUrl: String): List<String> {
        val unescaped = DeepStreamExtractor.unescapeWebPayload(jsonBody)
        val urls = linkedSetOf<String>()
        JSON_MIRROR_URL_REGEX.findAll(unescaped).take(8).forEach { match ->
            val raw = match.groupValues.getOrNull(1)?.trim().orEmpty()
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, raw) ?: return@forEach
            if (!resolved.equals(baseUrl, ignoreCase = true) && !DeepStreamExtractor.isBlockedEmbedUrl(resolved)) {
                urls.add(resolved)
            }
        }
        return urls.toList()
    }

    private fun propagateQualityLabel(parentLabel: String, nested: EmbedCandidate): EmbedCandidate {
        val parentQuality = DeepStreamExtractor.inferQualityFromUrl(parentLabel) ?: return nested
        if (nested.label.contains(parentQuality, ignoreCase = true)) return nested
        return nested.copy(label = "$parentQuality • ${nested.label}".take(46))
    }

    private fun candidateKey(candidate: EmbedCandidate): String {
        val fields = candidate.formPostFields
        if (fields.isNullOrEmpty()) return candidate.url
        val sig = fields.entries.sortedBy { it.key }.joinToString("&") { "${it.key}=${it.value}" }
        return "${candidate.url}#POST:$sig"
    }

    private fun isPotentialBinaryVideoError(code: ErrorCode?): Boolean {
        return code == ErrorCode.UNSUPPORTED_CONTENT_TYPE || code == ErrorCode.PAYLOAD_TOO_LARGE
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
                if (allEmbedCandidates.putIfAbsent(candidateKey(candidate), candidate) == null) {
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
                if (allEmbedCandidates.putIfAbsent(candidateKey(candidate), candidate) == null) {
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
        private const val MAX_EMBED_DEPTH = 5
        private const val MAX_EMBED_FETCHES = 14
        private const val MAX_HEADLESS_EMBED_SNIFFS = 3
        private const val MAX_EMBED_FALLBACKS = 12

        private val JSON_MIRROR_URL_REGEX = Regex(
            """["'](?:url|link|download_url|downloadUrl|direct_url|directUrl|file|stream|stream_url|streamUrl|source)["']\s*:\s*["'](https?://[^"'\s<>]{6,1500})["']""",
            RegexOption.IGNORE_CASE
        )
    }
}
