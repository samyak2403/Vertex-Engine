package com.vertex.providerengine.provider

import com.vertex.providerengine.discovery.FeedDiscovery
import com.vertex.providerengine.discovery.HtmlDiscovery
import com.vertex.providerengine.discovery.JsonApiDiscovery
import com.vertex.providerengine.discovery.SitemapDiscovery
import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.discovery.WebsiteInspector
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.DiscoveredEndpoint
import com.vertex.providerengine.models.DiscoveryReport
import com.vertex.providerengine.models.DiscoveryStage
import com.vertex.providerengine.models.DiscoveryStageUpdate
import com.vertex.providerengine.models.EndpointKind
import com.vertex.providerengine.models.ErrorCode
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.PaginationInfo
import com.vertex.providerengine.models.PaginationStrategy
import com.vertex.providerengine.models.ParsingStrategy
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderFeature
import com.vertex.providerengine.models.ProviderInfo
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.models.ProviderStatus
import com.vertex.providerengine.models.StageStatus
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.network.ResponseMediaKind
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import com.vertex.providerengine.parser.HtmlParser
import com.vertex.providerengine.parser.JsonLdParser
import com.vertex.providerengine.parser.JsonParser
import com.vertex.providerengine.parser.M3uPlaylistParser
import com.vertex.providerengine.parser.UniversalDomExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import org.jsoup.Jsoup
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class DiscoveryOptions(
    val allowHttp: Boolean = false,
    val webViewMode: WebViewMode = WebViewMode.AUTO_SPA_FALLBACK,
    val userAgentProfile: UserAgentProfile = UserAgentProfile.ANDROID_CHROME,
    val enableDeepDomClustering: Boolean = true,
    val customRules: CustomSelectorRules = CustomSelectorRules(),
    val customHeaders: Map<String, String> = emptyMap(),
    val inspectSitemap: Boolean = true,
    val inspectFeeds: Boolean = true,
    val inspectJsonHints: Boolean = true,
    val allowLoopbackForTesting: Boolean = false
)

data class LiveRulePreviewResult(
    val sourceUrl: String,
    val mediaKind: String,
    val extractedPosts: List<MediaPost> = emptyList(),
    val extractedStreams: List<MediaStream> = emptyList(),
    val matchedContainerSelector: String? = null,
    val nextPageUrl: String? = null
)

class ProviderDiscoveryEngine(
    private val requestManager: RequestManager,
    private val providerFactory: ProviderFactory,
    private val spaRenderer: SpaPageRenderer? = null,
    private val websiteInspector: WebsiteInspector = WebsiteInspector(requestManager),
    private val htmlDiscovery: HtmlDiscovery = HtmlDiscovery(),
    private val feedDiscovery: FeedDiscovery = FeedDiscovery(requestManager),
    private val sitemapDiscovery: SitemapDiscovery = SitemapDiscovery(requestManager),
    private val jsonApiDiscovery: JsonApiDiscovery = JsonApiDiscovery(requestManager)
) {

    suspend fun discover(
        rawUrl: String,
        options: DiscoveryOptions = DiscoveryOptions(),
        onStageProgress: (List<DiscoveryStageUpdate>) -> Unit = {}
    ): ProviderResult<DiscoveryReport> {
        val stages = DiscoveryStage.entries.map { stage ->
            DiscoveryStageUpdate(stage = stage, status = StageStatus.PENDING, detail = "Queued")
        }.toMutableList()

        fun updateStage(stage: DiscoveryStage, status: StageStatus, detail: String, durationMs: Long = 0L) {
            val idx = stages.indexOfFirst { it.stage == stage }
            if (idx >= 0) {
                stages[idx] = DiscoveryStageUpdate(stage, status, detail, durationMs)
                onStageProgress(stages.toList())
            }
        }

        val warnings = mutableListOf<String>()

        try {
            // Stage 1: URL Validation
            val s1Start = System.currentTimeMillis()
            updateStage(DiscoveryStage.URL_VALIDATION, StageStatus.RUNNING, "Validating scheme, host, and security policy...")
            coroutineContext.ensureActive()

            val basePolicy = NetworkSecurityPolicy(
                allowHttp = options.allowHttp,
                allowLoopbackForTesting = options.allowLoopbackForTesting
            )

            val validation = UrlValidator.validate(rawUrl, basePolicy)
            if (validation is UrlValidationResult.Invalid) {
                updateStage(
                    DiscoveryStage.URL_VALIDATION,
                    StageStatus.FAILED,
                    validation.reason,
                    System.currentTimeMillis() - s1Start
                )
                return ProviderResult.failure(
                    code = if (validation.isSecurityViolation) ErrorCode.SECURITY_BLOCKED else ErrorCode.INVALID_URL,
                    message = validation.reason,
                    source = rawUrl,
                    url = rawUrl,
                    recoverable = false
                )
            }
            val normalized = (validation as UrlValidationResult.Valid).normalized
            updateStage(
                DiscoveryStage.URL_VALIDATION,
                StageStatus.COMPLETED,
                "Validated ${normalized.scheme.uppercase(Locale.ROOT)} target",
                System.currentTimeMillis() - s1Start
            )

            // Stage 2: Domain Normalization
            val s2Start = System.currentTimeMillis()
            updateStage(
                DiscoveryStage.DOMAIN_NORMALIZATION,
                StageStatus.COMPLETED,
                "Domain: ${normalized.canonicalDomain} (${normalized.baseOrigin})",
                System.currentTimeMillis() - s2Start
            )

            // Stage 3: Website Inspection (with automatic 404 & challenge recovery)
            val s3Start = System.currentTimeMillis()
            val primaryInspectUrl = normalized.requestUrl
            updateStage(DiscoveryStage.WEBSITE_INSPECTION, StageStatus.RUNNING, "Contacting $primaryInspectUrl...")
            coroutineContext.ensureActive()

            val effectiveHeaders = linkedMapOf<String, String>().apply {
                put("User-Agent", options.userAgentProfile.headerValue)
                putAll(options.customHeaders)
            }

            var inspectResult = websiteInspector.inspect(
                url = primaryInspectUrl,
                policy = basePolicy,
                customHeaders = effectiveHeaders,
                useCache = false
            )

            // Auto-heal HTTP 404 / 410 or soft-404 during initial discovery (trailing slash, .html, clean UA, www/apex, root origin)
            val initialIs404 = inspectResult.error?.httpStatus in setOf(404, 410) ||
                (inspectResult.error?.code == ErrorCode.HTTP_ERROR && inspectResult.error.message.contains("404")) ||
                (inspectResult.success && inspectResult.data?.response?.mediaKind == ResponseMediaKind.HTML &&
                    DynamicWebsiteProvider.isSoft404HtmlBody(inspectResult.data.response.body))

            if (initialIs404) {
                updateStage(
                    DiscoveryStage.WEBSITE_INSPECTION,
                    StageStatus.RUNNING,
                    "Endpoint returned HTTP 404 — running automatic path & origin recovery..."
                )
                val attempted = hashSetOf(primaryInspectUrl.lowercase(Locale.ROOT))

                // 1. Clean alternate UA retry on original URL (handles WAF/CDN fake 404s)
                val altUaProfile = if (options.userAgentProfile == UserAgentProfile.DESKTOP_CHROME) {
                    UserAgentProfile.ANDROID_CHROME
                } else {
                    UserAgentProfile.DESKTOP_CHROME
                }
                val cleanAltHeaders = linkedMapOf<String, String>().apply {
                    put("User-Agent", altUaProfile.headerValue)
                    put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                }
                val altUaInspect = websiteInspector.inspect(
                    url = primaryInspectUrl,
                    policy = basePolicy,
                    customHeaders = cleanAltHeaders,
                    useCache = false
                )
                val altUaValid = altUaInspect.success && altUaInspect.data != null &&
                    (altUaInspect.data.response.mediaKind != ResponseMediaKind.HTML ||
                        !DynamicWebsiteProvider.isSoft404HtmlBody(altUaInspect.data.response.body))
                if (altUaValid) {
                    inspectResult = altUaInspect
                    warnings.add("Recovered from HTTP 404 automatically using alternate browser headers.")
                } else {
                    // 2. Candidate path, host, and root-origin fallbacks
                    val discoveryCandidates = buildList {
                        DynamicWebsiteProvider.toggleTrailingSlashUrl(primaryInspectUrl)?.let { add(it to "trailing-slash normalization") }
                        DynamicWebsiteProvider.toggleHtmlExtensionUrl(primaryInspectUrl)?.let { add(it to ".html suffix normalization") }
                        if (primaryInspectUrl.contains("%25")) {
                            add(primaryInspectUrl.replace("%25", "%") to "URL encoding repair")
                        }
                        DynamicWebsiteProvider.toggleWwwHostUrl(primaryInspectUrl)?.let { add(it to "www/apex host normalization") }
                        if (!primaryInspectUrl.trimEnd('/').equals(normalized.baseOrigin.trimEnd('/'), ignoreCase = true)) {
                            add(normalized.baseOrigin to "provider root origin fallback")
                            add("${normalized.baseOrigin}/" to "provider root origin fallback")
                        }
                    }

                    for ((candidateUrl, reason) in discoveryCandidates) {
                        if (!attempted.add(candidateUrl.lowercase(Locale.ROOT))) continue
                        coroutineContext.ensureActive()
                        val attempt = websiteInspector.inspect(
                            url = candidateUrl,
                            policy = basePolicy,
                            customHeaders = effectiveHeaders,
                            useCache = false
                        )
                        val attemptValid = attempt.success && attempt.data != null &&
                            (attempt.data.response.mediaKind != ResponseMediaKind.HTML ||
                                !DynamicWebsiteProvider.isSoft404HtmlBody(attempt.data.response.body))
                        if (attemptValid) {
                            inspectResult = attempt
                            warnings.add("Recovered automatically from HTTP 404 via $reason ($candidateUrl).")
                            break
                        }
                    }
                }
            }

            val stillIs404 = inspectResult.error?.httpStatus in setOf(404, 410) ||
                (inspectResult.error?.code == ErrorCode.HTTP_ERROR && inspectResult.error.message.contains("404")) ||
                (inspectResult.success && inspectResult.data?.response?.mediaKind == ResponseMediaKind.HTML &&
                    DynamicWebsiteProvider.isSoft404HtmlBody(inspectResult.data.response.body))

            var recoveredViaStage3WebView = false
            val needsStage3WebViewRecovery = (
                (!inspectResult.success || inspectResult.data == null) &&
                    (RequestManager.isRecoverableHttpBlock(inspectResult.error?.httpStatus) ||
                        stillIs404 ||
                        inspectResult.error?.code == ErrorCode.TIMEOUT ||
                        inspectResult.error?.code == ErrorCode.NETWORK_ERROR)
                ) || (
                inspectResult.success &&
                    inspectResult.data?.response?.mediaKind == ResponseMediaKind.HTML &&
                    (RequestManager.isLikelyChallengePage(inspectResult.data.response.body) || stillIs404)
                )

            if (needsStage3WebViewRecovery && options.webViewMode != WebViewMode.DISABLED && spaRenderer != null) {
                val reason = inspectResult.error?.httpStatus?.let { "HTTP $it" }
                    ?: if (stillIs404) "Soft 404" else "JS challenge"
                updateStage(
                    DiscoveryStage.WEBSITE_INSPECTION,
                    StageStatus.RUNNING,
                    "Direct HTTP hit $reason — switching to WebView fallback..."
                )
                val spaRecovery = spaRenderer.renderPage(
                    url = primaryInspectUrl,
                    policy = basePolicy,
                    userAgent = options.userAgentProfile.headerValue
                )
                if (spaRecovery != null &&
                    spaRecovery.renderedHtml.isNotBlank() &&
                    (!stillIs404 || !DynamicWebsiteProvider.isSoft404HtmlBody(spaRecovery.renderedHtml))
                ) {
                    val resolvedFinalUrl = spaRecovery.finalUrl ?: primaryInspectUrl
                    requestManager.syncWebViewCookies(resolvedFinalUrl, spaRecovery.cookieHeader)
                    val syntheticResponse = com.vertex.providerengine.network.HttpFetchResponse(
                        finalUrl = resolvedFinalUrl,
                        statusCode = 200,
                        contentType = "text/html; charset=utf-8",
                        mediaKind = ResponseMediaKind.HTML,
                        body = spaRecovery.renderedHtml,
                        headers = emptyMap()
                    )
                    inspectResult = ProviderResult.ok(
                        data = com.vertex.providerengine.discovery.WebsiteInspectionResult(
                            response = syntheticResponse,
                            serverFingerprint = listOf("WebView Fallback")
                        ),
                        source = resolvedFinalUrl
                    )
                    recoveredViaStage3WebView = true
                    warnings.add("Direct HTTP returned $reason; recovered automatically using Chromium WebView fallback.")
                }
            }

            if (!inspectResult.success || inspectResult.data == null) {
                val err = inspectResult.error
                updateStage(
                    DiscoveryStage.WEBSITE_INSPECTION,
                    StageStatus.FAILED,
                    err?.message ?: "Unable to reach website.",
                    System.currentTimeMillis() - s3Start
                )
                val blockedStatus = if (err?.httpStatus in setOf(401, 403) || err?.code == ErrorCode.SECURITY_BLOCKED) {
                    ProviderStatus.BLOCKED
                } else {
                    ProviderStatus.ERROR
                }
                val failedReport = DiscoveryReport(
                    providerInfo = ProviderInfo(
                        id = normalized.providerId,
                        name = deriveDisplayName(normalized.canonicalDomain),
                        baseUrl = normalized.baseOrigin,
                        normalizedDomain = normalized.canonicalDomain,
                        httpStatusCode = err?.httpStatus,
                        status = blockedStatus
                    ),
                    normalizedBaseUrl = normalized.baseOrigin,
                    adapterId = "generic_dynamic",
                    stages = stages.toList(),
                    warnings = listOfNotNull(err?.message),
                    isSupported = false,
                    unsupportedReason = err?.message ?: "Target website did not return a readable public response."
                )
                return ProviderResult.failure(
                    code = err?.code ?: ErrorCode.NETWORK_ERROR,
                    message = err?.message ?: "Website inspection failed.",
                    source = normalized.normalizedUrl,
                    httpStatus = err?.httpStatus,
                    url = normalized.normalizedUrl,
                    partialData = failedReport
                )
            }

            val inspection = inspectResult.data
            val response = inspection.response
            updateStage(
                DiscoveryStage.WEBSITE_INSPECTION,
                StageStatus.COMPLETED,
                if (recoveredViaStage3WebView) {
                    "Recovered via WebView • HTML (${response.byteSize / 1024} KB)"
                } else {
                    "HTTP ${response.statusCode} • ${response.mediaKind.name} (${response.byteSize / 1024} KB)"
                },
                System.currentTimeMillis() - s3Start
            )

            // Stage 4 & Stage 5: HTML/Metadata/M3U/JSON Analysis + Hydration & Deep DOM Clustering
            val s4Start = System.currentTimeMillis()
            updateStage(DiscoveryStage.HTML_AND_METADATA_ANALYSIS, StageStatus.RUNNING, "Extracting metadata, schemas, and links...")
            coroutineContext.ensureActive()

            var websiteTitle: String? = null
            var siteName: String? = null
            var description: String? = null
            var logo: String? = null
            val frameworks = linkedSetOf<String>()
            frameworks.addAll(inspection.serverFingerprint)

            val endpoints = mutableListOf<DiscoveredEndpoint>()
            val catalogs = mutableListOf<CatalogItem>()
            val posts = mutableListOf<MediaPost>()
            val streams = mutableListOf<MediaStream>()
            val metadataFields = linkedSetOf<String>()
            val detectedFormats = linkedSetOf<String>()
            val features = linkedSetOf<ProviderFeature>()
            var paginationInfo = PaginationInfo()
            var candidateFeeds = emptyList<DiscoveredEndpoint>()
            var candidateOpenSearchUrls = emptyList<String>()
            var candidateJsonHints = mutableListOf<String>()
            var looksLikeSpaShell = false
            var usedWebViewFallback = recoveredViaStage3WebView
            if (recoveredViaStage3WebView) {
                features.add(ProviderFeature.WEBVIEW_SPA)
                detectedFormats.add("WebView Rendered DOM")
            }

            if (options.customRules.hasAnyRules) {
                features.add(ProviderFeature.CUSTOM_SELECTORS)
            }

            when (response.mediaKind) {
                ResponseMediaKind.M3U_PLAYLIST, ResponseMediaKind.HLS_MANIFEST -> {
                    val m3u = M3uPlaylistParser.parse(response.body, response.finalUrl)
                    if (m3u.isMasterHlsManifest) {
                        detectedFormats.add("HLS")
                        features.add(ProviderFeature.HLS_MANIFEST)
                        features.add(ProviderFeature.STREAMS)
                    } else {
                        detectedFormats.add("M3U Playlist")
                        features.add(ProviderFeature.M3U_PLAYLIST)
                        features.add(ProviderFeature.STREAMS)
                    }
                    features.add(ProviderFeature.CATALOG)
                    posts.addAll(m3u.posts)
                    streams.addAll(m3u.streams)
                    catalogs.addAll(m3u.categories)
                    endpoints.add(
                        DiscoveredEndpoint(
                            url = response.finalUrl,
                            kind = if (m3u.isMasterHlsManifest) EndpointKind.MEDIA_MANIFEST else EndpointKind.M3U_PLAYLIST,
                            label = if (m3u.isMasterHlsManifest) "HLS Master Manifest" else "M3U Playlist (${m3u.posts.size} entries)",
                            contentType = response.contentType ?: "application/x-mpegurl",
                            validated = true,
                            itemCount = m3u.posts.size
                        )
                    )
                    updateStage(
                        DiscoveryStage.HTML_AND_METADATA_ANALYSIS,
                        StageStatus.COMPLETED,
                        "Parsed M3U/HLS payload (${m3u.posts.size} items, ${m3u.streams.size} streams)",
                        System.currentTimeMillis() - s4Start
                    )
                    updateStage(
                        DiscoveryStage.HYDRATION_AND_DOM_CLUSTERING,
                        StageStatus.SKIPPED,
                        "Direct M3U/HLS stream input"
                    )
                }

                ResponseMediaKind.DASH_MANIFEST -> {
                    detectedFormats.add("DASH")
                    features.add(ProviderFeature.DASH_MANIFEST)
                    features.add(ProviderFeature.STREAMS)
                    features.add(ProviderFeature.CATALOG)
                    val dashStream = MediaStream(
                        id = "dash_${response.finalUrl.hashCode()}",
                        server = "DASH MPD Manifest",
                        url = response.finalUrl,
                        quality = "Adaptive",
                        format = StreamFormat.DASH
                    )
                    streams.add(dashStream)
                    posts.add(
                        MediaPost(
                            id = "dash_post_${response.finalUrl.hashCode()}",
                            title = response.finalUrl.substringAfterLast('/').ifBlank { "DASH Stream" },
                            description = "MPEG-DASH adaptive manifest stream.",
                            contentUrl = response.finalUrl
                        )
                    )
                    endpoints.add(
                        DiscoveredEndpoint(
                            url = response.finalUrl,
                            kind = EndpointKind.MEDIA_MANIFEST,
                            label = "MPEG-DASH Manifest",
                            contentType = response.contentType ?: "application/dash+xml",
                            validated = true,
                            itemCount = 1
                        )
                    )
                    updateStage(
                        DiscoveryStage.HTML_AND_METADATA_ANALYSIS,
                        StageStatus.COMPLETED,
                        "Parsed MPEG-DASH manifest",
                        System.currentTimeMillis() - s4Start
                    )
                    updateStage(
                        DiscoveryStage.HYDRATION_AND_DOM_CLUSTERING,
                        StageStatus.SKIPPED,
                        "Direct DASH manifest input"
                    )
                }

                ResponseMediaKind.JSON -> {
                    detectedFormats.add("JSON")
                    val parsed = JsonParser.parsePayload(response.body, response.finalUrl, options.customRules)
                    if (parsed.validJson) {
                        features.add(ProviderFeature.JSON_API)
                        posts.addAll(parsed.posts)
                        streams.addAll(parsed.streams)
                        metadataFields.addAll(parsed.metadataFieldsFound)
                        if (parsed.posts.isNotEmpty()) {
                            features.add(ProviderFeature.CATALOG)
                            endpoints.add(
                                DiscoveredEndpoint(
                                    url = response.finalUrl,
                                    kind = EndpointKind.JSON_API,
                                    label = "Primary JSON Endpoint",
                                    contentType = response.contentType ?: "application/json",
                                    validated = true,
                                    itemCount = parsed.posts.size
                                )
                            )
                        }
                        if (parsed.hasNextPage) {
                            features.add(ProviderFeature.PAGINATION)
                            paginationInfo = PaginationInfo(
                                supported = true,
                                strategy = PaginationStrategy.JSON_CURSOR,
                                nextPageUrl = parsed.nextPageUrl,
                                pageQueryParam = "page"
                            )
                        }
                        parsed.streams.forEach { s ->
                            detectedFormats.add(s.format.name)
                            features.add(ProviderFeature.STREAMS)
                            if (s.format == StreamFormat.HLS) features.add(ProviderFeature.HLS_MANIFEST)
                            if (s.format == StreamFormat.DASH) features.add(ProviderFeature.DASH_MANIFEST)
                        }
                    }
                    updateStage(
                        DiscoveryStage.HTML_AND_METADATA_ANALYSIS,
                        StageStatus.COMPLETED,
                        "Parsed JSON payload (${posts.size} items)",
                        System.currentTimeMillis() - s4Start
                    )
                    updateStage(
                        DiscoveryStage.HYDRATION_AND_DOM_CLUSTERING,
                        StageStatus.SKIPPED,
                        "Direct JSON API payload"
                    )
                }

                ResponseMediaKind.XML -> {
                    detectedFormats.add("XML")
                    val (feedPosts, feedStreams) = feedDiscovery.parseFeedXml(response.body, response.finalUrl, normalized.baseOrigin)
                    posts.addAll(feedPosts)
                    streams.addAll(feedStreams)
                    if (feedPosts.isNotEmpty()) {
                        features.add(ProviderFeature.RSS_FEED)
                        features.add(ProviderFeature.CATALOG)
                        endpoints.add(
                            DiscoveredEndpoint(
                                url = response.finalUrl,
                                kind = EndpointKind.RSS_FEED,
                                label = "Direct XML Feed",
                                contentType = response.contentType,
                                validated = true,
                                itemCount = feedPosts.size
                            )
                        )
                    }
                    feedStreams.forEach { s ->
                        detectedFormats.add(s.format.name)
                        features.add(ProviderFeature.STREAMS)
                    }
                    updateStage(
                        DiscoveryStage.HTML_AND_METADATA_ANALYSIS,
                        StageStatus.COMPLETED,
                        "Parsed XML feed (${posts.size} entries)",
                        System.currentTimeMillis() - s4Start
                    )
                    updateStage(
                        DiscoveryStage.HYDRATION_AND_DOM_CLUSTERING,
                        StageStatus.SKIPPED,
                        "Direct XML feed input"
                    )
                }

                else -> {
                    detectedFormats.add("HTML")
                    val htmlResult = htmlDiscovery.analyze(
                        html = response.body,
                        baseUrl = response.finalUrl,
                        customRules = options.customRules,
                        enableDeepDomClustering = options.enableDeepDomClustering
                    )
                    val bundle = htmlResult.bundle
                    val og = bundle.openGraph
                    val ld = bundle.jsonLd

                    websiteTitle = og.title ?: bundle.document.title().takeIf { it.isNotBlank() }
                    siteName = og.siteName ?: ld.siteName ?: deriveDisplayName(normalized.canonicalDomain)
                    description = og.description ?: ld.siteDescription
                    logo = ld.siteLogo ?: og.logo
                    frameworks.addAll(bundle.frameworks)
                    paginationInfo = htmlResult.pagination
                    looksLikeSpaShell = bundle.looksLikeUnrenderedSpaShell

                    if (og.rawTags.isNotEmpty()) {
                        features.add(ProviderFeature.OPEN_GRAPH)
                        metadataFields.addAll(og.rawTags.keys.take(12))
                    }
                    if (ld.detectedTypes.isNotEmpty()) {
                        features.add(ProviderFeature.JSON_LD)
                        detectedFormats.add("JSON-LD")
                        metadataFields.addAll(ld.detectedTypes)
                    }
                    if (paginationInfo.supported) {
                        features.add(ProviderFeature.PAGINATION)
                    }

                    catalogs.addAll(bundle.categoryCatalogs)
                    posts.addAll(bundle.extractedPosts)
                    streams.addAll(bundle.extractedStreams)
                    endpoints.addAll(bundle.searchEndpoints)

                    if (bundle.searchEndpoints.isNotEmpty()) {
                        features.add(ProviderFeature.SEARCH)
                    }
                    if (bundle.categoryCatalogs.isNotEmpty()) {
                        bundle.categoryCatalogs.take(6).forEach { cat ->
                            endpoints.add(
                                DiscoveredEndpoint(
                                    url = cat.sourceUrl ?: cat.filter,
                                    kind = EndpointKind.HTML_CATALOG,
                                    label = "Category: ${cat.title}",
                                    contentType = "text/html",
                                    validated = true
                                )
                            )
                        }
                    }
                    if (ld.episodes.isNotEmpty()) {
                        features.add(ProviderFeature.EPISODES)
                    }
                    bundle.extractedStreams.forEach { s ->
                        detectedFormats.add(s.format.name)
                        features.add(ProviderFeature.STREAMS)
                        if (s.format == StreamFormat.HLS) features.add(ProviderFeature.HLS_MANIFEST)
                        if (s.format == StreamFormat.DASH) features.add(ProviderFeature.DASH_MANIFEST)
                        endpoints.add(
                            DiscoveredEndpoint(
                                url = s.url,
                                kind = EndpointKind.MEDIA_MANIFEST,
                                label = "${s.format.name} Media Source",
                                validated = true
                            )
                        )
                    }

                    candidateFeeds = bundle.alternateFeeds
                    candidateOpenSearchUrls = bundle.openSearchXmlUrls
                    candidateJsonHints.addAll(bundle.jsonApiHints)

                    updateStage(
                        DiscoveryStage.HTML_AND_METADATA_ANALYSIS,
                        StageStatus.COMPLETED,
                        "Extracted ${catalogs.size} categories, ${ld.posts.size} JSON-LD items, ${frameworks.size} fingerprints",
                        System.currentTimeMillis() - s4Start
                    )

                    // Stage 5: Hydration State & Deep DOM Clustering report
                    val s5Start = System.currentTimeMillis()
                    if (bundle.hydration.posts.isNotEmpty() || bundle.hydration.detectedStateKeys.isNotEmpty()) {
                        features.add(ProviderFeature.HYDRATION_STATE)
                        detectedFormats.add("SPA Hydration JSON")
                    }
                    if (bundle.domClusters.posts.isNotEmpty()) {
                        features.add(ProviderFeature.DOM_CLUSTERING)
                        detectedFormats.add("DOM Card Cluster")
                    }
                    updateStage(
                        DiscoveryStage.HYDRATION_AND_DOM_CLUSTERING,
                        if (bundle.hydration.posts.isNotEmpty() || bundle.domClusters.posts.isNotEmpty()) StageStatus.COMPLETED else StageStatus.PARTIAL,
                        "Hydration: ${bundle.hydration.posts.size} items • DOM Cluster: ${bundle.domClusters.posts.size} items" +
                            (bundle.domClusters.detectedClusterSelector?.let { " ($it)" } ?: ""),
                        System.currentTimeMillis() - s5Start
                    )
                }
            }

            val sameOriginPolicy = basePolicy.copy(
                requireSameOrigin = false,
                originHost = normalized.host
            )

            // Stage 6: Feed, OpenSearch & Sitemap Discovery
            val s6Start = System.currentTimeMillis()
            updateStage(DiscoveryStage.FEED_AND_SITEMAP_DISCOVERY, StageStatus.RUNNING, "Inspecting feeds, OpenSearch XML & sitemaps...")
            coroutineContext.ensureActive()

            val (feedRes, sitemapRes) = coroutineScope {
                val feedDeferred = async {
                    if (options.inspectFeeds && response.mediaKind == ResponseMediaKind.HTML) {
                        feedDiscovery.discoverAndParse(
                            candidateFeeds = candidateFeeds,
                            openSearchUrls = candidateOpenSearchUrls,
                            baseUrl = normalized.baseOrigin,
                            policy = sameOriginPolicy,
                            customHeaders = effectiveHeaders,
                            probeCommonFeedPathsIfEmpty = posts.isEmpty()
                        )
                    } else null
                }
                val sitemapDeferred = async {
                    if (options.inspectSitemap && response.mediaKind == ResponseMediaKind.HTML) {
                        sitemapDiscovery.discover(normalized.baseOrigin, sameOriginPolicy, effectiveHeaders)
                    } else null
                }
                feedDeferred.await() to sitemapDeferred.await()
            }

            var subSourceCount = 0
            feedRes?.let { fr ->
                warnings.addAll(fr.warnings)
                if (fr.validatedFeeds.isNotEmpty()) {
                    features.add(ProviderFeature.RSS_FEED)
                    detectedFormats.add("RSS/Atom")
                    endpoints.addAll(fr.validatedFeeds)
                    posts.addAll(fr.posts)
                    streams.addAll(fr.streams)
                    subSourceCount += fr.validatedFeeds.size
                }
                if (fr.validatedSearchEndpoints.isNotEmpty()) {
                    features.add(ProviderFeature.OPENSEARCH)
                    features.add(ProviderFeature.SEARCH)
                    endpoints.addAll(fr.validatedSearchEndpoints)
                    subSourceCount += fr.validatedSearchEndpoints.size
                }
            }
            sitemapRes?.let { sr ->
                warnings.addAll(sr.warnings)
                if (sr.sitemaps.isNotEmpty()) {
                    features.add(ProviderFeature.SITEMAP)
                    detectedFormats.add("XML Sitemap")
                    endpoints.addAll(sr.sitemaps)
                    if (posts.size < 12) {
                        posts.addAll(sr.posts)
                    }
                    subSourceCount += sr.sitemaps.size
                }
            }

            updateStage(
                DiscoveryStage.FEED_AND_SITEMAP_DISCOVERY,
                if (subSourceCount > 0) StageStatus.COMPLETED else StageStatus.SKIPPED,
                if (subSourceCount > 0) "Validated $subSourceCount feed/OpenSearch/sitemap source(s)" else "No separate feeds or sitemaps required",
                System.currentTimeMillis() - s6Start
            )

            // Stage 7: Sandboxed WebView SPA Fallback (runs when static discovery found few/no items or mode == ALWAYS)
            val s7Start = System.currentTimeMillis()
            val shouldRunWebView = !recoveredViaStage3WebView &&
                response.mediaKind == ResponseMediaKind.HTML &&
                spaRenderer != null &&
                (options.webViewMode == WebViewMode.ALWAYS ||
                    (options.webViewMode == WebViewMode.AUTO_SPA_FALLBACK && (looksLikeSpaShell || posts.isEmpty())))

            if (recoveredViaStage3WebView) {
                updateStage(
                    DiscoveryStage.SANDBOXED_WEBVIEW_SPA_FALLBACK,
                    StageStatus.COMPLETED,
                    "Completed during Stage 3 HTTP recovery (${posts.size} items)"
                )
            } else if (shouldRunWebView) {
                updateStage(
                    DiscoveryStage.SANDBOXED_WEBVIEW_SPA_FALLBACK,
                    StageStatus.RUNNING,
                    "Rendering SPA in sandboxed headless WebView..."
                )
                coroutineContext.ensureActive()

                val spaResult = spaRenderer.renderPage(
                    url = response.finalUrl,
                    policy = basePolicy,
                    userAgent = options.userAgentProfile.headerValue
                )

                if (spaResult != null && spaResult.renderedHtml.isNotBlank()) {
                    usedWebViewFallback = true
                    requestManager.syncWebViewCookies(spaResult.finalUrl ?: response.finalUrl, spaResult.cookieHeader)
                    features.add(ProviderFeature.WEBVIEW_SPA)
                    detectedFormats.add("SPA Rendered DOM")

                    val spaHtmlResult = htmlDiscovery.analyze(
                        html = spaResult.renderedHtml,
                        baseUrl = spaResult.finalUrl ?: response.finalUrl,
                        customRules = options.customRules,
                        enableDeepDomClustering = options.enableDeepDomClustering
                    )
                    val spaBundle = spaHtmlResult.bundle
                    posts.addAll(spaBundle.extractedPosts)
                    streams.addAll(spaBundle.extractedStreams)
                    catalogs.addAll(spaBundle.categoryCatalogs)
                    endpoints.addAll(spaBundle.searchEndpoints)
                    candidateJsonHints.addAll(spaResult.observedJsonEndpoints)

                    spaResult.observedManifestUrls.forEachIndexed { idx, mUrl ->
                        val fmt = JsonLdParser.detectStreamFormat(mUrl)
                        detectedFormats.add(fmt.name)
                        features.add(ProviderFeature.STREAMS)
                        streams.add(
                            MediaStream(
                                id = "spa_stream_${mUrl.hashCode()}_$idx",
                                server = "SPA Network ${fmt.name}",
                                url = mUrl,
                                format = fmt
                            )
                        )
                        endpoints.add(
                            DiscoveredEndpoint(
                                url = mUrl,
                                kind = EndpointKind.MEDIA_MANIFEST,
                                label = "SPA ${fmt.name} Manifest",
                                validated = true
                            )
                        )
                    }

                    updateStage(
                        DiscoveryStage.SANDBOXED_WEBVIEW_SPA_FALLBACK,
                        StageStatus.COMPLETED,
                        "Rendered SPA DOM (${spaBundle.extractedPosts.size} items, ${spaResult.observedJsonEndpoints.size} XHRs)",
                        System.currentTimeMillis() - s7Start
                    )
                } else {
                    updateStage(
                        DiscoveryStage.SANDBOXED_WEBVIEW_SPA_FALLBACK,
                        StageStatus.PARTIAL,
                        "Headless WebView completed with no additional DOM items",
                        System.currentTimeMillis() - s7Start
                    )
                }
            } else {
                updateStage(
                    DiscoveryStage.SANDBOXED_WEBVIEW_SPA_FALLBACK,
                    StageStatus.SKIPPED,
                    if (options.webViewMode == WebViewMode.DISABLED) "Disabled in options" else "Static & hydration extraction already succeeded"
                )
            }

            // Stage 8: JSON & CMS API Discovery (including WordPress REST API & observed SPA XHR JSON endpoints)
            val s8Start = System.currentTimeMillis()
            if (options.inspectJsonHints && candidateJsonHints.isNotEmpty()) {
                updateStage(
                    DiscoveryStage.JSON_AND_CMS_API_DISCOVERY,
                    StageStatus.RUNNING,
                    "Validating ${candidateJsonHints.distinct().size} JSON / CMS API endpoint(s)..."
                )
                coroutineContext.ensureActive()
                val jsonRes = jsonApiDiscovery.validateEndpoints(
                    candidateUrls = candidateJsonHints.distinct(),
                    baseUrl = normalized.baseOrigin,
                    policy = sameOriginPolicy,
                    customHeaders = effectiveHeaders,
                    customRules = options.customRules
                )
                warnings.addAll(jsonRes.warnings)
                if (jsonRes.validatedEndpoints.isNotEmpty()) {
                    features.add(ProviderFeature.JSON_API)
                    val wpPostsEp = jsonRes.validatedEndpoints.firstOrNull { it.kind == EndpointKind.WORDPRESS_REST_API }
                    if (wpPostsEp != null) {
                        features.add(ProviderFeature.WORDPRESS_API)
                        val wpCatsUrl = DomainNormalizer.resolveRelativeUrl(
                            normalized.baseOrigin,
                            "/wp-json/wp/v2/categories?per_page=50&hide_empty=true"
                        )
                        if (wpCatsUrl != null) {
                            val wpCatRes = requestManager.get(
                                url = wpCatsUrl,
                                policy = sameOriginPolicy,
                                customHeaders = effectiveHeaders,
                                useCache = true
                            )
                            if (wpCatRes.success && wpCatRes.data?.mediaKind == ResponseMediaKind.JSON) {
                                val wpCatalogs = com.vertex.providerengine.parser.UniversalCategoryExtractor
                                    .parseWordPressCategoriesJson(
                                        rawJson = wpCatRes.data.body,
                                        baseUrl = normalized.baseOrigin,
                                        postsApiBaseUrl = wpPostsEp.url
                                    )
                                catalogs.addAll(wpCatalogs)
                            }
                        }
                    }
                    detectedFormats.add("JSON")
                    endpoints.addAll(jsonRes.validatedEndpoints)
                    posts.addAll(jsonRes.posts)
                    streams.addAll(jsonRes.streams)
                    metadataFields.addAll(jsonRes.metadataFields)
                }
                updateStage(
                    DiscoveryStage.JSON_AND_CMS_API_DISCOVERY,
                    if (jsonRes.validatedEndpoints.isNotEmpty()) StageStatus.COMPLETED else StageStatus.PARTIAL,
                    "Validated ${jsonRes.validatedEndpoints.size} public JSON/CMS API endpoint(s)",
                    System.currentTimeMillis() - s8Start
                )
            } else {
                updateStage(
                    DiscoveryStage.JSON_AND_CMS_API_DISCOVERY,
                    StageStatus.SKIPPED,
                    "No separate JSON/CMS API links advertised",
                    System.currentTimeMillis() - s8Start
                )
            }

            // Stage 9: Adapter Matching & Normalization
            val s9Start = System.currentTimeMillis()
            updateStage(DiscoveryStage.ADAPTER_MATCHING_AND_NORMALIZATION, StageStatus.RUNNING, "Normalizing models and matching provider adapter...")
            coroutineContext.ensureActive()

            val dedupedPosts = DynamicWebsiteProvider.deduplicatePosts(posts)
            val dedupedStreams = streams.distinctBy { it.url }
            val dedupedEndpoints = endpoints.distinctBy { "${it.kind}:${it.url}" }
            val finalCatalogs = buildCatalogs(catalogs, dedupedEndpoints, normalized.baseOrigin, dedupedPosts)

            if (dedupedPosts.isNotEmpty() || finalCatalogs.isNotEmpty()) {
                features.add(ProviderFeature.CATALOG)
                features.add(ProviderFeature.METADATA)
            }
            if (dedupedStreams.isNotEmpty()) {
                features.add(ProviderFeature.STREAMS)
            }
            if (dedupedPosts.isNotEmpty()) {
                dedupedPosts.forEach { p ->
                    metadataFields.add("title")
                    if (p.description != null) metadataFields.add("description")
                    if (p.imageUrl != null) metadataFields.add("imageUrl")
                    if (p.releaseYear != null) metadataFields.add("releaseYear")
                    if (p.rating != null) metadataFields.add("rating")
                    if (p.language != null) metadataFields.add("language")
                    if (p.genres.isNotEmpty()) metadataFields.add("genres")
                }
            }

            val hasUsableContent = dedupedPosts.isNotEmpty() ||
                dedupedStreams.isNotEmpty() ||
                finalCatalogs.isNotEmpty() ||
                dedupedEndpoints.any { it.validated }

            val status = when {
                dedupedPosts.isNotEmpty() || dedupedStreams.isNotEmpty() -> ProviderStatus.ACTIVE
                hasUsableContent || websiteTitle != null -> ProviderStatus.PARTIAL
                else -> ProviderStatus.UNSUPPORTED
            }

            val unsupportedReason = when (status) {
                ProviderStatus.ACTIVE -> null
                ProviderStatus.PARTIAL -> "Website metadata was extracted, but no public content items were exposed automatically. Open Provider Settings to test custom CSS selectors or JSON paths with Live Preview."
                else -> "Website responded with HTTP ${response.statusCode}, but no public structured metadata, feeds, sitemaps, or DOM content cards were discovered."
            }

            val finalName = siteName?.takeIf { it.isNotBlank() }
                ?: websiteTitle?.substringBefore(" - ")?.substringBefore(" | ")?.take(40)
                ?: deriveDisplayName(normalized.canonicalDomain)

            val providerInfo = ProviderInfo(
                id = normalized.providerId,
                name = finalName,
                baseUrl = normalized.baseOrigin,
                normalizedDomain = normalized.canonicalDomain,
                logo = logo,
                description = description,
                websiteTitle = websiteTitle,
                httpStatusCode = response.statusCode,
                status = status,
                supportedFeatures = features,
                detectedFrameworks = frameworks.toList(),
                lastInspectedAt = System.currentTimeMillis()
            )

            val preliminaryReport = DiscoveryReport(
                providerInfo = providerInfo,
                normalizedBaseUrl = normalized.baseOrigin,
                adapterId = "generic_dynamic",
                endpoints = dedupedEndpoints,
                catalogs = finalCatalogs,
                initialPosts = dedupedPosts,
                initialStreams = dedupedStreams,
                availableMetadataFields = metadataFields,
                detectedFormats = detectedFormats,
                paginationInfo = paginationInfo,
                stages = stages.toList(),
                warnings = warnings.distinct(),
                usedWebViewFallback = usedWebViewFallback,
                isSupported = status == ProviderStatus.ACTIVE || status == ProviderStatus.PARTIAL,
                unsupportedReason = unsupportedReason
            )

            val matchedAdapter = providerFactory.matchAdapter(normalized.canonicalDomain, preliminaryReport)
            updateStage(
                DiscoveryStage.ADAPTER_MATCHING_AND_NORMALIZATION,
                if (status == ProviderStatus.UNSUPPORTED) StageStatus.PARTIAL else StageStatus.COMPLETED,
                "Matched '${matchedAdapter.adapterId}' • ${dedupedPosts.size} items • ${dedupedStreams.size} streams",
                System.currentTimeMillis() - s9Start
            )

            val finalReport = preliminaryReport.copy(
                adapterId = matchedAdapter.adapterId,
                stages = stages.toList()
            )

            return ProviderResult.ok(
                data = finalReport,
                source = response.finalUrl,
                warnings = warnings.distinct()
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return ProviderResult.failure(
                code = ErrorCode.UNKNOWN,
                message = e.message ?: "Unexpected discovery failure.",
                source = rawUrl,
                url = rawUrl
            )
        }
    }

    /**
     * Interactive Live Preview for custom CSS selectors and JSON dot-paths against a provider URL.
     */
    suspend fun previewCustomRules(
        targetUrl: String,
        rules: CustomSelectorRules,
        allowHttp: Boolean = false,
        userAgentProfile: UserAgentProfile = UserAgentProfile.ANDROID_CHROME,
        customHeaders: Map<String, String> = emptyMap(),
        allowLoopbackForTesting: Boolean = false
    ): ProviderResult<LiveRulePreviewResult> {
        val policy = NetworkSecurityPolicy(
            allowHttp = allowHttp,
            allowLoopbackForTesting = allowLoopbackForTesting
        )
        val headers = linkedMapOf<String, String>().apply {
            put("User-Agent", userAgentProfile.headerValue)
            putAll(customHeaders)
        }
        val fetchRes = requestManager.get(
            url = targetUrl,
            policy = policy,
            customHeaders = headers,
            useCache = false
        )
        if (!fetchRes.success || fetchRes.data == null) {
            return ProviderResult(
                success = false,
                data = null,
                error = fetchRes.error,
                source = targetUrl
            )
        }

        val response = fetchRes.data
        return when (response.mediaKind) {
            ResponseMediaKind.JSON -> {
                val parsed = JsonParser.parsePayload(response.body, response.finalUrl, rules)
                if (!parsed.validJson) {
                    ProviderResult.failure(
                        code = ErrorCode.PARSE_ERROR,
                        message = parsed.error ?: "Invalid JSON response.",
                        source = response.finalUrl
                    )
                } else {
                    ProviderResult.ok(
                        data = LiveRulePreviewResult(
                            sourceUrl = response.finalUrl,
                            mediaKind = "JSON",
                            extractedPosts = parsed.posts.take(30),
                            extractedStreams = parsed.streams.take(20),
                            matchedContainerSelector = rules.jsonItemsPath.ifBlank { "auto-detected JSON array" },
                            nextPageUrl = parsed.nextPageUrl
                        ),
                        source = response.finalUrl
                    )
                }
            }
            ResponseMediaKind.M3U_PLAYLIST, ResponseMediaKind.HLS_MANIFEST -> {
                val parsed = M3uPlaylistParser.parse(response.body, response.finalUrl)
                ProviderResult.ok(
                    data = LiveRulePreviewResult(
                        sourceUrl = response.finalUrl,
                        mediaKind = "M3U/HLS",
                        extractedPosts = parsed.posts.take(30),
                        extractedStreams = parsed.streams.take(20),
                        matchedContainerSelector = "#EXTINF"
                    ),
                    source = response.finalUrl
                )
            }
            else -> {
                val doc = Jsoup.parse(response.body, response.finalUrl)
                val domResult = if (rules.hasCssRules) {
                    UniversalDomExtractor.applyCustomCssRules(doc, response.finalUrl, rules)
                } else {
                    UniversalDomExtractor.extract(doc, response.finalUrl, rules, enableDeepClustering = true)
                }
                val bundle = HtmlParser.parse(response.body, response.finalUrl, rules, enableDeepDomClustering = true)
                val combinedPosts = (domResult.posts + bundle.hydration.posts).distinctBy { it.contentUrl }.take(30)
                ProviderResult.ok(
                    data = LiveRulePreviewResult(
                        sourceUrl = response.finalUrl,
                        mediaKind = "HTML",
                        extractedPosts = combinedPosts,
                        extractedStreams = bundle.extractedStreams.take(20),
                        matchedContainerSelector = domResult.detectedClusterSelector,
                        nextPageUrl = domResult.customNextPageUrl
                    ),
                    source = response.finalUrl
                )
            }
        }
    }

    fun toProviderConfig(
        report: DiscoveryReport,
        options: DiscoveryOptions = DiscoveryOptions()
    ): ProviderConfig {
        val strategy = when {
            options.customRules.hasAnyRules -> ParsingStrategy.CUSTOM_SELECTORS_FIRST
            ProviderFeature.HYDRATION_STATE in report.providerInfo.supportedFeatures -> ParsingStrategy.HYDRATION_STATE_FIRST
            ProviderFeature.JSON_API in report.providerInfo.supportedFeatures -> ParsingStrategy.JSON_API_FIRST
            ProviderFeature.JSON_LD in report.providerInfo.supportedFeatures -> ParsingStrategy.JSON_LD_FIRST
            ProviderFeature.RSS_FEED in report.providerInfo.supportedFeatures -> ParsingStrategy.FEED_FIRST
            ProviderFeature.DOM_CLUSTERING in report.providerInfo.supportedFeatures -> ParsingStrategy.DOM_CLUSTER_HEURISTIC
            else -> ParsingStrategy.AUTO
        }
        return ProviderConfig(
            id = report.providerInfo.id,
            name = report.providerInfo.name,
            baseUrl = report.normalizedBaseUrl,
            normalizedDomain = report.providerInfo.normalizedDomain,
            adapterId = report.adapterId,
            enabled = true,
            allowHttp = options.allowHttp,
            webViewMode = options.webViewMode,
            userAgentProfile = options.userAgentProfile,
            enableDeepDomClustering = options.enableDeepDomClustering,
            parsingStrategy = strategy,
            paginationStrategy = report.paginationInfo.strategy,
            customRules = options.customRules,
            discoveredEndpoints = report.endpoints,
            customHeaders = options.customHeaders,
            lastSuccessfulDiscovery = report.discoveredAt,
            lastReport = report
        )
    }

    private fun buildCatalogs(
        discoveredCategories: List<CatalogItem>,
        endpoints: List<DiscoveredEndpoint>,
        baseOrigin: String,
        posts: List<MediaPost>
    ): List<CatalogItem> {
        val result = mutableListOf<CatalogItem>()
        result.add(
            CatalogItem(
                id = "all_items",
                title = "Home",
                category = "Home",
                filter = baseOrigin,
                page = 1,
                sourceUrl = baseOrigin,
                itemCount = posts.size.takeIf { it > 0 },
                group = "Overview",
                isHome = true
            )
        )
        result.addAll(discoveredCategories)

        // Add inline section categories derived from grouped posts when not already represented
        val existingTitles = result.map { it.title.lowercase(Locale.ROOT) }.toMutableSet()
        val sectionBuckets = posts
            .filter { !it.category.isNullOrBlank() }
            .groupBy { it.category!!.trim() }
            .filter { (sec, items) -> sec.length in 2..36 && items.size >= 2 }

        sectionBuckets.forEach { (sectionName, sectionItems) ->
            if (existingTitles.add(sectionName.lowercase(Locale.ROOT))) {
                val slug = sectionName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')
                result.add(
                    CatalogItem(
                        id = "sec_${slug}_${sectionName.hashCode()}",
                        title = sectionName,
                        category = sectionName,
                        filter = "$baseOrigin#section=$sectionName",
                        page = 1,
                        sourceUrl = baseOrigin,
                        itemCount = sectionItems.size,
                        group = "Sections",
                        isHome = false
                    )
                )
            }
        }

        endpoints.filter {
            it.kind in setOf(
                EndpointKind.RSS_FEED,
                EndpointKind.ATOM_FEED,
                EndpointKind.JSON_API,
                EndpointKind.WORDPRESS_REST_API,
                EndpointKind.M3U_PLAYLIST
            ) && it.validated
        }.forEachIndexed { idx, ep ->
            result.add(
                CatalogItem(
                    id = "ep_cat_$idx",
                    title = ep.label,
                    category = ep.kind.name.replace('_', ' '),
                    filter = ep.url,
                    page = 1,
                    sourceUrl = ep.url,
                    itemCount = ep.itemCount.takeIf { it > 0 },
                    group = "Feeds & APIs",
                    isHome = false
                )
            )
        }
        return result.distinctBy { it.filter.trimEnd('/').lowercase(Locale.ROOT) }
    }

    private fun deriveDisplayName(domain: String): String {
        val core = domain.substringBefore('.')
        return core.replaceFirstChar { it.titlecase(Locale.ROOT) }.ifBlank { domain }
    }
}
