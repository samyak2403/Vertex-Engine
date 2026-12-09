package com.vertex.providerengine.parser

import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.SubtitleTrack
import com.vertex.providerengine.network.DomainNormalizer
import org.jsoup.nodes.Document
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

data class EmbedCandidate(
    val url: String,
    val label: String,
    val parentUrl: String,
    val priority: Int = 0,
    val formPostFields: Map<String, String>? = null
)

data class DeepStreamExtractionResult(
    val streams: List<MediaStream> = emptyList(),
    val embedCandidates: List<EmbedCandidate> = emptyList(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val traceNotes: List<String> = emptyList(),
    val extensionlessCandidates: List<String> = emptyList()
)

/**
 * Multi-pass universal stream and player-embed extractor.
 * Handles HTML5 video/audio elements, unescaped JS/JSON player configs, protocol-relative and
 * relative media URLs, Base64/URL-encoded literals, subtitle tracks, and iframe/server embeds.
 */
object DeepStreamExtractor {

    private val NON_MEDIA_EXTENSIONS = setOf(
        ".js", ".mjs", ".css", ".png", ".jpg", ".jpeg", ".webp", ".gif", ".svg", ".ico",
        ".woff", ".woff2", ".ttf", ".eot", ".otf", ".vtt", ".srt", ".ass", ".ssa",
        ".pdf", ".zip", ".rar", ".gz", ".map", ".txt", ".wasm"
    )

    private val BLOCKED_EMBED_HOST_TOKENS = listOf(
        "googletagmanager.com",
        "doubleclick.net",
        "googlesyndication.com",
        "google-analytics.com",
        "googleadservices.com",
        "adservice.google",
        "facebook.com/plugins",
        "connect.facebook.net",
        "recaptcha",
        "hcaptcha.com",
        "challenges.cloudflare.com",
        "disqus.com",
        "platform.twitter.com",
        "amazon-adsystem.com",
        "taboola.com",
        "outbrain.com",
        "mgid.com",
        "popads.net",
        "exoclick.com",
        "propellerads.com",
        "mc.yandex.ru",
        "hotjar.com",
        "clarity.ms",
        "intercom.io",
        "zendesk.com"
    )

    private val PLAYER_EMBED_HINTS = listOf(
        "embed", "player", "stream", "video", "watch", "iframe", "hls", "play",
        "/e/", "/v/", "/f/", "/d/", "/w/", "vimeo", "dailymotion", "youtube.com/embed",
        "youtube-nocookie.com/embed", "twitch.tv", "jwplayer", "jwplatform", "vid", "filemoon",
        "streamtape", "dood", "voe", "mp4upload", "mixdrop", "sibnet", "ok.ru/videoembed",
        "vk.com/video_ext", "rumble.com/embed", "odysee.com", "bitchute.com/embed",
        "streamwish", "vidhide", "filelions", "lulustream", "vidoza", "upstream",
        "vidcloud", "megacloud", "rabbitstream", "vidplay", "mycloud", "embtaku",
        "gogoplay", "kwik", "yourupload", "pixeldrain", "gofile", "b-cdn.net",
        "videodelivery.net", "stream.mux.com", "cloudflarestream", "mediadelivery.net",
        "vidsrc", "embed.su"
    )

    private val ABSOLUTE_STREAM_REGEX = Regex(
        """https?://[^\s"'<>`\\)\]}]+\.(?:m3u8|m3u|mpd|mp4|m4v|webm|mkv|mov|mp3|aac|m4a|ogg|opus)(?:\?[^\s"'<>`\\)\]}]*)?""",
        RegexOption.IGNORE_CASE
    )

    private val PROTOCOL_RELATIVE_STREAM_REGEX = Regex(
        """(?<=["'(=\s,])//[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}[^\s"'<>`\\)\]}]*\.(?:m3u8|m3u|mpd|mp4|m4v|webm|mkv|mov|mp3|aac|m4a)(?:\?[^\s"'<>`\\)\]}]*)?""",
        RegexOption.IGNORE_CASE
    )

    private val RELATIVE_STREAM_REGEX = Regex(
        """["'](/[^"'\s<>`\\)\]}]{2,500}\.(?:m3u8|m3u|mpd|mp4|m4v|webm|mkv|mov|mp3|aac|m4a)(?:\?[^"'\s<>`\\)\]}]*)?)["']""",
        RegexOption.IGNORE_CASE
    )

    private val PLAYER_CONFIG_URL_REGEX = Regex(
        """(?:["']?(?:file|src|source|hls|dash|mp4|stream|streamUrl|stream_url|videoUrl|video_url|playbackUrl|playback_url|manifestUrl|manifest_url|contentUrl|hlsUrl|dashUrl|playlist|mediaUrl|media_url)["']?\s*[:=]\s*["'])([^"'\s<>]{5,1500})["']""",
        RegexOption.IGNORE_CASE
    )

    private val LOAD_SOURCE_REGEX = Regex(
        """(?:loadSource|attachSource|setSrc|setSource|initPlayer)\s*\(\s*["']([^"'\s<>]{5,1500})["']""",
        RegexOption.IGNORE_CASE
    )

    private val SUBTITLE_URL_REGEX = Regex(
        """https?://[^\s"'<>`\\)\]}]+\.(?:vtt|srt)(?:\?[^\s"'<>`\\)\]}]*)?""",
        RegexOption.IGNORE_CASE
    )

    private val ATOB_REGEX = Regex(
        """atob\s*\(\s*["']([A-Za-z0-9+/=_-]{16,2048})["']\s*\)""",
        RegexOption.IGNORE_CASE
    )

    private val BASE64_HTTP_LITERAL_REGEX = Regex(
        """["'](aHR0c[A-Za-z0-9+/=_-]{12,1500})["']"""
    )

    private val URL_ENCODED_HTTP_REGEX = Regex(
        """https?%3A%2F%2F[^\s"'<>`\\)\]}]{8,1500}""",
        RegexOption.IGNORE_CASE
    )

    private val SCRIPT_EMBED_URL_REGEX = Regex(
        """(?:["']?(?:embedUrl|embed_url|iframeUrl|iframe_url|playerUrl|player_url|iframe|embed)["']?\s*[:=]\s*["'])((?:https?:)?//[^"'\s<>]{6,1500})["']""",
        RegexOption.IGNORE_CASE
    )

    private val QUALITY_REGEX = Regex(
        """(?:^|[^a-z0-9])(2160p|4k|1440p|1080p|720p|480p|360p|240p)(?:[^a-z0-9]|$)""",
        RegexOption.IGNORE_CASE
    )

    private val FROM_CHAR_CODE_REGEX = Regex(
        """String\.fromCharCode\s*\(\s*([0-9,\s]{12,4000})\s*\)""",
        RegexOption.IGNORE_CASE
    )

    private val JSON_SOURCE_OBJECT_REGEX = Regex("""\{[^{}]{10,450}\}""")

    private val SOURCE_URL_FIELD_REGEX = Regex(
        """["']?(?:file|src|source|url|streamUrl|hls)["']?\s*:\s*["']([^"'\s<>]{5,1200})["']""",
        RegexOption.IGNORE_CASE
    )

    private val SOURCE_QUALITY_FIELD_REGEX = Regex(
        """["']?(?:label|quality|res|resolution|size)["']?\s*:\s*["']?([0-9]{3,4}p?|4K|UHD|FHD|HD|SD|Auto)["']?""",
        RegexOption.IGNORE_CASE
    )

    fun classifyStreamFormat(url: String, mimeHint: String? = null): StreamFormat {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return StreamFormat.UNKNOWN
        val lowerFull = trimmed.lowercase(Locale.ROOT)
        val cleanPath = lowerFull.substringBefore('?').substringBefore('#')
        val query = lowerFull.substringAfter('?', "")
        val mime = mimeHint?.lowercase(Locale.ROOT).orEmpty()

        // Skip individual HLS/DASH media chunks so master/variant playlists aren't drowned out
        if (cleanPath.endsWith(".ts") || cleanPath.endsWith(".m4s") || cleanPath.endsWith(".cmfv") || cleanPath.endsWith(".cmfa")) {
            return StreamFormat.UNKNOWN
        }

        // Explicit MIME type detection works even for extensionless CDN URLs
        when {
            mime.contains("mpegurl") || mime.contains("application/vnd.apple.mpegurl") || mime.contains("x-mpegurl") -> return StreamFormat.HLS
            mime.contains("dash+xml") || mime.contains("application/dash") -> return StreamFormat.DASH
            mime.contains("video/mp4") || mime.contains("video/quicktime") || mime.contains("video/x-matroska") ||
                mime.contains("video/matroska") || mime.contains("video/x-m4v") || mime.contains("video/3gpp") ||
                mime.contains("video/x-msvideo") -> return StreamFormat.MP4
            mime.contains("video/webm") -> return StreamFormat.WEBM
            mime.startsWith("audio/") -> return StreamFormat.AUDIO
        }

        if (NON_MEDIA_EXTENSIONS.any { cleanPath.endsWith(it) }) {
            return StreamFormat.UNKNOWN
        }

        return when {
            cleanPath.endsWith(".m3u8") || cleanPath.endsWith(".m3u") -> StreamFormat.HLS
            cleanPath.endsWith(".mpd") -> StreamFormat.DASH
            cleanPath.endsWith(".mp4") || cleanPath.endsWith(".m4v") || cleanPath.endsWith(".mov") ||
                cleanPath.endsWith(".mkv") || cleanPath.endsWith(".avi") -> StreamFormat.MP4
            cleanPath.endsWith(".webm") -> StreamFormat.WEBM
            cleanPath.endsWith(".mp3") || cleanPath.endsWith(".aac") || cleanPath.endsWith(".m4a") ||
                cleanPath.endsWith(".ogg") || cleanPath.endsWith(".opus") || cleanPath.endsWith(".flac") -> StreamFormat.AUDIO
            // Query-string / CDN manifest hints for extensionless stream endpoints
            query.contains(".m3u8") || query.contains("format=m3u8") || query.contains("type=hls") ||
                query.contains("format=hls") ||
                (cleanPath.contains("/hls/") && (cleanPath.contains("master") || cleanPath.contains("playlist") || cleanPath.contains("index") || cleanPath.contains("manifest") || cleanPath.contains("stream"))) -> StreamFormat.HLS
            query.contains(".mpd") || query.contains("format=mpd") || query.contains("type=dash") ||
                query.contains("format=dash") ||
                (cleanPath.contains("/dash/") && (cleanPath.contains("manifest") || cleanPath.contains("index") || cleanPath.contains("stream"))) -> StreamFormat.DASH
            query.contains("mime=video%2fmp4") || query.contains("mime=video/mp4") ||
                (cleanPath.contains("/videoplayback") && !query.contains("mime=audio")) -> StreamFormat.MP4
            query.contains("mime=video%2fwebm") || query.contains("mime=video/webm") -> StreamFormat.WEBM
            query.contains("mime=audio%2f") || query.contains("mime=audio/") -> StreamFormat.AUDIO
            else -> StreamFormat.UNKNOWN
        }
    }

    fun isLikelyExtensionlessStreamUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            return false
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        val cleanPath = lower.substringBefore('?').substringBefore('#')
        if (NON_MEDIA_EXTENSIONS.any { cleanPath.endsWith(it) } ||
            cleanPath.endsWith(".html") || cleanPath.endsWith(".htm") || cleanPath.endsWith(".php") ||
            cleanPath.endsWith(".ts") || cleanPath.endsWith(".m4s")
        ) {
            return false
        }
        if (isBlockedEmbedUrl(trimmed)) return false
        return cleanPath.contains("/hls") ||
            cleanPath.contains("/dash") ||
            cleanPath.contains("/stream") ||
            cleanPath.contains("/manifest") ||
            cleanPath.contains("/master") ||
            cleanPath.contains("/playlist") ||
            cleanPath.contains("/video/") ||
            cleanPath.contains("/media/") ||
            cleanPath.contains("/play/") ||
            cleanPath.contains("/cdn/") ||
            lower.contains("token=") ||
            lower.contains("sig=") ||
            lower.contains("signature=") ||
            lower.contains("expires=")
    }

    fun classifySubtitleTrack(url: String, mimeHint: String? = null, labelHint: String? = null): SubtitleTrack? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        val cleanPath = lower.substringBefore('?').substringBefore('#')
        val mime = mimeHint?.lowercase(Locale.ROOT).orEmpty()
        val resolvedMime = when {
            cleanPath.endsWith(".vtt") || mime.contains("text/vtt") -> "text/vtt"
            cleanPath.endsWith(".srt") || mime.contains("subrip") || mime.contains("x-srt") -> "application/x-subrip"
            cleanPath.endsWith(".ttml") || cleanPath.endsWith(".dfxp") || mime.contains("ttml+xml") -> "application/ttml+xml"
            else -> return null
        }
        val fileName = cleanPath.substringAfterLast('/').take(24)
        val inferredLang = inferSubtitleLanguage(labelHint ?: fileName)
        return SubtitleTrack(
            url = trimmed,
            language = inferredLang,
            label = labelHint?.takeIf { it.isNotBlank() } ?: fileName.ifBlank { "Subtitle" },
            mimeType = resolvedMime
        )
    }

    fun parseResolutionHeight(quality: String?): Int? {
        if (quality.isNullOrBlank()) return null
        val lower = quality.lowercase(Locale.ROOT)
        return when {
            lower.contains("2160") || lower.contains("4k") || lower.contains("uhd") -> 2160
            lower.contains("1440") || lower.contains("2k") -> 1440
            lower.contains("1080") || lower.contains("fhd") -> 1080
            lower.contains("720") || lower == "hd" -> 720
            lower.contains("540") -> 540
            lower.contains("480") || lower == "sd" -> 480
            lower.contains("360") -> 360
            lower.contains("240") -> 240
            else -> Regex("""(\d{3,4})p""").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
    }

    private fun inferSubtitleLanguage(hint: String): String? {
        val lower = hint.lowercase(Locale.ROOT)
        return when {
            lower.contains("english") || Regex("""(^|[._-])en([._-]|$)""").containsMatchIn(lower) -> "en"
            lower.contains("spanish") || lower.contains("español") || Regex("""(^|[._-])es([._-]|$)""").containsMatchIn(lower) -> "es"
            lower.contains("french") || Regex("""(^|[._-])fr([._-]|$)""").containsMatchIn(lower) -> "fr"
            lower.contains("german") || Regex("""(^|[._-])de([._-]|$)""").containsMatchIn(lower) -> "de"
            lower.contains("hindi") || Regex("""(^|[._-])hi([._-]|$)""").containsMatchIn(lower) -> "hi"
            lower.contains("japanese") || Regex("""(^|[._-])ja|jp([._-]|$)""").containsMatchIn(lower) -> "ja"
            lower.contains("arabic") || Regex("""(^|[._-])ar([._-]|$)""").containsMatchIn(lower) -> "ar"
            lower.contains("portuguese") || Regex("""(^|[._-])pt([._-]|$)""").containsMatchIn(lower) -> "pt"
            else -> null
        }
    }

    fun isPlayableDirectFormat(format: StreamFormat): Boolean {
        return format != StreamFormat.UNKNOWN && format != StreamFormat.EMBED
    }

    fun looksLikePlayableStream(url: String, mimeHint: String? = null): Boolean {
        return isPlayableDirectFormat(classifyStreamFormat(url, mimeHint))
    }

    fun buildPlaybackHeaders(
        sourcePageUrl: String?,
        userAgent: String? = null,
        existingHeaders: Map<String, String> = emptyMap()
    ): Map<String, String> {
        val headers = linkedMapOf<String, String>()
        existingHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) {
                headers[k] = v
            }
        }

        if (!sourcePageUrl.isNullOrBlank()) {
            val hasReferer = headers.keys.any { it.equals("Referer", ignoreCase = true) }
            if (!hasReferer) {
                headers["Referer"] = sourcePageUrl
            }
            val hasOrigin = headers.keys.any { it.equals("Origin", ignoreCase = true) }
            if (!hasOrigin) {
                extractOrigin(sourcePageUrl)?.let { headers["Origin"] = it }
            }
        }

        if (!userAgent.isNullOrBlank()) {
            val hasUa = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
            if (!hasUa) {
                headers["User-Agent"] = userAgent
            }
        }

        return headers
    }

    fun extractOrigin(url: String): String? {
        return try {
            val uri = URI(url)
            val scheme = uri.scheme ?: return null
            val host = uri.host ?: return null
            val portPart = if (uri.port != -1 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
            "$scheme://$host$portPart"
        } catch (_: Exception) {
            null
        }
    }

    fun extractFromHtmlAndScripts(
        document: Document,
        rawHtml: String,
        baseUrl: String,
        userAgent: String? = null,
        customRules: CustomSelectorRules = CustomSelectorRules(),
        originTag: String = "SCRIPT"
    ): DeepStreamExtractionResult {
        val defaultHeaders = buildPlaybackHeaders(baseUrl, userAgent)
        val streams = mutableListOf<MediaStream>()
        val embedCandidates = mutableListOf<EmbedCandidate>()
        val extensionlessCandidates = linkedSetOf<String>()
        val traceNotes = mutableListOf<String>()

        // 1. Subtitles from HTML5 <track> + script .vtt/.srt references
        val subtitles = extractSubtitles(document, rawHtml, baseUrl)

        // 2. HTML5 <video>, <audio>, <source>, and common data-* media attributes
        val mediaElements = document.select(
            "video, audio, source, " +
                "[data-video-url], [data-stream-url], [data-hls], [data-mp4], [data-m3u8], [data-mpd], " +
                "[data-file], [data-video], [data-stream], [data-source], [data-src]"
        )
        val mediaAttrNames = listOf(
            "src", "data-video-url", "data-stream-url", "data-hls", "data-mp4",
            "data-m3u8", "data-mpd", "data-file", "data-video", "data-stream", "data-source", "data-src"
        )
        mediaElements.forEachIndexed { idx, el ->
            val tagName = el.tagName().lowercase(Locale.ROOT)
            // Avoid mistaking plain lazy-loaded <img> tags with data-src for streams
            if (tagName == "img" || tagName == "picture" || tagName == "link") return@forEachIndexed
            val typeHint = el.attr("type").takeIf { it.isNotBlank() }
            for (attr in mediaAttrNames) {
                val rawVal = el.attr(attr).trim()
                if (rawVal.isEmpty()) continue
                val resolved = resolveMediaUrl(baseUrl, rawVal) ?: continue
                val format = classifyStreamFormat(resolved, typeHint)
                if (isPlayableDirectFormat(format)) {
                    val quality = el.attr("size").takeIf { it.isNotBlank() }?.let { "${it}p" }
                        ?: el.attr("label").takeIf { it.isNotBlank() }
                        ?: el.attr("data-quality").takeIf { it.isNotBlank() }
                        ?: inferQualityFromUrl(resolved)
                    streams.add(
                        MediaStream(
                            id = "html5_${resolved.hashCode()}_$idx",
                            server = "HTML5 ${format.name} Element",
                            url = resolved,
                            quality = quality,
                            format = format,
                            headers = defaultHeaders,
                            subtitles = subtitles,
                            sourceOrigin = "DIRECT"
                        )
                    )
                }
            }
        }

        // 3. Custom CSS selector stream rules if user configured any
        if (customRules.linkSelector.isNotBlank()) {
            try {
                document.select(customRules.linkSelector).forEachIndexed { idx, el ->
                    val candidate = el.attr("href").ifBlank { el.attr("src") }.ifBlank { el.attr("data-src") }
                    val resolved = resolveMediaUrl(baseUrl, candidate) ?: return@forEachIndexed
                    val format = classifyStreamFormat(resolved)
                    if (isPlayableDirectFormat(format)) {
                        streams.add(
                            MediaStream(
                                id = "custom_rule_${resolved.hashCode()}_$idx",
                                server = "Custom Rule ${format.name}",
                                url = resolved,
                                quality = inferQualityFromUrl(resolved),
                                format = format,
                                headers = defaultHeaders,
                                subtitles = subtitles,
                                sourceOrigin = "CUSTOM_RULE"
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                // Ignore invalid CSS selectors gracefully
            }
        }

        // 4. Unescaped HTML, hex-decoded, String.fromCharCode & Dean Edwards packed-JS script payload scan
        val unpackedScripts = PackedJsUnpacker.unpackAll(rawHtml)
        val charCodePayloads = decodeFromCharCodePayloads(rawHtml)
        val combinedPayload = buildString {
            append(rawHtml)
            if (unpackedScripts.isNotEmpty()) {
                append('\n')
                unpackedScripts.forEach { append(it).append('\n') }
            }
            if (charCodePayloads.isNotEmpty()) {
                append('\n')
                charCodePayloads.forEach { append(it).append('\n') }
            }
        }
        val unescaped = unescapeWebPayload(PackedJsUnpacker.decodeHexEscapes(combinedPayload))
        var scriptMatchesCount = 0

        // 4a. Paired JSON player source objects (preserves explicit 1080p/720p/480p quality labels in JWPlayer/Video.js/Plyr configs)
        JSON_SOURCE_OBJECT_REGEX.findAll(unescaped).take(120).forEachIndexed { idx, objMatch ->
            val objText = objMatch.value
            val urlMatch = SOURCE_URL_FIELD_REGEX.find(objText) ?: return@forEachIndexed
            val rawCandidate = urlMatch.groupValues.getOrNull(1)?.trim().orEmpty()
            val resolved = resolveMediaUrl(baseUrl, rawCandidate) ?: return@forEachIndexed
            val format = classifyStreamFormat(resolved)
            if (isPlayableDirectFormat(format)) {
                val explicitQuality = SOURCE_QUALITY_FIELD_REGEX.find(objText)
                    ?.groupValues?.getOrNull(1)?.trim()
                    ?.let { normalizeQualityLabel(it) }
                if (explicitQuality != null) {
                    scriptMatchesCount++
                    streams.add(
                        MediaStream(
                            id = "json_src_${resolved.hashCode()}_$idx",
                            server = "Player Config ${format.name}",
                            url = resolved,
                            quality = explicitQuality,
                            format = format,
                            headers = defaultHeaders,
                            subtitles = subtitles,
                            sourceOrigin = originTag
                        )
                    )
                }
            }
        }

        ABSOLUTE_STREAM_REGEX.findAll(unescaped).take(24).forEachIndexed { idx, match ->
            val resolved = sanitizeCandidateUrl(match.value) ?: return@forEachIndexed
            val format = classifyStreamFormat(resolved)
            if (isPlayableDirectFormat(format)) {
                scriptMatchesCount++
                streams.add(
                    MediaStream(
                        id = "script_abs_${resolved.hashCode()}_$idx",
                        server = "Script ${format.name} Source",
                        url = resolved,
                        quality = inferQualityFromUrl(resolved),
                        format = format,
                        headers = defaultHeaders,
                        subtitles = subtitles,
                        sourceOrigin = originTag
                    )
                )
            }
        }

        PROTOCOL_RELATIVE_STREAM_REGEX.findAll(unescaped).take(16).forEachIndexed { idx, match ->
            val resolved = resolveMediaUrl(baseUrl, match.value) ?: return@forEachIndexed
            val format = classifyStreamFormat(resolved)
            if (isPlayableDirectFormat(format)) {
                scriptMatchesCount++
                streams.add(
                    MediaStream(
                        id = "script_rel_${resolved.hashCode()}_$idx",
                        server = "Script ${format.name} Source",
                        url = resolved,
                        quality = inferQualityFromUrl(resolved),
                        format = format,
                        headers = defaultHeaders,
                        subtitles = subtitles,
                        sourceOrigin = originTag
                    )
                )
            }
        }

        RELATIVE_STREAM_REGEX.findAll(unescaped).take(16).forEachIndexed { idx, match ->
            val rawPath = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (rawPath.startsWith("//")) return@forEachIndexed
            val resolved = resolveMediaUrl(baseUrl, rawPath) ?: return@forEachIndexed
            val format = classifyStreamFormat(resolved)
            if (isPlayableDirectFormat(format)) {
                scriptMatchesCount++
                streams.add(
                    MediaStream(
                        id = "script_path_${resolved.hashCode()}_$idx",
                        server = "Relative ${format.name} Source",
                        url = resolved,
                        quality = inferQualityFromUrl(resolved),
                        format = format,
                        headers = defaultHeaders,
                        subtitles = subtitles,
                        sourceOrigin = originTag
                    )
                )
            }
        }

        // Player config key/value pairs (supports relative /hls/master.m3u8, explicit video keys & extensionless CDN URLs)
        (PLAYER_CONFIG_URL_REGEX.findAll(unescaped) + LOAD_SOURCE_REGEX.findAll(unescaped))
            .take(36)
            .forEachIndexed { idx, match ->
                val rawCandidate = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (rawCandidate.isEmpty() || rawCandidate.startsWith("data:") || rawCandidate.startsWith("blob:")) {
                    return@forEachIndexed
                }
                val resolved = resolveMediaUrl(baseUrl, rawCandidate) ?: return@forEachIndexed
                val format = classifyStreamFormat(resolved)
                if (isPlayableDirectFormat(format)) {
                    scriptMatchesCount++
                    streams.add(
                        MediaStream(
                            id = "player_cfg_${resolved.hashCode()}_$idx",
                            server = "Player Config ${format.name}",
                            url = resolved,
                            quality = inferQualityFromUrl(resolved),
                            format = format,
                            headers = defaultHeaders,
                            subtitles = subtitles,
                            sourceOrigin = originTag
                        )
                    )
                } else if (isLikelyExtensionlessStreamUrl(resolved)) {
                    extensionlessCandidates.add(resolved)
                }
            }

        // 5. Base64 (atob / aHR0c...) and URL-encoded stream / embed payloads
        var decodedHits = 0
        val b64Candidates = linkedSetOf<String>()
        ATOB_REGEX.findAll(unescaped).take(16).forEach { b64Candidates.add(it.groupValues[1]) }
        BASE64_HTTP_LITERAL_REGEX.findAll(unescaped).take(16).forEach { b64Candidates.add(it.groupValues[1]) }

        b64Candidates.forEachIndexed { idx, encoded ->
            val decoded = decodeBase64Utf8(encoded) ?: return@forEachIndexed
            val cleaned = unescapeWebPayload(decoded)
            ABSOLUTE_STREAM_REGEX.findAll(cleaned).take(6).forEach { m ->
                val resolved = sanitizeCandidateUrl(m.value) ?: return@forEach
                val format = classifyStreamFormat(resolved)
                if (isPlayableDirectFormat(format)) {
                    decodedHits++
                    streams.add(
                        MediaStream(
                            id = "b64_${resolved.hashCode()}_$idx",
                            server = "Decoded ${format.name} Source",
                            url = resolved,
                            quality = inferQualityFromUrl(resolved),
                            format = format,
                            headers = defaultHeaders,
                            subtitles = subtitles,
                            sourceOrigin = "DECODED"
                        )
                    )
                }
            }
            if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) {
                val singleUrl = sanitizeCandidateUrl(cleaned.substringBefore(' '))
                if (singleUrl != null) {
                    val format = classifyStreamFormat(singleUrl)
                    if (isPlayableDirectFormat(format)) {
                        decodedHits++
                        streams.add(
                            MediaStream(
                                id = "b64_single_${singleUrl.hashCode()}_$idx",
                                server = "Decoded ${format.name} Source",
                                url = singleUrl,
                                quality = inferQualityFromUrl(singleUrl),
                                format = format,
                                headers = defaultHeaders,
                                subtitles = subtitles,
                                sourceOrigin = "DECODED"
                            )
                        )
                    } else if (looksLikeEmbedUrl(singleUrl)) {
                        embedCandidates.add(
                            EmbedCandidate(
                                url = singleUrl,
                                label = "Decoded Player Embed",
                                parentUrl = baseUrl,
                                priority = 7
                            )
                        )
                    }
                }
            }
        }

        URL_ENCODED_HTTP_REGEX.findAll(unescaped).take(16).forEachIndexed { idx, match ->
            val decoded = try {
                URLDecoder.decode(match.value, "UTF-8")
            } catch (_: Exception) {
                return@forEachIndexed
            }
            val resolved = sanitizeCandidateUrl(decoded) ?: return@forEachIndexed
            val format = classifyStreamFormat(resolved)
            if (isPlayableDirectFormat(format)) {
                decodedHits++
                streams.add(
                    MediaStream(
                        id = "urldec_${resolved.hashCode()}_$idx",
                        server = "Decoded ${format.name} Source",
                        url = resolved,
                        quality = inferQualityFromUrl(resolved),
                        format = format,
                        headers = defaultHeaders,
                        subtitles = subtitles,
                        sourceOrigin = "DECODED"
                    )
                )
            } else if (looksLikeEmbedUrl(resolved)) {
                embedCandidates.add(
                    EmbedCandidate(
                        url = resolved,
                        label = "Decoded Embed URL",
                        parentUrl = baseUrl,
                        priority = 6
                    )
                )
            }
        }

        // 6. Embedded player iframes, <embed>, <object>, server-switcher links & multi-hop redirect candidates
        embedCandidates.addAll(extractEmbedCandidates(document, unescaped, baseUrl))
        val hopCandidates = PackedJsUnpacker.extractRedirectHopCandidates(document, unescaped, baseUrl)
        hopCandidates.forEach { hop ->
            if (looksLikePlayableStream(hop.url)) {
                val fmt = classifyStreamFormat(hop.url)
                streams.add(
                    MediaStream(
                        id = "hop_direct_${hop.url.hashCode()}",
                        server = "${hop.label} (${fmt.name})",
                        url = hop.url,
                        quality = inferQualityFromUrl(hop.url),
                        format = fmt,
                        headers = defaultHeaders,
                        subtitles = subtitles,
                        sourceOrigin = "DECODED"
                    )
                )
            } else if (!isBlockedEmbedUrl(hop.url)) {
                embedCandidates.add(hop)
            }
        }

        if (streams.isNotEmpty()) {
            traceNotes.add("Deep extractor found ${streams.distinctBy { it.url }.size} stream(s) on ${shortHost(baseUrl)} (scripts=$scriptMatchesCount, packed=${unpackedScripts.size}, decoded=$decodedHits).")
        } else {
            traceNotes.add("No direct streams in markup/scripts on ${shortHost(baseUrl)}; discovered ${embedCandidates.distinctBy { it.url }.size} embed/hop candidate(s).")
        }

        return DeepStreamExtractionResult(
            streams = streams.distinctBy { it.url },
            embedCandidates = embedCandidates
                .filterNot { it.formPostFields.isNullOrEmpty() && it.url.equals(baseUrl, ignoreCase = true) }
                .distinctBy { it.url to (it.formPostFields?.entries?.sortedBy { e -> e.key }?.joinToString("&") { e -> "${e.key}=${e.value}" } ?: "") }
                .sortedByDescending { it.priority },
            subtitles = subtitles,
            traceNotes = traceNotes,
            extensionlessCandidates = extensionlessCandidates
                .filterNot { cand -> streams.any { it.url == cand } }
                .take(6)
        )
    }

    fun extractEmbedCandidates(
        document: Document,
        unescapedHtml: String,
        baseUrl: String
    ): List<EmbedCandidate> {
        val candidates = mutableListOf<EmbedCandidate>()

        // Standard <iframe>, <embed>, and <object> player containers
        val iframeAttrs = listOf("src", "data-src", "data-lazy-src", "data-embed", "data-frame", "data-url", "data-litespeed-src")
        document.select("iframe, embed, object").forEachIndexed { idx, el ->
            val rawUrl = iframeAttrs.firstNotNullOfOrNull { attr ->
                el.attr(attr).trim().takeIf { it.isNotEmpty() && !it.startsWith("about:") && !it.startsWith("javascript:") }
            } ?: el.attr("data").trim().takeIf { it.isNotEmpty() } ?: return@forEachIndexed

            val resolved = resolveMediaUrl(baseUrl, rawUrl) ?: return@forEachIndexed
            if (isBlockedEmbedUrl(resolved)) return@forEachIndexed
            // Skip direct stream URLs (already captured as playable streams)
            if (looksLikePlayableStream(resolved)) return@forEachIndexed

            val title = el.attr("title").trim()
                .ifBlank { el.attr("name").trim() }
                .ifBlank { "Embedded Player ${idx + 1} (${shortHost(resolved)})" }

            candidates.add(
                EmbedCandidate(
                    url = resolved,
                    label = title,
                    parentUrl = baseUrl,
                    priority = scoreEmbedUrl(resolved, isIframeTag = true)
                )
            )
        }

        // Server-switcher buttons / tabs with data-embed / data-iframe / data-player / data-server-url
        val serverAttrs = listOf("data-embed", "data-iframe", "data-player", "data-server-url", "data-video", "data-link")
        document.select("[data-embed], [data-iframe], [data-player], [data-server-url]").forEachIndexed { idx, el ->
            if (el.tagName().equals("iframe", ignoreCase = true)) return@forEachIndexed
            val rawUrl = serverAttrs.firstNotNullOfOrNull { attr ->
                el.attr(attr).trim().takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("//") || it.startsWith("/") }
            } ?: return@forEachIndexed
            val resolved = resolveMediaUrl(baseUrl, rawUrl) ?: return@forEachIndexed
            if (isBlockedEmbedUrl(resolved) || looksLikePlayableStream(resolved)) return@forEachIndexed
            val label = el.text().trim().takeIf { it.length in 2..36 }
                ?: "Server Tab ${idx + 1} (${shortHost(resolved)})"
            candidates.add(
                EmbedCandidate(
                    url = resolved,
                    label = label,
                    parentUrl = baseUrl,
                    priority = scoreEmbedUrl(resolved, isIframeTag = false) + 2
                )
            )
        }

        // Script-assigned embedUrl / iframeUrl / playerUrl values
        SCRIPT_EMBED_URL_REGEX.findAll(unescapedHtml).take(12).forEachIndexed { idx, match ->
            val rawUrl = match.groupValues.getOrNull(1)?.trim().orEmpty()
            val resolved = resolveMediaUrl(baseUrl, rawUrl) ?: return@forEachIndexed
            if (isBlockedEmbedUrl(resolved) || looksLikePlayableStream(resolved)) return@forEachIndexed
            candidates.add(
                EmbedCandidate(
                    url = resolved,
                    label = "Script Embed ${idx + 1} (${shortHost(resolved)})",
                    parentUrl = baseUrl,
                    priority = scoreEmbedUrl(resolved, isIframeTag = false)
                )
            )
        }

        return candidates
            .distinctBy { it.url }
            .sortedByDescending { it.priority }
            .take(10)
    }

    fun rankStreams(streams: List<MediaStream>): List<MediaStream> {
        return streams
            .distinctBy { it.url }
            .sortedWith(
                compareBy<MediaStream>(
                    { if (it.drmInformation?.isProtected == true) 1 else 0 },
                    { verificationRank(it.isVerified) },
                    { streamFormatRank(it.format) },
                    { -(it.resolutionHeight ?: parseResolutionHeight(it.quality) ?: 0) },
                    { originRank(it.sourceOrigin) }
                )
            )
    }

    private fun verificationRank(isVerified: Boolean?): Int = when (isVerified) {
        true -> 0
        null -> 1
        false -> 2
    }

    private fun streamFormatRank(format: StreamFormat): Int = when (format) {
        StreamFormat.HLS -> 0
        StreamFormat.DASH -> 1
        StreamFormat.MP4 -> 2
        StreamFormat.WEBM -> 3
        StreamFormat.AUDIO -> 4
        StreamFormat.EMBED -> 8
        StreamFormat.UNKNOWN -> 9
    }

    private fun originRank(origin: String?): Int = when (origin?.uppercase(Locale.ROOT)) {
        "LIVE_SNIFF" -> 0
        "DIRECT" -> 1
        "HEADLESS_SNIFF" -> 2
        "IFRAME" -> 3
        "SCRIPT" -> 4
        "DECODED" -> 5
        "EMBED" -> 8
        else -> 6
    }

    fun unescapeWebPayload(raw: String): String {
        if (raw.isEmpty()) return raw
        return raw
            .replace("\\/", "/")
            .replace("\\u002F", "/")
            .replace("\\u002f", "/")
            .replace("\\u003A", ":")
            .replace("\\u003a", ":")
            .replace("\\u003F", "?")
            .replace("\\u003f", "?")
            .replace("\\u0026", "&")
            .replace("\\u003D", "=")
            .replace("\\u003d", "=")
            .replace("&amp;", "&")
    }

    fun inferQualityFromUrl(url: String): String? {
        val match = QUALITY_REGEX.find(url) ?: return null
        val q = match.groupValues[1].uppercase(Locale.ROOT)
        return if (q == "4K") "2160p" else q.lowercase(Locale.ROOT)
    }

    internal fun decodeFromCharCodePayloads(raw: String): List<String> {
        if (!raw.contains("fromCharCode", ignoreCase = true)) return emptyList()
        val decoded = mutableListOf<String>()
        FROM_CHAR_CODE_REGEX.findAll(raw).take(12).forEach { match ->
            val codes = match.groupValues.getOrNull(1).orEmpty()
                .split(',')
                .mapNotNull { it.trim().toIntOrNull() }
            if (codes.size >= 8 && codes.all { it in 9..126 }) {
                val text = buildString(codes.size) {
                    codes.forEach { append(it.toChar()) }
                }
                if (text.isNotBlank()) {
                    decoded.add(text)
                }
            }
        }
        return decoded
    }

    private fun normalizeQualityLabel(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.equals("4K", ignoreCase = true) || trimmed.equals("UHD", ignoreCase = true) -> "2160p"
            trimmed.equals("FHD", ignoreCase = true) -> "1080p"
            trimmed.all { it.isDigit() } && trimmed.toIntOrNull() in 144..4320 -> "${trimmed}p"
            else -> trimmed
        }
    }

    private fun extractSubtitles(document: Document, rawHtml: String, baseUrl: String): List<SubtitleTrack> {
        val tracks = mutableListOf<SubtitleTrack>()
        document.select("track[src]").forEach { track ->
            val src = resolveMediaUrl(baseUrl, track.attr("src")) ?: return@forEach
            tracks.add(
                SubtitleTrack(
                    url = src,
                    language = track.attr("srclang").takeIf { it.isNotBlank() },
                    label = track.attr("label").takeIf { it.isNotBlank() },
                    mimeType = if (src.lowercase(Locale.ROOT).contains(".srt")) "application/x-subrip" else "text/vtt"
                )
            )
        }
        val unescaped = unescapeWebPayload(rawHtml)
        SUBTITLE_URL_REGEX.findAll(unescaped).take(8).forEach { match ->
            val url = sanitizeCandidateUrl(match.value) ?: return@forEach
            tracks.add(
                SubtitleTrack(
                    url = url,
                    label = url.substringBefore('?').substringAfterLast('/').take(24),
                    mimeType = if (url.lowercase(Locale.ROOT).contains(".srt")) "application/x-subrip" else "text/vtt"
                )
            )
        }
        return tracks.distinctBy { it.url }
    }

    private fun resolveMediaUrl(baseUrl: String, candidate: String): String? {
        val sanitized = sanitizeCandidateUrl(candidate) ?: return null
        return DomainNormalizer.resolveRelativeUrl(baseUrl, sanitized)
    }

    private fun sanitizeCandidateUrl(raw: String): String? {
        val cleaned = raw
            .trim()
            .trim('"', '\'', ',', ';', ')', ']', '}')
            .replace("&amp;", "&")
            .trim()
        if (cleaned.length < 4) return null
        if (cleaned.startsWith("javascript:", ignoreCase = true) ||
            cleaned.startsWith("data:", ignoreCase = true) ||
            cleaned.startsWith("blob:", ignoreCase = true) ||
            cleaned.startsWith("mailto:", ignoreCase = true)
        ) {
            return null
        }
        return cleaned
    }

    internal fun isBlockedEmbedUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        if (NON_MEDIA_EXTENSIONS.any { lower.substringBefore('?').endsWith(it) }) return true
        return BLOCKED_EMBED_HOST_TOKENS.any { lower.contains(it) }
    }

    private fun looksLikeEmbedUrl(url: String): Boolean {
        if (isBlockedEmbedUrl(url)) return false
        val lower = url.lowercase(Locale.ROOT)
        return PLAYER_EMBED_HINTS.any { lower.contains(it) }
    }

    private fun scoreEmbedUrl(url: String, isIframeTag: Boolean): Int {
        var score = if (isIframeTag) 5 else 2
        val lower = url.lowercase(Locale.ROOT)
        if (PLAYER_EMBED_HINTS.any { lower.contains(it) }) score += 5
        if (lower.contains("embed") || lower.contains("player")) score += 3
        if (lower.contains("stream") || lower.contains("video")) score += 2
        return score
    }

    private fun shortHost(url: String): String {
        return try {
            URI(url).host?.removePrefix("www.") ?: url.take(28)
        } catch (_: Exception) {
            url.take(28)
        }
    }

    /**
     * Pure Kotlin Base64 decoder (works identically on Android API 24+ and JVM unit tests).
     */
    internal fun decodeBase64Utf8(input: String): String? {
        val normalized = input
            .trim()
            .replace('-', '+')
            .replace('_', '/')
            .let { str ->
                val rem = str.length % 4
                if (rem == 0) str else str + "=".repeat(4 - rem)
            }
        if (normalized.isEmpty()) return null

        val out = ByteArray((normalized.length * 3) / 4)
        var outIndex = 0
        var i = 0
        while (i < normalized.length) {
            val c0 = base64Value(normalized[i])
            val c1 = base64Value(normalized[i + 1])
            val c2 = if (normalized[i + 2] == '=') -2 else base64Value(normalized[i + 2])
            val c3 = if (normalized[i + 3] == '=') -2 else base64Value(normalized[i + 3])
            if (c0 < 0 || c1 < 0 || c2 == -1 || c3 == -1) return null

            val triple = (c0 shl 18) or (c1 shl 12) or ((if (c2 >= 0) c2 else 0) shl 6) or (if (c3 >= 0) c3 else 0)
            out[outIndex++] = ((triple shr 16) and 0xFF).toByte()
            if (c2 >= 0) out[outIndex++] = ((triple shr 8) and 0xFF).toByte()
            if (c3 >= 0) out[outIndex++] = (triple and 0xFF).toByte()
            i += 4
        }

        val text = String(out, 0, outIndex, Charsets.UTF_8)
        // Reject binary garbage
        val printableCount = text.count { it.code in 32..126 || it == '\n' || it == '\r' || it == '\t' }
        return if (text.isNotEmpty() && printableCount.toDouble() / text.length >= 0.85) text else null
    }

    private fun base64Value(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> ch - 'a' + 26
        in '0'..'9' -> ch - '0' + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }
}
