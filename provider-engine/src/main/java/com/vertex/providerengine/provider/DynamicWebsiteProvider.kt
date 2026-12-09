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
import com.vertex.providerengine.parser.UniversalCategoryExtractor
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

    @Volatile
    private var activeBaseUrl: String = config.baseUrl

    private val filterNextPageMap = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun currentBaseUrl(): String = activeBaseUrl

    private fun rewriteForActiveOrigin(url: String): String {
        val originalOrigin = extractOriginOrNull(config.baseUrl) ?: return url
        val activeOrigin = extractOriginOrNull(activeBaseUrl) ?: return url
        if (originalOrigin.equals(activeOrigin, ignoreCase = true)) return url
        return if (url.startsWith(originalOrigin, ignoreCase = true)) {
            activeOrigin + url.substring(originalOrigin.length)
        } else {
            url
        }
    }

    private fun recordRedirectedOriginIfApplicable(requestedUrl: String, finalUrl: String) {
        val reqOrigin = extractOriginOrNull(requestedUrl) ?: return
        val finalOrigin = extractOriginOrNull(finalUrl) ?: return
        val origOrigin = extractOriginOrNull(config.baseUrl) ?: return
        if ((reqOrigin.equals(origOrigin, ignoreCase = true) || reqOrigin.equals(extractOriginOrNull(activeBaseUrl), ignoreCase = true)) &&
            !finalOrigin.equals(reqOrigin, ignoreCase = true)
        ) {
            activeBaseUrl = finalOrigin
        }
    }

    private fun extractOriginOrNull(url: String): String? {
        return try {
            DomainNormalizer.normalize(url).baseOrigin
        } catch (_: Exception) {
            null
        }
    }

    private fun effectiveHeaders(): Map<String, String> {
        val base = linkedMapOf<String, String>()
        base["User-Agent"] = config.userAgentProfile.headerValue
        base["Referer"] = currentBaseUrl()
        base.putAll(config.customHeaders)
        return base
    }

    private suspend fun fetchWithWebViewFallback(
        url: String,
        useCache: Boolean = true,
        redirectDepth: Int = 0
    ): ProviderResult<com.vertex.providerengine.network.HttpFetchResponse> {
        val resolvedUrl = rewriteForActiveOrigin(url)
        val policy = buildSecurityPolicy(requireSameOrigin = false)
        var res = requestManager.get(
            url = resolvedUrl,
            policy = policy,
            customHeaders = effectiveHeaders(),
            useCache = useCache
        )

        // If blocked with 403/406 on the primary UA profile, retry once with the alternate Desktop/Mobile Chrome UA
        if ((!res.success || res.data == null) && res.error?.httpStatus in setOf(403, 406)) {
            val altProfile = if (config.userAgentProfile == com.vertex.providerengine.models.UserAgentProfile.DESKTOP_CHROME) {
                com.vertex.providerengine.models.UserAgentProfile.ANDROID_CHROME
            } else {
                com.vertex.providerengine.models.UserAgentProfile.DESKTOP_CHROME
            }
            val altHeaders = effectiveHeaders().toMutableMap().apply {
                put("User-Agent", altProfile.headerValue)
                put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            }
            val altRes = requestManager.get(
                url = resolvedUrl,
                policy = policy,
                customHeaders = altHeaders,
                useCache = false
            )
            if (altRes.success && altRes.data != null) {
                res = altRes.copy(
                    warnings = (altRes.warnings + "Recovered automatically using alternate browser User-Agent.").distinct()
                )
            }
        }

        if (res.success && res.data != null) {
            recordRedirectedOriginIfApplicable(resolvedUrl, res.data.finalUrl)

            // Follow HTML <meta http-equiv="refresh"> or lightweight JS window.location redirects (max 2 hops)
            if (redirectDepth < 2 && res.data.mediaKind == ResponseMediaKind.HTML) {
                val htmlRedirectTarget = RequestManager.extractHtmlRedirectTarget(res.data.body, res.data.finalUrl)
                if (htmlRedirectTarget != null &&
                    !htmlRedirectTarget.equals(res.data.finalUrl, ignoreCase = true)
                ) {
                    val hopped = fetchWithWebViewFallback(
                        url = htmlRedirectTarget,
                        useCache = useCache,
                        redirectDepth = redirectDepth + 1
                    )
                    if (hopped.success && hopped.data != null) {
                        recordRedirectedOriginIfApplicable(resolvedUrl, hopped.data.finalUrl)
                        return hopped
                    }
                }
            }
        }

        val needsFallback = (
            (!res.success || res.data == null) &&
                (RequestManager.isRecoverableHttpBlock(res.error?.httpStatus) ||
                    res.error?.code == ErrorCode.TIMEOUT)
            ) || (
            res.success &&
                res.data?.mediaKind == ResponseMediaKind.HTML &&
                RequestManager.isLikelyChallengePage(res.data.body)
            )

        if (needsFallback && config.webViewMode != WebViewMode.DISABLED && spaRenderer != null) {
            val spaRes = spaRenderer.renderPage(
                url = resolvedUrl,
                policy = policy,
                userAgent = config.userAgentProfile.headerValue
            )
            if (spaRes != null && spaRes.renderedHtml.isNotBlank()) {
                val finalUrl = spaRes.finalUrl ?: resolvedUrl
                recordRedirectedOriginIfApplicable(resolvedUrl, finalUrl)
                requestManager.syncWebViewCookies(finalUrl, spaRes.cookieHeader)
                return ProviderResult.ok(
                    data = com.vertex.providerengine.network.HttpFetchResponse(
                        finalUrl = finalUrl,
                        statusCode = 200,
                        contentType = "text/html; charset=utf-8",
                        mediaKind = ResponseMediaKind.HTML,
                        body = spaRes.renderedHtml,
                        headers = emptyMap()
                    ),
                    source = finalUrl,
                    warnings = listOf("Recovered automatically via Chromium WebView fallback.")
                )
            }
        }

        return res
    }

    override suspend fun getCatalog(): ProviderResult<List<CatalogItem>> =
        loadCatalogInternal(forceRefresh = false)

    override suspend fun refreshCatalog(): ProviderResult<List<CatalogItem>> =
        loadCatalogInternal(forceRefresh = true)

    private suspend fun loadCatalogInternal(forceRefresh: Boolean): ProviderResult<List<CatalogItem>> {
        val report = config.lastReport
        val catalogs = mutableListOf<CatalogItem>()
        val warnings = mutableListOf<String>()

        val homeBase = CatalogItem(
            id = "all_items",
            title = "Home",
            category = "Home",
            filter = config.baseUrl,
            page = 1,
            sourceUrl = config.baseUrl,
            itemCount = report?.initialPosts?.size?.takeIf { it > 0 },
            group = "Overview",
            isHome = true
        )
        catalogs.add(homeBase)

        val savedNonHome = report?.catalogs.orEmpty().filterNot { isHomeCatalog(it) }
        if (!forceRefresh && savedNonHome.isNotEmpty()) {
            catalogs.addAll(savedNonHome)
        }

        // Fetch fresh categories live when forced or when saved discovery has no real category entries yet
        if (forceRefresh || savedNonHome.isEmpty()) {
            val (liveRes, recoveryWarnings) = fetchWith404Recovery(
                contentUrl = config.baseUrl,
                fallbackTitle = null,
                mode = RecoveryMode.CATEGORY,
                useCache = !forceRefresh
            )
            warnings.addAll(liveRes.warnings)
            warnings.addAll(recoveryWarnings)
            val fetch = liveRes.data
            if (liveRes.success && fetch != null) {
                when (fetch.mediaKind) {
                    ResponseMediaKind.M3U_PLAYLIST, ResponseMediaKind.HLS_MANIFEST -> {
                        val m3u = M3uPlaylistParser.parse(fetch.body, fetch.finalUrl)
                        catalogs.addAll(m3u.categories.map { it.copy(group = it.group ?: "Playlist") })
                    }
                    ResponseMediaKind.HTML -> {
                        var htmlResult = htmlDiscovery.analyze(
                            html = fetch.body,
                            baseUrl = fetch.finalUrl,
                            customRules = config.customRules,
                            enableDeepDomClustering = config.enableDeepDomClustering
                        )
                        var extractedCats = htmlResult.bundle.categoryCatalogs

                        // If static HTML yielded no categories on a JS-heavy site, render via WebView
                        if (extractedCats.isEmpty() &&
                            config.webViewMode != WebViewMode.DISABLED &&
                            spaRenderer != null
                        ) {
                            val spaRes = spaRenderer.renderPage(
                                url = fetch.finalUrl,
                                policy = buildSecurityPolicy(requireSameOrigin = false),
                                userAgent = config.userAgentProfile.headerValue
                            )
                            if (spaRes != null && spaRes.renderedHtml.isNotBlank()) {
                                requestManager.syncWebViewCookies(spaRes.finalUrl ?: fetch.finalUrl, spaRes.cookieHeader)
                                htmlResult = htmlDiscovery.analyze(
                                    html = spaRes.renderedHtml,
                                    baseUrl = spaRes.finalUrl ?: fetch.finalUrl,
                                    customRules = config.customRules,
                                    enableDeepDomClustering = config.enableDeepDomClustering
                                )
                                extractedCats = htmlResult.bundle.categoryCatalogs
                            }
                        }

                        catalogs.addAll(extractedCats)

                        // Probe WordPress REST categories if WordPress is detected
                        val isWordPress = htmlResult.bundle.frameworks.any { it.contains("WordPress", ignoreCase = true) } ||
                            config.discoveredEndpoints.any { it.kind == EndpointKind.WORDPRESS_REST_API }
                        if (isWordPress) {
                            val wpPostsUrl = config.discoveredEndpoints
                                .firstOrNull { it.kind == EndpointKind.WORDPRESS_REST_API }
                                ?.url
                            val wpCatsUrl = DomainNormalizer.resolveRelativeUrl(
                                config.baseUrl,
                                "/wp-json/wp/v2/categories?per_page=50&hide_empty=true"
                            )
                            if (wpCatsUrl != null) {
                                val wpRes = requestManager.get(
                                    url = wpCatsUrl,
                                    policy = buildSecurityPolicy(requireSameOrigin = false),
                                    customHeaders = effectiveHeaders(),
                                    useCache = !forceRefresh
                                )
                                if (wpRes.success && wpRes.data?.mediaKind == ResponseMediaKind.JSON) {
                                    catalogs.addAll(
                                        UniversalCategoryExtractor.parseWordPressCategoriesJson(
                                            rawJson = wpRes.data.body,
                                            baseUrl = config.baseUrl,
                                            postsApiBaseUrl = wpPostsUrl
                                        )
                                    )
                                }
                            }
                        }

                        // Also add inline section buckets discovered from homepage headings
                        val existingTitles = catalogs.map { it.title.lowercase(Locale.ROOT) }.toMutableSet()
                        htmlResult.bundle.extractedPosts
                            .filter { !it.category.isNullOrBlank() }
                            .groupBy { it.category!!.trim() }
                            .filter { (sec, items) -> sec.length in 2..36 && items.size >= 2 }
                            .forEach { (sectionName, sectionItems) ->
                                if (existingTitles.add(sectionName.lowercase(Locale.ROOT))) {
                                    val slug = sectionName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')
                                    catalogs.add(
                                        CatalogItem(
                                            id = "sec_${slug}_${sectionName.hashCode()}",
                                            title = sectionName,
                                            category = sectionName,
                                            filter = "${config.baseUrl}#section=$sectionName",
                                            page = 1,
                                            sourceUrl = config.baseUrl,
                                            itemCount = sectionItems.size,
                                            group = "Sections",
                                            isHome = false
                                        )
                                    )
                                }
                            }
                    }
                    else -> Unit
                }
            }
        }

        val deduped = catalogs.distinctBy { it.filter.trimEnd('/').lowercase(Locale.ROOT) }
        return ProviderResult.ok(data = deduped, source = config.baseUrl, warnings = warnings.distinct())
    }

    override suspend fun getPosts(filter: String, page: Int): ProviderResult<PaginatedPosts> =
        getPosts(filter = filter, page = page, forceRefresh = false)

    override suspend fun getPosts(filter: String, page: Int, forceRefresh: Boolean): ProviderResult<PaginatedPosts> {
        val rawFilter = filter.ifBlank { config.baseUrl }
        // Support M3U group filters (#group=Name) and inline section filters (#section=Name)
        val groupFilter = when {
            rawFilter.contains("#group=") -> rawFilter.substringAfter("#group=")
            rawFilter.contains("#section=") -> rawFilter.substringAfter("#section=")
            else -> null
        }
        val targetBase = rawFilter
            .substringBefore("#group=")
            .substringBefore("#section=")
            .ifBlank { config.baseUrl }

        val paginationInfo = config.lastReport?.paginationInfo ?: PaginationInfo()
        val normTargetKey = targetBase.trimEnd('/').lowercase(Locale.ROOT)
        if (page == 1 && forceRefresh) {
            filterNextPageMap.keys.removeIf { it.startsWith("$normTargetKey|") }
        }

        val targetUrl = if (page > 1) {
            filterNextPageMap["$normTargetKey|$page"]
                ?: PaginationParser.buildPageUrl(targetBase, page, paginationInfo)
        } else {
            targetBase
        }

        val (response, recoveryWarnings) = fetchWith404Recovery(
            contentUrl = targetUrl,
            fallbackTitle = if (page == 1) catalogTitleForFilter(targetBase) else null,
            mode = if (page > 1) RecoveryMode.PAGINATION else RecoveryMode.CATEGORY,
            useCache = !forceRefresh,
            paginationBaseUrl = targetBase,
            paginationPage = page,
            paginationInfo = paginationInfo
        )
        val warnings = (response.warnings + recoveryWarnings).distinct().toMutableList()

        if (!response.success || response.data == null) {
            // Graceful end-of-pagination: when page 2+ confirms 404 across all pagination patterns, end list cleanly
            val isNotFound = response.error?.httpStatus in setOf(404, 410) ||
                (response.error?.code == ErrorCode.HTTP_ERROR && response.error.message.contains("404"))
            if (page > 1 && isNotFound) {
                return ProviderResult.ok(
                    data = PaginatedPosts(
                        items = emptyList(),
                        currentPage = page,
                        nextPageUrl = null,
                        hasNextPage = false,
                        totalDiscovered = 0
                    ),
                    source = targetUrl,
                    warnings = (warnings + "Reached the last available page.").distinct()
                )
            }

            if (page == 1 &&
                targetBase.trimEnd('/').equals(config.baseUrl.trimEnd('/'), ignoreCase = true) &&
                !config.lastReport?.initialPosts.isNullOrEmpty()
            ) {
                val cachedPosts = filterByGroup(deduplicatePosts(config.lastReport.initialPosts), groupFilter)
                return ProviderResult.ok(
                    data = PaginatedPosts(
                        items = cachedPosts,
                        currentPage = 1,
                        nextPageUrl = paginationInfo.nextPageUrl,
                        hasNextPage = paginationInfo.supported,
                        totalDiscovered = cachedPosts.size
                    ),
                    source = targetUrl,
                    warnings = warnings + "Live refresh failed (${response.error?.message}); showing last discovered snapshot."
                )
            }
            return ProviderResult(
                success = false,
                data = null,
                error = response.error,
                source = targetUrl,
                warnings = warnings
            )
        }

        val fetch = response.data
        val existingPrimaryUrls = config.lastReport?.catalogs.orEmpty().map { it.filter }.toSet()
        var extracted = extractPostsFromResponse(
            body = fetch.body,
            url = fetch.finalUrl,
            kind = fetch.mediaKind,
            customRules = config.customRules,
            existingPrimaryUrls = existingPrimaryUrls
        )

        // If static fetch yielded 0 items (and 0 sub-categories) on an SPA and WebView fallback is enabled, render via sandboxed WebView
        if (extracted.items.isEmpty() &&
            extracted.subCategories.isEmpty() &&
            fetch.mediaKind == ResponseMediaKind.HTML &&
            config.webViewMode != WebViewMode.DISABLED &&
            spaRenderer != null
        ) {
            val spaRes = spaRenderer.renderPage(
                url = fetch.finalUrl,
                policy = buildSecurityPolicy(requireSameOrigin = false),
                userAgent = config.userAgentProfile.headerValue
            )
            if (spaRes != null && spaRes.renderedHtml.isNotBlank()) {
                val renderedUrl = spaRes.finalUrl ?: fetch.finalUrl
                requestManager.syncWebViewCookies(renderedUrl, spaRes.cookieHeader)
                extracted = extractPostsFromResponse(
                    body = spaRes.renderedHtml,
                    url = renderedUrl,
                    kind = ResponseMediaKind.HTML,
                    customRules = config.customRules,
                    existingPrimaryUrls = existingPrimaryUrls
                )
                if (extracted.items.isNotEmpty() || extracted.subCategories.isNotEmpty()) {
                    warnings.add("Category content rendered via Chromium WebView fallback.")
                }
            }
        }

        val merged = if (page == 1 &&
            targetBase.trimEnd('/').equals(config.baseUrl.trimEnd('/'), ignoreCase = true) &&
            extracted.items.isEmpty()
        ) {
            filterByGroup(deduplicatePosts(config.lastReport?.initialPosts.orEmpty()), groupFilter)
        } else {
            filterByGroup(deduplicatePosts(extracted.items), groupFilter)
        }

        // Record discovered nextPageUrl for this specific category/filter so page + 1 follows the exact cursor/path
        if (!extracted.nextPageUrl.isNullOrBlank() &&
            !extracted.nextPageUrl.trimEnd('/').equals(fetch.finalUrl.trimEnd('/'), ignoreCase = true)
        ) {
            filterNextPageMap["$normTargetKey|${page + 1}"] = extracted.nextPageUrl
        }

        // Only surface sub-categories when browsing a non-home category URL
        val isHomeTarget = targetBase.trimEnd('/').equals(config.baseUrl.trimEnd('/'), ignoreCase = true) && groupFilter == null
        val subCategories = if (isHomeTarget) emptyList() else extracted.subCategories

        return ProviderResult.ok(
            data = PaginatedPosts(
                items = merged,
                currentPage = page,
                nextPageUrl = extracted.nextPageUrl,
                hasNextPage = extracted.hasNextPage,
                totalDiscovered = merged.size,
                subCategories = subCategories
            ),
            source = fetch.finalUrl,
            warnings = warnings.distinct()
        )
    }

    private fun isHomeCatalog(item: CatalogItem): Boolean {
        if (item.isHome) return true
        val normFilter = item.filter.trimEnd('/').lowercase(Locale.ROOT)
        val normBase = config.baseUrl.trimEnd('/').lowercase(Locale.ROOT)
        return normFilter == normBase && !item.filter.contains("#")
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

        val candidateSearchUrls = mutableListOf<String>()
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
            candidateSearchUrls.add(pagedUrl)
        } else {
            // Probe common public streaming/CMS search routes when no <form> or OpenSearch was advertised
            val cleanBase = currentBaseUrl().trimEnd('/')
            val pageSuffix = if (page > 1) "&page=$page" else ""
            candidateSearchUrls.add("$cleanBase/?s=$encoded$pageSuffix")
            candidateSearchUrls.add("$cleanBase/search?q=$encoded$pageSuffix")
            candidateSearchUrls.add("$cleanBase/search/$encoded")
        }

        for (candidateUrl in candidateSearchUrls.distinct()) {
            val res = fetchWithWebViewFallback(url = candidateUrl, useCache = true)
            if (res.success && res.data != null) {
                var parsed = extractPostsFromResponse(res.data.body, res.data.finalUrl, res.data.mediaKind, config.customRules)
                if (parsed.items.isEmpty() &&
                    res.data.mediaKind == ResponseMediaKind.HTML &&
                    config.webViewMode != WebViewMode.DISABLED &&
                    spaRenderer != null
                ) {
                    val spaRes = spaRenderer.renderPage(
                        url = res.data.finalUrl,
                        policy = buildSecurityPolicy(requireSameOrigin = false),
                        userAgent = config.userAgentProfile.headerValue
                    )
                    if (spaRes != null && spaRes.renderedHtml.isNotBlank()) {
                        requestManager.syncWebViewCookies(spaRes.finalUrl ?: res.data.finalUrl, spaRes.cookieHeader)
                        parsed = extractPostsFromResponse(
                            body = spaRes.renderedHtml,
                            url = spaRes.finalUrl ?: res.data.finalUrl,
                            kind = ResponseMediaKind.HTML,
                            customRules = config.customRules
                        )
                    }
                }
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
                listOf("Searched discovered catalog items locally (no live search endpoint returned matches).")
            } else {
                emptyList()
            }
        )
    }

    override suspend fun getMetadata(contentUrl: String): ProviderResult<MediaMetadata> =
        getMetadata(contentUrl = contentUrl, fallbackTitle = null)

    override suspend fun getMetadata(contentUrl: String, fallbackTitle: String?): ProviderResult<MediaMetadata> {
        if (JsonLdParser.looksLikePlayableStream(contentUrl)) {
            return ProviderResult.ok(
                data = metadataExtractor.extractFromDirectStreamUrl(contentUrl).metadata,
                source = contentUrl
            )
        }

        val (res, recoveryWarnings) = fetchWith404Recovery(
            contentUrl = contentUrl,
            fallbackTitle = fallbackTitle
        )
        if (!res.success || res.data == null) {
            return ProviderResult(
                success = false,
                data = null,
                error = res.error,
                source = contentUrl,
                warnings = (res.warnings + recoveryWarnings).distinct()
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
                requestManager.syncWebViewCookies(spaRes.finalUrl ?: res.data.finalUrl, spaRes.cookieHeader)
                extracted = metadataExtractor.extractFromHtml(
                    spaRes.renderedHtml,
                    spaRes.finalUrl ?: res.data.finalUrl,
                    config.customRules
                )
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
            source = res.data.finalUrl,
            warnings = (res.warnings + recoveryWarnings).distinct()
        )
    }

    private enum class RecoveryMode {
        CONTENT,
        CATEGORY,
        PAGINATION,
        EPISODES
    }

    private fun catalogTitleForFilter(filterUrl: String): String? {
        val norm = filterUrl.trimEnd('/').lowercase(Locale.ROOT)
        return config.lastReport?.catalogs.orEmpty()
            .firstOrNull {
                !it.isHome && (
                    it.filter.substringBefore("#").trimEnd('/').lowercase(Locale.ROOT) == norm ||
                        it.sourceUrl?.trimEnd('/')?.lowercase(Locale.ROOT) == norm
                    )
            }
            ?.title
            ?.takeIf { it.length >= 2 }
    }

    private suspend fun fetchWith404Recovery(
        contentUrl: String,
        fallbackTitle: String?,
        mode: RecoveryMode = RecoveryMode.CONTENT,
        useCache: Boolean = true,
        paginationBaseUrl: String? = null,
        paginationPage: Int = 1,
        paginationInfo: PaginationInfo = PaginationInfo()
    ): Pair<ProviderResult<com.vertex.providerengine.network.HttpFetchResponse>, List<String>> {
        val resolvedOriginal = rewriteForActiveOrigin(contentUrl)
        val initial = fetchWithWebViewFallback(url = resolvedOriginal, useCache = useCache)
        if (initial.success && initial.data != null && !isSoft404Response(initial.data)) {
            return initial to emptyList()
        }

        val isNotFound = initial.error?.httpStatus in setOf(404, 410) ||
            (initial.error?.code == ErrorCode.HTTP_ERROR && initial.error.message.contains("404")) ||
            (initial.success && initial.data != null && isSoft404Response(initial.data))

        if (!isNotFound) {
            return initial to emptyList()
        }

        val attempted = hashSetOf(resolvedOriginal.lowercase(Locale.ROOT))
        val warnings = mutableListOf<String>()
        val policy = buildSecurityPolicy(requireSameOrigin = false)

        suspend fun tryCandidate(candidateUrl: String, reason: String): ProviderResult<com.vertex.providerengine.network.HttpFetchResponse>? {
            val normalizedCandidate = rewriteForActiveOrigin(candidateUrl)
            if (!attempted.add(normalizedCandidate.lowercase(Locale.ROOT))) return null
            val attempt = fetchWithWebViewFallback(url = normalizedCandidate, useCache = useCache)
            if (attempt.success && attempt.data != null && !isSoft404Response(attempt.data)) {
                warnings.add(reason)
                return attempt
            }
            return null
        }

        // Stage A0: Clean-header & alternate User-Agent retry on the exact URL (recovers WAF/CDN fake 404s)
        run {
            val altProfile = if (config.userAgentProfile == com.vertex.providerengine.models.UserAgentProfile.DESKTOP_CHROME) {
                com.vertex.providerengine.models.UserAgentProfile.ANDROID_CHROME
            } else {
                com.vertex.providerengine.models.UserAgentProfile.DESKTOP_CHROME
            }
            val cleanHeaders = linkedMapOf<String, String>().apply {
                put("User-Agent", altProfile.headerValue)
                put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                // Omit Referer to avoid strict CDN/WAF fake-404 hotlink/referer filters
            }
            val cleanAttempt = requestManager.get(
                url = resolvedOriginal,
                policy = policy,
                customHeaders = cleanHeaders,
                useCache = false
            )
            if (cleanAttempt.success && cleanAttempt.data != null && !isSoft404Response(cleanAttempt.data)) {
                recordRedirectedOriginIfApplicable(resolvedOriginal, cleanAttempt.data.finalUrl)
                warnings.add("Recovered from HTTP 404 using clean browser headers and alternate User-Agent.")
                return cleanAttempt to warnings
            }
        }

        // Stage A: Fast path & host normalization (trailing-slash, .html/.htm, %25, lowercase path, www/apex)
        val stageACandidates = buildList {
            toggleTrailingSlashUrl(resolvedOriginal)?.let { add(it to "Recovered URL via trailing-slash normalization.") }
            toggleHtmlExtensionUrl(resolvedOriginal)?.let { add(it to "Recovered URL via .html extension normalization.") }
            if (resolvedOriginal.contains("%25")) {
                add(resolvedOriginal.replace("%25", "%") to "Recovered URL by repairing double-encoded characters.")
            }
            lowercasePathUrl(resolvedOriginal)?.let { add(it to "Recovered URL via lowercase path normalization.") }
            toggleWwwHostUrl(resolvedOriginal)?.let { add(it to "Recovered URL via www/apex host normalization.") }
        }
        for ((candidate, reason) in stageACandidates) {
            tryCandidate(candidate, reason)?.let { return it to warnings }
        }

        // Stage B (PAGINATION): Probe alternate pagination URL schemes (?page=N, ?p=N, ?paged=N, /page/N, /N/)
        if (mode == RecoveryMode.PAGINATION && paginationPage > 1 && !paginationBaseUrl.isNullOrBlank()) {
            val pageCandidates = PaginationParser
                .buildFallbackPageUrls(paginationBaseUrl, paginationPage, paginationInfo)
                .take(MAX_404_PAGINATION_PROBES)
            for (candidate in pageCandidates) {
                tryCandidate(
                    candidate,
                    "Recovered page $paginationPage via alternate pagination URL pattern."
                )?.let { return it to warnings }
            }
            // Pagination past the last page should NOT search for random posts — return so caller ends pagination cleanly
            return initial to warnings
        }

        val slug = extractUrlSlugSegment(resolvedOriginal)
        val queryTitle = fallbackTitle?.trim()?.takeIf { it.length >= 2 }
            ?: humanizeSlug(slug)
        val normQueryTitle = normalizeComparisonTitle(queryTitle)
        val origin = extractOriginOrNull(resolvedOriginal) ?: extractOriginOrNull(currentBaseUrl())
        val pathSegments = extractPathSegments(resolvedOriginal)

        // Stage B (CATEGORY): Check discovered catalog index + observed/common category route prefixes
        if (mode == RecoveryMode.CATEGORY) {
            if (normQueryTitle.length >= 2) {
                val cachedCatalog = config.lastReport?.catalogs.orEmpty()
                    .firstOrNull { cat ->
                        !cat.isHome &&
                            (normalizeComparisonTitle(cat.title) == normQueryTitle ||
                                extractUrlSlugSegment(cat.sourceUrl ?: cat.filter).equals(slug, ignoreCase = true)) &&
                            !(cat.sourceUrl ?: cat.filter).substringBefore("#").trimEnd('/')
                                .equals(resolvedOriginal.trimEnd('/'), ignoreCase = true)
                    }
                val catUrl = cachedCatalog?.sourceUrl ?: cachedCatalog?.filter?.substringBefore("#")
                if (!catUrl.isNullOrBlank()) {
                    tryCandidate(catUrl, "Recovered category URL from discovered catalog index.")
                        ?.let { return it to warnings }
                }
            }

            if (origin != null && slug.length >= 2 && pathSegments.size <= 2) {
                val observedCatPrefixes = config.lastReport?.catalogs.orEmpty()
                    .mapNotNull { cat ->
                        val segs = extractPathSegments(cat.sourceUrl ?: cat.filter)
                        if (segs.size >= 2) "/${segs.first().lowercase(Locale.ROOT)}" else null
                    }
                    .distinct()
                val commonCatPrefixes = listOf(
                    "/cat", "/category", "/categories", "/genre", "/genres",
                    "/tag", "/channel", "/collection", "/movies", "/series"
                )
                val catPrefixCandidates = (observedCatPrefixes + commonCatPrefixes)
                    .distinct()
                    .filterNot { prefix ->
                        pathSegments.size == 2 && "/${pathSegments.first().lowercase(Locale.ROOT)}" == prefix
                    }
                    .take(MAX_404_PREFIX_PROBES)

                for (prefix in catPrefixCandidates) {
                    val candidateUrl = "$origin$prefix/$slug"
                    tryCandidate(candidateUrl, "Recovered category route prefix ($prefix/) automatically after HTTP 404.")
                        ?.let { return it to warnings }
                }
            }
        }

        // Stage B (CONTENT / EPISODES): Cached post index + observed & common media route prefixes
        if (mode == RecoveryMode.CONTENT || mode == RecoveryMode.EPISODES) {
            // B1: Check if any cached initial post has the same title or slug with a different working URL
            if (normQueryTitle.length >= 2 || slug.length >= 3) {
                val cachedMatch = config.lastReport?.initialPosts.orEmpty()
                    .firstOrNull { post ->
                        val sameTitle = normQueryTitle.length >= 2 && normalizeComparisonTitle(post.title) == normQueryTitle
                        val sameSlug = slug.length >= 3 && extractUrlSlugSegment(post.contentUrl).equals(slug, ignoreCase = true)
                        (sameTitle || sameSlug) &&
                            !post.contentUrl.trimEnd('/').equals(resolvedOriginal.trimEnd('/'), ignoreCase = true)
                    }
                if (cachedMatch != null) {
                    tryCandidate(cachedMatch.contentUrl, "Recovered URL from provider catalog index.")
                        ?.let { return it to warnings }
                }
            }

            // B2: Probe site-observed route prefixes first, then common media/episode route prefixes
            if (origin != null && slug.length >= 2 && pathSegments.size <= 2) {
                val observedPosts = config.lastReport?.initialPosts.orEmpty()
                val observedUsesHtml = observedPosts.any {
                    it.contentUrl.substringBefore('?').endsWith(".html", ignoreCase = true)
                }
                val observedPrefixes = observedPosts
                    .mapNotNull { post ->
                        val segs = extractPathSegments(post.contentUrl)
                        if (segs.size >= 2) "/${segs.first().lowercase(Locale.ROOT)}" else null
                    }
                    .distinct()
                val commonPrefixes = if (mode == RecoveryMode.EPISODES) {
                    listOf(
                        "/series", "/show", "/tv", "/season", "/episodes",
                        "/episode", "/watch", "/anime", "/movie", "/title"
                    )
                } else {
                    listOf(
                        "/movie", "/movies", "/watch", "/video", "/videos",
                        "/film", "/series", "/show", "/tv", "/title"
                    )
                }
                val prefixCandidates = (observedPrefixes + commonPrefixes)
                    .distinct()
                    .filterNot { prefix ->
                        pathSegments.size == 2 && "/${pathSegments.first().lowercase(Locale.ROOT)}" == prefix
                    }
                    .take(MAX_404_PREFIX_PROBES)

                val suffix = if (resolvedOriginal.substringBefore('?').endsWith(".html", ignoreCase = true) || observedUsesHtml) {
                    ".html"
                } else {
                    ""
                }

                for (prefix in prefixCandidates) {
                    val candidateUrl = "$origin$prefix/$slug$suffix"
                    tryCandidate(candidateUrl, "Recovered route prefix ($prefix/) automatically after HTTP 404.")
                        ?.let { return it to warnings }
                    if (suffix.isNotEmpty()) {
                        tryCandidate("$origin$prefix/$slug", "Recovered route prefix ($prefix/) automatically after HTTP 404.")
                            ?.let { return it to warnings }
                    }
                }
            }
        }

        // Stage C: Live Provider Search Auto-Healing
        if (queryTitle.length >= 2) {
            val searchRes = search(queryTitle, page = 1)
            val searchItems = searchRes.data?.items.orEmpty()
            val filteredItems = if (mode == RecoveryMode.CATEGORY) {
                searchItems
            } else {
                searchItems.filter { !it.isCategoryCard }
            }
            val rankedMatches = filteredItems
                .map { it to titleMatchScore(queryTitle, it.title) }
                .filter { (_, score) -> score >= 0.55 }
                .sortedByDescending { (_, score) -> score }
                .take(2)

            for ((matchedPost, _) in rankedMatches) {
                tryCandidate(matchedPost.contentUrl, "Recovered working page automatically via provider search.")
                    ?.let { return it to warnings }
            }
        }

        // Stage D: WebView SPA client-router / anti-bot fake-404 recovery
        if (config.webViewMode != WebViewMode.DISABLED && spaRenderer != null) {
            val spaRes = spaRenderer.renderPage(
                url = resolvedOriginal,
                policy = policy,
                userAgent = config.userAgentProfile.headerValue
            )
            if (spaRes != null &&
                (spaRes.renderedHtml.isNotBlank() ||
                    spaRes.observedMediaRequests.isNotEmpty() ||
                    spaRes.observedManifestUrls.isNotEmpty()) &&
                (spaRes.renderedHtml.isBlank() || !isSoft404HtmlBody(spaRes.renderedHtml))
            ) {
                val finalUrl = spaRes.finalUrl ?: resolvedOriginal
                val hasValidRenderedContent = when (mode) {
                    RecoveryMode.CATEGORY -> {
                        val extracted = extractPostsFromResponse(
                            body = spaRes.renderedHtml,
                            url = finalUrl,
                            kind = ResponseMediaKind.HTML,
                            customRules = config.customRules
                        )
                        extracted.items.isNotEmpty() || extracted.subCategories.isNotEmpty()
                    }
                    else -> {
                        spaRes.observedMediaRequests.isNotEmpty() ||
                            spaRes.observedManifestUrls.isNotEmpty() ||
                            metadataExtractor.extractFromHtml(
                                spaRes.renderedHtml,
                                finalUrl,
                                config.customRules
                            ) != null
                    }
                }
                if (hasValidRenderedContent) {
                    recordRedirectedOriginIfApplicable(resolvedOriginal, finalUrl)
                    requestManager.syncWebViewCookies(finalUrl, spaRes.cookieHeader)
                    warnings.add("Recovered SPA route via Chromium WebView fallback after HTTP 404.")
                    return ProviderResult.ok(
                        data = com.vertex.providerengine.network.HttpFetchResponse(
                            finalUrl = finalUrl,
                            statusCode = 200,
                            contentType = "text/html; charset=utf-8",
                            mediaKind = ResponseMediaKind.HTML,
                            body = spaRes.renderedHtml,
                            headers = emptyMap()
                        ),
                        source = finalUrl,
                        warnings = warnings
                    ) to warnings
                }
            }
        }

        return initial to warnings
    }

    private fun extractPathSegments(url: String): List<String> {
        val path = try {
            java.net.URI(url).rawPath.orEmpty()
        } catch (_: Exception) {
            url.substringBefore('?').substringBefore('#')
                .substringAfter("://", "")
                .substringAfter('/', "")
        }
        return path.trim('/').split('/').filter { it.isNotEmpty() }
    }

    private fun extractUrlSlugSegment(url: String): String {
        val last = extractPathSegments(url).lastOrNull().orEmpty()
        return last
            .substringBeforeLast(".html")
            .substringBeforeLast(".htm")
            .trim()
    }

    private fun humanizeSlug(slug: String): String {
        if (slug.isBlank()) return ""
        val decoded = try {
            java.net.URLDecoder.decode(slug, Charsets.UTF_8.name())
        } catch (_: Exception) {
            slug
        }
        return decoded
            .replace(Regex("[-_+.]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun normalizeComparisonTitle(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    private fun titleMatchScore(query: String, candidateTitle: String): Double {
        val normQ = normalizeComparisonTitle(query)
        val normC = normalizeComparisonTitle(candidateTitle)
        if (normQ.isEmpty() || normC.isEmpty()) return 0.0
        if (normQ == normC) return 1.0
        if (normC.contains(normQ) || normQ.contains(normC)) return 0.85
        val qTokens = normQ.split(' ').filter { it.length >= 2 }.toSet()
        val cTokens = normC.split(' ').filter { it.length >= 2 }.toSet()
        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0.0
        val overlap = qTokens.intersect(cTokens).size
        return overlap.toDouble() / qTokens.size.coerceAtLeast(1).toDouble()
    }

    private fun isSoft404Response(response: com.vertex.providerengine.network.HttpFetchResponse): Boolean {
        if (response.mediaKind != ResponseMediaKind.HTML) return false
        return isSoft404HtmlBody(response.body)
    }

    override suspend fun getEpisodes(seasonUrl: String): ProviderResult<List<Episode>> {
        val (res, recoveryWarnings) = fetchWith404Recovery(
            contentUrl = seasonUrl,
            fallbackTitle = null,
            mode = RecoveryMode.EPISODES,
            useCache = true
        )
        if (!res.success || res.data == null) {
            return ProviderResult(
                success = false,
                data = null,
                error = res.error,
                source = seasonUrl,
                warnings = (res.warnings + recoveryWarnings).distinct()
            )
        }

        var extracted = metadataExtractor.extractFromResponse(res.data, config.customRules)
        var episodes = extracted?.episodes
            ?.distinctBy { it.episodeUrl }
            ?.sortedWith(compareBy<Episode>({ it.seasonNumber ?: Int.MAX_VALUE }, { it.episodeNumber ?: Int.MAX_VALUE }))
            .orEmpty()

        // If static HTML had 0 episodes on a JS-rendered series page, retry via WebView
        if (episodes.isEmpty() &&
            res.data.mediaKind == ResponseMediaKind.HTML &&
            config.webViewMode != WebViewMode.DISABLED &&
            spaRenderer != null
        ) {
            val spaRes = spaRenderer.renderPage(
                url = res.data.finalUrl,
                policy = buildSecurityPolicy(requireSameOrigin = false),
                userAgent = config.userAgentProfile.headerValue
            )
            if (spaRes != null && spaRes.renderedHtml.isNotBlank()) {
                requestManager.syncWebViewCookies(spaRes.finalUrl ?: res.data.finalUrl, spaRes.cookieHeader)
                extracted = metadataExtractor.extractFromHtml(
                    spaRes.renderedHtml,
                    spaRes.finalUrl ?: res.data.finalUrl,
                    config.customRules
                )
                episodes = extracted?.episodes
                    ?.distinctBy { it.episodeUrl }
                    ?.sortedWith(compareBy<Episode>({ it.seasonNumber ?: Int.MAX_VALUE }, { it.episodeNumber ?: Int.MAX_VALUE }))
                    .orEmpty()
            }
        }

        val combinedWarnings = buildList {
            addAll(res.warnings)
            addAll(recoveryWarnings)
            if (episodes.isEmpty()) {
                add("No public episodic list was detected on this page.")
            }
        }.distinct()

        return ProviderResult.ok(
            data = episodes,
            source = res.data.finalUrl,
            warnings = combinedWarnings
        )
    }

    override suspend fun getStreams(contentUrl: String): ProviderResult<List<MediaStream>> =
        getStreams(contentUrl = contentUrl, fallbackTitle = null)

    override suspend fun getStreams(contentUrl: String, fallbackTitle: String?): ProviderResult<List<MediaStream>> {
        val resolver = com.vertex.providerengine.discovery.UniversalStreamResolver(
            requestManager = requestManager,
            metadataExtractor = metadataExtractor,
            spaRenderer = spaRenderer
        )
        val rewrittenOriginal = rewriteForActiveOrigin(contentUrl)
        val initialResult = resolver.resolveStreams(
            contentUrl = rewrittenOriginal,
            config = config.copy(baseUrl = currentBaseUrl()),
            policy = buildSecurityPolicy(requireSameOrigin = false),
            baseHeaders = effectiveHeaders()
        )
        val is404Failure = !initialResult.success && (
            initialResult.error?.httpStatus in setOf(404, 410) ||
                initialResult.error?.message?.contains("404") == true
            )
        if (!is404Failure) {
            return initialResult
        }

        // Auto-heal 404 stream page URL via the full multi-stage recovery pipeline (including fallbackTitle live search)
        val (recovered, warnings) = fetchWith404Recovery(
            contentUrl = contentUrl,
            fallbackTitle = fallbackTitle,
            mode = RecoveryMode.CONTENT,
            useCache = true
        )
        val recoveredData = recovered.data
        if (recovered.success && recoveredData != null) {
            val recoveredUrl = recoveredData.finalUrl
            if (!recoveredUrl.equals(rewrittenOriginal, ignoreCase = true)) {
                val retried = resolver.resolveStreams(
                    contentUrl = recoveredUrl,
                    config = config.copy(baseUrl = currentBaseUrl()),
                    policy = buildSecurityPolicy(requireSameOrigin = false),
                    baseHeaders = effectiveHeaders()
                )
                return retried.copy(warnings = (retried.warnings + warnings).distinct())
            } else {
                val bundle = metadataExtractor.extractFromResponse(recoveredData, config.customRules)
                val extractedStreams = if (bundle != null && bundle.streams.isNotEmpty()) {
                    bundle.streams
                } else {
                    val doc = org.jsoup.Jsoup.parse(recoveredData.body, recoveredUrl)
                    val deep = com.vertex.providerengine.parser.DeepStreamExtractor.extractFromHtmlAndScripts(
                        document = doc,
                        rawHtml = recoveredData.body,
                        baseUrl = recoveredUrl,
                        userAgent = config.userAgentProfile.headerValue,
                        customRules = config.customRules
                    )
                    deep.streams
                }
                if (extractedStreams.isNotEmpty()) {
                    return ProviderResult.ok(
                        data = extractedStreams,
                        source = recoveredUrl,
                        warnings = warnings.distinct()
                    )
                }
            }
        }
        return initialResult.copy(warnings = (initialResult.warnings + warnings).distinct())
    }

    fun extractPostsFromResponse(
        body: String,
        url: String,
        kind: ResponseMediaKind,
        customRules: CustomSelectorRules = config.customRules,
        existingPrimaryUrls: Set<String> = emptySet()
    ): PaginatedPosts {
        return when (kind) {
            ResponseMediaKind.M3U_PLAYLIST, ResponseMediaKind.HLS_MANIFEST -> {
                val m3u = M3uPlaylistParser.parse(body, url)
                PaginatedPosts(
                    items = deduplicatePosts(m3u.posts),
                    nextPageUrl = null,
                    hasNextPage = false,
                    subCategories = m3u.categories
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
                val subCats = UniversalCategoryExtractor.extractSubCategories(
                    document = htmlResult.bundle.document,
                    rawHtml = body,
                    currentUrl = url,
                    parentBaseUrl = config.baseUrl,
                    existingPrimaryUrls = existingPrimaryUrls
                )
                PaginatedPosts(
                    items = deduplicatePosts(htmlResult.bundle.extractedPosts),
                    nextPageUrl = htmlResult.pagination.nextPageUrl,
                    hasNextPage = htmlResult.pagination.supported,
                    subCategories = subCats
                )
            }
        }
    }

    private fun filterByGroup(posts: List<MediaPost>, groupFilter: String?): List<MediaPost> {
        if (groupFilter.isNullOrBlank()) return posts
        return posts.filter {
            it.category.equals(groupFilter, ignoreCase = true) ||
                it.genres.any { g -> g.equals(groupFilter, ignoreCase = true) }
        }
    }

    companion object {
        private const val MAX_404_PREFIX_PROBES = 12
        private const val MAX_404_PAGINATION_PROBES = 7

        fun isSoft404HtmlBody(html: String): Boolean {
            if (html.isBlank()) return true
            val headLower = html.take(6000).lowercase(Locale.ROOT)
            val titleMatch = Regex("<title[^>]*>([^<]{1,140})</title>", RegexOption.IGNORE_CASE).find(headLower)
            val titleText = titleMatch?.groupValues?.get(1)?.trim().orEmpty()
            if (titleText.contains("404") ||
                titleText.contains("page not found") ||
                titleText.contains("not found") ||
                titleText.contains("doesn't exist") ||
                titleText.contains("does not exist")
            ) {
                // Confirm across the full document (up to 120 KB) that there is no real movie/video metadata
                val bodySampleLower = html.take(120_000).lowercase(Locale.ROOT)
                val hasMediaSignal = bodySampleLower.contains("application/ld+json") ||
                    bodySampleLower.contains("og:video") ||
                    bodySampleLower.contains("<video") ||
                    bodySampleLower.contains(".m3u8") ||
                    bodySampleLower.contains("<iframe")
                return !hasMediaSignal
            }
            return false
        }

        fun toggleTrailingSlashUrl(url: String): String? {
            val basePart = url.substringBefore('?').substringBefore('#')
            val suffix = url.substring(basePart.length)
            val origin = try {
                DomainNormalizer.normalize(basePart).baseOrigin
            } catch (_: Exception) {
                return null
            }
            if (basePart.length <= origin.length + 1) return null
            val toggled = if (basePart.endsWith("/")) basePart.trimEnd('/') else "$basePart/"
            return toggled + suffix
        }

        fun toggleHtmlExtensionUrl(url: String): String? {
            val basePart = url.substringBefore('?').substringBefore('#')
            val suffix = url.substring(basePart.length)
            val origin = try {
                DomainNormalizer.normalize(basePart).baseOrigin
            } catch (_: Exception) {
                return null
            }
            if (basePart.length <= origin.length + 1) return null
            val trimmed = basePart.trimEnd('/')
            val lastSeg = trimmed.substringAfterLast('/')
            if (lastSeg.isEmpty()) return null
            return when {
                trimmed.endsWith(".html", ignoreCase = true) -> trimmed.dropLast(5) + suffix
                trimmed.endsWith(".htm", ignoreCase = true) -> trimmed.dropLast(4) + suffix
                !lastSeg.contains('.') -> "$trimmed.html$suffix"
                else -> null
            }
        }

        fun lowercasePathUrl(url: String): String? {
            return try {
                val uri = java.net.URI(url)
                val rawPath = uri.rawPath.orEmpty()
                val lowerPath = rawPath.lowercase(Locale.ROOT)
                if (rawPath == lowerPath || rawPath.isEmpty()) return null
                val query = uri.rawQuery?.let { "?$it" }.orEmpty()
                val port = if (uri.port != -1) ":${uri.port}" else ""
                "${uri.scheme}://${uri.host}$port$lowerPath$query"
            } catch (_: Exception) {
                null
            }
        }

        fun toggleWwwHostUrl(url: String): String? {
            return try {
                val uri = java.net.URI(url)
                val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
                val host = uri.host?.lowercase(Locale.ROOT) ?: return null
                // Never toggle www. on localhost, IPv4, or IPv6 hosts
                if (host == "localhost" ||
                    host.contains(':') ||
                    Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$").matches(host) ||
                    !host.contains('.')
                ) {
                    return null
                }
                val newHost = if (host.startsWith("www.")) {
                    host.removePrefix("www.")
                } else {
                    "www.$host"
                }
                val port = if (uri.port != -1) ":${uri.port}" else ""
                val rawPath = uri.rawPath.orEmpty()
                val rawQuery = uri.rawQuery?.let { "?$it" }.orEmpty()
                "$scheme://$newHost$port$rawPath$rawQuery"
            } catch (_: Exception) {
                null
            }
        }

        fun deduplicatePosts(posts: List<MediaPost>): List<MediaPost> {
            val byUrl = LinkedHashMap<String, MediaPost>()
            val seenTitleYear = hashSetOf<String>()
            for (post in posts) {
                val normUrl = post.contentUrl.substringBefore('#').trimEnd('/').lowercase(Locale.ROOT)
                val existing = byUrl[normUrl]
                if (existing != null) {
                    // Merge richer metadata if the same URL appears twice (e.g. text link + poster card)
                    byUrl[normUrl] = existing.copy(
                        title = if (existing.title.length >= post.title.length) existing.title else post.title,
                        description = existing.description ?: post.description,
                        imageUrl = existing.imageUrl ?: post.imageUrl,
                        releaseYear = existing.releaseYear ?: post.releaseYear,
                        rating = existing.rating ?: post.rating,
                        category = existing.category ?: post.category,
                        genres = if (existing.genres.isNotEmpty()) existing.genres else post.genres
                    )
                    continue
                }
                val normTitle = post.title.trim().lowercase(Locale.ROOT)
                if (normTitle.isNotEmpty() && post.releaseYear != null) {
                    val key = "$normTitle|${post.releaseYear}|${post.isCategoryCard}"
                    if (!seenTitleYear.add(key)) continue
                }
                byUrl[normUrl] = post
            }
            return byUrl.values.toList()
        }
    }
}
