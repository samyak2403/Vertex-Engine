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
    val looksLikeUnrenderedSpaShell: Boolean
)

object HtmlParser {

    private val STREAM_URL_REGEX = Regex(
        """https?://[^\s"'<>\\]+\.(?:m3u8|m3u|mpd|mp4|webm)(?:\?[^\s"'<>\\]*)?""",
        RegexOption.IGNORE_CASE
    )

    private val CATEGORY_HINTS = listOf(
        "movie", "movies", "film", "films", "show", "shows", "series", "tv",
        "drama", "comedy", "action", "documentary", "anime", "kids", "music",
        "live", "news", "sports", "originals", "trending", "popular", "videos",
        "watch", "browse", "catalog", "channels", "podcasts", "articles", "categories"
    )

    fun parse(
        html: String,
        baseUrl: String,
        customRules: CustomSelectorRules = CustomSelectorRules(),
        enableDeepDomClustering: Boolean = true
    ): HtmlParseBundle {
        val document = Jsoup.parse(html, baseUrl)
        val openGraph = OpenGraphParser.parse(document, baseUrl)
        val jsonLd = JsonLdParser.parse(document, baseUrl)
        val hydration = HydrationStateExtractor.extract(document, baseUrl, customRules)
        val domClusters = UniversalDomExtractor.extract(
            document = document,
            baseUrl = baseUrl,
            customRules = customRules,
            enableDeepClustering = enableDeepDomClustering
        )
        val frameworks = detectFrameworks(document, html, hydration)
        val feeds = discoverAlternateFeeds(document, baseUrl)
        val (searchEndpoints, openSearchUrls) = discoverSearchEndpoints(document, baseUrl, jsonLd.searchUrlTemplate)
        val jsonApiHints = discoverPublicJsonHints(document, html, baseUrl)
        val catalogs = discoverCategoryLinks(document, baseUrl)
        val htmlStreams = extractVideoAndManifestStreams(document, html, baseUrl, openGraph)

        val mergedPosts = if (customRules.hasCssRules && domClusters.posts.isNotEmpty()) {
            (domClusters.posts + jsonLd.posts + hydration.posts).distinctBy { it.contentUrl }
        } else {
            (jsonLd.posts + hydration.posts + domClusters.posts).distinctBy { it.contentUrl }
        }

        val mergedStreams = (jsonLd.streams + hydration.streams + htmlStreams)
            .distinctBy { it.url }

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
            looksLikeUnrenderedSpaShell = looksLikeSpaShell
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
        if (document.selectFirst("meta[name=generator][content*=WordPress i]") != null || rawHtml.contains("/wp-content/") || rawHtml.contains("/wp-json/")) {
            detected.add("WordPress")
        }
        if (document.selectFirst("div#root, div#app, [data-reactroot], app-root") != null) {
            detected.add("SPA Runtime")
        }
        if (document.selectFirst("meta[name=generator][content*=Gatsby i]") != null) {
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
        val bodyTextLength = document.body()?.text()?.trim()?.length ?: 0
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

    private fun discoverCategoryLinks(document: Document, baseUrl: String): List<CatalogItem> {
        val baseHost = try {
            DomainNormalizer.normalize(baseUrl).host
        } catch (_: Exception) {
            return emptyList()
        }

        val items = mutableListOf<CatalogItem>()
        val navLinks = document.select("header a[href], nav a[href], [role=navigation] a[href], [class*=menu i] a[href], [class*=category i] a[href]")
        navLinks.forEachIndexed { idx, anchor ->
            val text = anchor.text().trim()
            if (text.length !in 2..36) return@forEachIndexed
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, anchor.attr("href")) ?: return@forEachIndexed
            if (resolved == baseUrl || resolved == "$baseUrl/") return@forEachIndexed

            val targetHost = try {
                DomainNormalizer.normalize(resolved).host
            } catch (_: Exception) {
                return@forEachIndexed
            }
            if (!DomainNormalizer.isSameOriginOrSubdomain(baseHost, targetHost)) return@forEachIndexed

            val lowerText = text.lowercase(Locale.ROOT)
            val lowerUrl = resolved.lowercase(Locale.ROOT)
            val isMediaCategory = CATEGORY_HINTS.any { hint ->
                lowerText.contains(hint) || lowerUrl.contains("/$hint")
            } || anchor.parents().any { it.tagName().equals("nav", ignoreCase = true) }

            if (!isMediaCategory) return@forEachIndexed

            val slug = lowerText.replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "cat-$idx" }
            items.add(
                CatalogItem(
                    id = "cat_${slug}_${resolved.hashCode()}",
                    title = text,
                    category = text,
                    filter = resolved,
                    page = 1,
                    sourceUrl = resolved
                )
            )
        }

        return items.distinctBy { it.sourceUrl }.take(20)
    }

    private fun extractVideoAndManifestStreams(
        document: Document,
        rawHtml: String,
        baseUrl: String,
        openGraph: OpenGraphData
    ): List<MediaStream> {
        val streams = mutableListOf<MediaStream>()
        val subtitles = document.select("video track[src]").mapNotNull { track ->
            val src = DomainNormalizer.resolveRelativeUrl(baseUrl, track.attr("src")) ?: return@mapNotNull null
            SubtitleTrack(
                url = src,
                language = track.attr("srclang").takeIf { it.isNotBlank() },
                label = track.attr("label").takeIf { it.isNotBlank() }
            )
        }

        // Standard HTML5 <video>, <audio>, and <source> tags
        document.select("video[src], video source[src], audio[src], audio source[src], [data-video-url], [data-stream-url]").forEachIndexed { idx, el ->
            val rawSrc = el.attr("src")
                .ifBlank { el.attr("data-video-url") }
                .ifBlank { el.attr("data-stream-url") }
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, rawSrc) ?: return@forEachIndexed
            val format = JsonLdParser.detectStreamFormat(resolved)
            streams.add(
                MediaStream(
                    id = "html_media_${resolved.hashCode()}_$idx",
                    server = "HTML5 Media Element",
                    url = resolved,
                    quality = el.attr("size").takeIf { it.isNotBlank() }?.let { "${it}p" }
                        ?: el.attr("label").takeIf { it.isNotBlank() },
                    format = format,
                    subtitles = subtitles
                )
            )
        }

        // Open Graph video URL if playable format
        openGraph.videoUrl?.let { ogVideo ->
            val format = JsonLdParser.detectStreamFormat(ogVideo)
            if (format != com.vertex.providerengine.models.StreamFormat.UNKNOWN) {
                streams.add(
                    MediaStream(
                        id = "og_video_${ogVideo.hashCode()}",
                        server = "Open Graph Video",
                        url = ogVideo,
                        format = format,
                        subtitles = subtitles
                    )
                )
            }
        }

        // Publicly referenced HLS (.m3u8), M3U (.m3u), DASH (.mpd), and MP4/WebM streams in markup
        STREAM_URL_REGEX.findAll(rawHtml).take(16).forEachIndexed { idx, match ->
            val url = match.value.replace("\\/", "/")
            val format = JsonLdParser.detectStreamFormat(url)
            if (format != com.vertex.providerengine.models.StreamFormat.UNKNOWN) {
                streams.add(
                    MediaStream(
                        id = "manifest_${url.hashCode()}_$idx",
                        server = "Public ${format.name} Source",
                        url = url,
                        format = format,
                        subtitles = subtitles
                    )
                )
            }
        }

        return streams.distinctBy { it.url }
    }
}
