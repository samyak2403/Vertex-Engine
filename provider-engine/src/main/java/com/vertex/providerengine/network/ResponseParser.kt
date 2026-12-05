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

    fun maxBytesFor(kind: ResponseMediaKind, policy: NetworkSecurityPolicy): Long {
        return when (kind) {
            ResponseMediaKind.HTML -> policy.maxHtmlBytes
            ResponseMediaKind.JSON -> policy.maxJsonBytes
            ResponseMediaKind.XML -> policy.maxHtmlBytes
            ResponseMediaKind.M3U_PLAYLIST -> 1_572_864L // 1.5 MB M3U playlist cap
            ResponseMediaKind.HLS_MANIFEST, ResponseMediaKind.DASH_MANIFEST -> 524_288L // 512 KB
            ResponseMediaKind.TEXT -> 1_048_576L
            ResponseMediaKind.UNSUPPORTED -> 0L
        }
    }
}
