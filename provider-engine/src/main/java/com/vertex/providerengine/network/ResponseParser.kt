package com.vertex.providerengine.network

import java.util.Locale

enum class ResponseMediaKind {
    HTML,
    JSON,
    XML,
    M3U_PLAYLIST,
    HLS_MANIFEST,
    DASH_MANIFEST,
    TEXT,
    UNSUPPORTED
}

data class HttpFetchResponse(
    val finalUrl: String,
    val statusCode: Int,
    val contentType: String?,
    val mediaKind: ResponseMediaKind,
    val body: String,
    val headers: Map<String, String>,
    val redirectChain: List<String> = emptyList(),
    val byteSize: Int = body.toByteArray(Charsets.UTF_8).size,
    val fromCache: Boolean = false
)

object ResponseParser {

    fun classifyContentType(contentType: String?, url: String, bodySample: String = ""): ResponseMediaKind {
        val normalizedType = contentType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        val lowerUrl = url.substringBefore('?').lowercase(Locale.ROOT)
        val trimmedSample = bodySample.trimStart()

        return when {
            lowerUrl.endsWith(".m3u") ||
                normalizedType == "audio/x-mpegurl" ||
                normalizedType == "audio/mpegurl" ||
                (trimmedSample.startsWith("#EXTM3U") && trimmedSample.contains("#EXTINF:") && !trimmedSample.contains("#EXT-X-TARGETDURATION") && !trimmedSample.contains("#EXT-X-STREAM-INF")) ->
                ResponseMediaKind.M3U_PLAYLIST

            normalizedType == "application/vnd.apple.mpegurl" ||
                normalizedType == "application/x-mpegurl" ||
                lowerUrl.endsWith(".m3u8") ||
                (trimmedSample.startsWith("#EXTM3U") && (trimmedSample.contains("#EXT-X-TARGETDURATION") || trimmedSample.contains("#EXT-X-STREAM-INF"))) ->
                ResponseMediaKind.HLS_MANIFEST

            normalizedType == "application/dash+xml" ||
                lowerUrl.endsWith(".mpd") ||
                trimmedSample.contains("<MPD ") ->
                ResponseMediaKind.DASH_MANIFEST

            normalizedType == "application/json" ||
                normalizedType == "application/ld+json" ||
                normalizedType.endsWith("+json") ||
                normalizedType == "text/json" ||
                (normalizedType.startsWith("text/plain") && (trimmedSample.startsWith("{") || trimmedSample.startsWith("["))) ->
                ResponseMediaKind.JSON

            normalizedType == "text/html" ||
                normalizedType == "application/xhtml+xml" ->
                ResponseMediaKind.HTML

            normalizedType == "application/xml" ||
                normalizedType == "text/xml" ||
                normalizedType == "application/rss+xml" ||
                normalizedType == "application/atom+xml" ||
                normalizedType == "application/opensearchdescription+xml" ||
                normalizedType.endsWith("+xml") ||
                trimmedSample.startsWith("<?xml") ||
                trimmedSample.startsWith("<rss") ||
                trimmedSample.startsWith("<feed") ->
                ResponseMediaKind.XML

            normalizedType.startsWith("text/") -> {
                if (trimmedSample.startsWith("#EXTM3U")) ResponseMediaKind.M3U_PLAYLIST
                else ResponseMediaKind.TEXT
            }

            normalizedType == "application/javascript" || normalizedType == "application/x-javascript" -> {
                ResponseMediaKind.TEXT
            }

            normalizedType == "application/octet-stream" || normalizedType == "binary/octet-stream" -> {
                when {
                    lowerUrl.endsWith(".m3u8") ||
                        (trimmedSample.startsWith("#EXTM3U") && (trimmedSample.contains("#EXT-X-TARGETDURATION") || trimmedSample.contains("#EXT-X-STREAM-INF"))) ->
                        ResponseMediaKind.HLS_MANIFEST
                    lowerUrl.endsWith(".m3u") || trimmedSample.startsWith("#EXTM3U") ->
                        ResponseMediaKind.M3U_PLAYLIST
                    lowerUrl.endsWith(".mpd") || trimmedSample.contains("<MPD ") ->
                        ResponseMediaKind.DASH_MANIFEST
                    lowerUrl.endsWith(".json") || trimmedSample.startsWith("{") || trimmedSample.startsWith("[") ->
                        ResponseMediaKind.JSON
                    lowerUrl.endsWith(".xml") || lowerUrl.endsWith(".rss") || lowerUrl.endsWith(".atom") ||
                        trimmedSample.startsWith("<?xml") || trimmedSample.startsWith("<rss") || trimmedSample.startsWith("<feed") ->
                        ResponseMediaKind.XML
                    lowerUrl.endsWith(".html") || lowerUrl.endsWith(".htm") ||
                        trimmedSample.startsWith("<!doctype", ignoreCase = true) ||
                        trimmedSample.startsWith("<html", ignoreCase = true) ->
                        ResponseMediaKind.HTML
                    else -> ResponseMediaKind.UNSUPPORTED
                }
            }

            normalizedType.isEmpty() -> {
                when {
                    lowerUrl.endsWith(".json") -> ResponseMediaKind.JSON
                    lowerUrl.endsWith(".xml") || lowerUrl.endsWith(".rss") || lowerUrl.endsWith(".atom") -> ResponseMediaKind.XML
                    trimmedSample.startsWith("#EXTM3U") -> ResponseMediaKind.M3U_PLAYLIST
                    else -> ResponseMediaKind.HTML
                }
            }

            else -> ResponseMediaKind.UNSUPPORTED
        }
    }

    fun isSniffableOctetStream(contentType: String?): Boolean {
        val normalized = contentType
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        return normalized == "application/octet-stream" || normalized == "binary/octet-stream"
    }

    fun decodeBody(bytes: ByteArray, contentType: String?): String {
        val headerCharset = extractCharsetFromHeader(contentType)
        if (headerCharset != null) {
            return String(bytes, headerCharset)
        }
        // Inspect first 2 KB as ASCII/ISO-8859-1 for <meta charset="..."> or xml encoding="..."
        val headSample = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        val metaCharset = extractCharsetFromMarkup(headSample)
        if (metaCharset != null) {
            return String(bytes, metaCharset)
        }
        return String(bytes, Charsets.UTF_8)
    }

    private fun extractCharsetFromHeader(contentType: String?): java.nio.charset.Charset? {
        if (contentType.isNullOrBlank()) return null
        val match = Regex("""charset\s*=\s*["']?([A-Za-z0-9._-]+)["']?""", RegexOption.IGNORE_CASE)
            .find(contentType) ?: return null
        return resolveCharsetOrNull(match.groupValues[1])
    }

    private fun extractCharsetFromMarkup(headSample: String): java.nio.charset.Charset? {
        val metaMatch = Regex(
            """<meta[^>]+charset\s*=\s*["']?\s*([A-Za-z0-9._-]+)""",
            RegexOption.IGNORE_CASE
        ).find(headSample)
            ?: Regex(
                """<\?xml[^>]+encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""",
                RegexOption.IGNORE_CASE
            ).find(headSample)
            ?: return null
        return resolveCharsetOrNull(metaMatch.groupValues[1])
    }

    private fun resolveCharsetOrNull(rawName: String): java.nio.charset.Charset? {
        val cleaned = rawName.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty() || cleaned == "utf-8" || cleaned == "utf8") return Charsets.UTF_8
        return try {
            java.nio.charset.Charset.forName(cleaned)
        } catch (_: Exception) {
            null
        }
    }

    fun maxBytesFor(kind: ResponseMediaKind, policy: NetworkSecurityPolicy): Long {
        return when (kind) {
            ResponseMediaKind.HTML -> policy.maxHtmlBytes
            ResponseMediaKind.JSON -> policy.maxJsonBytes
            ResponseMediaKind.XML -> policy.maxHtmlBytes
            ResponseMediaKind.M3U_PLAYLIST -> 4_194_304L // 4 MB M3U playlist cap
            ResponseMediaKind.HLS_MANIFEST, ResponseMediaKind.DASH_MANIFEST -> 1_048_576L // 1 MB
            ResponseMediaKind.TEXT -> 2_097_152L
            ResponseMediaKind.UNSUPPORTED -> 0L
        }
    }
}
