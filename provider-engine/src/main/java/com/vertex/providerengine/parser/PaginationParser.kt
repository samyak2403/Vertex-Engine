package com.vertex.providerengine.parser

import com.vertex.providerengine.models.PaginationInfo
import com.vertex.providerengine.models.PaginationStrategy
import com.vertex.providerengine.network.DomainNormalizer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.jsoup.nodes.Document
import java.net.URI
import java.util.Locale

object PaginationParser {

    private val PAGE_PARAM_CANDIDATES = listOf("page", "p", "pg", "pageNumber", "offset", "cursor")

    fun parseHtmlPagination(document: Document, baseUrl: String): PaginationInfo {
        // 1. Standard <link rel="next"> or <a rel="next">
        val relNext = document.selectFirst("link[rel=next][href]")?.attr("href")
            ?: document.selectFirst("a[rel=next][href]")?.attr("href")
        if (!relNext.isNullOrBlank()) {
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, relNext)
            if (resolved != null) {
                return PaginationInfo(
                    supported = true,
                    strategy = PaginationStrategy.LINK_REL_NEXT,
                    nextPageUrl = resolved,
                    pageQueryParam = detectQueryParam(resolved),
                    detectedPageUrls = listOf(resolved)
                )
            }
        }

        // 2. Look for pagination anchor links (?page=2, /page/2, "Next")
        val detectedUrls = linkedSetOf<String>()
        var nextCandidate: String? = null
        var detectedParam: String? = null
        var strategy = PaginationStrategy.NONE

        document.select("a[href]").forEach { anchor ->
            val href = anchor.attr("href").trim()
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, href) ?: return@forEach
            val text = anchor.text().trim().lowercase(Locale.ROOT)
            val param = detectQueryParam(resolved)

            if (param != null) {
                detectedUrls.add(resolved)
                if (detectedParam == null) detectedParam = param
                if (strategy == PaginationStrategy.NONE) strategy = PaginationStrategy.QUERY_PARAMETER
                if (nextCandidate == null && (text.contains("next") || text == "2" || text == "›" || text == "»")) {
                    nextCandidate = resolved
                }
            } else if (Regex("/page/\\d+/?$", RegexOption.IGNORE_CASE).containsMatchIn(resolved)) {
                detectedUrls.add(resolved)
                if (strategy == PaginationStrategy.NONE) strategy = PaginationStrategy.PATH_SEGMENT
                if (nextCandidate == null && (resolved.contains("/page/2") || text.contains("next"))) {
                    nextCandidate = resolved
                }
            }
        }

        val finalNext = nextCandidate ?: detectedUrls.firstOrNull()
        return PaginationInfo(
            supported = finalNext != null || detectedUrls.isNotEmpty(),
            strategy = strategy,
            nextPageUrl = finalNext,
            pageQueryParam = detectedParam,
            detectedPageUrls = detectedUrls.take(8)
        )
    }

    fun parseJsonPagination(root: JsonObject, baseUrl: String): PaginationInfo {
        val directNext = listOf("next", "nextPage", "next_page_url", "nextUrl", "nextLink")
            .firstNotNullOfOrNull { key ->
                (root[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
            }

        if (directNext != null) {
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, directNext)
            if (resolved != null) {
                return PaginationInfo(
                    supported = true,
                    strategy = PaginationStrategy.JSON_CURSOR,
                    nextPageUrl = resolved,
                    pageQueryParam = detectQueryParam(resolved),
                    detectedPageUrls = listOf(resolved)
                )
            }
        }

        val hasMore = (root["hasMore"] ?: root["has_more"] ?: root["hasNextPage"])
            ?.let { (it as? JsonPrimitive)?.booleanOrNull }
        val currentPage = (root["page"] ?: root["currentPage"] ?: root["current_page"])
            ?.let { (it as? JsonPrimitive)?.intOrNull }
        val totalPages = (root["totalPages"] ?: root["total_pages"] ?: root["pages"])
            ?.let { (it as? JsonPrimitive)?.intOrNull }

        val supported = hasMore == true || (currentPage != null && totalPages != null && currentPage < totalPages)
        return PaginationInfo(
            supported = supported,
            strategy = if (supported) PaginationStrategy.QUERY_PARAMETER else PaginationStrategy.NONE,
            pageQueryParam = if (supported) "page" else null
        )
    }

    fun buildPageUrl(baseUrl: String, page: Int, paginationInfo: PaginationInfo): String {
        if (page <= 1) return baseUrl
        val nextUrl = paginationInfo.nextPageUrl
        if (page == 2 && !nextUrl.isNullOrBlank() && isNextUrlScopedToBase(baseUrl, nextUrl)) {
            return nextUrl
        }
        val param = paginationInfo.pageQueryParam ?: "page"
        return when (paginationInfo.strategy) {
            PaginationStrategy.PATH_SEGMENT -> {
                val baseNoQuery = baseUrl.substringBefore('?').substringBefore('#')
                    .replace(Regex("/page/\\d+/?$", RegexOption.IGNORE_CASE), "")
                    .trimEnd('/')
                val query = baseUrl.substringAfter('?', missingDelimiterValue = "").substringBefore('#')
                if (query.isNotEmpty()) "$baseNoQuery/page/$page?$query" else "$baseNoQuery/page/$page"
            }
            else -> appendOrReplaceQueryParam(baseUrl, param, page.toString())
        }
    }

    /**
     * Generates deduplicated fallback pagination URLs when the primary page 2+ URL returns HTTP 404.
     * Covers query-param (?page=, ?p=, ?paged=, ?pg=) and path-segment (/page/N, /page/N/, /N/, /N) sites.
     */
    fun buildFallbackPageUrls(baseUrl: String, page: Int, paginationInfo: PaginationInfo): List<String> {
        if (page <= 1) return emptyList()
        val candidates = linkedSetOf<String>()
        val baseNoQuery = baseUrl.substringBefore('?').substringBefore('#')
            .replace(Regex("/page/\\d+/?$", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')
        val query = baseUrl.substringAfter('?', missingDelimiterValue = "").substringBefore('#')
        val querySuffix = if (query.isNotEmpty()) "?$query" else ""

        // Query-parameter patterns
        val paramOrder = buildList {
            paginationInfo.pageQueryParam?.let(::add)
            add("page")
            add("p")
            add("paged")
            add("pg")
        }.distinct()
        for (param in paramOrder) {
            candidates.add(appendOrReplaceQueryParam(baseUrl, param, page.toString()))
        }

        // Path-segment patterns
        candidates.add("$baseNoQuery/page/$page$querySuffix")
        candidates.add("$baseNoQuery/page/$page/$querySuffix")
        candidates.add("$baseNoQuery/$page/$querySuffix")
        candidates.add("$baseNoQuery/$page$querySuffix")

        return candidates.filterNot {
            it.trimEnd('/').equals(baseUrl.trimEnd('/'), ignoreCase = true)
        }
    }

    private fun isNextUrlScopedToBase(baseUrl: String, nextUrl: String): Boolean {
        return try {
            val baseUri = URI(baseUrl)
            val nextUri = URI(nextUrl)
            if (!baseUri.host.equals(nextUri.host, ignoreCase = true)) return false
            val basePath = baseUri.path.orEmpty().trimEnd('/')
            if (basePath.isEmpty()) return true
            val nextPath = nextUri.path.orEmpty().trimEnd('/')
            nextPath.equals(basePath, ignoreCase = true) ||
                nextPath.startsWith("$basePath/", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    fun appendOrReplaceQueryParam(url: String, key: String, value: String): String {
        return try {
            val uri = URI(url)
            val existing = uri.rawQuery
                ?.split("&")
                ?.filter { it.isNotBlank() && !it.startsWith("$key=") }
                .orEmpty()
            val newQuery = (existing + "$key=$value").joinToString("&")
            URI(uri.scheme, uri.authority, uri.path, newQuery, null).toASCIIString()
        } catch (_: Exception) {
            val separator = if (url.contains("?")) "&" else "?"
            "$url$separator$key=$value"
        }
    }

    private fun detectQueryParam(url: String): String? {
        val query = url.substringAfter('?', missingDelimiterValue = "")
        if (query.isEmpty()) return null
        val params = query.split('&').mapNotNull { part ->
            part.substringBefore('=', missingDelimiterValue = "").takeIf { it.isNotEmpty() }
        }
        return PAGE_PARAM_CANDIDATES.firstOrNull { candidate ->
            params.any { it.equals(candidate, ignoreCase = true) }
        }
    }
}
