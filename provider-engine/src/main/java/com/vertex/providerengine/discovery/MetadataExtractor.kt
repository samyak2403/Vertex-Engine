package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.HttpFetchResponse
import com.vertex.providerengine.network.ResponseMediaKind
import com.vertex.providerengine.parser.HtmlParser
import com.vertex.providerengine.parser.JsonLdParser
import com.vertex.providerengine.parser.JsonParser
import com.vertex.providerengine.parser.M3uPlaylistParser
import com.vertex.providerengine.parser.EmbedCandidate
import com.vertex.providerengine.parser.VertexMetaLinkExtractor
import org.jsoup.nodes.Document
import java.util.Locale

data class ExtractedDetailBundle(
    val metadata: MediaMetadata,
    val episodes: List<Episode>,
    val streams: List<MediaStream>,
    val embedCandidates: List<EmbedCandidate> = emptyList(),
    val extensionlessStreamCandidates: List<String> = emptyList()
)

class MetadataExtractor {

    fun extractFromResponse(
        response: HttpFetchResponse,
        customRules: CustomSelectorRules = CustomSelectorRules()
    ): ExtractedDetailBundle? {
        return when (response.mediaKind) {
            ResponseMediaKind.JSON -> extractFromJson(response.body, response.finalUrl)
            ResponseMediaKind.M3U_PLAYLIST, ResponseMediaKind.HLS_MANIFEST -> extractFromM3u(response.body, response.finalUrl)
            ResponseMediaKind.DASH_MANIFEST -> extractFromDashManifest(response.finalUrl)
            ResponseMediaKind.HTML, ResponseMediaKind.XML, ResponseMediaKind.TEXT -> {
                // Also check if URL itself is a direct video/stream link
                if (JsonLdParser.looksLikePlayableStream(response.finalUrl)) {
                    extractFromDirectStreamUrl(response.finalUrl)
                } else {
                    extractFromHtml(response.body, response.finalUrl, customRules)
                }
            }
            else -> null
        }
    }

    fun extractFromM3u(rawM3u: String, url: String): ExtractedDetailBundle {
        val parsed = M3uPlaylistParser.parse(rawM3u, url)
        val firstPost = parsed.posts.firstOrNull()
        val metadata = MediaMetadata(
            title = firstPost?.title ?: url.substringAfterLast('/'),
            description = firstPost?.description ?: "M3U / HLS Playlist (${parsed.streams.size} streams)",
            poster = firstPost?.imageUrl,
            backdrop = firstPost?.imageUrl,
            contentType = if (parsed.isMasterHlsManifest) ContentType.VIDEO else ContentType.LIVE,
            sourceUrl = url,
            discoveredStreams = parsed.streams
        )
        return ExtractedDetailBundle(
            metadata = metadata,
            episodes = emptyList(),
            streams = parsed.streams
        )
    }

    fun extractFromDashManifest(url: String): ExtractedDetailBundle {
        val stream = MediaStream(
            id = "dash_${url.hashCode()}",
            server = "DASH MPD Manifest",
            url = url,
            quality = "Adaptive",
            format = StreamFormat.DASH
        )
        return ExtractedDetailBundle(
            metadata = MediaMetadata(
                title = url.substringBefore('?').substringAfterLast('/').ifBlank { "DASH Stream" },
                description = "Direct MPEG-DASH (.mpd) adaptive stream manifest.",
                contentType = ContentType.VIDEO,
                sourceUrl = url,
                discoveredStreams = listOf(stream)
            ),
            episodes = emptyList(),
            streams = listOf(stream)
        )
    }

    fun extractFromDirectStreamUrl(url: String): ExtractedDetailBundle {
        val format = JsonLdParser.detectStreamFormat(url)
        val stream = MediaStream(
            id = "direct_${url.hashCode()}",
            server = "Direct ${format.name} Media",
            url = url,
            format = format
        )
        return ExtractedDetailBundle(
            metadata = MediaMetadata(
                title = url.substringBefore('?').substringAfterLast('/').ifBlank { "Direct Media Stream" },
                description = "Direct authorized ${format.name} stream.",
                contentType = ContentType.VIDEO,
                sourceUrl = url,
                discoveredStreams = listOf(stream)
            ),
            episodes = emptyList(),
            streams = listOf(stream)
        )
    }

    fun extractFromJson(rawJson: String, url: String): ExtractedDetailBundle? {
        val meta = JsonParser.extractMetadataFromJson(rawJson, url) ?: return null
        val payload = JsonParser.parsePayload(rawJson, url)
        val mergedStreams = (meta.discoveredStreams + payload.streams).distinctBy { it.url }
        return ExtractedDetailBundle(
            metadata = meta.copy(discoveredStreams = mergedStreams),
            episodes = payload.episodes,
            streams = mergedStreams
        )
    }

    fun extractFromHtml(
        html: String,
        url: String,
        customRules: CustomSelectorRules = CustomSelectorRules()
    ): ExtractedDetailBundle? {
        val bundle = HtmlParser.parse(html, url, customRules = customRules)
        val ld = bundle.jsonLd.primaryMetadata
        val og = bundle.openGraph
        val doc = bundle.document

        val rawTitle = ld?.title
            ?: og.title
            ?: doc.selectFirst("h1, [class~=(?i)title]")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.title().trim().takeIf { it.isNotEmpty() }

        val title = rawTitle ?: run {
            val hasUsefulContent = bundle.extractedStreams.isNotEmpty() ||
                bundle.embedCandidates.isNotEmpty() ||
                bundle.extractedPosts.isNotEmpty() ||
                !og.image.isNullOrBlank()
            if (!hasUsefulContent) return null
            url.substringBefore('?').substringBefore('#').trimEnd('/')
                .substringAfterLast('/')
                .substringBeforeLast(".html")
                .substringBeforeLast(".htm")
                .replace(Regex("[-_+.]+"), " ")
                .trim()
                .replaceFirstChar { it.titlecase(Locale.ROOT) }
                .takeIf { it.length >= 2 }
                ?: "Media Item"
        }

        val description = ld?.description
            ?: og.description
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("article p, main p, [class~=(?i)(synopsis|description)]")
                ?.text()?.trim()?.takeIf { it.length >= 15 }

        val effectiveBase = bundle.effectiveBaseUrl.ifBlank { url }
        val poster = ld?.poster ?: og.image
            ?: doc.selectFirst("article img, main img")?.let {
                com.vertex.providerengine.parser.UniversalDomExtractor.extractImageFromElement(it, effectiveBase)
            }
        val backdrop = ld?.backdrop ?: og.image ?: poster
        val releaseDate = ld?.releaseDate ?: og.releaseDate
        val releaseYear = ld?.releaseYear ?: releaseDate?.take(4)?.toIntOrNull()
        val duration = ld?.duration ?: og.duration?.let { JsonLdParser.formatIsoDuration(it) }
        val language = ld?.language ?: og.locale
        val htmlEpisodes = extractEpisodesFromHtmlLinks(doc, effectiveBase)
        val episodes = (bundle.jsonLd.episodes + htmlEpisodes).distinctBy { it.episodeUrl }
        val streams = (bundle.extractedStreams + (ld?.discoveredStreams.orEmpty())).distinctBy { it.url }

        val contentType = when {
            ld != null && ld.contentType != ContentType.UNKNOWN -> ld.contentType
            og.type?.lowercase(Locale.ROOT)?.contains("movie") == true -> ContentType.MOVIE
            og.type?.lowercase(Locale.ROOT)?.contains("tv_show") == true -> ContentType.SERIES
            og.type?.lowercase(Locale.ROOT)?.contains("episode") == true -> ContentType.EPISODE
            og.type?.lowercase(Locale.ROOT)?.contains("video") == true -> ContentType.VIDEO
            episodes.size >= 2 -> ContentType.SERIES
            else -> ContentType.UNKNOWN
        }

        val vertexExtra = VertexMetaLinkExtractor.extract(
            document = doc,
            rawHtml = html,
            baseUrl = effectiveBase,
            contentType = contentType,
            discoveredStreams = streams,
            embedCandidates = bundle.embedCandidates
        )

        val mergedGenres = (ld?.genres.orEmpty() + vertexExtra.htmlGenres).distinctBy { it.lowercase(Locale.ROOT) }
        val mergedCast = (ld?.cast.orEmpty() + vertexExtra.htmlCast).distinctBy { it.lowercase(Locale.ROOT) }

        val listingPosts = bundle.extractedPosts
            .filterNot { it.contentUrl.trimEnd('/').equals(url.trimEnd('/'), ignoreCase = true) }
            .take(60)
        val urlLooksLikeCategory = com.vertex.providerengine.parser.UniversalCategoryExtractor.looksLikeCategoryUrl(url, title) ||
            com.vertex.providerengine.parser.UniversalCategoryExtractor.looksLikeCategoryDirectoryPage(url)
        val hasSingleVideoSignal = streams.isNotEmpty() ||
            bundle.embedCandidates.isNotEmpty() ||
            (ld != null && ld.contentType in setOf(ContentType.MOVIE, ContentType.SERIES, ContentType.EPISODE, ContentType.VIDEO)) ||
            !vertexExtra.imdbId.isNullOrBlank()
        val isCategoryListing = !hasSingleVideoSignal && (
            (urlLooksLikeCategory && listingPosts.isNotEmpty()) ||
                (listingPosts.size >= 3 && vertexExtra.linkList.isEmpty() && episodes.size < 2)
            )
        val resolvedContentType = if (isCategoryListing) ContentType.CATEGORY else contentType

        val metadata = MediaMetadata(
            title = title,
            originalTitle = ld?.originalTitle,
            description = description,
            poster = poster,
            backdrop = backdrop,
            releaseDate = releaseDate,
            releaseYear = releaseYear,
            rating = ld?.rating ?: vertexExtra.htmlRating,
            genres = mergedGenres,
            cast = mergedCast,
            director = ld?.director,
            duration = duration,
            language = language,
            country = ld?.country,
            contentType = resolvedContentType,
            sourceUrl = url,
            seasonUrls = ld?.seasonUrls.orEmpty(),
            discoveredStreams = streams,
            imdbId = vertexExtra.imdbId,
            tags = vertexExtra.tags,
            linkList = vertexExtra.linkList,
            isCategoryListing = isCategoryListing,
            listingPosts = if (isCategoryListing) listingPosts else emptyList()
        )

        return ExtractedDetailBundle(
            metadata = metadata,
            episodes = episodes,
            streams = streams,
            embedCandidates = bundle.embedCandidates,
            extensionlessStreamCandidates = bundle.extensionlessStreamCandidates
        )
    }

    private fun extractEpisodesFromHtmlLinks(document: Document, baseUrl: String): List<Episode> {
        val episodes = mutableListOf<Episode>()
        val sxePattern = Regex("""s(\d{1,2})\s*[\-_.]?\s*e(\d{1,4})""", RegexOption.IGNORE_CASE)
        val xPattern = Regex("""\b(\d{1,2})x(\d{1,4})\b""", RegexOption.IGNORE_CASE)
        val episodePattern = Regex("""(?:episode|ep)[\s\-_#/:]*(\d{1,4})""", RegexOption.IGNORE_CASE)
        val seasonPattern = Regex("""(?:season|s)[\s\-_]*(\d{1,2})""", RegexOption.IGNORE_CASE)

        document.select("a[href]").forEach { anchor ->
            val href = anchor.attr("href").trim()
            if (href.isEmpty() || href == "#" || href.startsWith("javascript:", ignoreCase = true)) return@forEach
            val text = anchor.text().trim()
            val titleAttr = anchor.attr("title").trim()
            val combined = "$text $titleAttr $href"

            var seasonNum: Int? = null
            var epNum: Int? = null

            val sxe = sxePattern.find(combined)
            val xMatch = if (sxe == null) xPattern.find(combined) else null
            val epMatch = if (sxe == null && xMatch == null) episodePattern.find(combined) else null

            when {
                sxe != null -> {
                    seasonNum = sxe.groupValues[1].toIntOrNull()
                    epNum = sxe.groupValues[2].toIntOrNull()
                }
                xMatch != null -> {
                    seasonNum = xMatch.groupValues[1].toIntOrNull()
                    epNum = xMatch.groupValues[2].toIntOrNull()
                }
                epMatch != null -> {
                    epNum = epMatch.groupValues[1].toIntOrNull()
                    seasonNum = seasonPattern.find(combined)?.groupValues?.get(1)?.toIntOrNull()
                }
                else -> {
                    // Check explicit data-episode / data-ep attributes or numbered links inside episode containers
                    val dataEp = anchor.attr("data-episode").ifBlank { anchor.attr("data-ep") }.ifBlank { anchor.attr("data-num") }
                    val parsedDataEp = dataEp.toIntOrNull()
                    val insideEpisodeList = anchor.parents().take(4).any { parent ->
                        val clsId = "${parent.className()} ${parent.id()}".lowercase(Locale.ROOT)
                        clsId.contains("episode") || clsId.contains("ep-list") || clsId.contains("eplist")
                    }
                    val pureNum = if (insideEpisodeList) text.toIntOrNull() else null
                    epNum = parsedDataEp ?: pureNum ?: return@forEach
                    seasonNum = anchor.attr("data-season").toIntOrNull()
                        ?: seasonPattern.find(combined)?.groupValues?.get(1)?.toIntOrNull()
                }
            }

            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, href) ?: return@forEach
            val img = com.vertex.providerengine.parser.UniversalDomExtractor.extractImageFromElement(anchor, baseUrl)

            episodes.add(
                Episode(
                    id = "ep_html_${resolved.hashCode()}",
                    title = titleAttr.ifBlank { text }.ifBlank { "Episode ${epNum ?: (episodes.size + 1)}" },
                    episodeNumber = epNum,
                    seasonNumber = seasonNum,
                    thumbnail = img,
                    episodeUrl = resolved
                )
            )
        }
        return episodes.distinctBy { it.episodeUrl }.take(150)
    }
}
