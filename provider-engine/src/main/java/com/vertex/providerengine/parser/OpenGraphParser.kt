package com.vertex.providerengine.parser

import com.vertex.providerengine.network.DomainNormalizer
import org.jsoup.nodes.Document

data class OpenGraphData(
    val title: String? = null,
    val siteName: String? = null,
    val description: String? = null,
    val image: String? = null,
    val logo: String? = null,
    val canonicalUrl: String? = null,
    val type: String? = null,
    val locale: String? = null,
    val videoUrl: String? = null,
    val videoType: String? = null,
    val releaseDate: String? = null,
    val duration: String? = null,
    val rawTags: Map<String, String> = emptyMap()
)

object OpenGraphParser {

    fun parse(document: Document, baseUrl: String): OpenGraphData {
        val tags = linkedMapOf<String, String>()

        document.select("meta[property], meta[name]").forEach { meta ->
            val key = (meta.attr("property").ifBlank { meta.attr("name") }).trim().lowercase()
            val content = meta.attr("content").trim()
            if (key.isNotEmpty() && content.isNotEmpty() && key !in tags) {
                tags[key] = content
            }
        }

        val title = tags["og:title"]
            ?: tags["twitter:title"]
            ?: document.title().trim().takeIf { it.isNotEmpty() }

        val siteName = tags["og:site_name"]
            ?: tags["application-name"]
            ?: tags["twitter:site"]?.removePrefix("@")

        val description = tags["og:description"]
            ?: tags["twitter:description"]
            ?: tags["description"]

        val rawImage = tags["og:image:secure_url"]
            ?: tags["og:image"]
            ?: tags["twitter:image"]
            ?: tags["twitter:image:src"]

        val image = rawImage?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }

        val rawIcon = document.select("link[rel~=(?i)^(shortcut icon|icon|apple-touch-icon)]")
            .firstOrNull { it.attr("href").isNotBlank() }
            ?.attr("href")
        val logo = rawIcon?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) } ?: image

        val canonicalUrl = (tags["og:url"]
            ?: document.selectFirst("link[rel=canonical]")?.attr("href"))
            ?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }

        val videoUrl = (tags["og:video:secure_url"] ?: tags["og:video:url"] ?: tags["og:video"])
            ?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }

        return OpenGraphData(
            title = title,
            siteName = siteName,
            description = description,
            image = image,
            logo = logo,
            canonicalUrl = canonicalUrl,
            type = tags["og:type"],
            locale = tags["og:locale"] ?: document.selectFirst("html")?.attr("lang")?.takeIf { it.isNotBlank() },
            videoUrl = videoUrl,
            videoType = tags["og:video:type"],
            releaseDate = tags["video:release_date"] ?: tags["article:published_time"],
            duration = tags["video:duration"],
            rawTags = tags
        )
    }
}
