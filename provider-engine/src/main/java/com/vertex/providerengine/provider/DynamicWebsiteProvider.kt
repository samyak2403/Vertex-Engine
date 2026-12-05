package com.vertex.providerengine.provider

import com.vertex.providerengine.discovery.FeedDiscovery
import com.vertex.providerengine.discovery.HtmlDiscovery
import com.vertex.providerengine.discovery.MetadataExtractor
import com.vertex.providerengine.discovery.SitemapDiscovery
import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.EndpointKind
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.ErrorCode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.PaginatedPosts
import com.vertex.providerengine.models.PaginationInfo
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderFeature
import com.vertex.providerengine.models.ProviderInfo
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.models.ProviderStatus
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.network.ResponseMediaKind
import com.vertex.providerengine.parser.JsonLdParser
import com.vertex.providerengine.parser.JsonParser
import com.vertex.providerengine.parser.M3uPlaylistParser
import com.vertex.providerengine.parser.PaginationParser
import java.net.URLEncoder
import java.util.Locale

class DynamicWebsiteProvider(
    override val config: ProviderConfig,
    private val requestManager: RequestManager,
    private val htmlDiscovery: HtmlDiscovery = HtmlDiscovery(),
    private val metadataExtractor: MetadataExtractor = MetadataExtractor(),
    private val feedDiscovery: FeedDiscovery = FeedDiscovery(requestManager),
    private val sitemapDiscovery: SitemapDiscovery = SitemapDiscovery(requestManager),
    private val spaRenderer: SpaPageRenderer? = null,
    private val allowLoopbackForTesting: Boolean = false
) : Provider {

    override val info: ProviderInfo
        get() = config.lastReport?.providerInfo ?: ProviderInfo(
            id = config.id,
            name = config.name,
            baseUrl = config.baseUrl,
            normalizedDomain = config.normalizedDomain,
            status = if (config.enabled) ProviderStatus.ACTIVE else ProviderStatus.DISABLED
        )

    override val capabilities: ProviderCapabilities
        get() {
            val report = config.lastReport
            val features = report?.providerInfo?.supportedFeatures.orEmpty()
            return ProviderCapabilities(
                features = features,
                supportsPagination = report?.paginationInfo?.supported == true,
                supportsSearch = ProviderFeature.SEARCH in features ||
                    ProviderFeature.OPENSEARCH in features ||
                    config.discoveredEndpoints.any {
                        it.kind == EndpointKind.SEARCH_FORM || it.kind == EndpointKind.OPENSEARCH_XML
                    } ||
                    (report?.initialPosts?.isNotEmpty() == true),
                supportsEpisodes = ProviderFeature.EPISODES in features,
                supportsDirectStreams = ProviderFeature.STREAMS in features ||
                    ProviderFeature.HLS_MANIFEST in features ||
                    ProviderFeature.DASH_MANIFEST in features ||
                    ProviderFeature.M3U_PLAYLIST in features,
                supportedFormats = report?.detectedFormats.orEmpty()
            )
        }

    private fun buildSecurityPolicy(requireSameOrigin: Boolean = false): NetworkSecurityPolicy {
        val originHost = try {
            DomainNormalizer.normalize(config.baseUrl).host
        } catch (_: Exception) {
            config.normalizedDomain
        }
        return NetworkSecurityPolicy(
            allowHttp = config.allowHttp,
            requireSameOrigin = requireSameOrigin,
            originHost = originHost,
            allowLoopbackForTesting = allowLoopbackForTesting
        )
    }

    private fun effectiveHeaders(): Map<String, String> {
        val base = linkedMapOf<String, String>()
        base["User-Agent"] = config.userAgentProfile.headerValue
        base.putAll(config.customHeaders)
        return base
    }

    override suspend fun getCatalog(): ProviderResult<List<CatalogItem>> {
        val report = config.lastReport
        val catalogs = mutableListOf<CatalogItem>()

        if (report != null) {
            catalogs.addAll(report.catalogs)
            if (catalogs.isEmpty() && report.initialPosts.isNotEmpty()) {
                catalogs.add(
                    CatalogItem(
                        id = "all_discovered",
                        title = "All Discovered",
                        category = "All",
                        filter = config.baseUrl,
                        page = 1,
                        sourceUrl = config.baseUrl,
                        itemCount = report.initialPosts.size
                    )
                )
            }
        } else {
            catalogs.add(
                CatalogItem(
                    id = "home",
                    title = "Home",
                    category = "Home",
                    filter = config.baseUrl,
                    page = 1,
                    sourceUrl = config.baseUrl
                )
            )
        }

        val deduped = catalogs.distinctBy { it.filter }
        return ProviderResult.ok(data = deduped, source = config.baseUrl)
    }

    override suspend fun getPosts(filter: String, page: Int): ProviderResult<PaginatedPosts> {
        val rawFilter = filter.ifBlank { config.baseUrl }
        // Support M3U group filters (#group=Name)
        val groupFilter = if (rawFilter.contains("#group=")) {
            rawFilter.substringAfter("#group=")
        } else null
        val targetBase = rawFilter.substringBefore("#group=")

        val paginationInfo = config.lastReport?.paginationInfo ?: PaginationInfo()

        val targetUrl = if (page > 1) {
            PaginationParser.buildPageUrl(targetBase, page, paginationInfo)
        } else {
            targetBase
        }

        val response = requestManager.get(
            url = targetUrl,
            policy = buildSecurityPolicy(requireSameOrigin = false),
            customHeaders = effectiveHeaders(),
            useCache = true
        )

        if (!response.success || response.data == null) {
            if (page == 1 && !config.lastReport?.initialPosts.isNullOrEmpty()) {
                val cachedPosts = filterByGroup(deduplicatePosts(config.lastReport!!.initialPosts), groupFilter)
                return ProviderResult.ok(
                    data = PaginatedPosts(
                        items = cachedPosts,
                        currentPage = 1,
                        nextPageUrl = paginationInfo.nextPageUrl,
                        hasNextPage = paginationInfo.supported,
                        totalDiscovered = cachedPosts.size
                    ),
                    source = targetUrl,
                    warnings = listOf("Live refresh failed (${response.error?.message}); showing last discovered snapshot.")
                )
            }
            return ProviderResult(
                success = false,
                data = null,
                error = response.error,
                source = targetUrl
            )
        }

        val fetch = response.data
        var extracted = extractPostsFromResponse(fetch.body, fetch.finalUrl, fetch.mediaKind, config.customRules)

        // If static fetch yielded 0 items on an SPA and WebView fallback is enabled, render via sandboxed WebView
        if (extracted.items.isEmpty() &&
            fetch.mediaKind == ResponseMediaKind.HTML &&
            config.webViewMode != WebViewMode.DISABLED &&
            spaRenderer != null
        ) {
            val spaRes = spaRenderer.renderPage(
                url = fetch.finalUrl,
                policy = buildSecurityPolicy(requireSameOrigin = false),
                userAgent = config.userAgentProfile.headerValue
            )
            if (spaRes != null) {
                extracted = extractPostsFromResponse(
                    body = spaRes.renderedHtml,
                    url = fetch.finalUrl,
                    kind = ResponseMediaKind.HTML,
                    customRules = config.customRules
                )
            }
        }

        val merged = if (page == 1 && targetBase == config.baseUrl && extracted.items.isEmpty()) {
            filterByGroup(deduplicatePosts(config.lastReport?.initialPosts.orEmpty()), groupFilter)
        } else {
            filterByGroup(deduplicatePosts(extracted.items), groupFilter)
        }

        return ProviderResult.ok(
            data = PaginatedPosts(
                items = merged,
                currentPage = page,
                nextPageUrl = extracted.nextPageUrl,
                hasNextPage = extracted.hasNextPage,
                totalDiscovered = merged.size
            ),
            source = fetch.finalUrl
        )
    }

    override suspend fun search(query: String, page: Int): ProviderResult<PaginatedPosts> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return ProviderResult.failure(
                code = ErrorCode.INVALID_URL,
                message = "Search query cannot be blank.",
                source = config.baseUrl
            )
        }

        val encoded = URLEncoder.encode(trimmed, Charsets.UTF_8.name())
        val searchEndpoint = config.discoveredEndpoints.firstOrNull {
            it.kind == EndpointKind.SEARCH_FORM || it.kind == EndpointKind.OPENSEARCH_XML
        } ?: config.discoveredEndpoints.firstOrNull { it.kind == EndpointKind.WORDPRESS_REST_API }

        if (searchEndpoint != null) {
            val rawSearchUrl = when {
                searchEndpoint.kind == EndpointKind.WORDPRESS_REST_API ->
                    PaginationParser.appendOrReplaceQueryParam(searchEndpoint.url, "search", encoded)
                searchEndpoint.url.contains("{query}") -> searchEndpoint.url.replace("{query}", encoded)
                !searchEndpoint.queryParam.isNullOrBlank() ->
                    PaginationParser.appendOrReplaceQueryParam(searchEndpoint.url, searchEndpoint.queryParam, encoded)
                else -> PaginationParser.appendOrReplaceQueryParam(searchEndpoint.url, "q", encoded)
            }
            val pagedUrl = if (page > 1) {
                PaginationParser.appendOrReplaceQueryParam(rawSearchUrl, "page", page.toString())
            } else {
                rawSearchUrl
            }

            val res = requestManager.get(
                url = pagedUrl,
                policy = buildSecurityPolicy(requireSameOrigin = false),
                customHeaders = effectiveHeaders(),
                useCache = true
            )

            if (res.success && res.data != null) {
                val parsed = extractPostsFromResponse(res.data.body, res.data.finalUrl, res.data.mediaKind, config.customRules)
                val deduped = deduplicatePosts(parsed.items)
                if (deduped.isNotEmpty()) {
                    return ProviderResult.ok(
                        data = PaginatedPosts(
                            items = deduped,
                            currentPage = page,
                            nextPageUrl = parsed.nextPageUrl,
                            hasNextPage = parsed.hasNextPage,
                            totalDiscovered = deduped.size
                        ),
                        source = res.data.finalUrl
                    )
                }
            }
        }

        // Local search over all discovered posts
        val localPool = config.lastReport?.initialPosts.orEmpty()
        val lower = trimmed.lowercase(Locale.ROOT)
        val matches = deduplicatePosts(
            localPool.filter { post ->
                post.title.lowercase(Locale.ROOT).contains(lower) ||
                    post.description?.lowercase(Locale.ROOT)?.contains(lower) == true ||
                    post.genres.any { it.lowercase(Locale.ROOT).contains(lower) } ||
                    post.category?.lowercase(Locale.ROOT)?.contains(lower) == true
            }
        )

        return ProviderResult.ok(
            data = PaginatedPosts(
                items = matches,
                currentPage = 1,
                nextPageUrl = null,
                hasNextPage = false,
                totalDiscovered = matches.size
            ),
            source = config.baseUrl,
            warnings = if (searchEndpoint == null) {
                listOf("Searched discovered catalog items locally (no separate search endpoint exposed by website).")
            } else {
                emptyList()
            }
        )
    }

    override suspend fun getMetadata(contentUrl: String): ProviderResult<MediaMetadata> {
        if (JsonLdParser.looksLikePlayableStream(contentUrl)) {
            return ProviderResult.ok(
                data = metadataExtractor.extractFromDirectStreamUrl(contentUrl).metadata,
                source = contentUrl
            )
        }

        val res = requestManager.get(
            url = contentUrl,
            policy = buildSecurityPolicy(requireSameOrigin = false),
            customHeaders = effectiveHeaders(),
            useCache = true
        )
        if (!res.success || res.data == null) {
            return ProviderResult(
                success = false,
                data = null,
                error = res.error,
                source = contentUrl
            )
        }

        var extracted = metadataExtractor.extractFromResponse(res.data, config.customRules)

        // If SPA page needs WebView rendering to populate metadata
        if (extracted == null &&
            res.data.mediaKind == ResponseMediaKind.HTML &&
            config.webViewMode != WebViewMode.DISABLED &&
            spaRenderer != null
        ) {
            val spaRes = spaRenderer.renderPage(
                url = res.data.finalUrl,
                policy = buildSecurityPolicy(requireSameOrigin = false),
                userAgent = config.userAgentProfile.headerValue
            )
            if (spaRes != null) {
                extracted = metadataExtractor.extractFromHtml(spaRes.renderedHtml, res.data.finalUrl, config.customRules)
            }
        }

        if (extracted == null) {
            return ProviderResult.failure(
                code = ErrorCode.PARSE_ERROR,
                message = "No structured metadata found at $contentUrl.",
                source = res.data.finalUrl,
                url = res.data.finalUrl
            )
        }

        return ProviderResult.ok(
            data = extracted.metadata,
            source = res.data.finalUrl
        )
    }

    override suspend fun getEpisodes(seasonUrl: String): ProviderResult<List<Episode>> {
        val res = requestManager.get(
            url = seasonUrl,
            policy = buildSecurityPolicy(requireSameOrigin = false),
            customHeaders = effectiveHeaders(),
            useCache = true
        )
        if (!res.success || res.data == null) {
            return ProviderResult(
                success = false,
                data = null,
                error = res.error,
                source = seasonUrl
            )
        }

        val extracted = metadataExtractor.extractFromResponse(res.data, config.customRules)
        val episodes = extracted?.episodes
            ?.distinctBy { it.episodeUrl }
            ?.sortedWith(compareBy<Episode>({ it.seasonNumber ?: Int.MAX_VALUE }, { it.episodeNumber ?: Int.MAX_VALUE }))
            .orEmpty()

        return ProviderResult.ok(
            data = episodes,
            source = res.data.finalUrl,
            warnings = if (episodes.isEmpty()) {
                listOf("No public episodic list was detected on this page.")
            } else {
                emptyList()
            }
        )
    }

    override suspend fun getStreams(contentUrl: String): ProviderResult<List<MediaStream>> {
        if (JsonLdParser.looksLikePlayableStream(contentUrl)) {
            val direct = metadataExtractor.extractFromDirectStreamUrl(contentUrl).streams
            return ProviderResult.ok(data = direct, source = contentUrl)
        }

        val res = requestManager.get(
            url = contentUrl,
            policy = buildSecurityPolicy(requireSameOrigin = false),
            customHeaders = effectiveHeaders(),
            useCache = true
        )
        if (!res.success || res.data == null) {
            return ProviderResult(
                success = false,
                data = null,
                error = res.error,
                source = contentUrl
            )
        }

        val extracted = metadataExtractor.extractFromResponse(res.data, config.customRules)
        val rawStreams = mutableListOf<MediaStream>()
        rawStreams.addAll(extracted?.streams.orEmpty())

        // If no streams found in static HTML and WebView fallback is enabled, check SPA rendered DOM & observed manifests
        if (rawStreams.isEmpty() &&
            res.data.mediaKind == ResponseMediaKind.HTML &&
            config.webViewMode != WebViewMode.DISABLED &&
            spaRenderer != null
        ) {
            val spaRes = spaRenderer.renderPage(
                url = res.data.finalUrl,
                policy = buildSecurityPolicy(requireSameOrigin = false),
                userAgent = config.userAgentProfile.headerValue
            )
            if (spaRes != null) {
                val fromSpaHtml = metadataExtractor.extractFromHtml(spaRes.renderedHtml, res.data.finalUrl, config.customRules)
                rawStreams.addAll(fromSpaHtml?.streams.orEmpty())
                spaRes.observedManifestUrls.forEachIndexed { idx, manifestUrl ->
                    val format = JsonLdParser.detectStreamFormat(manifestUrl)
                    rawStreams.add(
                        MediaStream(
                            id = "spa_manifest_${manifestUrl.hashCode()}_$idx",
                            server = "SPA Network ${format.name}",
                            url = manifestUrl,
                            format = format
                        )
                    )
                }
            }
        }

        val streams = rawStreams
            .filter { stream ->
                val check = com.vertex.providerengine.network.UrlValidator.validate(
                    stream.url,
                    buildSecurityPolicy(requireSameOrigin = false)
                )
                check is com.vertex.providerengine.network.UrlValidationResult.Valid
            }
            .distinctBy { it.url }

        return ProviderResult.ok(
            data = streams,
            source = res.data.finalUrl,
            warnings = if (streams.isEmpty()) {
                listOf("No publicly accessible HLS, DASH, M3U, or direct MP4/WebM streams were advertised on this page.")
            } else {
                emptyList()
            }
        )
    }

    fun extractPostsFromResponse(
        body: String,
        url: String,
        kind: ResponseMediaKind,
        customRules: CustomSelectorRules = config.customRules
    ): PaginatedPosts {
        return when (kind) {
            ResponseMediaKind.M3U_PLAYLIST, ResponseMediaKind.HLS_MANIFEST -> {
                val m3u = M3uPlaylistParser.parse(body, url)
                PaginatedPosts(
                    items = deduplicatePosts(m3u.posts),
                    nextPageUrl = null,
                    hasNextPage = false
                )
            }
            ResponseMediaKind.JSON -> {
                val parsed = JsonParser.parsePayload(body, url, customRules)
                PaginatedPosts(
                    items = deduplicatePosts(parsed.posts),
                    nextPageUrl = parsed.nextPageUrl,
                    hasNextPage = parsed.hasNextPage
                )
            }
            ResponseMediaKind.XML -> {
                val (feedPosts, _) = feedDiscovery.parseFeedXml(body, url, config.baseUrl)
                val posts = if (feedPosts.isNotEmpty()) {
                    feedPosts
                } else {
                    sitemapDiscovery.parseSitemapXml(body, config.baseUrl).urls
                }
                PaginatedPosts(
                    items = deduplicatePosts(posts),
                    nextPageUrl = null,
                    hasNextPage = false
                )
            }
            else -> {
                val htmlResult = htmlDiscovery.analyze(
                    html = body,
                    baseUrl = url,
                    customRules = customRules,
                    enableDeepDomClustering = config.enableDeepDomClustering
                )
                PaginatedPosts(
                    items = deduplicatePosts(htmlResult.bundle.extractedPosts),
                    nextPageUrl = htmlResult.pagination.nextPageUrl,
                    hasNextPage = htmlResult.pagination.supported
                )
            }
        }
    }

    private fun filterByGroup(posts: List<MediaPost>, groupFilter: String?): List<MediaPost> {
        if (groupFilter.isNullOrBlank()) return posts
        return posts.filter { it.category.equals(groupFilter, ignoreCase = true) }
    }

    companion object {
        fun deduplicatePosts(posts: List<MediaPost>): List<MediaPost> {
            val seenUrls = hashSetOf<String>()
            val seenTitles = hashSetOf<String>()
            val result = mutableListOf<MediaPost>()
            for (post in posts) {
                val normUrl = post.contentUrl.trimEnd('/').lowercase(Locale.ROOT)
                val normTitle = post.title.trim().lowercase(Locale.ROOT)
                if (seenUrls.add(normUrl) && (normTitle.isEmpty() || seenTitles.add("$normTitle|${post.releaseYear}"))) {
                    result.add(post)
                }
            }
            return result
        }
    }
}
