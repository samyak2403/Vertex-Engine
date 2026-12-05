package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.DiscoveredEndpoint
import com.vertex.providerengine.models.EndpointKind
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.parser.JsonLdParser
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

data class FeedDiscoveryResult(
    val validatedFeeds: List<DiscoveredEndpoint> = emptyList(),
    val validatedSearchEndpoints: List<DiscoveredEndpoint> = emptyList(),
    val posts: List<MediaPost> = emptyList(),
    val streams: List<MediaStream> = emptyList(),
    val warnings: List<String> = emptyList()
)

class FeedDiscovery(
    private val requestManager: RequestManager
) {
    suspend fun discoverAndParse(
        candidateFeeds: List<DiscoveredEndpoint>,
        openSearchUrls: List<String> = emptyList(),
        baseUrl: String,
        policy: NetworkSecurityPolicy,
        customHeaders: Map<String, String> = emptyMap(),
        probeCommonFeedPathsIfEmpty: Boolean = true
    ): FeedDiscoveryResult {
        val feedQueue = candidateFeeds.toMutableList()
        if (feedQueue.isEmpty() && probeCommonFeedPathsIfEmpty) {
            val baseOrigin = try {
                DomainNormalizer.normalize(baseUrl).baseOrigin
            } catch (_: Exception) {
                baseUrl.trimEnd('/')
            }
            listOf("/feed", "/rss.xml", "/feed.xml", "/atom.xml").forEach { path ->
                feedQueue.add(
                    DiscoveredEndpoint(
                        url = "$baseOrigin$path",
                        kind = EndpointKind.RSS_FEED,
                        label = "Standard Feed ($path)"
                    )
                )
            }
        }

        val validated = mutableListOf<DiscoveredEndpoint>()
        val searchDiscovered = mutableListOf<DiscoveredEndpoint>()
        val posts = mutableListOf<MediaPost>()
        val streams = mutableListOf<MediaStream>()
        val warnings = mutableListOf<String>()

        for (candidate in feedQueue.distinctBy { it.url }.take(4)) {
            val response = requestManager.get(
                url = candidate.url,
                policy = policy,
                customHeaders = customHeaders,
                useCache = true
            )
            if (!response.success || response.data == null) {
                if (candidate in candidateFeeds) {
                    warnings.add("Feed '${candidate.label}' unavailable: ${response.error?.message ?: "fetch failed"}")
                }
                continue
            }

            val parsed = parseFeedXml(response.data.body, candidate.url, baseUrl)
            if (parsed.first.isNotEmpty()) {
                validated.add(
                    candidate.copy(
                        url = response.data.finalUrl,
                        validated = true,
                        contentType = response.data.contentType ?: candidate.contentType,
                        itemCount = parsed.first.size
                    )
                )
                posts.addAll(parsed.first)
                streams.addAll(parsed.second)
                // If we found a working probed feed, no need to probe more fallback feed paths
                if (candidate !in candidateFeeds) break
            }
        }

        // Inspect OpenSearch XML descriptors (<OpenSearchDescription><Url template="..."/></OpenSearchDescription>)
        for (osUrl in openSearchUrls.distinct().take(2)) {
            val res = requestManager.get(osUrl, policy, customHeaders, useCache = true)
            if (res.success && res.data != null) {
                parseOpenSearchTemplate(res.data.body, baseUrl)?.let { template ->
                    searchDiscovered.add(
                        DiscoveredEndpoint(
                            url = template,
                            kind = EndpointKind.OPENSEARCH_XML,
                            label = "OpenSearch XML Template",
                            contentType = "application/opensearchdescription+xml",
                            validated = true
                        )
                    )
                }
            }
        }

        return FeedDiscoveryResult(
            validatedFeeds = validated,
            validatedSearchEndpoints = searchDiscovered,
            posts = posts.distinctBy { it.contentUrl },
            streams = streams.distinctBy { it.url },
            warnings = warnings
        )
    }

    fun parseOpenSearchTemplate(xml: String, baseUrl: String): String? {
        return try {
            val doc = Jsoup.parse(xml, baseUrl, Parser.xmlParser())
            val urlEl = doc.selectFirst("Url[type=text/html][template], Url[template]") ?: return null
            val rawTemplate = urlEl.attr("template").trim()
            if (rawTemplate.isEmpty()) return null
            val normalizedTemplate = rawTemplate.replace("{searchTerms}", "{query}")
            if (normalizedTemplate.startsWith("http://") || normalizedTemplate.startsWith("https://")) {
                normalizedTemplate
            } else {
                DomainNormalizer.resolveRelativeUrl(baseUrl, normalizedTemplate)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun parseFeedXml(xml: String, feedUrl: String, baseUrl: String): Pair<List<MediaPost>, List<MediaStream>> {
        val doc = try {
            Jsoup.parse(xml, feedUrl, Parser.xmlParser())
        } catch (_: Exception) {
            return emptyList<MediaPost>() to emptyList()
        }

        val posts = mutableListOf<MediaPost>()
        val streams = mutableListOf<MediaStream>()
        val channelImage = doc.selectFirst("channel > image > url, itunes|image")?.let {
            it.attr("href").ifBlank { it.text() }.trim()
        }?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }

        // RSS 2.0 & Podcast <item>
        doc.select("item").forEachIndexed { idx, item ->
            val title = item.selectFirst("title")?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
            val mediaEnclosure = item.selectFirst("enclosure[url], media|content[url]")
            val enclosureUrl = mediaEnclosure?.attr("url")?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }

            val rawLink = item.selectFirst("link")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: item.selectFirst("guid[isPermaLink=true]")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: enclosureUrl
                ?: return@forEachIndexed
            val contentUrl = DomainNormalizer.resolveRelativeUrl(baseUrl, rawLink) ?: return@forEachIndexed

            val description = (item.selectFirst("itunes|summary") ?: item.selectFirst("description"))
                ?.text()?.let { Jsoup.parse(it).text().trim() }
                ?.takeIf { it.isNotEmpty() }

            val image = item.selectFirst("media|thumbnail, thumbnail")?.attr("url")
                ?: item.selectFirst("itunes|image")?.attr("href")
                ?: item.selectFirst("media|content[medium=image]")?.attr("url")
                ?: item.selectFirst("enclosure[type^=image/]")?.attr("url")
            val resolvedImage = image?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) } ?: channelImage

            val categories = item.select("category").mapNotNull { it.text().trim().takeIf { s -> s.isNotEmpty() } }
            val pubYear = item.selectFirst("pubDate")?.text()
                ?.let { Regex("\\b(19|20)\\d{2}\\b").find(it)?.value?.toIntOrNull() }

            if (enclosureUrl != null && JsonLdParser.looksLikePlayableStream(enclosureUrl)) {
                streams.add(
                    MediaStream(
                        id = "rss_stream_${enclosureUrl.hashCode()}",
                        server = "Feed Enclosure ($title)",
                        url = enclosureUrl,
                        format = JsonLdParser.detectStreamFormat(enclosureUrl)
                    )
                )
            }

            posts.add(
                MediaPost(
                    id = "rss_${contentUrl.hashCode()}_$idx",
                    title = title,
                    description = description,
                    imageUrl = resolvedImage,
                    contentUrl = contentUrl,
                    releaseYear = pubYear,
                    contentType = if (enclosureUrl != null) ContentType.VIDEO else ContentType.ARTICLE,
                    category = categories.firstOrNull(),
                    genres = categories
                )
            )
        }

        // Atom <entry>
        if (posts.isEmpty()) {
            doc.select("entry").forEachIndexed { idx, entry ->
                val title = entry.selectFirst("title")?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEachIndexed
                val rawLink = entry.selectFirst("link[rel=alternate][href]")?.attr("href")
                    ?: entry.selectFirst("link[href]")?.attr("href")
                    ?: return@forEachIndexed
                val contentUrl = DomainNormalizer.resolveRelativeUrl(baseUrl, rawLink) ?: return@forEachIndexed
                val summary = (entry.selectFirst("summary") ?: entry.selectFirst("content"))
                    ?.text()?.let { Jsoup.parse(it).text().trim() }?.takeIf { it.isNotEmpty() }
                val image = entry.selectFirst("media|thumbnail, thumbnail")?.attr("url")
                    ?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
                val year = (entry.selectFirst("published") ?: entry.selectFirst("updated"))
                    ?.text()?.take(4)?.toIntOrNull()
                val categories = entry.select("category").mapNotNull {
                    it.attr("term").ifBlank { it.text() }.trim().takeIf { s -> s.isNotEmpty() }
                }

                posts.add(
                    MediaPost(
                        id = "atom_${contentUrl.hashCode()}_$idx",
                        title = title,
                        description = summary,
                        imageUrl = image,
                        contentUrl = contentUrl,
                        releaseYear = year,
                        contentType = ContentType.ARTICLE,
                        category = categories.firstOrNull(),
                        genres = categories
                    )
                )
            }
        }

        return posts.take(60) to streams.distinctBy { it.url }
    }
}
