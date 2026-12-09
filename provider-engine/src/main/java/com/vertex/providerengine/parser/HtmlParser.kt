package com.vertex.providerengine.parser

import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.DiscoveredEndpoint
import com.vertex.providerengine.models.EndpointKind
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.SubtitleTrack
import com.vertex.providerengine.network.DomainNormalizer
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.Locale

data class HtmlParseBundle(
    val document: Document,
    val openGraph: OpenGraphData,
    val jsonLd: JsonLdExtraction,
    val hydration: HydrationExtractionResult,
    val domClusters: DomClusterExtractionResult,
    val frameworks: List<String>,
    val alternateFeeds: List<DiscoveredEndpoint>,
    val searchEndpoints: List<DiscoveredEndpoint>,
    val openSearchXmlUrls: List<String>,
    val jsonApiHints: List<String>,
    val categoryCatalogs: List<CatalogItem>,
    val extractedPosts: List<MediaPost>,
    val extractedStreams: List<MediaStream>,
    val embedCandidates: List<EmbedCandidate> = emptyList(),
    val extensionlessStreamCandidates: List<String> = emptyList(),
    val looksLikeUnrenderedSpaShell: Boolean,
    val effectiveBaseUrl: String = ""
)

object HtmlParser {

    fun resolveDocumentBaseUrl(document: Document, fallbackBaseUrl: String): String {
        val rawBaseHref = document.selectFirst("base[href]")?.attr("href")?.trim()
        if (!rawBaseHref.isNullOrBlank()) {
            val resolved = DomainNormalizer.resolveRelativeUrl(fallbackBaseUrl, rawBaseHref)
            if (resolved != null) {
                document.setBaseUri(resolved)
                return resolved
            }
        }
        return fallbackBaseUrl
    }

    fun parse(
        html: String,
        baseUrl: String,
        customRules: CustomSelectorRules = CustomSelectorRules(),
        enableDeepDomClustering: Boolean = true
    ): HtmlParseBundle {
        val document = Jsoup.parse(html, baseUrl)
        val effectiveBase = resolveDocumentBaseUrl(document, baseUrl)
        val openGraph = OpenGraphParser.parse(document, effectiveBase)
        val jsonLd = JsonLdParser.parse(document, effectiveBase)
        val hydration = HydrationStateExtractor.extract(document, effectiveBase, customRules)
        val domClusters = UniversalDomExtractor.extract(
            document = document,
            baseUrl = effectiveBase,
            customRules = customRules,
            enableDeepClustering = enableDeepDomClustering
        )
        val frameworks = detectFrameworks(document, html, hydration)
        val feeds = discoverAlternateFeeds(document, effectiveBase)
        val (searchEndpoints, openSearchUrls) = discoverSearchEndpoints(document, effectiveBase, jsonLd.searchUrlTemplate)
        val jsonApiHints = discoverPublicJsonHints(document, html, effectiveBase)
        val catalogs = UniversalCategoryExtractor.extractFromDocument(document, html, effectiveBase)
        val deepResult = DeepStreamExtractor.extractFromHtmlAndScripts(
            document = document,
            rawHtml = html,
            baseUrl = effectiveBase,
            customRules = customRules
        )
        val ogExtras = extractOpenGraphVideoOrEmbed(openGraph, effectiveBase, deepResult.subtitles)
        val htmlStreams = (deepResult.streams + ogExtras.first).distinctBy { it.url }
        val allEmbeds = (deepResult.embedCandidates + ogExtras.second).distinctBy { it.url }

        val rawMergedPosts = reconcileAndMergePosts(
            document = document,
            baseUrl = effectiveBase,
            domPosts = domClusters.posts,
            jsonLdPosts = jsonLd.posts,
            hydrationPosts = hydration.posts,
            preferDomFirst = customRules.hasCssRules && domClusters.posts.isNotEmpty()
        )
        val mergedPosts = UniversalCategoryExtractor.enrichPostsWithSectionHeadings(
            document = document,
            baseUrl = effectiveBase,
            posts = rawMergedPosts
        ).map { post ->
            if (!post.isCategory && UniversalCategoryExtractor.looksLikeCategoryUrl(post.contentUrl, post.title)) {
                post.copy(isCategory = true, contentType = com.vertex.providerengine.models.ContentType.CATEGORY)
            } else {
                post
            }
        }

        val mergedStreams = DeepStreamExtractor.rankStreams(jsonLd.streams + hydration.streams + htmlStreams)

        val looksLikeSpaShell = detectUnrenderedSpaShell(document, mergedPosts)

        return HtmlParseBundle(
            document = document,
            openGraph = openGraph,
            jsonLd = jsonLd,
            hydration = hydration,
            domClusters = domClusters,
            frameworks = frameworks,
            alternateFeeds = feeds,
            searchEndpoints = searchEndpoints,
            openSearchXmlUrls = openSearchUrls,
            jsonApiHints = jsonApiHints,
            categoryCatalogs = catalogs,
            extractedPosts = mergedPosts,
            extractedStreams = mergedStreams,
            embedCandidates = allEmbeds,
            extensionlessStreamCandidates = deepResult.extensionlessCandidates,
            looksLikeUnrenderedSpaShell = looksLikeSpaShell,
            effectiveBaseUrl = effectiveBase
        )
    }

    fun detectFrameworks(
        document: Document,
        rawHtml: String,
        hydration: HydrationExtractionResult
    ): List<String> {
        val detected = linkedSetOf<String>()
        if (document.selectFirst("script#__NEXT_DATA__") != null || rawHtml.contains("/_next/static/")) {
            detected.add("Next.js")
        }
        if (rawHtml.contains("__NUXT__") || rawHtml.contains("/_nuxt/")) {
            detected.add("Nuxt.js")
        }
        if (rawHtml.contains("__REMIX_CONTEXT__")) {
            detected.add("Remix")
        }
        if (document.selectFirst("meta[name=generator][content~=(?i)WordPress]") != null || rawHtml.contains("/wp-content/") || rawHtml.contains("/wp-json/")) {
            detected.add("WordPress")
        }
        if (document.selectFirst("div#root, div#app, [data-reactroot], app-root") != null) {
            detected.add("SPA Runtime")
        }
        if (document.selectFirst("meta[name=generator][content~=(?i)Gatsby]") != null) {
            detected.add("Gatsby")
        }
        if (document.select("script[type=application/ld+json]").isNotEmpty()) {
            detected.add("Schema.org JSON-LD")
        }
        if (document.select("meta[property^=og:]").isNotEmpty()) {
            detected.add("Open Graph")
        }
        detected.addAll(hydration.detectedStateKeys)
        return detected.toList()
    }

    private fun detectUnrenderedSpaShell(document: Document, extractedPosts: List<MediaPost>): Boolean {
        if (extractedPosts.size >= 3) return false
        val hasSpaMountNode = document.selectFirst("div#root, div#app, div#__next, div#__nuxt, app-root") != null
        val scriptCount = document.select("script[src]").size
        val bodyTextLength = document.body().text().trim().length
        return (hasSpaMountNode && extractedPosts.isEmpty()) || (scriptCount >= 3 && bodyTextLength < 250 && extractedPosts.isEmpty())
    }

    private fun discoverAlternateFeeds(document: Document, baseUrl: String): List<DiscoveredEndpoint> {
        val endpoints = mutableListOf<DiscoveredEndpoint>()
        document.select("link[rel~=alternate][href]").forEach { link ->
            val type = link.attr("type").lowercase(Locale.ROOT)
            val href = link.attr("href").trim()
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, href) ?: return@forEach
            when {
                type.contains("rss") || href.endsWith(".rss") -> endpoints.add(
                    DiscoveredEndpoint(
                        url = resolved,
                        kind = EndpointKind.RSS_FEED,
                        label = link.attr("title").ifBlank { "RSS Feed" },
                        contentType = type.ifBlank { "application/rss+xml" }
                    )
                )
                type.contains("atom") || href.endsWith(".atom") -> endpoints.add(
                    DiscoveredEndpoint(
                        url = resolved,
                        kind = EndpointKind.ATOM_FEED,
                        label = link.attr("title").ifBlank { "Atom Feed" },
                        contentType = type.ifBlank { "application/atom+xml" }
                    )
                )
                type.contains("json") -> endpoints.add(
                    DiscoveredEndpoint(
                        url = resolved,
                        kind = EndpointKind.JSON_API,
                        label = link.attr("title").ifBlank { "Alternate JSON Feed" },
                        contentType = type
                    )
                )
            }
        }
        return endpoints.distinctBy { it.url }
    }

    private fun discoverSearchEndpoints(
        document: Document,
        baseUrl: String,
        jsonLdTemplate: String?
    ): Pair<List<DiscoveredEndpoint>, List<String>> {
        val result = mutableListOf<DiscoveredEndpoint>()
        val openSearchUrls = mutableListOf<String>()

        if (!jsonLdTemplate.isNullOrBlank()) {
            result.add(
                DiscoveredEndpoint(
                    url = jsonLdTemplate,
                    kind = EndpointKind.SEARCH_FORM,
                    label = "Schema.org SearchAction",
                    validated = true
                )
            )
        }

        // OpenSearch XML discovery (<link rel="search" type="application/opensearchdescription+xml">)
        document.select("link[rel=search][type*=opensearchdescription][href]").forEach { link ->
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, link.attr("href")) ?: return@forEach
            openSearchUrls.add(resolved)
        }

        document.select("form").forEach { form ->
            val method = form.attr("method").ifBlank { "GET" }.uppercase(Locale.ROOT)
            if (method != "GET") return@forEach
            val searchInput = form.selectFirst("input[type=search], input[name~=(?i)^(q|query|search|s|keyword|term)$]")
                ?: return@forEach
            val paramName = searchInput.attr("name").ifBlank { "q" }
            val action = form.attr("action").ifBlank { baseUrl }
            val resolvedAction = DomainNormalizer.resolveRelativeUrl(baseUrl, action) ?: return@forEach
            result.add(
                DiscoveredEndpoint(
                    url = resolvedAction,
                    kind = EndpointKind.SEARCH_FORM,
                    label = "HTML Search Form (?$paramName=)",
                    method = "GET",
                    queryParam = paramName,
                    validated = true
                )
            )
        }

        return result.distinctBy { "${it.url}|${it.queryParam}" } to openSearchUrls.distinct()
    }

    private fun discoverPublicJsonHints(document: Document, rawHtml: String, baseUrl: String): List<String> {
        val hints = linkedSetOf<String>()
        // WordPress REST API link discovery (standards-based link rel="https://api.w.org/")
        document.select("link[rel=https://api.w.org/][href]").forEach { link ->
            val rootApi = DomainNormalizer.resolveRelativeUrl(baseUrl, link.attr("href")) ?: return@forEach
            val postsEndpoint = if (rootApi.endsWith("/")) "${rootApi}wp/v2/posts?_embed=1" else "$rootApi/wp/v2/posts?_embed=1"
            hints.add(postsEndpoint)
        }
        // Standard oEmbed JSON discovery
        document.select("link[type=application/json+oembed][href]").forEach { link ->
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, link.attr("href")) ?: return@forEach
            hints.add(resolved)
        }
        // Standard application/json <link> references
        document.select("link[type=application/json][href]").forEach { link ->
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, link.attr("href")) ?: return@forEach
            hints.add(resolved)
        }
        // If WordPress fingerprint is detected in markup, include standard wp-json posts endpoint
        if (rawHtml.contains("/wp-content/") || rawHtml.contains("wp-json")) {
            DomainNormalizer.resolveRelativeUrl(baseUrl, "/wp-json/wp/v2/posts?_embed=1")?.let { hints.add(it) }
        }
        return hints.toList()
    }

    private fun extractOpenGraphVideoOrEmbed(
        openGraph: OpenGraphData,
        baseUrl: String,
        subtitles: List<SubtitleTrack>
    ): Pair<List<MediaStream>, List<EmbedCandidate>> {
        val ogVideo = openGraph.videoUrl ?: return emptyList<MediaStream>() to emptyList()
        val format = DeepStreamExtractor.classifyStreamFormat(ogVideo)
        return if (DeepStreamExtractor.isPlayableDirectFormat(format)) {
            listOf(
                MediaStream(
                    id = "og_video_${ogVideo.hashCode()}",
                    server = "Open Graph Video",
                    url = ogVideo,
                    format = format,
                    headers = DeepStreamExtractor.buildPlaybackHeaders(baseUrl),
                    subtitles = subtitles,
                    sourceOrigin = "DIRECT"
                )
            ) to emptyList()
        } else {
            emptyList<MediaStream>() to listOf(
                EmbedCandidate(
                    url = ogVideo,
                    label = "Open Graph Player Embed",
                    parentUrl = baseUrl,
                    priority = 6
                )
            )
        }
    }

    /**
     * Prevents HTTP 404 errors caused by bare JSON/hydration slugs (e.g. `"slug": "the-man-with-the-bag"`
     * resolving to `/the-man-with-the-bag`) when the real rendered DOM contains clickable links like
     * `<a href="/movies/the-man-with-the-bag">The Man with the Bag</a>`.
     * Always prefers verified DOM `<a href>` URLs while retaining rich JSON-LD/hydration metadata.
     */
    private fun reconcileAndMergePosts(
        document: Document,
        baseUrl: String,
        domPosts: List<MediaPost>,
        jsonLdPosts: List<MediaPost>,
        hydrationPosts: List<MediaPost>,
        preferDomFirst: Boolean
    ): List<MediaPost> {
        val baseHost = extractHostOrNull(baseUrl)
        val verifiedDomUrls = linkedSetOf<String>()
        val verifiedByTitle = linkedMapOf<String, String>()
        val verifiedBySlug = linkedMapOf<String, String>()

        fun registerVerifiedLink(url: String, label: String?) {
            val normUrl = url.trimEnd('/').lowercase(Locale.ROOT)
            verifiedDomUrls.add(normUrl)

            val normTitle = normalizeKeyTitle(label)
            if (normTitle.length >= 2) {
                val existing = verifiedByTitle[normTitle]
                if (existing == null || scoreVerifiedUrl(url) > scoreVerifiedUrl(existing)) {
                    verifiedByTitle[normTitle] = url
                }
            }

            val slug = extractLastPathSegment(url)
            if (slug.length >= 3) {
                val existing = verifiedBySlug[slug]
                if (existing == null || scoreVerifiedUrl(url) > scoreVerifiedUrl(existing)) {
                    verifiedBySlug[slug] = url
                }
            }
        }

        // 1. Register verified links from extracted DOM clusters first
        domPosts.forEach { post ->
            registerVerifiedLink(post.contentUrl, post.title)
        }

        // 2. Register all clickable <a href> anchors on the page (same host/subdomain)
        document.select("a[href]").forEach { anchor ->
            val href = anchor.attr("href").trim()
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, href) ?: return@forEach
            val targetHost = extractHostOrNull(resolved)
            if (baseHost != null && targetHost != null && !DomainNormalizer.isSameOriginOrSubdomain(baseHost, targetHost)) {
                return@forEach
            }
            val label = anchor.attr("title").trim()
                .ifBlank { anchor.selectFirst("h1, h2, h3, h4, img[alt]")?.let { el -> el.attr("alt").ifBlank { el.text() } }.orEmpty().trim() }
                .ifBlank { anchor.text().trim() }
            registerVerifiedLink(resolved, label)
        }

        fun healPostUrl(post: MediaPost): MediaPost {
            val normUrl = post.contentUrl.trimEnd('/').lowercase(Locale.ROOT)
            if (normUrl in verifiedDomUrls) return post

            val postHost = extractHostOrNull(post.contentUrl)
            val normTitle = normalizeKeyTitle(post.title)
            val titleMatch = if (normTitle.length >= 2) verifiedByTitle[normTitle] else null
            if (titleMatch != null && isCompatibleHost(postHost, extractHostOrNull(titleMatch))) {
                return post.copy(contentUrl = titleMatch)
            }

            val postSlug = extractLastPathSegment(post.contentUrl)
            val slugMatch = if (postSlug.length >= 3) verifiedBySlug[postSlug] else null
            if (slugMatch != null && isCompatibleHost(postHost, extractHostOrNull(slugMatch))) {
                return post.copy(contentUrl = slugMatch)
            }

            // Also try matching slugified title (e.g. "The Man with the Bag" -> "the-man-with-the-bag")
            val titleSlug = slugifyTitle(post.title)
            val titleSlugMatch = if (titleSlug.length >= 3) verifiedBySlug[titleSlug] else null
            if (titleSlugMatch != null && isCompatibleHost(postHost, extractHostOrNull(titleSlugMatch))) {
                return post.copy(contentUrl = titleSlugMatch)
            }

            return post
        }

        val healedJsonLd = jsonLdPosts.map(::healPostUrl)
        val healedHydration = hydrationPosts.map(::healPostUrl)

        val ordered = if (preferDomFirst || domPosts.isNotEmpty()) {
            // Put verified DOM cards first, then JSON-LD, then reconciled hydration
            domPosts + healedJsonLd + healedHydration
        } else {
            healedJsonLd + healedHydration + domPosts
        }

        // Merge duplicates by URL and by normalized title, enriching metadata without overwriting verified DOM URLs
        val mergedByUrl = linkedMapOf<String, MediaPost>()
        val urlByTitle = linkedMapOf<String, String>()

        for (post in ordered) {
            val urlKey = post.contentUrl.trimEnd('/').lowercase(Locale.ROOT)
            val titleKey = normalizeKeyTitle(post.title)
            val existingUrlForTitle = if (titleKey.length >= 2) urlByTitle[titleKey] else null

            val targetKey = when {
                mergedByUrl.containsKey(urlKey) -> urlKey
                existingUrlForTitle != null && mergedByUrl.containsKey(existingUrlForTitle) -> {
                    val existing = mergedByUrl[existingUrlForTitle]!!
                    val existingVerified = existingUrlForTitle in verifiedDomUrls
                    val incomingVerified = urlKey in verifiedDomUrls
                    if (!existingVerified && incomingVerified) {
                        // Upgrade to the verified DOM URL!
                        mergedByUrl.remove(existingUrlForTitle)
                        mergedByUrl[urlKey] = mergePostMetadata(primary = post, secondary = existing)
                        urlByTitle[titleKey] = urlKey
                        continue
                    }
                    existingUrlForTitle
                }
                else -> null
            }

            if (targetKey != null) {
                val existing = mergedByUrl[targetKey]!!
                mergedByUrl[targetKey] = mergePostMetadata(primary = existing, secondary = post)
            } else {
                mergedByUrl[urlKey] = post
                if (titleKey.length >= 2) {
                    urlByTitle.putIfAbsent(titleKey, urlKey)
                }
            }
        }

        return mergedByUrl.values.toList()
    }

    private fun mergePostMetadata(primary: MediaPost, secondary: MediaPost): MediaPost {
        return primary.copy(
            description = primary.description ?: secondary.description,
            imageUrl = primary.imageUrl ?: secondary.imageUrl,
            releaseYear = primary.releaseYear ?: secondary.releaseYear,
            rating = primary.rating ?: secondary.rating,
            language = primary.language ?: secondary.language,
            category = primary.category ?: secondary.category,
            genres = (primary.genres + secondary.genres).distinctBy { it.lowercase(Locale.ROOT) },
            contentType = if (primary.contentType != com.vertex.providerengine.models.ContentType.UNKNOWN) {
                primary.contentType
            } else {
                secondary.contentType
            },
            isCategory = primary.isCategory || secondary.isCategory,
            itemCount = primary.itemCount ?: secondary.itemCount
        )
    }

    private fun scoreVerifiedUrl(url: String): Int {
        var score = 0
        val path = try {
            java.net.URI(url).rawPath.orEmpty().trim('/')
        } catch (_: Exception) {
            ""
        }
        val segments = path.split('/').filter { it.isNotEmpty() }
        score += segments.size.coerceAtMost(4) * 10
        val lower = path.lowercase(Locale.ROOT)
        if (lower.startsWith("movie") || lower.startsWith("watch") || lower.startsWith("video") ||
            lower.startsWith("film") || lower.startsWith("series") || lower.startsWith("show") ||
            lower.startsWith("title") || lower.startsWith("anime")
        ) {
            score += 25
        }
        if (!url.contains('?')) score += 5
        return score
    }

    private fun extractLastPathSegment(url: String): String {
        val path = try {
            java.net.URI(url).rawPath.orEmpty().trim('/')
        } catch (_: Exception) {
            url.substringBefore('?').substringBefore('#').trimEnd('/')
        }
        val last = path.substringAfterLast('/')
            .substringBeforeLast(".html")
            .substringBeforeLast(".htm")
            .lowercase(Locale.ROOT)
            .trim()
        return last
    }

    private fun normalizeKeyTitle(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    private fun slugifyTitle(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
    }

    private fun extractHostOrNull(url: String): String? {
        return try {
            DomainNormalizer.normalize(url).host
        } catch (_: Exception) {
            null
        }
    }

    private fun isCompatibleHost(hostA: String?, hostB: String?): Boolean {
        if (hostA == null || hostB == null) return true
        return DomainNormalizer.isSameOriginOrSubdomain(hostA, hostB) ||
            DomainNormalizer.isSameOriginOrSubdomain(hostB, hostA)
    }
}
