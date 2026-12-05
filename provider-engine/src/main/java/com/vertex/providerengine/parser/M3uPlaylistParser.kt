package com.vertex.providerengine.parser

import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.network.DomainNormalizer

data class M3uParseResult(
    val isMasterHlsManifest: Boolean,
    val posts: List<MediaPost> = emptyList(),
    val streams: List<MediaStream> = emptyList(),
    val categories: List<CatalogItem> = emptyList()
)

object M3uPlaylistParser {

    private val ATTR_REGEX = Regex("""([a-zA-Z0-9_-]+)="([^"]*)"""")

    fun parse(content: String, baseUrl: String): M3uParseResult {
        val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) {
            return M3uParseResult(isMasterHlsManifest = false)
        }

        val isMasterHls = lines.any {
            it.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) ||
                it.startsWith("#EXT-X-TARGETDURATION", ignoreCase = true)
        }

        if (isMasterHls) {
            val streams = mutableListOf<MediaStream>()
            // Always include the master manifest URL itself
            streams.add(
                MediaStream(
                    id = "hls_master_${baseUrl.hashCode()}",
                    server = "HLS Master Manifest",
                    url = baseUrl,
                    quality = "Adaptive",
                    format = StreamFormat.HLS
                )
            )
            var pendingQuality: String? = null
            for (line in lines) {
                if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                    val resMatch = Regex("""RESOLUTION=(\d+x\d+)""", RegexOption.IGNORE_CASE).find(line)
                    val bwMatch = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE).find(line)
                    pendingQuality = resMatch?.groupValues?.get(1)
                        ?: bwMatch?.groupValues?.get(1)?.toIntOrNull()?.let { "${it / 1000} kbps" }
                } else if (!line.startsWith("#")) {
                    val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, line)
                    if (resolved != null) {
                        streams.add(
                            MediaStream(
                                id = "hls_variant_${resolved.hashCode()}",
                                server = "HLS Variant",
                                url = resolved,
                                quality = pendingQuality,
                                format = StreamFormat.HLS
                            )
                        )
                    }
                    pendingQuality = null
                }
            }
            val singlePost = MediaPost(
                id = "m3u8_${baseUrl.hashCode()}",
                title = derivePlaylistTitle(baseUrl),
                description = "Direct HLS stream manifest (${streams.size} stream variants detected).",
                contentUrl = baseUrl,
                contentType = ContentType.VIDEO,
                category = "HLS Stream"
            )
            return M3uParseResult(
                isMasterHlsManifest = true,
                posts = listOf(singlePost),
                streams = streams.distinctBy { it.url }
            )
        }

        // Standard #EXTM3U / #EXTINF channel or VOD playlist
        val posts = mutableListOf<MediaPost>()
        val streams = mutableListOf<MediaStream>()
        val groupSet = linkedSetOf<String>()

        var currentTitle: String? = null
        var currentLogo: String? = null
        var currentGroup: String? = null
        var currentLanguage: String? = null

        lines.forEachIndexed { idx, line ->
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val attrs = ATTR_REGEX.findAll(line).associate {
                    it.groupValues[1].lowercase() to it.groupValues[2].trim()
                }
                val commaTitle = line.substringAfterLast(',', missingDelimiterValue = "").trim()
                currentTitle = commaTitle.ifEmpty { attrs["tvg-name"].orEmpty() }.ifEmpty { "Stream Entry #${posts.size + 1}" }
                currentLogo = attrs["tvg-logo"]?.takeIf { it.isNotEmpty() }
                    ?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
                currentGroup = attrs["group-title"]?.takeIf { it.isNotEmpty() } ?: "Playlist"
                currentLanguage = attrs["tvg-language"]?.takeIf { it.isNotEmpty() }
            } else if (!line.startsWith("#")) {
                val streamUrl = DomainNormalizer.resolveRelativeUrl(baseUrl, line) ?: return@forEachIndexed
                val title = currentTitle ?: derivePlaylistTitle(streamUrl)
                val group = currentGroup ?: "Channels & Streams"
                groupSet.add(group)
                val format = JsonLdParser.detectStreamFormat(streamUrl).let {
                    if (it == StreamFormat.UNKNOWN) StreamFormat.HLS else it
                }
                val isLive = format == StreamFormat.HLS && !streamUrl.endsWith(".mp4", ignoreCase = true)

                posts.add(
                    MediaPost(
                        id = "m3u_${streamUrl.hashCode()}_$idx",
                        title = title,
                        description = "Group: $group • Format: ${format.name}",
                        imageUrl = currentLogo,
                        contentUrl = streamUrl,
                        language = currentLanguage,
                        contentType = if (isLive) ContentType.LIVE else ContentType.VIDEO,
                        category = group,
                        genres = listOf(group)
                    )
                )
                streams.add(
                    MediaStream(
                        id = "m3u_stream_${streamUrl.hashCode()}",
                        server = title,
                        url = streamUrl,
                        quality = group,
                        format = format,
                        isLive = isLive
                    )
                )
                currentTitle = null
                currentLogo = null
                currentGroup = null
                currentLanguage = null
            }
        }

        val catalogItems = groupSet.mapIndexed { idx, group ->
            CatalogItem(
                id = "m3u_group_$idx",
                title = group,
                category = group,
                filter = "$baseUrl#group=$group",
                page = 1,
                sourceUrl = baseUrl
            )
        }

        return M3uParseResult(
            isMasterHlsManifest = false,
            posts = posts.distinctBy { it.contentUrl }.take(200),
            streams = streams.distinctBy { it.url }.take(200),
            categories = catalogItems
        )
    }

    private fun derivePlaylistTitle(url: String): String {
        val last = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
        return last.ifBlank { "Authorized Media Stream" }
    }
}
