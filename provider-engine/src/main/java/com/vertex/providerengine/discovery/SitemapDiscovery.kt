package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.DiscoveredEndpoint
import com.vertex.providerengine.models.EndpointKind
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.util.Locale

data class SitemapDiscoveryResult(
    val sitemaps: List<DiscoveredEndpoint> = emptyList(),
    val posts: List<MediaPost> = emptyList(),
    val warnings: List<String> = emptyList()
)

class SitemapDiscovery(
    private val requestManager: RequestManager
) {
    suspend fun discover(
        baseOrigin: String,
        policy: NetworkSecurityPolicy,
        customHeaders: Map<String, String> = emptyMap()
    ): SitemapDiscoveryResult {
        val candidateSitemapUrls = linkedSetOf<String>()
        val warnings = mutableListOf<String>()

        // 1. Check public robots.txt for advertised Sitemap directives
        val robotsUrl = "$baseOrigin/robots.txt"
        val robotsResult = requestManager.get(robotsUrl, policy, customHeaders, useCache = true)
        if (robotsResult.success && robotsResult.data != null) {
            robotsResult.data.body.lineSequence().forEach { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("sitemap:", ignoreCase = true)) {
                    val raw = trimmed.substringAfter(":").trim()
                    DomainNormalizer.resolveRelativeUrl(baseOrigin, raw)?.let { candidateSitemapUrls.add(it) }
                }
            }
        }

        // 2. Fallback to standard /sitemap.xml only if robots.txt didn't advertise one
        if (candidateSitemapUrls.isEmpty()) {
            candidateSitemapUrls.add("$baseOrigin/sitemap.xml")
        }

        val discoveredEndpoints = mutableListOf<DiscoveredEndpoint>()
        val posts = mutableListOf<MediaPost>()

        for (sitemapUrl in candidateSitemapUrls.take(2)) {
            val res = requestManager.get(sitemapUrl, policy, customHeaders, useCache = true)
            if (!res.success || res.data == null) {
                warnings.add("Sitemap $sitemapUrl not accessible: ${res.error?.message ?: "unavailable"}")
                continue
            }

            val parsed = parseSitemapXml(res.data.body, baseOrigin)
            if (parsed.urls.isNotEmpty() || parsed.childSitemaps.isNotEmpty()) {
                discoveredEndpoints.add(
                    DiscoveredEndpoint(
                        url = res.data.finalUrl,
                        kind = EndpointKind.SITEMAP,
                        label = "Public Sitemap (${parsed.urls.size + parsed.childSitemaps.size} entries)",
                        contentType = res.data.contentType ?: "application/xml",
                        validated = true,
                        itemCount = parsed.urls.size
                    )
                )
                posts.addAll(parsed.urls)

                // If sitemap index, inspect first media-looking child sitemap
                if (posts.isEmpty() && parsed.childSitemaps.isNotEmpty()) {
                    val preferredChild = parsed.childSitemaps.firstOrNull { url ->
                        val lower = url.lowercase(Locale.ROOT)
                        lower.contains("movie") || lower.contains("show") || lower.contains("video") || lower.contains("series")
                    } ?: parsed.childSitemaps.first()

                    val childRes = requestManager.get(preferredChild, policy, customHeaders, useCache = true)
                    if (childRes.success && childRes.data != null) {
                        val childParsed = parseSitemapXml(childRes.data.body, baseOrigin)
                        if (childParsed.urls.isNotEmpty()) {
                            discoveredEndpoints.add(
                                DiscoveredEndpoint(
                                    url = childRes.data.finalUrl,
                                    kind = EndpointKind.SITEMAP,
                                    label = "Child Sitemap",
                                    contentType = childRes.data.contentType ?: "application/xml",
                                    validated = true,
                                    itemCount = childParsed.urls.size
                                )
                            )
                            posts.addAll(childParsed.urls)
                        }
                    }
                }
            }
        }

        return SitemapDiscoveryResult(
            sitemaps = discoveredEndpoints.distinctBy { it.url },
            posts = posts.distinctBy { it.contentUrl }.take(40),
            warnings = warnings
        )
    }

    data class ParsedSitemap(
        val urls: List<MediaPost>,
        val childSitemaps: List<String>
    )

    fun parseSitemapXml(xml: String, baseOrigin: String): ParsedSitemap {
        val doc = try {
            Jsoup.parse(xml, baseOrigin, Parser.xmlParser())
        } catch (_: Exception) {
            return ParsedSitemap(emptyList(), emptyList())
        }

        val childSitemaps = doc.select("sitemap > loc")
            .mapNotNull { DomainNormalizer.resolveRelativeUrl(baseOrigin, it.text().trim()) }
            .distinct()
            .take(10)

        val posts = mutableListOf<MediaPost>()
        doc.select("url").take(50).forEachIndexed { idx, urlEl ->
            val loc = urlEl.selectFirst("loc")?.text()?.trim() ?: return@forEachIndexed
            val resolved = DomainNormalizer.resolveRelativeUrl(baseOrigin, loc) ?: return@forEachIndexed
            val videoEl = urlEl.selectFirst("video|video, video")
            val videoTitle = videoEl?.selectFirst("video|title, title")?.text()?.trim()
            val videoDesc = videoEl?.selectFirst("video|description, description")?.text()?.trim()
            val videoThumb = videoEl?.selectFirst("video|thumbnail_loc, thumbnail_loc")?.text()?.trim()
                ?.let { DomainNormalizer.resolveRelativeUrl(baseOrigin, it) }

            val slugTitle = deriveTitleFromUrl(resolved)
            val title = videoTitle?.takeIf { it.isNotEmpty() } ?: slugTitle ?: return@forEachIndexed

            val lowerUrl = resolved.lowercase(Locale.ROOT)
            val contentType = when {
                videoEl != null -> ContentType.VIDEO
                lowerUrl.contains("/movie") || lowerUrl.contains("/film") -> ContentType.MOVIE
                lowerUrl.contains("/show") || lowerUrl.contains("/series") -> ContentType.SERIES
                lowerUrl.contains("/episode") -> ContentType.EPISODE
                else -> ContentType.UNKNOWN
            }

            posts.add(
                MediaPost(
                    id = "sitemap_${resolved.hashCode()}_$idx",
                    title = title,
                    description = videoDesc?.takeIf { it.isNotEmpty() },
                    imageUrl = videoThumb,
                    contentUrl = resolved,
                    contentType = contentType
                )
            )
        }

        return ParsedSitemap(urls = posts, childSitemaps = childSitemaps)
    }

    private fun deriveTitleFromUrl(url: String): String? {
        val path = url.substringAfter("://").substringAfter('/', missingDelimiterValue = "")
            .substringBefore('?')
            .trim('/')
        if (path.isEmpty()) return null
        val lastSegment = path.substringAfterLast('/')
            .substringBeforeLast('.')
            .replace(Regex("[-_]+"), " ")
            .trim()
        if (lastSegment.length < 3 || lastSegment.all { it.isDigit() }) return null
        return lastSegment.split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) }
            }
    }
}
