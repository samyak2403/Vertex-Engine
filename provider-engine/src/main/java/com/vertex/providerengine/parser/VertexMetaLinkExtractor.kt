package com.vertex.providerengine.parser

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.DirectMediaLink
import com.vertex.providerengine.models.MediaLinkGroup
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.network.DomainNormalizer
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.Locale

data class VertexMetaExtra(
    val imdbId: String? = null,
    val tags: List<String> = emptyList(),
    val linkList: List<MediaLinkGroup> = emptyList(),
    val htmlGenres: List<String> = emptyList(),
    val htmlRating: String? = null,
    val htmlCast: List<String> = emptyList()
)

/**
 * Universal extractor matching the Vertex/Vega provider `getMeta` schema (`imdbId`, `tags`, `linkList`).
 * Automatically groups quality tiers (4K/1080p/720p/480p), seasons, audio releases, watch servers,
 * episode hub links, and discovered embeds into structured MediaLinkGroup cards for any website.
 */
object VertexMetaLinkExtractor {

    private val IMDB_ID_REGEX = Regex("""\b(tt\d{6,9})\b""", RegexOption.IGNORE_CASE)

    private val QUALITY_BADGE_REGEX = Regex(
        """\b(2160p|4K|UHD|1440p|1080p|720p|576p|480p|360p|HD|HDRip|WEB-DL|WEBRip|BluRay|HEVC|x265)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SEASON_REGEX = Regex(
        """\b(?:Season\s*\d{1,2}|S0?\d{1,2})\b""",
        RegexOption.IGNORE_CASE
    )

    private val RELEASE_TAG_PATTERNS = listOf(
        "4K" to Regex("""\b(2160p|4k|uhd)\b""", RegexOption.IGNORE_CASE),
        "1080p" to Regex("""\b1080p\b""", RegexOption.IGNORE_CASE),
        "720p" to Regex("""\b720p\b""", RegexOption.IGNORE_CASE),
        "480p" to Regex("""\b480p\b""", RegexOption.IGNORE_CASE),
        "Dual Audio" to Regex("""\bdual[\s\-]?audio\b""", RegexOption.IGNORE_CASE),
        "Multi Audio" to Regex("""\bmulti[\s\-]?audio\b""", RegexOption.IGNORE_CASE),
        "WEB-DL" to Regex("""\bweb[\s\-]?dl\b""", RegexOption.IGNORE_CASE),
        "BluRay" to Regex("""\bblu[\s\-]?ray\b""", RegexOption.IGNORE_CASE),
        "HEVC" to Regex("""\b(hevc|x265|10bit)\b""", RegexOption.IGNORE_CASE),
        "ESub" to Regex("""\b(esub|msub|subbed|english\s+sub)\b""", RegexOption.IGNORE_CASE),
        "Dubbed" to Regex("""\b(dubbed|hindi\s+dub)\b""", RegexOption.IGNORE_CASE)
    )

    private val EPISODE_LINK_HINTS = listOf(
        "episode", "episodes", "ep list", "g-direct", "batch", "all ep", "pack",
        "season", "v-cloud", "complete", "zip"
    )

    private val ACTION_LINK_HINTS = listOf(
        "watch", "play", "stream", "server", "mirror", "download", "direct", "cloud",
        "fast", "instant", "gdirect", "hubcloud", "vcloud", "gdflix", "filepress",
        "gofile", "pixeldrain", "streamwish", "filemoon", "dood", "mixdrop", "mp4",
        "hls", "1080p", "720p", "480p", "4k", "episode", "link", "player", "embed"
    )

    private val BOILERPLATE_LINK_HINTS = listOf(
        "login", "register", "signup", "signin", "dmca", "privacy", "terms", "contact",
        "about", "telegram", "discord", "facebook", "twitter", "whatsapp", "instagram",
        "comment", "reply", "share", "report", "home", "search", "tag/", "/category/",
        "/genre/", "/author/", "mailto:", "javascript:"
    )

    fun extract(
        document: Document,
        rawHtml: String,
        baseUrl: String,
        contentType: ContentType,
        discoveredStreams: List<MediaStream>,
        embedCandidates: List<EmbedCandidate>
    ): VertexMetaExtra {
        val imdbId = extractImdbId(document, rawHtml)
        val tags = extractReleaseTags(document)
        val htmlGenres = extractHtmlGenres(document)
        val htmlRating = extractHtmlRating(document)
        val htmlCast = extractHtmlCast(document)

        val groups = mutableListOf<MediaLinkGroup>()
        val seenDirectUrls = HashSet<String>()

        // 1. Structured Quality / Season / Release Heading Groups inside main content
        val mainArea = document.selectFirst("main, article, [role=main], .entry-content, .post-content, .content, #content")
            ?: document.body()

        val headingNodes = mainArea.select(
            "h2, h3, h4, h5, p:has(strong), p:has(b), div[class~=(?i)(quality|season|download|links|server|mirror|release|accordion|tab-pane)]"
        )

        headingNodes.forEachIndexed { idx, node ->
            val headingText = cleanGroupTitle(node.text()) ?: return@forEachIndexed
            val quality = extractQualityLabel(headingText)
            val hasSeason = SEASON_REGEX.containsMatchIn(headingText)
            val looksLikeReleaseHeader = quality != null || hasSeason ||
                listOf("download", "watch", "stream", "server", "dual audio", "episode", "links", "mirror")
                    .any { headingText.lowercase(Locale.ROOT).contains(it) }

            if (!looksLikeReleaseHeader) return@forEachIndexed

            // Gather candidate anchors either inside this container or inside its immediate link-bearing sibling(s)
            val anchors = collectAssociatedAnchors(node)
            if (anchors.isEmpty()) return@forEachIndexed

            var episodesLink: String? = null
            val directLinks = mutableListOf<DirectMediaLink>()

            for (anchor in anchors) {
                val resolved = resolveActionAnchorUrl(anchor, baseUrl) ?: continue
                if (isBoilerplateLink(anchor.text(), resolved, baseUrl)) continue
                val linkLabel = cleanLinkTitle(anchor.text(), anchor.attr("title"), resolved)
                val linkQuality = extractQualityLabel("$linkLabel $headingText") ?: quality
                val isEpHub = looksLikeEpisodeHubLink(linkLabel, resolved, hasSeason, contentType)

                if (isEpHub && episodesLink == null) {
                    episodesLink = resolved
                    // Also keep as a direct playable/inspectable link in case user taps Play directly
                    if (seenDirectUrls.add(resolved.lowercase(Locale.ROOT))) {
                        directLinks.add(
                            DirectMediaLink(
                                title = linkLabel,
                                link = resolved,
                                quality = linkQuality,
                                type = "series"
                            )
                        )
                    }
                } else if (seenDirectUrls.add(resolved.lowercase(Locale.ROOT))) {
                    directLinks.add(
                        DirectMediaLink(
                            title = linkLabel,
                            link = resolved,
                            quality = linkQuality,
                            type = if (hasSeason || contentType == ContentType.SERIES) "series" else "movie"
                        )
                    )
                }
            }

            if (directLinks.isNotEmpty() || episodesLink != null) {
                groups.add(
                    MediaLinkGroup(
                        id = "grp_${idx}_${headingText.hashCode()}",
                        title = headingText,
                        quality = quality,
                        episodesLink = episodesLink,
                        directLinks = directLinks.take(12)
                    )
                )
            }
        }

        // 2. Server Switcher Tabs / Buttons & Standalone Action Links
        val serverLinks = mutableListOf<DirectMediaLink>()
        mainArea.select("[data-embed], [data-iframe], [data-player], [data-server-url], [class~=(?i)(server|player-btn|mirror|watch-btn|download-btn)] a[href], a[class~=(?i)(btn|button|download|watch|server|stream)]")
            .forEach { el ->
                val raw = el.attr("data-embed")
                    .ifBlank { el.attr("data-iframe") }
                    .ifBlank { el.attr("data-player") }
                    .ifBlank { el.attr("data-server-url") }
                    .ifBlank { el.attr("href") }
                    .trim()
                if (raw.isEmpty()) return@forEach
                val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, raw) ?: return@forEach
                val label = cleanLinkTitle(el.text(), el.attr("title"), resolved)
                if (isBoilerplateLink(label, resolved, baseUrl)) return@forEach
                val lowerAll = "$label $resolved".lowercase(Locale.ROOT)
                val isActionable = el.hasAttr("data-embed") || el.hasAttr("data-iframe") ||
                    el.hasAttr("data-player") || el.hasAttr("data-server-url") ||
                    ACTION_LINK_HINTS.any { lowerAll.contains(it) }
                if (!isActionable) return@forEach

                if (seenDirectUrls.add(resolved.lowercase(Locale.ROOT))) {
                    serverLinks.add(
                        DirectMediaLink(
                            title = label,
                            link = resolved,
                            quality = extractQualityLabel(label),
                            type = if (contentType == ContentType.SERIES) "series" else "movie"
                        )
                    )
                }
            }

        if (serverLinks.isNotEmpty()) {
            groups.add(
                MediaLinkGroup(
                    id = "grp_servers_${baseUrl.hashCode()}",
                    title = "Watch & Server Links",
                    quality = serverLinks.firstNotNullOfOrNull { it.quality },
                    directLinks = serverLinks.take(16)
                )
            )
        }

        // 3. Discovered Direct Streams & Player Embeds (ensures linkList is populated whenever media sources exist)
        val mediaSourceLinks = mutableListOf<DirectMediaLink>()
        discoveredStreams.forEach { stream ->
            if (seenDirectUrls.add(stream.url.lowercase(Locale.ROOT))) {
                mediaSourceLinks.add(
                    DirectMediaLink(
                        title = "${stream.server} (${stream.format.name})",
                        link = stream.url,
                        quality = stream.quality,
                        type = if (contentType == ContentType.SERIES) "series" else "movie"
                    )
                )
            }
        }
        embedCandidates.take(6).forEach { embed ->
            if (seenDirectUrls.add(embed.url.lowercase(Locale.ROOT))) {
                mediaSourceLinks.add(
                    DirectMediaLink(
                        title = embed.label,
                        link = embed.url,
                        quality = "Web Player",
                        type = if (contentType == ContentType.SERIES) "series" else "movie"
                    )
                )
            }
        }
        if (mediaSourceLinks.isNotEmpty()) {
            groups.add(
                MediaLinkGroup(
                    id = "grp_direct_embeds_${baseUrl.hashCode()}",
                    title = "Direct Streams & Embedded Players",
                    quality = mediaSourceLinks.firstNotNullOfOrNull { it.quality },
                    directLinks = mediaSourceLinks.take(12)
                )
            )
        }

        return VertexMetaExtra(
            imdbId = imdbId,
            tags = tags,
            linkList = groups.distinctBy { it.title.lowercase(Locale.ROOT) }.take(20),
            htmlGenres = htmlGenres,
            htmlRating = htmlRating,
            htmlCast = htmlCast
        )
    }

    fun extractImdbId(document: Document, rawHtml: String): String? {
        document.select("a[href*=imdb.com/title/tt]").firstOrNull()?.attr("href")?.let { href ->
            IMDB_ID_REGEX.find(href)?.groupValues?.getOrNull(1)?.let { return it.lowercase(Locale.ROOT) }
        }
        document.selectFirst("[data-imdb], [data-imdb-id], [data-imdbid]")?.let { el ->
            val raw = el.attr("data-imdb").ifBlank { el.attr("data-imdb-id") }.ifBlank { el.attr("data-imdbid") }
            IMDB_ID_REGEX.find(raw)?.groupValues?.getOrNull(1)?.let { return it.lowercase(Locale.ROOT) }
        }
        return IMDB_ID_REGEX.find(rawHtml)?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
    }

    private fun extractReleaseTags(document: Document): List<String> {
        val sample = buildString {
            append(document.title()).append(' ')
            document.select("h1, h2, h3, [class~=(?i)(badge|tag|quality|meta|info)]")
                .take(18)
                .forEach { append(it.text()).append(' ') }
        }
        return RELEASE_TAG_PATTERNS
            .filter { (_, regex) -> regex.containsMatchIn(sample) }
            .map { it.first }
            .distinct()
            .take(8)
    }

    private fun extractHtmlGenres(document: Document): List<String> {
        return document.select("[class~=(?i)genre] a, a[href*=/genre/], a[href*=/genres/], [rel=tag]")
            .map { it.text().trim() }
            .filter { it.length in 2..28 && !it.equals("home", true) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(10)
    }

    private fun extractHtmlRating(document: Document): String? {
        val candidateTexts = buildList {
            document.select("[class~=(?i)(imdb|rating|score)], a[href*=imdb.com/title/tt]")
                .take(8)
                .forEach { add(it.text()) }
        }
        val scoreRegex = Regex("""\b(\d(?:\.\d)?)\s*(?:/\s*10)?\b""")
        for (text in candidateTexts) {
            val match = scoreRegex.find(text) ?: continue
            val value = match.groupValues[1].toDoubleOrNull() ?: continue
            if (value in 1.0..10.0) return "${match.groupValues[1]}/10"
        }
        val inlineImdb = Regex("""(?:imdb|rating)\s*[:\-]?\s*(\d(?:\.\d)?)\s*(?:/\s*10)?""", RegexOption.IGNORE_CASE)
            .find(document.body()?.text().orEmpty().take(4000))
        if (inlineImdb != null) {
            val value = inlineImdb.groupValues[1].toDoubleOrNull()
            if (value != null && value in 1.0..10.0) {
                return "${inlineImdb.groupValues[1]}/10"
            }
        }
        return null
    }

    private fun extractHtmlCast(document: Document): List<String> {
        return document.select("[class~=(?i)(cast|actor|star)] a")
            .map { it.text().trim() }
            .filter { it.length in 3..40 && it.contains(' ') }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(10)
    }

    private fun collectAssociatedAnchors(node: Element): List<Element> {
        val inside = node.select("a[href]")
        if (inside.isNotEmpty() && inside.size <= 16) return inside

        val collected = mutableListOf<Element>()
        var sibling = node.nextElementSibling()
        var steps = 0
        while (sibling != null && steps < 3) {
            val tag = sibling.tagName().lowercase(Locale.ROOT)
            if (tag in setOf("h1", "h2", "h3", "h4", "h5", "hr")) break
            val links = sibling.select("a[href]")
            if (links.isNotEmpty()) {
                collected.addAll(links)
                if (collected.size >= 12) break
            }
            sibling = sibling.nextElementSibling()
            steps++
        }
        return collected
    }

    private fun resolveActionAnchorUrl(anchor: Element, baseUrl: String): String? {
        val raw = anchor.attr("href").trim()
            .ifBlank { anchor.attr("data-href").trim() }
            .ifBlank { anchor.attr("data-url").trim() }
        if (raw.isEmpty() || raw == "#" || raw.startsWith("javascript:", true)) return null
        return DomainNormalizer.resolveRelativeUrl(baseUrl, raw)
    }

    private fun looksLikeEpisodeHubLink(
        label: String,
        url: String,
        hasSeasonHeader: Boolean,
        contentType: ContentType
    ): Boolean {
        val combined = "$label $url".lowercase(Locale.ROOT)
        if (DeepStreamExtractor.looksLikePlayableStream(url)) return false
        if (EPISODE_LINK_HINTS.any { combined.contains(it) }) return true
        return hasSeasonHeader && contentType == ContentType.SERIES && !combined.contains("player") && !combined.contains("embed")
    }

    private fun isBoilerplateLink(label: String, url: String, baseUrl: String): Boolean {
        if (url.trimEnd('/').equals(baseUrl.trimEnd('/'), ignoreCase = true)) return true
        val lowerUrl = url.lowercase(Locale.ROOT)
        val lowerLabel = label.lowercase(Locale.ROOT)
        if (BOILERPLATE_LINK_HINTS.any { lowerUrl.contains(it) || lowerLabel == it }) return true
        return false
    }

    private fun extractQualityLabel(text: String): String? {
        val match = QUALITY_BADGE_REGEX.find(text) ?: return null
        val q = match.groupValues[1].uppercase(Locale.ROOT)
        return when (q) {
            "2160P", "UHD" -> "4K"
            "1080P" -> "1080p"
            "720P" -> "720p"
            "576P" -> "576p"
            "480P" -> "480p"
            "360P" -> "360p"
            else -> match.groupValues[1]
        }
    }

    private fun cleanGroupTitle(raw: String): String? {
        val cleaned = raw.replace(Regex("""\s+"""), " ").trim()
        if (cleaned.length !in 4..110) return null
        return cleaned
    }

    private fun cleanLinkTitle(text: String, titleAttr: String, url: String): String {
        val cleaned = text.replace(Regex("""\s+"""), " ").trim()
            .ifBlank { titleAttr.trim() }
        if (cleaned.length in 2..64) return cleaned
        val host = try {
            java.net.URI(url).host?.removePrefix("www.") ?: "Watch Link"
        } catch (_: Exception) {
            "Watch Link"
        }
        return "Play ($host)"
    }
}
