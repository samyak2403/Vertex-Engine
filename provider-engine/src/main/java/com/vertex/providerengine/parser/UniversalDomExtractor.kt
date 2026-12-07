package com.vertex.providerengine.parser

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.network.DomainNormalizer
import org.jsoup.Jsoup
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
 * Universal structural DOM extractor tuned for real-world media and streaming websites:
 * 1. Applies user-configured CSS selector rules if provided.
 * 2. Excludes navigation, header, footer, and pagination chrome when scoring media card grids.
 * 3. Prioritizes real lazy-loaded poster attributes (data-src, data-original, data-bg, srcset)
 *    ahead of placeholder src thumbnails.
 * 4. Ranks image-backed media cards first and falls back to meaningful content links.
 */
object UniversalDomExtractor {

    private val BOILERPLATE_LINK_WORDS = setOf(
        "home", "menu", "search", "more", "view all", "see all", "show more", "load more",
        "next", "previous", "prev", "last", "first", "top", "back to top", "back",
        "login", "log in", "sign in", "signin", "sign up", "signup", "register", "logout",
        "privacy", "privacy policy", "terms", "terms of use", "terms of service", "cookie", "cookies",
        "contact", "contact us", "about", "about us", "help", "faq", "careers", "support",
        "advertise", "dmca", "legal", "feedback", "settings", "account", "profile", "my list",
        "watchlist", "bookmark", "bookmarks", "skip to content", "share", "download app",
        "subscribe", "donate", "request", "report", "discord", "telegram", "twitter",
        "facebook", "instagram", "youtube", "tiktok", "reddit", "rss", "sitemap"
    )

    private val CHROME_ANCESTOR_TAGS = setOf("header", "nav", "footer")

    private val CHROME_ROLE_VALUES = setOf("navigation", "banner", "contentinfo")

    private val CHROME_CLASS_TOKENS = listOf(
        "navbar", "nav-bar", "topbar", "top-bar", "site-header", "main-header",
        "site-footer", "main-footer", "footer-menu", "footer-links", "breadcrumb",
        "pagination", "pager", "cookie-banner", "social-links"
    )

    private val PLACEHOLDER_IMAGE_TOKENS = listOf(
        "blank.gif", "spacer.", "placeholder", "loading.", "loader.", "spinner.",
        "pixel.gif", "pixel.png", "1x1", "transparent.", "no-image", "noimage",
        "default-thumb", "data:image/gif", "data:image/svg", "data:image/png;base64,ivbor"
    )

    private val CSS_BG_URL_REGEX = Regex("""url\(['"]?([^'")]+)['"]?\)""", RegexOption.IGNORE_CASE)

    private val ONCLICK_URL_REGEX = Regex(
        """(?:location\.href|window\.location(?:\.href)?|location\.assign|location\.replace|window\.open)\s*(?:=|\()\s*['"]([^'"]{2,500})['"]""",
        RegexOption.IGNORE_CASE
    )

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

        // 2. Score content-area parent containers that hold 3+ repeating child card structures
        val candidateParents = document.select("main *, section, div, ul, ol")
        var bestClusterPosts = emptyList<MediaPost>()
        var currentBestScore = 0

        for (parent in candidateParents) {
            if (isInsideChromeOrNav(parent)) continue
            val children = parent.children()
            if (children.size < 3 || children.size > 160) continue

            val dominantTag = children.groupingBy { it.tagName() }.eachCount().maxByOrNull { it.value }
            if (dominantTag == null || dominantTag.value < 3) continue

            val matchingChildren = children.filter { it.tagName() == dominantTag.key }
            val extractedFromCluster = matchingChildren.mapNotNullIndexed { idx, child ->
                extractCardFromElement(child, baseUrl, baseHost, idx)
            }.distinctBy { it.contentUrl }

            if (extractedFromCluster.size < 3) continue

            // Strongly favor real media grids (cards with posters, headings, release years, descriptions)
            val qualityScore = extractedFromCluster.sumOf { post ->
                var score = 1
                if (!post.imageUrl.isNullOrBlank()) score += 6
                if (!post.description.isNullOrBlank()) score += 2
                if (post.releaseYear != null) score += 2
                if (post.title.length >= 6) score += 1
                if (post.contentType != ContentType.UNKNOWN) score += 2
                score
            }

            if (qualityScore > currentBestScore) {
                bestClusterPosts = extractedFromCluster
                currentBestScore = qualityScore
                winningSelector = buildReadableSelector(parent, dominantTag.key)
            }
        }

        posts.addAll(bestClusterPosts)

        // 3. Scan visual media cards across streaming/CMS layouts (excluding header/nav/footer chrome)
        val visualCards = document.select(
            "article, [class~=(?i)(card|item|movie|film|video|show|series|anime|drama|poster|thumb|episode|channel|post|media|categor|genre)], " +
                "[class~=(?i)grid] > *, .swiper-slide, .owl-item, a[href]:has(img), [data-href], [data-url], [data-link]"
        )
        visualCards.forEachIndexed { idx, el ->
            if (isInsideChromeOrNav(el)) return@forEachIndexed
            extractCardFromElement(el, baseUrl, baseHost, posts.size + idx)?.let { posts.add(it) }
        }

        // 4. Universal fallback: if still fewer than 3 items, extract meaningful content links on the domain
        val dedupedSoFar = posts.distinctBy { it.contentUrl }
        if (dedupedSoFar.size < 3) {
            val linkPosts = extractMeaningfulContentLinks(document, baseUrl, baseHost)
            posts.addAll(linkPosts)
        }

        // Prioritize poster-backed media cards over plain text links
        val rankedPosts = posts
            .distinctBy { it.contentUrl }
            .sortedByDescending { post ->
                var rank = 0
                if (!post.imageUrl.isNullOrBlank()) rank += 10
                if (post.contentType != ContentType.UNKNOWN) rank += 3
                if (post.releaseYear != null) rank += 2
                if (!post.description.isNullOrBlank()) rank += 1
                rank
            }
            .take(80)

        return DomClusterExtractionResult(
            posts = rankedPosts,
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
                    container.selectFirst("h1, h2, h3, h4, [class~=(?i)(title|name)]")
                }

                val title = titleEl?.text()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: linkEl.attr("title").trim().takeIf { it.isNotEmpty() }
                    ?: container.selectFirst("img")?.attr("alt")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: container.text().trim().take(100).takeIf { it.isNotEmpty() }
                    ?: return@forEachIndexed

                val imgEl = if (rules.imageSelector.isNotBlank()) {
                    container.selectFirst(rules.imageSelector.trim())
                } else {
                    container.selectFirst("img, picture source, [data-bg], [data-poster], [style*=background-image]")
                }
                val imageUrl = extractImageFromElement(imgEl ?: container, baseUrl)

                val desc = if (rules.descriptionSelector.isNotBlank()) {
                    container.selectFirst(rules.descriptionSelector.trim())?.text()?.trim()
                } else {
                    container.selectFirst("p, [class~=(?i)(desc|summary)]")?.text()?.trim()
                }

                val isCategory = classifyAsCategoryCard(resolvedUrl, title, container, baseUrl)
                val inferredType = if (isCategory) ContentType.CATEGORY else inferContentTypeFromUrlAndText(resolvedUrl, title)
                posts.add(
                    MediaPost(
                        id = "custom_css_${resolvedUrl.hashCode()}_$idx",
                        title = title,
                        description = desc?.takeIf { it.isNotEmpty() && it != title },
                        imageUrl = imageUrl,
                        contentUrl = resolvedUrl,
                        contentType = inferredType,
                        isCategory = isCategory,
                        itemCount = if (isCategory) extractCountBadge(container) else null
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
        val directAnchor = if (element.tagName().equals("a", ignoreCase = true) && element.hasAttr("href")) {
            element
        } else {
            element.selectFirst("a[href]")
        }

        val linkElement: Element
        val rawHref: String
        if (directAnchor != null) {
            linkElement = directAnchor
            rawHref = directAnchor.attr("href").trim()
        } else {
            val spaLink = extractSpaLinkFromElement(element) ?: return null
            linkElement = spaLink.first
            rawHref = spaLink.second
        }

        if (rawHref.isEmpty() || rawHref == "#" || rawHref.startsWith("javascript:", ignoreCase = true)) {
            return null
        }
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
        val headingText = element.selectFirst("h1, h2, h3, h4, h5, [class~=(?i)(title|name)], [itemprop=name]")
            ?.text()?.trim()?.takeIf { it.length in 2..150 }
        val anchorTitle = linkElement.attr("title").trim().takeIf { it.length in 2..150 }
            ?: linkElement.attr("data-title").trim().takeIf { it.length in 2..150 }
            ?: linkElement.attr("aria-label").trim().takeIf { it.length in 2..150 }
        val imgAlt = element.selectFirst("img[alt], img[title]")?.let { img ->
            img.attr("alt").trim().takeIf { it.length in 2..150 }
                ?: img.attr("title").trim().takeIf { it.length in 2..150 }
        }
        val anchorText = linkElement.text().trim().takeIf { it.length in 3..130 }

        val title = headingText ?: anchorTitle ?: imgAlt ?: anchorText ?: return null
        if (isBoilerplateTitle(title)) return null

        val description = element.selectFirst("p, [class~=(?i)(desc|synopsis)], [itemprop=description]")
            ?.text()?.trim()?.takeIf { it.length in 6..400 && it != title }

        val yearMatch = Regex("""\b(19[5-9]\d|20[0-2]\d)\b""").find(element.text())?.value?.toIntOrNull()
        val isCategory = classifyAsCategoryCard(resolvedUrl, title, element, baseUrl)
        val inferredType = if (isCategory) ContentType.CATEGORY else inferContentTypeFromUrlAndText(resolvedUrl, title)

        return MediaPost(
            id = "dom_${resolvedUrl.hashCode()}_$index",
            title = title,
            description = description,
            imageUrl = imageUrl,
            contentUrl = resolvedUrl,
            releaseYear = if (isCategory) null else yearMatch,
            contentType = inferredType,
            isCategory = isCategory,
            itemCount = if (isCategory) extractCountBadge(element) else null
        )
    }

    private fun extractMeaningfulContentLinks(
        document: Document,
        baseUrl: String,
        baseHost: String
    ): List<MediaPost> {
        val results = mutableListOf<MediaPost>()
        document.select("main a[href], article a[href], body a[href]").forEachIndexed { idx, anchor ->
            if (isInsideChromeOrNav(anchor)) return@forEachIndexed
            val text = anchor.text().trim().ifEmpty { anchor.attr("title").trim() }
            if (text.length !in 4..120) return@forEachIndexed
            if (isBoilerplateTitle(text)) return@forEachIndexed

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

            val path = resolved.substringAfter(norm.baseOrigin).trim('/')
            if (path.length < 2) return@forEachIndexed

            val imgUrl = extractImageFromElement(anchor, baseUrl)
                ?: anchor.parent()?.let { extractImageFromElement(it, baseUrl) }

            val isCategory = classifyAsCategoryCard(resolved, text, anchor, baseUrl)
            val inferredType = if (isCategory) ContentType.CATEGORY else inferContentTypeFromUrlAndText(resolved, text)
            results.add(
                MediaPost(
                    id = "link_${resolved.hashCode()}_$idx",
                    title = text,
                    imageUrl = imgUrl,
                    contentUrl = resolved,
                    contentType = inferredType,
                    isCategory = isCategory,
                    itemCount = if (isCategory) extractCountBadge(anchor) else null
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
            // Prioritize lazy-loaded real poster attributes ahead of placeholder src values
            val lazyCandidates = listOf(
                img.attr("data-src"),
                img.attr("data-original"),
                img.attr("data-lazy-src"),
                img.attr("data-ll-src"),
                img.attr("data-poster"),
                img.attr("data-thumb"),
                img.attr("data-url"),
                extractFirstSrcsetUrl(img.attr("data-srcset")),
                extractFirstSrcsetUrl(img.attr("srcset")),
                img.attr("src")
            )
            for (raw in lazyCandidates) {
                val clean = raw.trim()
                if (clean.isNotEmpty() && !isPlaceholderImageUrl(clean)) {
                    DomainNormalizer.resolveRelativeUrl(baseUrl, clean)?.let { return it }
                }
            }
        }

        val sourceEl = element.selectFirst("picture source[data-srcset], picture source[srcset]")
        if (sourceEl != null) {
            val first = extractFirstSrcsetUrl(sourceEl.attr("data-srcset").ifBlank { sourceEl.attr("srcset") })
            if (first.isNotEmpty() && !isPlaceholderImageUrl(first)) {
                DomainNormalizer.resolveRelativeUrl(baseUrl, first)?.let { return it }
            }
        }

        // Check data-bg / data-background / data-poster attributes on card or child wrapper
        val bgAttrEl = element.takeIf {
            it.hasAttr("data-bg") || it.hasAttr("data-background") || it.hasAttr("data-poster")
        } ?: element.selectFirst("[data-bg], [data-background], [data-poster]")
        if (bgAttrEl != null) {
            val rawBg = bgAttrEl.attr("data-bg")
                .ifBlank { bgAttrEl.attr("data-background") }
                .ifBlank { bgAttrEl.attr("data-poster") }
                .trim()
            if (rawBg.isNotEmpty() && !isPlaceholderImageUrl(rawBg)) {
                DomainNormalizer.resolveRelativeUrl(baseUrl, rawBg)?.let { return it }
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
            if (!bgUrl.isNullOrBlank() && !isPlaceholderImageUrl(bgUrl)) {
                DomainNormalizer.resolveRelativeUrl(baseUrl, bgUrl)?.let { return it }
            }
        }

        // Check <noscript><img src="..."></noscript> lazy-load fallbacks
        val noscript = element.selectFirst("noscript")
        if (noscript != null) {
            val noscriptHtml = noscript.html().trim()
            if (noscriptHtml.contains("<img", ignoreCase = true)) {
                try {
                    val parsedImg = Jsoup.parseBodyFragment(noscriptHtml).selectFirst("img")
                    if (parsedImg != null) {
                        val nsCandidates = listOf(
                            parsedImg.attr("data-src"),
                            parsedImg.attr("data-original"),
                            extractFirstSrcsetUrl(parsedImg.attr("srcset")),
                            parsedImg.attr("src")
                        )
                        for (raw in nsCandidates) {
                            val clean = raw.trim()
                            if (clean.isNotEmpty() && !isPlaceholderImageUrl(clean)) {
                                DomainNormalizer.resolveRelativeUrl(baseUrl, clean)?.let { return it }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        return null
    }

    private fun extractSpaLinkFromElement(element: Element): Pair<Element, String>? {
        val candidateEl = element.takeIf {
            it.hasAttr("data-href") || it.hasAttr("data-url") || it.hasAttr("data-link") || it.hasAttr("onclick")
        } ?: element.selectFirst("[data-href], [data-url], [data-link], [onclick]") ?: return null

        val attrUrl = candidateEl.attr("data-href").trim()
            .ifBlank { candidateEl.attr("data-url").trim() }
            .ifBlank { candidateEl.attr("data-link").trim() }
        if (attrUrl.isNotEmpty() && !attrUrl.startsWith("javascript:", ignoreCase = true) && attrUrl != "#") {
            return candidateEl to attrUrl
        }

        val onclick = candidateEl.attr("onclick").trim()
        if (onclick.isNotEmpty()) {
            val match = ONCLICK_URL_REGEX.find(onclick)
            val target = match?.groupValues?.getOrNull(1)?.trim()
            if (!target.isNullOrBlank()) {
                return candidateEl to target
            }
        }
        return null
    }

    private fun isInsideChromeOrNav(element: Element): Boolean {
        var current: Element? = element
        while (current != null) {
            val tag = current.tagName().lowercase(Locale.ROOT)
            if (tag in CHROME_ANCESTOR_TAGS) return true
            val role = current.attr("role").lowercase(Locale.ROOT)
            if (role in CHROME_ROLE_VALUES) return true
            val clsAndId = "${current.className()} ${current.id()}".lowercase(Locale.ROOT)
            if (CHROME_CLASS_TOKENS.any { clsAndId.contains(it) }) return true
            current = current.parent()
        }
        return false
    }

    private fun isBoilerplateTitle(title: String): Boolean {
        val lower = title.trim().lowercase(Locale.ROOT)
        if (lower in BOILERPLATE_LINK_WORDS) return true
        // Reject pure numeric pagination buttons ("1", "2", "»")
        if (lower.all { it.isDigit() || it in setOf('«', '»', '‹', '›', '>', '<', '.', ' ') }) return true
        return false
    }

    private fun isPlaceholderImageUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return PLACEHOLDER_IMAGE_TOKENS.any { lower.contains(it) }
    }

    private fun extractFirstSrcsetUrl(srcset: String): String {
        if (srcset.isBlank()) return ""
        return srcset.substringBefore(',').trim().substringBefore(' ').trim()
    }

    private fun classifyAsCategoryCard(
        resolvedUrl: String,
        title: String,
        element: Element,
        pageBaseUrl: String
    ): Boolean {
        if (UniversalCategoryExtractor.looksLikeCategoryUrl(resolvedUrl, title)) return true

        val lowerUrl = resolvedUrl.lowercase(Locale.ROOT)
        val hasExplicitPlaySignal = listOf("/watch/", "/play/", "/embed/", "/episode/", "/ep/", "/video/").any {
            lowerUrl.contains(it)
        }
        if (hasExplicitPlaySignal) return false

        // Check DOM classes on the card or its immediate container (e.g. .category-card, .cat-item, .genre-box)
        val selfAndParentClasses = buildString {
            append(element.className()).append(' ').append(element.id()).append(' ')
            element.parent()?.let { p -> append(p.className()).append(' ').append(p.id()).append(' ') }
            element.parent()?.parent()?.let { gp -> append(gp.className()).append(' ').append(gp.id()) }
        }.lowercase(Locale.ROOT)
        if (listOf("category-card", "cat-card", "cat-item", "cat_item", "category-item", "categories-list", "genre-card", "genre-item", "tag-card", "channel-card")
                .any { selfAndParentClasses.contains(it) }
        ) {
            return true
        }

        // If the page itself is a Categories directory (e.g. /categories, /genres) and card links to a short slug
        if (UniversalCategoryExtractor.looksLikeCategoryDirectoryPage(pageBaseUrl)) {
            val pathSegments = try {
                java.net.URI(resolvedUrl).path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
            } catch (_: Exception) {
                emptyList()
            }
            if (pathSegments.size in 1..2 && title.length <= 42) {
                return true
            }
        }
        return false
    }

    private fun extractCountBadge(element: Element): Int? {
        val badgeText = element.selectFirst("[class~=(?i)(count|badge|total|num|videos)], small")?.text()
            ?: return null
        val digits = Regex("""\b(\d{1,6})\b""").find(badgeText)?.groupValues?.getOrNull(1)
        return digits?.toIntOrNull()?.takeIf { it > 0 }
    }

    private fun inferContentTypeFromUrlAndText(url: String, title: String): ContentType {
        if (UniversalCategoryExtractor.looksLikeCategoryUrl(url, title)) {
            return ContentType.CATEGORY
        }
        val lower = "$url $title".lowercase(Locale.ROOT)
        return when {
            lower.contains("/movie") || lower.contains("/film") -> ContentType.MOVIE
            lower.contains("/show") || lower.contains("/series") || lower.contains("/tv") || lower.contains("/anime") || lower.contains("season") -> ContentType.SERIES
            lower.contains("/episode") || lower.contains("ep-") || lower.contains("/ep/") -> ContentType.EPISODE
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
