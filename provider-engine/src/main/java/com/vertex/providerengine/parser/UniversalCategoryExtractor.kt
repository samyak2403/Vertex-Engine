package com.vertex.providerengine.parser

import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.network.DomainNormalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.Locale

/**
 * Universal multi-source category and sub-category extractor that works across
 * traditional HTML websites, streaming portals, WordPress REST sites, SPA hydration
 * payloads (__NEXT_DATA__, __NUXT__), section-based homepages, and <select> filter menus.
 */
object UniversalCategoryExtractor {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val MEDIA_CATEGORY_HINTS = listOf(
        "movie", "movies", "film", "films", "cinema", "bollywood", "hollywood", "south",
        "show", "shows", "series", "tv", "web-series", "webseries", "drama", "dramas", "kdrama",
        "comedy", "action", "thriller", "horror", "romance", "sci-fi", "scifi", "fantasy",
        "adventure", "crime", "mystery", "animation", "cartoon", "anime", "donghua", "manga",
        "documentary", "docs", "kids", "family", "music", "live", "iptv", "news", "sports",
        "originals", "trending", "popular", "featured", "latest", "recent", "new", "top",
        "rated", "imdb", "videos", "video", "watch", "browse", "catalog", "catalogue",
        "channels", "channel", "podcasts", "podcast", "articles", "categories", "category",
        "genre", "genres", "tag", "tags", "collection", "collections", "country", "language",
        "hindi", "english", "tamil", "telugu", "korean", "japanese", "chinese", "spanish",
        "dubbed", "subbed", "dual-audio", "4k", "hd", "uhd", "shorts", "clips", "trailers"
    )

    private val CATEGORY_URL_SEGMENTS = listOf(
        "/category/", "/categories/", "/cat/", "/genre/", "/genres/", "/tag/", "/tags/",
        "/type/", "/section/", "/channel/", "/channels/", "/collection/", "/collections/",
        "/browse/", "/discover/", "/movies", "/movie", "/series", "/tv", "/shows", "/anime",
        "/drama", "/videos", "/films", "/live", "/sports", "/music", "/kids", "/country/",
        "/language/", "/year/", "/trending", "/popular", "/latest", "/top", "/featured",
        "/filter", "?genre=", "?category=", "?cat=", "?type=", "?tag=", "?section="
    )

    private val BOILERPLATE_TEXT = setOf(
        "home", "homepage", "index", "login", "log in", "sign in", "signin", "sign up", "signup",
        "register", "join", "account", "my account", "profile", "settings", "preferences",
        "dmca", "privacy", "privacy policy", "terms", "terms of use", "terms of service", "tos",
        "cookie", "cookie policy", "contact", "contact us", "about", "about us", "faq", "faqs",
        "help", "support", "feedback", "report", "search", "download", "download app", "app",
        "apk", "android app", "ios app", "discord", "telegram", "facebook", "twitter", "x",
        "instagram", "youtube", "tiktok", "reddit", "whatsapp", "rss", "sitemap", "request",
        "donate", "vip", "premium", "subscribe", "subscription", "pricing", "plans", "advertise",
        "ads", "disclaimer", "copyright", "legal", "careers", "jobs", "press", "blog",
        "next", "prev", "previous", "first", "last", "back", "more", "view all", "see all",
        "show all", "all", "close", "menu", "skip to content", "skip to main content",
        "dark mode", "light mode", "random", "bookmark", "bookmarks", "watchlist", "history",
        "favorites", "favourites", "notifications"
    )

    private val BOILERPLATE_URL_SUBSTRINGS = listOf(
        "/login", "/logout", "/register", "/signin", "/signup", "/auth", "/account", "/profile",
        "/user/", "/users/", "/settings", "/dmca", "/privacy", "/terms", "/tos", "/contact",
        "/about", "/faq", "/help", "/support", "/advertise", "/disclaimer", "/copyright",
        "/wp-login", "/wp-admin", "/cart", "/checkout", "/pricing", "/subscribe", "/vip",
        "/telegram", "/discord", "/facebook", "/twitter", "/instagram", "/sitemap", "/feed"
    )

    private val VIEW_ALL_REGEX = Regex(
        """^(view\s*all|see\s*all|show\s*all|browse\s*all|more|all\s+.*|explore\s*all|→|»|>)$""",
        RegexOption.IGNORE_CASE
    )

    private val PAGINATION_URL_REGEX = Regex(
        """(/page/\d+/?$|[?&](page|p|paged)=\d+(&|$))""",
        RegexOption.IGNORE_CASE
    )

    private val NUMERIC_OR_PAGER_TEXT_REGEX = Regex("""^(\d+|«|»|‹|›|<|>|\.{2,}|page\s*\d+)$""", RegexOption.IGNORE_CASE)

    private val NON_HTML_ASSET_EXTENSIONS = listOf(
        ".jpg", ".jpeg", ".png", ".gif", ".webp", ".svg", ".ico", ".css", ".js",
        ".pdf", ".zip", ".rar", ".apk", ".exe", ".mp4", ".m3u8", ".mpd", ".webm", ".mkv", ".mp3"
    )

    private val HYDRATION_CATEGORY_KEYS = setOf(
        "categories", "category", "genres", "genre", "collections", "collection",
        "channels", "channel", "sections", "section", "tabs", "menu", "menus",
        "nav", "navitems", "navigation", "tags", "topics", "playlists", "catalogs", "filters"
    )

    private data class ScoredCategory(
        val item: CatalogItem,
        val score: Int
    )

    /**
     * Extracts all discoverable categories from an HTML document and its embedded scripts.
     */
    fun extractFromDocument(
        document: Document,
        rawHtml: String,
        baseUrl: String,
        maxItems: Int = 40
    ): List<CatalogItem> {
        val baseHost = extractHost(baseUrl) ?: return emptyList()
        val normalizedBase = normalizeCompareUrl(baseUrl)
        val candidates = mutableListOf<ScoredCategory>()

        // 1. Primary navigation, headers, sidebars, drawers, mega-menus
        val navSelector = "header a[href], nav a[href], [role=navigation] a[href], " +
            "[class~=(?i)(menu|nav|drawer|dropdown|sidebar)] a[href], aside a[href]"
        document.select(navSelector).forEachIndexed { idx, anchor ->
            evaluateAnchor(
                anchor = anchor,
                baseUrl = baseUrl,
                baseHost = baseHost,
                normalizedBase = normalizedBase,
                defaultGroup = "Navigation",
                baseBonus = 22,
                idx = idx
            )?.let { candidates.add(it) }
        }

        // 2. Dedicated genre, category, tag, topic, year, country, language lists
        val taxonomySelector = "[class~=(?i)(genre|categor|cat-|\\bcat\\b|-cat|tag|filter|topic|browse|collection|channel|country|language)] a[href], " +
            "[id~=(?i)(genre|categor|tag|filter|topic|browse|collection|channel|country|language)] a[href]"
        document.select(taxonomySelector).forEachIndexed { idx, anchor ->
            val group = classifyTaxonomyGroup(anchor)
            evaluateAnchor(
                anchor = anchor,
                baseUrl = baseUrl,
                baseHost = baseHost,
                normalizedBase = normalizedBase,
                defaultGroup = group,
                baseBonus = 30,
                idx = idx
            )?.let { candidates.add(it) }
        }

        // 3. Homepage / page section headings paired with "View All" or linked headings
        candidates.addAll(extractSectionHeadingCategories(document, baseUrl, baseHost, normalizedBase))

        // 4. <select> dropdowns containing category/genre URLs or filter params
        candidates.addAll(extractSelectDropdownCategories(document, baseUrl, baseHost, normalizedBase))

        // 5. Embedded SPA hydration JSON category lists (__NEXT_DATA__, __NUXT__, application/json)
        candidates.addAll(extractHydrationCategories(document, rawHtml, baseUrl, baseHost, normalizedBase))

        return finalizeCandidates(candidates, maxItems)
    }

    /**
     * Extracts sub-categories or refinement filters found on a clicked category page,
     * excluding the current category URL and top-level site chrome duplicates.
     */
    fun extractSubCategories(
        document: Document,
        rawHtml: String,
        currentUrl: String,
        parentBaseUrl: String,
        existingPrimaryUrls: Set<String> = emptySet(),
        maxItems: Int = 24
    ): List<CatalogItem> {
        val baseHost = extractHost(currentUrl) ?: extractHost(parentBaseUrl) ?: return emptyList()
        val normCurrent = normalizeCompareUrl(currentUrl)
        val normBase = normalizeCompareUrl(parentBaseUrl)
        val normalizedExisting = existingPrimaryUrls.map { normalizeCompareUrl(it) }.toSet()
        val candidates = mutableListOf<ScoredCategory>()

        // Focus on content-area filters, sub-navs, genre clouds, pills, tabs, and dropdowns
        val contentRoot: Element = document.selectFirst("main, [role=main], #main, #content, .main-content, .content")
            ?: document.body()

        val subSelectors = "[class~=(?i)(subcat|sub-cat|genre|filter|chip|pill|tab|categor|tag|year|sort|country|language|alpha|letter)] a[href], " +
            "[id~=(?i)(subcat|sub-cat|genre|filter|categor|tag|year|sort|country|language)] a[href], " +
            "aside a[href]"

        contentRoot.select(subSelectors).forEachIndexed { idx, anchor ->
            val evaluated = evaluateAnchor(
                anchor = anchor,
                baseUrl = currentUrl,
                baseHost = baseHost,
                normalizedBase = normBase,
                defaultGroup = "Sub-Categories",
                baseBonus = 28,
                idx = idx,
                allowQueryFilters = true
            ) ?: return@forEachIndexed

            val normTarget = normalizeCompareUrl(evaluated.item.filter)
            if (normTarget == normCurrent || normTarget == normBase) return@forEachIndexed
            if (normTarget in normalizedExisting) return@forEachIndexed
            candidates.add(evaluated)
        }

        // Also check <select> filter dropdowns on the category page
        extractSelectDropdownCategories(document, currentUrl, baseHost, normBase)
            .filter {
                val n = normalizeCompareUrl(it.item.filter)
                n != normCurrent && n != normBase && n !in normalizedExisting
            }
            .forEach { candidates.add(it.copy(item = it.item.copy(group = "Filters"))) }

        // Check section headings on hub pages (e.g., /genres page with linked genre headings)
        extractSectionHeadingCategories(document, currentUrl, baseHost, normBase)
            .filter {
                val n = normalizeCompareUrl(it.item.filter)
                n != normCurrent && n != normBase && n !in normalizedExisting
            }
            .forEach { candidates.add(it.copy(item = it.item.copy(group = "Sub-Categories"))) }

        // If the page is a dedicated category hub (e.g., /genres, /categories) with minimal videos,
        // also accept clean links inside main content grids that look like category slugs
        if (candidates.size < 4 && looksLikeCategoryHubUrl(currentUrl)) {
            contentRoot.select("a[href]").forEachIndexed { idx, anchor ->
                val evaluated = evaluateAnchor(
                    anchor = anchor,
                    baseUrl = currentUrl,
                    baseHost = baseHost,
                    normalizedBase = normBase,
                    defaultGroup = "Sub-Categories",
                    baseBonus = 18,
                    idx = idx,
                    allowQueryFilters = true
                ) ?: return@forEachIndexed
                val normTarget = normalizeCompareUrl(evaluated.item.filter)
                if (normTarget != normCurrent && normTarget != normBase && normTarget !in normalizedExisting) {
                    candidates.add(evaluated)
                }
            }
        }

        // Include hydration categories specific to this category page
        extractHydrationCategories(document, rawHtml, currentUrl, baseHost, normBase)
            .filter {
                val n = normalizeCompareUrl(it.item.filter)
                n != normCurrent && n != normBase && n !in normalizedExisting
            }
            .forEach { candidates.add(it.copy(item = it.item.copy(group = "Sub-Categories"))) }

        return finalizeCandidates(candidates, maxItems)
    }

    /**
     * Parses a WordPress REST `/wp-json/wp/v2/categories` JSON payload into clickable CatalogItems.
     */
    fun parseWordPressCategoriesJson(
        rawJson: String,
        baseUrl: String,
        postsApiBaseUrl: String? = null
    ): List<CatalogItem> {
        val root = try {
            json.parseToJsonElement(rawJson)
        } catch (_: Exception) {
            return emptyList()
        }
        val array = root as? JsonArray ?: return emptyList()
        val results = mutableListOf<CatalogItem>()

        array.forEachIndexed { idx, element ->
            val obj = element as? JsonObject ?: return@forEachIndexed
            val id = obj["id"]?.let { (it as? JsonPrimitive)?.intOrNull }
            val name = obj["name"]?.let { (it as? JsonPrimitive)?.contentOrNull }?.trim().orEmpty()
            val count = obj["count"]?.let { (it as? JsonPrimitive)?.intOrNull }
            val link = obj["link"]?.let { (it as? JsonPrimitive)?.contentOrNull }?.trim()
            val slug = obj["slug"]?.let { (it as? JsonPrimitive)?.contentOrNull }?.trim()

            if (name.length !in 2..40) return@forEachIndexed
            if (name.equals("Uncategorized", ignoreCase = true)) return@forEachIndexed
            if (count != null && count <= 0) return@forEachIndexed

            val filterUrl = when {
                !postsApiBaseUrl.isNullOrBlank() && id != null -> {
                    PaginationParser.appendOrReplaceQueryParam(postsApiBaseUrl, "categories", id.toString())
                }
                !link.isNullOrBlank() -> DomainNormalizer.resolveRelativeUrl(baseUrl, link)
                !slug.isNullOrBlank() -> DomainNormalizer.resolveRelativeUrl(baseUrl, "/category/$slug/")
                else -> null
            } ?: return@forEachIndexed

            val safeSlug = (slug ?: name).lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "wp-$idx" }
            results.add(
                CatalogItem(
                    id = "wp_cat_${id ?: safeSlug}",
                    title = decodeBasicHtmlEntities(name),
                    category = decodeBasicHtmlEntities(name),
                    filter = filterUrl,
                    page = 1,
                    sourceUrl = link ?: filterUrl,
                    itemCount = count,
                    group = "Categories"
                )
            )
        }

        return results.sortedByDescending { it.itemCount ?: 0 }.take(30)
    }

    /**
     * Associates extracted MediaPosts with their nearest enclosing section heading
     * (e.g., "Trending Movies", "Latest Episodes") when posts lack an explicit category label.
     * This enables grouped Home Rails even on sites without separate category URLs.
     */
    fun enrichPostsWithSectionHeadings(
        document: Document,
        baseUrl: String,
        posts: List<MediaPost>
    ): List<MediaPost> {
        if (posts.isEmpty()) return posts

        // Map normalized link URL -> enclosing section heading title
        val urlToSection = HashMap<String, String>()
        val sections = document.select("section, [class~=(?i)(section|row|shelf|block|widget|carousel|slider)]")
        for (section in sections) {
            val heading = section.selectFirst("h1, h2, h3, h4, [class~=(?i)(section-title|block-title|widget-title|row-title)]")
                ?: continue
            val headingTitle = cleanCategoryLabel(heading.text()) ?: continue
            if (headingTitle.lowercase(Locale.ROOT) in BOILERPLATE_TEXT) continue

            val anchors = section.select("a[href]")
            if (anchors.size !in 2..60) continue
            for (a in anchors) {
                val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, a.attr("href")) ?: continue
                val key = normalizeCompareUrl(resolved)
                urlToSection.putIfAbsent(key, headingTitle)
            }
        }

        if (urlToSection.isEmpty()) return posts

        return posts.map { post ->
            if (!post.category.isNullOrBlank()) {
                post
            } else {
                val matched = urlToSection[normalizeCompareUrl(post.contentUrl)]
                if (!matched.isNullOrBlank()) post.copy(category = matched) else post
            }
        }
    }

    private fun extractSectionHeadingCategories(
        document: Document,
        baseUrl: String,
        baseHost: String,
        normalizedBase: String
    ): List<ScoredCategory> {
        val result = mutableListOf<ScoredCategory>()
        val headings = document.select("h1, h2, h3, h4, [class~=(?i)(section-title|heading|row-title|block-title)]")

        headings.forEachIndexed { idx, heading ->
            val rawHeadingText = cleanCategoryLabel(heading.text())
            // Case A: Heading itself contains a link (<h2><a href="/trending">Trending Now</a></h2>)
            val innerLink = heading.selectFirst("a[href]")
            if (innerLink != null) {
                val linkText = cleanCategoryLabel(innerLink.text()) ?: rawHeadingText
                if (linkText != null) {
                    buildCandidateFromTextAndHref(
                        label = linkText,
                        href = innerLink.attr("href"),
                        baseUrl = baseUrl,
                        baseHost = baseHost,
                        normalizedBase = normalizedBase,
                        group = "Sections",
                        score = 34,
                        idx = idx,
                        requireHint = false
                    )?.let { result.add(it) }
                }
                return@forEachIndexed
            }

            if (rawHeadingText == null) return@forEachIndexed

            // Case B: Heading has a sibling or parent-container "View All / More" anchor
            val parent = heading.parent()
            val candidateAnchors = buildList {
                heading.nextElementSibling()?.let { sib ->
                    if (sib.tagName().equals("a", ignoreCase = true)) add(sib)
                    else sib.selectFirst("a[href]")?.let { add(it) }
                }
                parent?.select("> a[href]")?.forEach { add(it) }
            }

            val viewAllAnchor = candidateAnchors.firstOrNull { a ->
                val aText = a.text().trim()
                aText.isEmpty() || VIEW_ALL_REGEX.matches(aText) || aText.lowercase(Locale.ROOT).contains("all") || aText.lowercase(Locale.ROOT).contains("more")
            }

            if (viewAllAnchor != null) {
                buildCandidateFromTextAndHref(
                    label = rawHeadingText,
                    href = viewAllAnchor.attr("href"),
                    baseUrl = baseUrl,
                    baseHost = baseHost,
                    normalizedBase = normalizedBase,
                    group = "Sections",
                    score = 38,
                    idx = idx,
                    requireHint = false
                )?.let { result.add(it) }
            }
        }

        return result
    }

    private fun extractSelectDropdownCategories(
        document: Document,
        baseUrl: String,
        baseHost: String,
        normalizedBase: String
    ): List<ScoredCategory> {
        val result = mutableListOf<ScoredCategory>()
        val selects = document.select("select")

        selects.forEachIndexed { sIdx, select ->
            val attrs = "${select.attr("name")} ${select.attr("id")} ${select.className()}".lowercase(Locale.ROOT)
            val paramName = select.attr("name").ifBlank { select.attr("id") }.trim()
            val looksLikeCategorySelect = listOf("cat", "genre", "type", "section", "channel", "country", "lang", "year", "topic", "filter", "browse")
                .any { attrs.contains(it) }

            val options = select.select("option[value]")
            if (options.size < 2) return@forEachIndexed

            options.forEachIndexed { oIdx, option ->
                val rawValue = option.attr("value").trim()
                val label = cleanCategoryLabel(option.text()) ?: return@forEachIndexed
                if (rawValue.isBlank() || rawValue == "#" || rawValue == "0" || rawValue.equals("all", ignoreCase = true)) {
                    return@forEachIndexed
                }

                val targetHref = when {
                    rawValue.startsWith("http://") || rawValue.startsWith("https://") || rawValue.startsWith("/") -> rawValue
                    rawValue.startsWith("?") -> rawValue
                    looksLikeCategorySelect && paramName.isNotBlank() && rawValue.length in 1..40 -> {
                        PaginationParser.appendOrReplaceQueryParam(baseUrl, paramName, rawValue)
                    }
                    else -> null
                } ?: return@forEachIndexed

                buildCandidateFromTextAndHref(
                    label = label,
                    href = targetHref,
                    baseUrl = baseUrl,
                    baseHost = baseHost,
                    normalizedBase = normalizedBase,
                    group = "Filters",
                    score = if (looksLikeCategorySelect) 26 else 16,
                    idx = sIdx * 100 + oIdx,
                    requireHint = !looksLikeCategorySelect,
                    allowQueryFilters = true
                )?.let { result.add(it) }
            }
        }

        return result
    }

    private fun extractHydrationCategories(
        document: Document,
        rawHtml: String,
        baseUrl: String,
        baseHost: String,
        normalizedBase: String
    ): List<ScoredCategory> {
        val results = mutableListOf<ScoredCategory>()
        val jsonPayloads = mutableListOf<String>()

        document.select("script#__NEXT_DATA__, script#__NUXT_DATA__, script[type=application/json], script[type=application/state+json]")
            .forEach { script ->
                val data = script.data().trim()
                if (data.length in 20..700_000 && (data.startsWith("{") || data.startsWith("["))) {
                    jsonPayloads.add(data)
                }
            }

        // Also check common window.__STATE__ inline JSON assignments
        if (jsonPayloads.isEmpty() && rawHtml.contains("__INITIAL_STATE__")) {
            val m = Regex("""window\.__INITIAL_STATE__\s*=\s*(\{.+?\})\s*;?\s*</script>""", RegexOption.DOT_MATCHES_ALL)
                .find(rawHtml)
            m?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.length in 20..500_000 }?.let { jsonPayloads.add(it) }
        }

        for (payload in jsonPayloads) {
            val root = try {
                json.parseToJsonElement(payload)
            } catch (_: Exception) {
                continue
            }
            walkJsonForCategories(
                element = root,
                parentKey = null,
                baseUrl = baseUrl,
                baseHost = baseHost,
                normalizedBase = normalizedBase,
                out = results,
                depth = 0
            )
            if (results.size >= 30) break
        }

        return results
    }

    private fun walkJsonForCategories(
        element: JsonElement,
        parentKey: String?,
        baseUrl: String,
        baseHost: String,
        normalizedBase: String,
        out: MutableList<ScoredCategory>,
        depth: Int
    ) {
        if (depth > 6 || out.size >= 40) return
        when (element) {
            is JsonObject -> {
                for ((key, value) in element) {
                    val lowerKey = key.lowercase(Locale.ROOT)
                    if (value is JsonArray && lowerKey in HYDRATION_CATEGORY_KEYS) {
                        extractCategoryArrayFromJson(value, lowerKey, baseUrl, baseHost, normalizedBase, out)
                    } else if (value is JsonObject || value is JsonArray) {
                        walkJsonForCategories(value, lowerKey, baseUrl, baseHost, normalizedBase, out, depth + 1)
                    }
                }
            }
            is JsonArray -> {
                if (parentKey != null && parentKey in HYDRATION_CATEGORY_KEYS) {
                    extractCategoryArrayFromJson(element, parentKey, baseUrl, baseHost, normalizedBase, out)
                } else {
                    element.take(15).forEach { child ->
                        if (child is JsonObject || child is JsonArray) {
                            walkJsonForCategories(child, parentKey, baseUrl, baseHost, normalizedBase, out, depth + 1)
                        }
                    }
                }
            }
            else -> Unit
        }
    }

    private fun extractCategoryArrayFromJson(
        array: JsonArray,
        sourceKey: String,
        baseUrl: String,
        baseHost: String,
        normalizedBase: String,
        out: MutableList<ScoredCategory>
    ) {
        val defaultPrefix = when {
            sourceKey.contains("genre") -> "/genre/"
            sourceKey.contains("tag") -> "/tag/"
            sourceKey.contains("channel") -> "/channel/"
            sourceKey.contains("collection") -> "/collection/"
            else -> "/category/"
        }

        array.take(35).forEachIndexed { idx, item ->
            val obj = item as? JsonObject ?: return@forEachIndexed
            val title = firstString(obj, "title", "name", "label", "categoryName", "genreName")
                ?.let { cleanCategoryLabel(it) } ?: return@forEachIndexed
            val directHref = firstString(obj, "url", "href", "link", "path", "route", "permalink")
            val slug = firstString(obj, "slug", "handle", "code")
            val href = directHref ?: slug?.let { "$defaultPrefix${it.trimStart('/')}" } ?: return@forEachIndexed
            val count = firstInt(obj, "count", "itemCount", "total", "videoCount", "movieCount")

            buildCandidateFromTextAndHref(
                label = title,
                href = href,
                baseUrl = baseUrl,
                baseHost = baseHost,
                normalizedBase = normalizedBase,
                group = if (sourceKey.contains("genre")) "Genres" else "Categories",
                score = 32,
                idx = idx,
                itemCount = count,
                requireHint = false,
                allowQueryFilters = true
            )?.let { out.add(it) }
        }
    }

    private fun evaluateAnchor(
        anchor: Element,
        baseUrl: String,
        baseHost: String,
        normalizedBase: String,
        defaultGroup: String,
        baseBonus: Int,
        idx: Int,
        allowQueryFilters: Boolean = false
    ): ScoredCategory? {
        val rawHref = anchor.attr("href").trim()
        if (rawHref.isEmpty() || rawHref.startsWith("#") || rawHref.startsWith("javascript:", true) ||
            rawHref.startsWith("mailto:", true) || rawHref.startsWith("tel:", true)
        ) {
            return null
        }

        val label = cleanCategoryLabel(anchor.text())
            ?: cleanCategoryLabel(anchor.attr("title"))
            ?: cleanCategoryLabel(anchor.attr("aria-label"))
            ?: return null

        val inNav = anchor.parents().any { it.tagName().equals("nav", ignoreCase = true) || it.attr("role").equals("navigation", ignoreCase = true) }
        val inTaxonomyContainer = anchor.parents().any { parent ->
            val cls = "${parent.className()} ${parent.id()}".lowercase(Locale.ROOT)
            cls.contains("genre") || cls.contains("categor") || cls.contains("filter") || cls.contains("tag") || cls.contains("topic")
        }

        val countHint = extractTrailingBadgeCount(anchor)

        return buildCandidateFromTextAndHref(
            label = label,
            href = rawHref,
            baseUrl = baseUrl,
            baseHost = baseHost,
            normalizedBase = normalizedBase,
            group = defaultGroup,
            score = baseBonus + (if (inNav) 8 else 0) + (if (inTaxonomyContainer) 10 else 0),
            idx = idx,
            itemCount = countHint,
            requireHint = !(inNav || inTaxonomyContainer),
            allowQueryFilters = allowQueryFilters
        )
    }

    private fun buildCandidateFromTextAndHref(
        label: String,
        href: String,
        baseUrl: String,
        baseHost: String,
        normalizedBase: String,
        group: String,
        score: Int,
        idx: Int,
        itemCount: Int? = null,
        requireHint: Boolean = true,
        allowQueryFilters: Boolean = false
    ): ScoredCategory? {
        val cleanedLabel = cleanCategoryLabel(label) ?: return null
        val lowerText = cleanedLabel.lowercase(Locale.ROOT)

        if (lowerText in BOILERPLATE_TEXT) return null
        if (NUMERIC_OR_PAGER_TEXT_REGEX.matches(cleanedLabel)) return null

        val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, href) ?: return null
        val normResolved = normalizeCompareUrl(resolved)
        if (normResolved == normalizedBase) return null

        val targetHost = extractHost(resolved) ?: return null
        if (!DomainNormalizer.isSameOriginOrSubdomain(baseHost, targetHost)) return null

        val lowerUrl = resolved.lowercase(Locale.ROOT)
        if (BOILERPLATE_URL_SUBSTRINGS.any { lowerUrl.contains(it) }) return null
        if (NON_HTML_ASSET_EXTENSIONS.any { lowerUrl.substringBefore('?').endsWith(it) }) return null
        if (PAGINATION_URL_REGEX.containsMatchIn(lowerUrl)) return null
        if (!allowQueryFilters && lowerUrl.contains("?s=") || lowerUrl.contains("?q=")) return null

        val hasUrlCategorySignal = CATEGORY_URL_SEGMENTS.any { lowerUrl.contains(it) }
        val hasTextHint = MEDIA_CATEGORY_HINTS.any { hint ->
            lowerText == hint || lowerText.contains(hint) || lowerUrl.contains("/$hint")
        }

        if (requireHint && !hasUrlCategorySignal && !hasTextHint) return null

        var finalScore = score
        if (hasUrlCategorySignal) finalScore += 18
        if (hasTextHint) finalScore += 14
        if (cleanedLabel.split(' ').size in 1..3) finalScore += 5
        if (itemCount != null && itemCount > 0) finalScore += 6

        val slug = lowerText.replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "cat-$idx" }
        val isGenreCategory = group in setOf("Genres", "Tags", "Countries", "Languages", "Years") ||
            listOf("/genre/", "/genres/", "/tag/", "/tags/", "/country/", "/language/", "/year/", "?genre=", "?tag=").any {
                lowerUrl.contains(it)
            } || lowerText in setOf(
                "action", "adventure", "animation", "biography", "comedy", "crime",
                "documentary", "drama", "family", "fantasy", "history", "horror",
                "music", "musical", "mystery", "romance", "sci-fi", "scifi", "sport",
                "sports", "thriller", "war", "western", "cyberpunk", "superhero"
            )
        val effectiveGroup = if (isGenreCategory && group == "Navigation") "Genres" else group
        val item = CatalogItem(
            id = "cat_${slug}_${resolved.hashCode()}",
            title = cleanedLabel,
            category = cleanedLabel,
            filter = resolved,
            page = 1,
            sourceUrl = resolved,
            itemCount = itemCount,
            group = effectiveGroup,
            isHome = false,
            isGenre = isGenreCategory
        )
        return ScoredCategory(item = item, score = finalScore)
    }

    private fun finalizeCandidates(candidates: List<ScoredCategory>, maxItems: Int): List<CatalogItem> {
        if (candidates.isEmpty()) return emptyList()

        // Keep highest-scored entry per normalized URL, then deduplicate by normalized title
        val bestByUrl = LinkedHashMap<String, ScoredCategory>()
        for (candidate in candidates) {
            val urlKey = normalizeCompareUrl(candidate.item.filter)
            val existing = bestByUrl[urlKey]
            if (existing == null || candidate.score > existing.score) {
                bestByUrl[urlKey] = candidate
            }
        }

        val seenTitles = HashSet<String>()
        return bestByUrl.values
            .sortedByDescending { it.score }
            .map { it.item }
            .filter { item -> seenTitles.add(item.title.lowercase(Locale.ROOT)) }
            .take(maxItems)
    }

    private fun classifyTaxonomyGroup(anchor: Element): String {
        val context = anchor.parents().take(3).joinToString(" ") { "${it.className()} ${it.id()}" }.lowercase(Locale.ROOT)
        return when {
            context.contains("genre") -> "Genres"
            context.contains("country") -> "Countries"
            context.contains("language") -> "Languages"
            context.contains("year") -> "Years"
            context.contains("tag") -> "Tags"
            context.contains("channel") -> "Channels"
            context.contains("collection") -> "Collections"
            else -> "Categories"
        }
    }

    fun looksLikeCategoryDirectoryPage(url: String): Boolean {
        val path = extractNormalizedPath(url)
        if (path.isEmpty() || path == "/") return false
        val segments = path.trim('/').split('/').filter { it.isNotBlank() }
        val first = segments.firstOrNull()?.lowercase(Locale.ROOT) ?: return false
        if (segments.size == 1 && first in setOf(
                "categories", "category", "cats", "cat", "genres", "genre",
                "tags", "tag", "channels", "channel", "collections", "collections",
                "browse", "discover", "topics", "types", "countries", "languages", "sections"
            )
        ) {
            return true
        }
        return looksLikeCategoryHubUrl(url) && segments.size <= 2 &&
            !segments.last().all { it.isDigit() }
    }

    /**
     * Universally classifies whether a URL points to a Category / Taxonomy / Listing page
     * (e.g., `/cat/30`, `/category/action`, `/genre/comedy`, `/movies/hindi`, `/videos/trending`,
     * `?cat=12`) rather than an individual video/movie/episode watch page.
     */
    fun looksLikeCategoryUrl(url: String, title: String? = null): Boolean {
        val lowerUrl = url.lowercase(Locale.ROOT)
        // Explicit single-media watch/playback/stream URLs are never categories
        if (NON_HTML_ASSET_EXTENSIONS.any { lowerUrl.substringBefore('?').endsWith(it) }) return false
        if (listOf("/watch/", "/watch?", "/play/", "/embed/", "/player/", "/episode/", "/ep/", "/v/").any {
                lowerUrl.contains(it)
            }
        ) {
            return false
        }

        // Explicit category/taxonomy query parameters
        if (listOf("?cat=", "&cat=", "?category=", "&category=", "?genre=", "&genre=", "?tag=", "&tag=", "?type=", "&type=", "?section=", "&section=").any {
                lowerUrl.contains(it)
            }
        ) {
            return true
        }

        val path = extractNormalizedPath(url)
        if (path.isEmpty() || path == "/") return false
        val segments = path.trim('/').split('/').filter { it.isNotBlank() }.map { it.lowercase(Locale.ROOT) }
        if (segments.isEmpty()) return false

        val first = segments[0]

        // Strong explicit taxonomy prefixes (e.g. /cat/30, /category/action, /genre/scifi, /tag/hd)
        val explicitTaxonomyRoots = setOf(
            "cat", "cats", "category", "categories", "genre", "genres",
            "tag", "tags", "channel", "channels", "collection", "collections",
            "section", "sections", "browse", "discover", "country", "countries",
            "language", "languages", "year", "years", "type", "types",
            "topic", "topics", "filter", "playlist", "playlists",
            "studio", "studios", "network", "networks", "actor", "actors",
            "star", "stars", "model", "models", "pornstar", "pornstars"
        )
        if (first in explicitTaxonomyRoots) return true
        // Nested taxonomy segment like /videos/category/action or /movies/genre/drama
        if (segments.size >= 2 && segments[1] in explicitTaxonomyRoots) return true

        // Single-segment root media directory pages (/movies, /videos, /series, /trending, /top-rated)
        val rootListingBuckets = setOf(
            "movies", "films", "videos", "series", "tv", "tv-series", "tvshows", "shows",
            "anime", "drama", "dramas", "live", "sports", "music", "kids", "cartoon", "cartoons",
            "trending", "popular", "latest", "recent", "new", "top", "top-rated", "featured",
            "most-viewed", "best", "hd", "4k", "uhd", "shorts", "clips", "documentaries",
            "bollywood", "hollywood", "south", "web-series", "webseries", "originals"
        )
        if (segments.size == 1 && first in rootListingBuckets) return true

        // Two-segment media bucket listings like /movies/action, /movies/hindi, /movies/2025, /videos/popular
        // Careful not to flag single movie pages like /movie/inception-2010 or /video/123456/my-title
        if (segments.size == 2 && first in setOf("movies", "films", "videos", "series", "shows", "tv", "anime", "drama")) {
            val second = segments[1]
            val secondClean = second.removeSuffix(".html").removeSuffix(".htm")
            val isYear = secondClean.matches(Regex("""^(19|20)\d{2}$"""))
            val isKnownTaxonomySlug = secondClean in TAXONOMY_SUB_SLUGS ||
                MEDIA_CATEGORY_HINTS.any { hint ->
                    secondClean == hint || secondClean == "${hint}s" || secondClean.startsWith("$hint-")
                }
            if (isYear || isKnownTaxonomySlug) return true

            // Short category-like slug without digits (e.g., /movies/xyz when title is short and generic)
            val cleanTitle = title?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (cleanTitle.isNotEmpty() && cleanTitle in TAXONOMY_SUB_SLUGS) return true
        }

        return false
    }

    private val TAXONOMY_SUB_SLUGS = setOf(
        "action", "adventure", "animation", "anime", "biography", "bollywood", "chinese",
        "classic", "comedy", "crime", "documentary", "drama", "dual-audio", "dubbed",
        "english", "family", "fantasy", "featured", "free", "full", "hd", "hindi", "history",
        "hollywood", "horror", "indian", "japanese", "kdrama", "kids", "korean", "latest",
        "live", "most-viewed", "mystery", "new", "originals", "popular", "punjabi", "recent",
        "romance", "sci-fi", "scifi", "short", "shorts", "south", "spanish", "sport", "sports",
        "subbed", "tamil", "telugu", "thriller", "top", "top-rated", "trending", "uhd", "4k",
        "war", "western", "best", "hot", "viral", "recommended", "all"
    )

    private fun extractNormalizedPath(url: String): String {
        return try {
            java.net.URI(url).path.orEmpty()
        } catch (_: Exception) {
            url.substringAfter("://", url).substringAfter('/', "").substringBefore('?').substringBefore('#')
                .let { if (it.isEmpty()) "" else "/$it" }
        }
    }

    private fun looksLikeCategoryHubUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return listOf("/genres", "/categories", "/cats", "/browse", "/discover", "/tags", "/channels", "/collections", "/types", "/countries")
            .any { lower.contains(it) }
    }

    private fun extractTrailingBadgeCount(anchor: Element): Int? {
        val badge = anchor.selectFirst("span[class~=(?i)(count|badge)], small, .count") ?: return null
        val digits = badge.text().replace(Regex("[^0-9]"), "")
        return digits.toIntOrNull()?.takeIf { it in 1..999_999 }
    }

    private fun cleanCategoryLabel(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        // Strip trailing counts like "Action (124)" or "Comedy 45"
        val stripped = raw
            .replace(Regex("""\s*\(\d+\)\s*$"""), "")
            .replace(Regex("""\s+\d{1,5}$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (stripped.length !in 2..36) return null
        if (stripped.count { it.isLetter() } < 2 && !stripped.matches(Regex("""^(19|20)\d{2}$"""))) return null
        return decodeBasicHtmlEntities(stripped)
    }

    private fun decodeBasicHtmlEntities(text: String): String {
        return text
            .replace("&amp;", "&")
            .replace("&#038;", "&")
            .replace("&quot;", "\"")
            .replace("&#8217;", "'")
            .replace("&#039;", "'")
    }

    private fun extractHost(url: String): String? {
        return try {
            DomainNormalizer.normalize(url).host
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeCompareUrl(url: String): String {
        return url.trim().trimEnd('/').lowercase(Locale.ROOT)
    }

    private fun firstString(obj: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val v = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun firstInt(obj: JsonObject, vararg keys: String): Int? {
        for (key in keys) {
            val v = (obj[key] as? JsonPrimitive)?.intOrNull
            if (v != null && v > 0) return v
        }
        return null
    }
}
