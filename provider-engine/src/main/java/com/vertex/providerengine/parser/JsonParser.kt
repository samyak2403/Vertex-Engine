package com.vertex.providerengine.parser

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.network.DomainNormalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Locale

data class JsonExtractionResult(
    val validJson: Boolean,
    val posts: List<MediaPost> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val streams: List<MediaStream> = emptyList(),
    val categories: List<String> = emptyList(),
    val nextPageUrl: String? = null,
    val hasNextPage: Boolean = false,
    val totalItems: Int? = null,
    val metadataFieldsFound: Set<String> = emptySet(),
    val error: String? = null
)

object JsonParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val COLLECTION_KEYS = listOf(
        "items", "results", "data", "content", "list", "entries",
        "videos", "movies", "shows", "series", "episodes", "posts",
        "catalog", "records", "feed", "hits", "media", "cards",
        "sections", "containers", "tabs", "modules", "rows", "nodes", "edges"
    )

    fun parsePayload(
        rawJson: String,
        baseUrl: String,
        customRules: CustomSelectorRules = CustomSelectorRules()
    ): JsonExtractionResult {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return JsonExtractionResult(validJson = false, error = "Empty JSON body.")
        }
        val root = try {
            json.parseToJsonElement(trimmed)
        } catch (e: Exception) {
            return JsonExtractionResult(validJson = false, error = "Invalid JSON: ${e.message}")
        }

        val posts = mutableListOf<MediaPost>()
        val episodes = mutableListOf<Episode>()
        val streams = mutableListOf<MediaStream>()
        val categories = linkedSetOf<String>()
        val fieldsFound = linkedSetOf<String>()

        var nextPageUrl: String? = null
        var hasNextPage = false
        var totalItems: Int? = null

        if (root is JsonObject) {
            val paging = PaginationParser.parseJsonPagination(root, baseUrl)
            nextPageUrl = paging.nextPageUrl
            hasNextPage = paging.supported
            totalItems = (root["total"] ?: root["totalItems"] ?: root["total_results"] ?: root["count"])
                ?.let { (it as? JsonPrimitive)?.intOrNull }
        }

        val candidateArrays = if (customRules.jsonItemsPath.isNotBlank()) {
            resolveDotPathToArray(root, customRules.jsonItemsPath.trim())?.let { listOf(it) }
                ?: findCandidateArrays(root, maxDepth = 6)
        } else {
            findCandidateArrays(root, maxDepth = 6)
        }

        for (array in candidateArrays) {
            array.forEachIndexed { idx, item ->
                val obj = (item as? JsonObject)?.let {
                    (it["node"] as? JsonObject) ?: it
                } ?: return@forEachIndexed

                extractStreamFromObject(obj, baseUrl, customRules)?.let { streams.add(it) }
                val post = extractPostFromObject(obj, baseUrl, idx, fieldsFound, customRules)
                if (post != null) {
                    posts.add(post)
                    post.category?.let { categories.add(it) }
                    post.genres.forEach { categories.add(it) }
                }
                if (looksLikeEpisodeObject(obj)) {
                    extractEpisodeFromObject(obj, baseUrl)?.let { episodes.add(it) }
                }
            }
        }

        // Also handle single-object media endpoints (including WordPress / oEmbed single items)
        if (root is JsonObject && posts.isEmpty()) {
            extractPostFromObject(root, baseUrl, 0, fieldsFound, customRules)?.let { posts.add(it) }
            extractStreamFromObject(root, baseUrl, customRules)?.let { streams.add(it) }
        }

        val dedupedPosts = posts.distinctBy { "${it.contentUrl}|${it.title.lowercase(Locale.ROOT)}" }
        val dedupedEpisodes = episodes.distinctBy { it.episodeUrl }
        val dedupedStreams = streams.distinctBy { it.url }

        return JsonExtractionResult(
            validJson = true,
            posts = dedupedPosts,
            episodes = dedupedEpisodes,
            streams = dedupedStreams,
            categories = categories.toList(),
            nextPageUrl = nextPageUrl,
            hasNextPage = hasNextPage,
            totalItems = totalItems,
            metadataFieldsFound = fieldsFound
        )
    }

    fun extractMetadataFromJson(rawJson: String, baseUrl: String): MediaMetadata? {
        val root = try {
            json.parseToJsonElement(rawJson.trim()) as? JsonObject ?: return null
        } catch (_: Exception) {
            return null
        }
        val target = (root["data"] as? JsonObject) ?: (root["item"] as? JsonObject) ?: root
        val title = target.firstStringOrRendered("title", "name", "headline") ?: return null
        val poster = extractNestedImage(target, baseUrl)
        val backdrop = target.firstStringOrRendered("backdrop", "backdropUrl", "banner", "cover")
            ?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
        val genres = extractListField(target["genres"] ?: target["genre"] ?: target["categories"])
        val cast = extractListField(target["cast"] ?: target["actors"] ?: target["stars"])
        val releaseDate = target.firstStringOrRendered("releaseDate", "release_date", "publishedAt", "datePublished", "date")
        val year = (target["releaseYear"] ?: target["year"])?.let { (it as? JsonPrimitive)?.intOrNull }
            ?: releaseDate?.take(4)?.toIntOrNull()

        val streams = mutableListOf<MediaStream>()
        extractStreamFromObject(target, baseUrl, CustomSelectorRules())?.let { streams.add(it) }
        (target["streams"] as? JsonArray)?.forEach { el ->
            (el as? JsonObject)?.let { extractStreamFromObject(it, baseUrl, CustomSelectorRules())?.let(streams::add) }
        }

        return MediaMetadata(
            title = title,
            originalTitle = target.firstStringOrRendered("originalTitle", "original_title", "alternateName"),
            description = target.firstStringOrRendered("description", "synopsis", "overview", "summary", "excerpt"),
            poster = poster,
            backdrop = backdrop ?: poster,
            releaseDate = releaseDate,
            releaseYear = year,
            rating = target.firstStringOrRendered("rating", "imdbRating", "score"),
            genres = genres,
            cast = cast,
            director = target.firstStringOrRendered("director", "author_name"),
            duration = target.firstStringOrRendered("duration", "runtime"),
            language = target.firstStringOrRendered("language", "lang"),
            country = target.firstStringOrRendered("country", "region"),
            contentType = detectContentType(target),
            sourceUrl = baseUrl,
            discoveredStreams = streams.distinctBy { it.url }
        )
    }

    private fun resolveDotPathToArray(root: JsonElement, dotPath: String): JsonArray? {
        val segments = dotPath.split('.').map { it.trim() }.filter { it.isNotEmpty() }
        var current: JsonElement = root
        for (segment in segments) {
            current = when (current) {
                is JsonObject -> current[segment] ?: return null
                is JsonArray -> {
                    val idx = segment.toIntOrNull() ?: return null
                    current.getOrNull(idx) ?: return null
                }
                else -> return null
            }
        }
        return current as? JsonArray
    }

    private fun findCandidateArrays(element: JsonElement, maxDepth: Int): List<JsonArray> {
        if (maxDepth < 0) return emptyList()
        val found = mutableListOf<JsonArray>()
        when (element) {
            is JsonArray -> {
                if (element.any { it is JsonObject }) {
                    found.add(element)
                }
            }
            is JsonObject -> {
                for (key in COLLECTION_KEYS) {
                    val child = element[key] ?: continue
                    found.addAll(findCandidateArrays(child, maxDepth - 1))
                }
                for ((_, value) in element) {
                    if (value is JsonArray || value is JsonObject) {
                        found.addAll(findCandidateArrays(value, maxDepth - 1))
                    }
                }
            }
            else -> Unit
        }
        return found.distinct()
    }

    private fun extractPostFromObject(
        obj: JsonObject,
        baseUrl: String,
        index: Int,
        fieldsFound: MutableSet<String>,
        customRules: CustomSelectorRules
    ): MediaPost? {
        val titleKeys = buildList {
            if (customRules.jsonTitleKey.isNotBlank()) add(customRules.jsonTitleKey.trim())
            addAll(listOf("title", "name", "headline", "showTitle", "videoTitle", "label"))
        }.toTypedArray()

        val title = obj.firstStringOrRendered(*titleKeys) ?: return null

        val explicitUrlKeys = buildList {
            if (customRules.jsonUrlKey.isNotBlank()) add(customRules.jsonUrlKey.trim())
            addAll(listOf("url", "contentUrl", "link", "href", "webUrl", "shareUrl", "permalink", "canonicalUrl", "path", "route"))
        }.toTypedArray()

        val explicitRawUrl = obj.firstStringOrRendered(*explicitUrlKeys)
        val bareSlug = if (explicitRawUrl == null) obj.firstStringOrRendered("slug") else null
        val rawUrl = explicitRawUrl ?: bareSlug ?: return null
        val detectedType = detectContentType(obj)

        val resolvedUrl = when {
            rawUrl.startsWith("http://") || rawUrl.startsWith("https://") || rawUrl.startsWith("/") -> {
                DomainNormalizer.resolveRelativeUrl(baseUrl, rawUrl)
            }
            rawUrl.contains("/") -> {
                DomainNormalizer.resolveRelativeUrl(baseUrl, "/$rawUrl")
            }
            bareSlug != null -> {
                val cleanSlug = bareSlug.trim().trim('/')
                if (cleanSlug.isEmpty() || cleanSlug.contains(' ')) return null
                val inferredPrefix = inferSlugRoutePrefix(detectedType, obj, baseUrl)
                DomainNormalizer.resolveRelativeUrl(baseUrl, "$inferredPrefix/$cleanSlug")
            }
            else -> {
                DomainNormalizer.resolveRelativeUrl(baseUrl, "/$rawUrl")
            }
        } ?: return null

        val desc = obj.firstStringOrRendered("description", "synopsis", "overview", "summary", "excerpt", "shortDescription")
        val image = if (customRules.jsonImageKey.isNotBlank()) {
            obj.firstStringOrRendered(customRules.jsonImageKey.trim())
                ?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
                ?: extractNestedImage(obj, baseUrl)
        } else {
            extractNestedImage(obj, baseUrl)
        }

        val year = (obj["releaseYear"] ?: obj["year"])?.let { (it as? JsonPrimitive)?.intOrNull }
            ?: obj.firstStringOrRendered("releaseDate", "release_date", "publishedAt", "date")?.take(4)?.toIntOrNull()
        val rating = obj.firstStringOrRendered("rating", "imdbRating", "score", "contentRating")
        val language = obj.firstStringOrRendered("language", "lang", "audioLanguage")
        val category = obj.firstStringOrRendered("category", "section", "typeName")
        val genres = extractListField(obj["genres"] ?: obj["genre"] ?: obj["tags"])

        fieldsFound.add("title")
        if (desc != null) fieldsFound.add("description")
        if (image != null) fieldsFound.add("imageUrl")
        if (year != null) fieldsFound.add("releaseYear")
        if (rating != null) fieldsFound.add("rating")
        if (language != null) fieldsFound.add("language")
        if (genres.isNotEmpty()) fieldsFound.add("genres")

        val id = obj.firstStringOrRendered("id", "_id", "uid", "slug") ?: "json_${resolvedUrl.hashCode()}_$index"

        return MediaPost(
            id = id,
            title = title,
            description = desc,
            imageUrl = image,
            contentUrl = resolvedUrl,
            releaseYear = year,
            rating = rating,
            language = language,
            contentType = detectedType,
            category = category,
            genres = genres
        )
    }

    private fun inferSlugRoutePrefix(
        contentType: ContentType,
        obj: JsonObject,
        baseUrl: String
    ): String {
        val explicitSection = obj.firstStringOrRendered("basePath", "urlPrefix", "routePrefix")
            ?.trim()
            ?.trim('/')
            ?.takeIf { it.isNotEmpty() && !it.contains(' ') }
        if (explicitSection != null) return "/$explicitSection"

        // If the JSON payload came from a known media section URL like /movies or /series, preserve that section
        val basePath = try {
            java.net.URI(baseUrl).rawPath.orEmpty().trim('/')
        } catch (_: Exception) {
            ""
        }
        val firstSegment = basePath.substringBefore('/').lowercase(Locale.ROOT)
        if (firstSegment in setOf("movie", "movies", "film", "films", "watch", "video", "videos", "series", "show", "shows", "tv", "anime", "title")) {
            return "/$firstSegment"
        }

        return when (contentType) {
            ContentType.MOVIE -> "/movie"
            ContentType.SERIES -> "/series"
            ContentType.EPISODE -> "/episode"
            ContentType.VIDEO -> "/video"
            else -> ""
        }
    }

    private fun extractEpisodeFromObject(obj: JsonObject, baseUrl: String): Episode? {
        val title = obj.firstStringOrRendered("title", "name", "episodeTitle") ?: return null
        val rawUrl = obj.firstStringOrRendered("episodeUrl", "url", "contentUrl", "link", "streamUrl") ?: return null
        val url = DomainNormalizer.resolveRelativeUrl(baseUrl, rawUrl) ?: return null
        val epNum = (obj["episodeNumber"] ?: obj["episode_number"] ?: obj["sequence"])
            ?.let { (it as? JsonPrimitive)?.intOrNull }
        val seasonNum = (obj["seasonNumber"] ?: obj["season_number"])
            ?.let { (it as? JsonPrimitive)?.intOrNull }
        return Episode(
            id = obj.firstStringOrRendered("id", "_id") ?: "ep_${url.hashCode()}",
            title = title,
            episodeNumber = epNum,
            seasonNumber = seasonNum,
            description = obj.firstStringOrRendered("description", "synopsis"),
            thumbnail = extractNestedImage(obj, baseUrl),
            episodeUrl = url,
            duration = obj.firstStringOrRendered("duration", "runtime")
        )
    }

    private fun extractStreamFromObject(
        obj: JsonObject,
        baseUrl: String,
        customRules: CustomSelectorRules
    ): MediaStream? {
        val streamKeys = buildList {
            if (customRules.jsonStreamKey.isNotBlank()) add(customRules.jsonStreamKey.trim())
            addAll(
                listOf(
                    "streamUrl", "stream_url", "hlsUrl", "hls", "dashUrl", "dash",
                    "manifestUrl", "videoUrl", "mediaUrl", "playbackUrl", "src", "file"
                )
            )
        }.toTypedArray()

        val candidateUrl = obj.firstStringOrRendered(*streamKeys) ?: return null
        val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, candidateUrl) ?: return null
        val format = JsonLdParser.detectStreamFormat(resolved)
        if (format == com.vertex.providerengine.models.StreamFormat.UNKNOWN) return null
        val isLive = (obj["isLive"] ?: obj["live"])?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false
        return MediaStream(
            id = "stream_${resolved.hashCode()}",
            server = obj.firstStringOrRendered("server", "provider", "source") ?: "Public JSON Stream",
            url = resolved,
            quality = obj.firstStringOrRendered("quality", "resolution", "label"),
            format = format,
            isLive = isLive
        )
    }

    private fun looksLikeEpisodeObject(obj: JsonObject): Boolean {
        return obj.containsKey("episodeNumber") ||
            obj.containsKey("episode_number") ||
            obj.firstStringOrRendered("type", "contentType")?.equals("episode", ignoreCase = true) == true
    }

    private fun detectContentType(obj: JsonObject): ContentType {
        val raw = obj.firstStringOrRendered("contentType", "type", "mediaType", "kind")?.lowercase(Locale.ROOT)
        return when {
            raw == null -> ContentType.UNKNOWN
            raw.contains("movie") || raw.contains("film") -> ContentType.MOVIE
            raw.contains("series") || raw.contains("show") || raw.contains("tv") -> ContentType.SERIES
            raw.contains("episode") -> ContentType.EPISODE
            raw.contains("live") -> ContentType.LIVE
            raw.contains("video") || raw.contains("clip") || raw.contains("trailer") -> ContentType.VIDEO
            raw.contains("article") || raw.contains("news") || raw.contains("post") -> ContentType.ARTICLE
            else -> ContentType.UNKNOWN
        }
    }

    private fun extractNestedImage(obj: JsonObject, baseUrl: String): String? {
        val direct = obj.firstStringOrRendered(
            "imageUrl", "image_url", "poster", "posterUrl", "thumbnail",
            "thumbnailUrl", "thumbnail_url", "thumb", "cover", "image", "jetpack_featured_media_url"
        )
        if (direct != null) return DomainNormalizer.resolveRelativeUrl(baseUrl, direct)
        val imageInfo = obj["imageInfo"] ?: obj["images"] ?: obj["thumbnails"]
        return when (imageInfo) {
            is JsonArray -> imageInfo.firstNotNullOfOrNull { el ->
                (el as? JsonObject)?.firstStringOrRendered("url", "src", "href")
                    ?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
            }
            is JsonObject -> imageInfo.firstStringOrRendered("url", "src", "poster", "landscape", "portrait")
                ?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
            else -> null
        }
    }

    private fun extractListField(element: JsonElement?): List<String> {
        return when (element) {
            is JsonPrimitive -> element.contentOrNull
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            is JsonArray -> element.mapNotNull { el ->
                when (el) {
                    is JsonPrimitive -> el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    is JsonObject -> el.firstStringOrRendered("name", "title", "label")
                    else -> null
                }
            }
            else -> emptyList()
        }.distinct()
    }

    /**
     * Supports both plain string fields (`"title": "Movie"`) and WordPress REST API rendered objects
     * (`"title": {"rendered": "Movie"}`).
     */
    private fun JsonObject.firstStringOrRendered(vararg keys: String): String? {
        for (key in keys) {
            when (val el = this[key]) {
                is JsonPrimitive -> {
                    val value = el.contentOrNull?.trim()
                    if (!value.isNullOrEmpty() && value != "null") return cleanHtmlTags(value)
                }
                is JsonObject -> {
                    val rendered = (el["rendered"] as? JsonPrimitive)?.contentOrNull?.trim()
                        ?: (el["text"] as? JsonPrimitive)?.contentOrNull?.trim()
                    if (!rendered.isNullOrEmpty() && rendered != "null") return cleanHtmlTags(rendered)
                }
                else -> Unit
            }
        }
        return null
    }

    private fun cleanHtmlTags(raw: String): String {
        if (!raw.contains("<")) return raw
        return raw.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
    }
}
