package com.vertex.providerengine.parser

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.network.DomainNormalizer
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.Locale

data class DomClusterExtractionResult(
    val posts: List<MediaPost> = emptyList(),
    val customNextPageUrl: String? = null,
    val usedCustomSelectors: Boolean = false,
    val detectedClusterSelector: String? = null
)

/**
 * Universal structural DOM extractor:
 * 1. Applies user-configured CSS selector rules if provided.
 * 2. Detects repeating sibling card containers in arbitrary websites without relying on fixed class names.
 * 3. Extracts lazy-loaded images (src, data-src, data-original, srcset, picture, style background-image).
 * 4. Falls back to meaningful content link extraction so any public website produces browsable items.
 */
object UniversalDomExtractor {

    private val BOILERPLATE_LINK_WORDS = setOf(
        "login", "log in", "sign in", "signin", "sign up", "signup", "register",
        "privacy", "privacy policy", "terms", "terms of use", "cookie", "cookies",
        "contact", "contact us", "about", "about us", "help", "faq", "careers",
        "advertise", "dmca", "legal", "feedback", "settings", "account", "skip to content"
    )

    private val CSS_BG_URL_REGEX = Regex("""url\(['"]?([^'")]+)['"]?\)""", RegexOption.IGNORE_CASE)

    fun extract(
        document: Document,
        baseUrl: String,
        customRules: CustomSelectorRules = CustomSelectorRules(),
        enableDeepClustering: Boolean = true
    ): DomClusterExtractionResult {
        // 1. Custom CSS Selectors take highest priority when configured
        if (customRules.hasCssRules) {
            val customResult = applyCustomCssRules(document, baseUrl, customRules)
            if (customResult.posts.isNotEmpty() || customResult.customNextPageUrl != null) {
                return customResult
            }
        }

        if (!enableDeepClustering) {
            return DomClusterExtractionResult()
        }

        val baseHost = try {
            DomainNormalizer.normalize(baseUrl).host
        } catch (_: Exception) {
            ""
        }

        val posts = mutableListOf<MediaPost>()
        var winningSelector: String? = null

        // 2. Score parent containers that hold 3+ repeating child card structures
        val candidateParents = document.select("main *, section, div, ul, ol")
        var bestClusterPosts = emptyList<MediaPost>()

        for (parent in candidateParents) {
            val children = parent.children()
            if (children.size < 3 || children.size > 120) continue

            // Group children by tag name
            val dominantTag = children.groupingBy { it.tagName() }.eachCount().maxByOrNull { it.value }
            if (dominantTag == null || dominantTag.value < 3) continue

            val matchingChildren = children.filter { it.tagName() == dominantTag.key }
            val extractedFromCluster = matchingChildren.mapNotNullIndexed { idx, child ->
                extractCardFromElement(child, baseUrl, baseHost, idx)
            }.distinctBy { it.contentUrl }

            // Favor clusters where items have images or multi-word titles
            val qualityScore = extractedFromCluster.sumOf { post ->
                var score = 1
                if (!post.imageUrl.isNullOrBlank()) score += 3
                if (!post.description.isNullOrBlank()) score += 1
                if (post.title.length >= 8) score += 1
                score
            }
            val currentBestScore = bestClusterPosts.sumOf { post ->
                var score = 1
                if (!post.imageUrl.isNullOrBlank()) score += 3
                if (!post.description.isNullOrBlank()) score += 1
                if (post.title.length >= 8) score += 1
                score
            }

            if (extractedFromCluster.size >= 3 && qualityScore > currentBestScore) {
                bestClusterPosts = extractedFromCluster
                winningSelector = buildReadableSelector(parent, dominantTag.key)
            }
        }

        posts.addAll(bestClusterPosts)

        // 3. Also scan all visual media cards anywhere on page (anchors wrapping images or headings)
        val visualCards = document.select(
            "article, [class*=card i], [class*=item i], [class*=movie i], [class*=video i], [class*=show i], [class*=post i], [class*=grid i] > *, a[href]:has(img)"
        )
        visualCards.forEachIndexed { idx, el ->
            extractCardFromElement(el, baseUrl, baseHost, posts.size + idx)?.let { posts.add(it) }
        }

        // 4. Universal fallback: if still fewer than 3 items, extract meaningful content links on the domain
        val dedupedSoFar = posts.distinctBy { it.contentUrl }
        if (dedupedSoFar.size < 3) {
            val linkPosts = extractMeaningfulContentLinks(document, baseUrl, baseHost)
            posts.addAll(linkPosts)
        }

        return DomClusterExtractionResult(
            posts = posts.distinctBy { it.contentUrl }.take(80),
            usedCustomSelectors = false,
            detectedClusterSelector = winningSelector
        )
    }

    fun applyCustomCssRules(
        document: Document,
        baseUrl: String,
        rules: CustomSelectorRules
    ): DomClusterExtractionResult {
        val posts = mutableListOf<MediaPost>()
        var nextPageUrl: String? = null

        try {
            if (rules.nextPageSelector.isNotBlank()) {
                val nextEl = document.selectFirst(rules.nextPageSelector.trim())
                val rawNext = nextEl?.attr("href")?.ifBlank { nextEl.text() }
                if (!rawNext.isNullOrBlank()) {
                    nextPageUrl = DomainNormalizer.resolveRelativeUrl(baseUrl, rawNext)
                }
            }

            val containerQuery = rules.itemContainerSelector.trim().ifEmpty { "article, a[href]" }
            val containers = document.select(containerQuery).take(100)

            containers.forEachIndexed { idx, container ->
                val linkEl = if (rules.linkSelector.isNotBlank()) {
                    container.selectFirst(rules.linkSelector.trim()) ?: container
                } else if (container.tagName().equals("a", ignoreCase = true)) {
                    container
                } else {
                    container.selectFirst("a[href]") ?: container
                }

                val rawHref = linkEl.attr("href").ifBlank { linkEl.attr("data-href") }.trim()
                val resolvedUrl = DomainNormalizer.resolveRelativeUrl(baseUrl, rawHref) ?: return@forEachIndexed

                val titleEl = if (rules.titleSelector.isNotBlank()) {
                    container.selectFirst(rules.titleSelector.trim())
                } else {
                    container.selectFirst("h1, h2, h3, h4, [class*=title i]")
                }

                val title = titleEl?.text()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: linkEl.attr("title").trim().takeIf { it.isNotEmpty() }
                    ?: container.selectFirst("img")?.attr("alt")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: container.text().trim().take(100).takeIf { it.isNotEmpty() }
                    ?: return@forEachIndexed

                val imgEl = if (rules.imageSelector.isNotBlank()) {
                    container.selectFirst(rules.imageSelector.trim())
                } else {
                    container.selectFirst("img, picture source, [style*=background-image]")
                }
                val imageUrl = extractImageFromElement(imgEl ?: container, baseUrl)

                val desc = if (rules.descriptionSelector.isNotBlank()) {
                    container.selectFirst(rules.descriptionSelector.trim())?.text()?.trim()
                } else {
                    container.selectFirst("p, [class*=desc i], [class*=summary i]")?.text()?.trim()
                }

                posts.add(
                    MediaPost(
                        id = "custom_css_${resolvedUrl.hashCode()}_$idx",
                        title = title,
                        description = desc?.takeIf { it.isNotEmpty() && it != title },
                        imageUrl = imageUrl,
                        contentUrl = resolvedUrl,
                        contentType = inferContentTypeFromUrlAndText(resolvedUrl, title)
                    )
                )
            }
        } catch (_: Exception) {
            // Guard against invalid CSS selector syntax
        }

        return DomClusterExtractionResult(
            posts = posts.distinctBy { it.contentUrl },
            customNextPageUrl = nextPageUrl,
            usedCustomSelectors = true,
            detectedClusterSelector = rules.itemContainerSelector.takeIf { it.isNotBlank() }
        )
    }

    private fun extractCardFromElement(
        element: Element,
        baseUrl: String,
        baseHost: String,
        index: Int
    ): MediaPost? {
        val anchor = if (element.tagName().equals("a", ignoreCase = true) && element.hasAttr("href")) {
            element
        } else {
            element.selectFirst("a[href]") ?: return null
        }

        val rawHref = anchor.attr("href").trim()
        val resolvedUrl = DomainNormalizer.resolveRelativeUrl(baseUrl, rawHref) ?: return null
        if (resolvedUrl == baseUrl || resolvedUrl == "$baseUrl/") return null

        if (baseHost.isNotEmpty()) {
            val targetHost = try {
                DomainNormalizer.normalize(resolvedUrl).host
            } catch (_: Exception) {
                ""
            }
            if (targetHost.isNotEmpty() && !DomainNormalizer.isSameOriginOrSubdomain(baseHost, targetHost)) {
                return null
            }
        }

        val imageUrl = extractImageFromElement(element, baseUrl)
        val headingText = element.selectFirst("h1, h2, h3, h4, h5, [class*=title i], [class*=name i], [itemprop=name]")
            ?.text()?.trim()?.takeIf { it.length in 2..150 }
        val imgAlt = element.selectFirst("img[alt]")?.attr("alt")?.trim()?.takeIf { it.length in 2..150 }
        val anchorTitle = anchor.attr("title").trim().takeIf { it.length in 2..150 }
            ?: anchor.attr("aria-label").trim().takeIf { it.length in 2..150 }
        val anchorText = anchor.text().trim().takeIf { it.length in 3..130 }

        val title = headingText ?: anchorTitle ?: imgAlt ?: anchorText ?: return null
        if (title.lowercase(Locale.ROOT) in BOILERPLATE_LINK_WORDS) return null

        val description = element.selectFirst("p, [class*=desc i], [class*=synopsis i], [itemprop=description]")
            ?.text()?.trim()?.takeIf { it.length in 6..400 && it != title }

        val yearMatch = Regex("""\b(19[5-9]\d|20[0-2]\d)\b""").find(element.text())?.value?.toIntOrNull()

        return MediaPost(
            id = "dom_${resolvedUrl.hashCode()}_$index",
            title = title,
            description = description,
            imageUrl = imageUrl,
            contentUrl = resolvedUrl,
            releaseYear = yearMatch,
            contentType = inferContentTypeFromUrlAndText(resolvedUrl, title)
        )
    }

    private fun extractMeaningfulContentLinks(
        document: Document,
        baseUrl: String,
        baseHost: String
    ): List<MediaPost> {
        val results = mutableListOf<MediaPost>()
        document.select("main a[href], article a[href], body a[href]").forEachIndexed { idx, anchor ->
            val text = anchor.text().trim().ifEmpty { anchor.attr("title").trim() }
            if (text.length !in 4..120) return@forEachIndexed
            if (text.lowercase(Locale.ROOT) in BOILERPLATE_LINK_WORDS) return@forEachIndexed

            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, anchor.attr("href")) ?: return@forEachIndexed
            if (resolved == baseUrl || resolved == "$baseUrl/") return@forEachIndexed

            val norm = try {
                DomainNormalizer.normalize(resolved)
            } catch (_: Exception) {
                return@forEachIndexed
            }
            if (baseHost.isNotEmpty() && !DomainNormalizer.isSameOriginOrSubdomain(baseHost, norm.host)) {
                return@forEachIndexed
            }

            // Require a non-root path segment
            val path = resolved.substringAfter(norm.baseOrigin).trim('/')
            if (path.length < 2) return@forEachIndexed

            val imgUrl = extractImageFromElement(anchor, baseUrl)
                ?: anchor.parent()?.let { extractImageFromElement(it, baseUrl) }

            results.add(
                MediaPost(
                    id = "link_${resolved.hashCode()}_$idx",
                    title = text,
                    imageUrl = imgUrl,
                    contentUrl = resolved,
                    contentType = inferContentTypeFromUrlAndText(resolved, text)
                )
            )
        }
        return results.distinctBy { it.contentUrl }.take(40)
    }

    fun extractImageFromElement(element: Element, baseUrl: String): String? {
        val img = if (element.tagName().equals("img", ignoreCase = true)) {
            element
        } else {
            element.selectFirst("img")
        }

        if (img != null) {
            val candidates = listOf(
                img.attr("src"),
                img.attr("data-src"),
                img.attr("data-original"),
                img.attr("data-lazy-src"),
                img.attr("data-url"),
                extractFirstSrcsetUrl(img.attr("srcset")),
                extractFirstSrcsetUrl(img.attr("data-srcset"))
            )
            for (raw in candidates) {
                val clean = raw.trim()
                if (clean.isNotEmpty() && !clean.startsWith("data:image/gif") && !clean.startsWith("data:image/svg")) {
                    DomainNormalizer.resolveRelativeUrl(baseUrl, clean)?.let { return it }
                }
            }
        }

        val sourceEl = element.selectFirst("picture source[srcset]")
        if (sourceEl != null) {
            val first = extractFirstSrcsetUrl(sourceEl.attr("srcset"))
            if (first.isNotEmpty()) {
                DomainNormalizer.resolveRelativeUrl(baseUrl, first)?.let { return it }
            }
        }

        // Check inline CSS background-image
        val styled = if (element.attr("style").contains("url(")) {
            element
        } else {
            element.selectFirst("[style*=url(]")
        }
        if (styled != null) {
            val match = CSS_BG_URL_REGEX.find(styled.attr("style"))
            val bgUrl = match?.groupValues?.get(1)?.trim()
            if (!bgUrl.isNullOrBlank()) {
                DomainNormalizer.resolveRelativeUrl(baseUrl, bgUrl)?.let { return it }
            }
        }

        return null
    }

    private fun extractFirstSrcsetUrl(srcset: String): String {
        if (srcset.isBlank()) return ""
        return srcset.substringBefore(',').trim().substringBefore(' ').trim()
    }

    private fun inferContentTypeFromUrlAndText(url: String, title: String): ContentType {
        val lower = "$url $title".lowercase(Locale.ROOT)
        return when {
            lower.contains("/movie") || lower.contains("/film") -> ContentType.MOVIE
            lower.contains("/show") || lower.contains("/series") || lower.contains("/tv") || lower.contains("season") -> ContentType.SERIES
            lower.contains("/episode") || lower.contains("ep-") -> ContentType.EPISODE
            lower.contains("/live") || lower.contains("stream") -> ContentType.LIVE
            lower.contains("/video") || lower.contains("/watch") || lower.contains("/clip") -> ContentType.VIDEO
            lower.contains("/blog") || lower.contains("/news") || lower.contains("/article") || lower.contains("/post") -> ContentType.ARTICLE
            else -> ContentType.UNKNOWN
        }
    }

    private fun buildReadableSelector(parent: Element, childTag: String): String {
        val parentTag = parent.tagName()
        val id = parent.id().trim()
        val cls = parent.classNames().firstOrNull { it.length in 2..28 }
        return when {
            id.isNotEmpty() -> "$parentTag#$id > $childTag"
            cls != null -> "$parentTag.$cls > $childTag"
            else -> "$parentTag > $childTag"
        }
    }

    private inline fun <T, R : Any> Iterable<T>.mapNotNullIndexed(transform: (Int, T) -> R?): List<R> {
        val destination = ArrayList<R>()
        var index = 0
        for (element in this) {
            transform(index++, element)?.let { destination.add(it) }
        }
        return destination
    }
}
