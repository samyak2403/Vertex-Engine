package com.vertex.providerengine.parser

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.SeasonReference
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.network.DomainNormalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.nodes.Document
import java.util.Locale

data class JsonLdExtraction(
    val siteName: String? = null,
    val siteDescription: String? = null,
    val siteLogo: String? = null,
    val searchUrlTemplate: String? = null,
    val posts: List<MediaPost> = emptyList(),
    val primaryMetadata: MediaMetadata? = null,
    val episodes: List<Episode> = emptyList(),
    val streams: List<MediaStream> = emptyList(),
    val detectedTypes: Set<String> = emptySet()
)

object JsonLdParser {

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(document: Document, baseUrl: String): JsonLdExtraction {
        val scripts = document.select("script[type=application/ld+json]")
        if (scripts.isEmpty()) return JsonLdExtraction()

        val objects = mutableListOf<JsonObject>()
        for (script in scripts) {
            val raw = script.data().trim()
            if (raw.isEmpty() || raw.length > 500_000) continue
            try {
                val element = lenientJson.parseToJsonElement(raw)
                collectObjects(element, objects)
            } catch (_: Exception) {
                // Ignore malformed JSON-LD blocks gracefully
            }
        }

        if (objects.isEmpty()) return JsonLdExtraction()

        var siteName: String? = null
        var siteDesc: String? = null
        var siteLogo: String? = null
        var searchTemplate: String? = null
        val posts = mutableListOf<MediaPost>()
        val episodes = mutableListOf<Episode>()
        val streams = mutableListOf<MediaStream>()
        val types = linkedSetOf<String>()
        var primaryMeta: MediaMetadata? = null

        for (obj in objects) {
            val objTypes = extractTypes(obj)
            types.addAll(objTypes)

            for (type in objTypes) {
                when (type.lowercase(Locale.ROOT)) {
                    "website", "organization" -> {
                        if (siteName == null) siteName = obj.stringField("name")
                        if (siteDesc == null) siteDesc = obj.stringField("description")
                        if (siteLogo == null) {
                            siteLogo = extractImageUrl(obj["logo"] ?: obj["image"], baseUrl)
                        }
                        if (searchTemplate == null) {
                            searchTemplate = extractSearchAction(obj, baseUrl)
                        }
                    }

                    "itemlist" -> {
                        val listElements = obj["itemListElement"] as? JsonArray ?: continue
                        listElements.forEachIndexed { idx, el ->
                            val itemObj = (el as? JsonObject)?.let {
                                (it["item"] as? JsonObject) ?: it
                            } ?: return@forEachIndexed
                            parseMediaPostFromObject(itemObj, baseUrl, idx)?.let { posts.add(it) }
                        }
                    }

                    "movie", "tvseries", "tvclip", "videoobject", "clip", "creativework" -> {
                        val meta = parseMetadataFromObject(obj, type, baseUrl)
                        if (meta != null) {
                            if (primaryMeta == null || isRicherMetadata(meta, primaryMeta)) {
                                primaryMeta = meta
                            }
                            streams.addAll(meta.discoveredStreams)
                        }
                        parseMediaPostFromObject(obj, baseUrl, posts.size)?.let { posts.add(it) }
                        episodes.addAll(extractEpisodesFromSeries(obj, baseUrl))
                    }

                    "tvepisode", "episode" -> {
                        parseEpisodeFromObject(obj, baseUrl, null)?.let { episodes.add(it) }
                    }
                }
            }
        }

        return JsonLdExtraction(
            siteName = siteName,
            siteDescription = siteDesc,
            siteLogo = siteLogo,
            searchUrlTemplate = searchTemplate,
            posts = posts.distinctBy { it.contentUrl },
            primaryMetadata = primaryMeta,
            episodes = episodes.distinctBy { it.episodeUrl },
            streams = streams.distinctBy { it.url },
            detectedTypes = types
        )
    }

    private fun collectObjects(element: JsonElement, out: MutableList<JsonObject>) {
        when (element) {
            is JsonObject -> {
                val graph = element["@graph"]
                if (graph != null) {
                    collectObjects(graph, out)
                } else {
                    out.add(element)
                }
            }
            is JsonArray -> element.forEach { collectObjects(it, out) }
            else -> Unit
        }
    }

    private fun extractTypes(obj: JsonObject): List<String> {
        val raw = obj["@type"] ?: return emptyList()
        return when (raw) {
            is JsonPrimitive -> listOfNotNull(raw.contentOrNull)
            is JsonArray -> raw.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            else -> emptyList()
        }
    }

    private fun extractSearchAction(obj: JsonObject, baseUrl: String): String? {
        val potential = obj["potentialAction"] ?: return null
        val candidates = when (potential) {
            is JsonObject -> listOf(potential)
            is JsonArray -> potential.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        for (action in candidates) {
            val types = extractTypes(action)
            if (types.any { it.equals("SearchAction", ignoreCase = true) }) {
                val target = action["target"]
                val template = when (target) {
                    is JsonPrimitive -> target.contentOrNull
                    is JsonObject -> target.stringField("urlTemplate")
                    else -> null
                }
                if (!template.isNullOrBlank()) {
                    val sanitized = template.replace("{search_term_string}", "{query}")
                    return if (sanitized.startsWith("http://") || sanitized.startsWith("https://")) {
                        sanitized
                    } else {
                        DomainNormalizer.resolveRelativeUrl(baseUrl, sanitized)
                    }
                }
            }
        }
        return null
    }

    private fun parseMediaPostFromObject(obj: JsonObject, baseUrl: String, index: Int): MediaPost? {
        val title = obj.stringField("name") ?: obj.stringField("headline") ?: return null
        val rawUrl = obj.stringField("url") ?: obj.stringField("@id") ?: return null
        val contentUrl = DomainNormalizer.resolveRelativeUrl(baseUrl, rawUrl) ?: return null
        val imageUrl = extractImageUrl(obj["image"] ?: obj["thumbnailUrl"], baseUrl)
        val types = extractTypes(obj)
        val contentType = mapContentType(types.firstOrNull())
        val releaseDate = obj.stringField("datePublished") ?: obj.stringField("uploadDate")
        val year = releaseDate?.take(4)?.toIntOrNull()
        val rating = extractRating(obj)
        val genres = extractStringList(obj["genre"])
        val language = extractLanguage(obj["inLanguage"])

        return MediaPost(
            id = "jsonld_${contentUrl.hashCode()}_$index",
            title = title,
            description = obj.stringField("description"),
            imageUrl = imageUrl,
            contentUrl = contentUrl,
            releaseYear = year,
            rating = rating,
            language = language,
            contentType = contentType,
            genres = genres
        )
    }

    private fun parseMetadataFromObject(obj: JsonObject, type: String, baseUrl: String): MediaMetadata? {
        val title = obj.stringField("name") ?: obj.stringField("headline") ?: return null
        val poster = extractImageUrl(obj["image"] ?: obj["thumbnailUrl"], baseUrl)
        val releaseDate = obj.stringField("datePublished") ?: obj.stringField("uploadDate")
        val year = releaseDate?.take(4)?.toIntOrNull()
        val genres = extractStringList(obj["genre"])
        val cast = extractPersonNames(obj["actor"])
        val director = extractPersonNames(obj["director"]).firstOrNull()
        val duration = formatIsoDuration(obj.stringField("duration"))
        val language = extractLanguage(obj["inLanguage"])
        val country = when (val c = obj["countryOfOrigin"]) {
            is JsonPrimitive -> c.contentOrNull
            is JsonObject -> c.stringField("name")
            else -> null
        }

        val discoveredStreams = mutableListOf<MediaStream>()
        val contentUrlStream = obj.stringField("contentUrl")?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
        if (contentUrlStream != null && looksLikePlayableStream(contentUrlStream)) {
            discoveredStreams.add(
                MediaStream(
                    id = "ld_${contentUrlStream.hashCode()}",
                    server = "JSON-LD Media",
                    url = contentUrlStream,
                    format = detectStreamFormat(contentUrlStream),
                    quality = obj.stringField("videoQuality")
                )
            )
        }

        val seasons = mutableListOf<SeasonReference>()
        val containsSeason = obj["containsSeason"]
        val seasonObjects = when (containsSeason) {
            is JsonObject -> listOf(containsSeason)
            is JsonArray -> containsSeason.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        seasonObjects.forEachIndexed { idx, sObj ->
            val sNum = (sObj["seasonNumber"] as? JsonPrimitive)?.intOrNull ?: (idx + 1)
            val sUrl = sObj.stringField("url")?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
                ?: obj.stringField("url")?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
                ?: baseUrl
            seasons.add(
                SeasonReference(
                    seasonNumber = sNum,
                    title = sObj.stringField("name") ?: "Season $sNum",
                    seasonUrl = sUrl,
                    episodeCount = (sObj["numberOfEpisodes"] as? JsonPrimitive)?.intOrNull
                )
            )
        }

        return MediaMetadata(
            title = title,
            originalTitle = obj.stringField("alternateName"),
            description = obj.stringField("description"),
            poster = poster,
            backdrop = poster,
            releaseDate = releaseDate,
            releaseYear = year,
            rating = extractRating(obj),
            genres = genres,
            cast = cast,
            director = director,
            duration = duration,
            language = language,
            country = country,
            contentType = mapContentType(type),
            sourceUrl = obj.stringField("url")?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) } ?: baseUrl,
            seasonUrls = seasons,
            discoveredStreams = discoveredStreams
        )
    }

    private fun extractEpisodesFromSeries(obj: JsonObject, baseUrl: String): List<Episode> {
        val result = mutableListOf<Episode>()
        val directEpisodes = obj["episode"]
        if (directEpisodes != null) {
            val list = when (directEpisodes) {
                is JsonObject -> listOf(directEpisodes)
                is JsonArray -> directEpisodes.mapNotNull { it as? JsonObject }
                else -> emptyList()
            }
            list.forEach { epObj ->
                parseEpisodeFromObject(epObj, baseUrl, null)?.let { result.add(it) }
            }
        }
        val seasons = obj["containsSeason"]
        val seasonList = when (seasons) {
            is JsonObject -> listOf(seasons)
            is JsonArray -> seasons.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        seasonList.forEachIndexed { idx, sObj ->
            val sNum = (sObj["seasonNumber"] as? JsonPrimitive)?.intOrNull ?: (idx + 1)
            val eps = sObj["episode"]
            val epList = when (eps) {
                is JsonObject -> listOf(eps)
                is JsonArray -> eps.mapNotNull { it as? JsonObject }
                else -> emptyList()
            }
            epList.forEach { epObj ->
                parseEpisodeFromObject(epObj, baseUrl, sNum)?.let { result.add(it) }
            }
        }
        return result
    }

    private fun parseEpisodeFromObject(obj: JsonObject, baseUrl: String, fallbackSeason: Int?): Episode? {
        val title = obj.stringField("name") ?: return null
        val epUrl = obj.stringField("url")?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
            ?: obj.stringField("@id")?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
            ?: return null
        val epNum = (obj["episodeNumber"] as? JsonPrimitive)?.intOrNull
        val seasonNum = (obj["partOfSeason"] as? JsonObject)?.let { (it["seasonNumber"] as? JsonPrimitive)?.intOrNull }
            ?: fallbackSeason
        return Episode(
            id = "ep_${epUrl.hashCode()}",
            title = title,
            episodeNumber = epNum,
            seasonNumber = seasonNum,
            description = obj.stringField("description"),
            thumbnail = extractImageUrl(obj["image"] ?: obj["thumbnailUrl"], baseUrl),
            episodeUrl = epUrl,
            duration = formatIsoDuration(obj.stringField("duration"))
        )
    }

    private fun isRicherMetadata(candidate: MediaMetadata, current: MediaMetadata): Boolean {
        val candidateScore = listOfNotNull(
            candidate.description, candidate.poster, candidate.releaseDate,
            candidate.director, candidate.duration, candidate.rating
        ).size + candidate.genres.size + candidate.cast.size
        val currentScore = listOfNotNull(
            current.description, current.poster, current.releaseDate,
            current.director, current.duration, current.rating
        ).size + current.genres.size + current.cast.size
        return candidateScore > currentScore
    }

    private fun extractImageUrl(element: JsonElement?, baseUrl: String): String? {
        val raw = when (element) {
            is JsonPrimitive -> element.contentOrNull
            is JsonObject -> element.stringField("url") ?: element.stringField("contentUrl")
            is JsonArray -> element.firstNotNullOfOrNull { extractImageUrl(it, baseUrl) }
            else -> null
        } ?: return null
        return DomainNormalizer.resolveRelativeUrl(baseUrl, raw)
    }

    private fun extractRating(obj: JsonObject): String? {
        val agg = obj["aggregateRating"] as? JsonObject ?: return obj.stringField("contentRating")
        val value = agg["ratingValue"]?.jsonPrimitive?.contentOrNull ?: return obj.stringField("contentRating")
        val best = agg["bestRating"]?.jsonPrimitive?.contentOrNull
        return if (best != null) "$value/$best" else value
    }

    private fun extractPersonNames(element: JsonElement?): List<String> {
        return when (element) {
            is JsonPrimitive -> listOfNotNull(element.contentOrNull?.takeIf { it.isNotBlank() })
            is JsonObject -> listOfNotNull(element.stringField("name"))
            is JsonArray -> element.flatMap { extractPersonNames(it) }
            else -> emptyList()
        }.distinct()
    }

    private fun extractStringList(element: JsonElement?): List<String> {
        return when (element) {
            is JsonPrimitive -> element.contentOrNull
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
            else -> emptyList()
        }.distinct()
    }

    private fun extractLanguage(element: JsonElement?): String? {
        return when (element) {
            is JsonPrimitive -> element.contentOrNull
            is JsonObject -> element.stringField("name") ?: element.stringField("alternateName")
            is JsonArray -> element.firstNotNullOfOrNull { extractLanguage(it) }
            else -> null
        }
    }

    fun formatIsoDuration(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val match = Regex("^PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?$", RegexOption.IGNORE_CASE).matchEntire(raw.trim())
            ?: return raw.trim()
        val hours = match.groupValues[1].toIntOrNull() ?: 0
        val mins = match.groupValues[2].toIntOrNull() ?: 0
        val secs = match.groupValues[3].toIntOrNull() ?: 0
        return buildString {
            if (hours > 0) append("${hours}h ")
            if (mins > 0) append("${mins}m ")
            if (secs > 0 && hours == 0) append("${secs}s")
        }.trim().ifEmpty { raw.trim() }
    }

    fun detectStreamFormat(url: String): StreamFormat {
        val clean = url.substringBefore('?').lowercase(Locale.ROOT)
        return when {
            clean.endsWith(".m3u8") -> StreamFormat.HLS
            clean.endsWith(".mpd") -> StreamFormat.DASH
            clean.endsWith(".mp4") || clean.endsWith(".m4v") -> StreamFormat.MP4
            clean.endsWith(".webm") -> StreamFormat.WEBM
            clean.endsWith(".mp3") || clean.endsWith(".aac") || clean.endsWith(".ogg") -> StreamFormat.AUDIO
            else -> StreamFormat.UNKNOWN
        }
    }

    fun looksLikePlayableStream(url: String): Boolean {
        return detectStreamFormat(url) != StreamFormat.UNKNOWN
    }

    private fun mapContentType(type: String?): ContentType {
        return when (type?.lowercase(Locale.ROOT)) {
            "movie" -> ContentType.MOVIE
            "tvseries", "tvseason" -> ContentType.SERIES
            "tvepisode", "episode" -> ContentType.EPISODE
            "videoobject", "tvclip", "clip" -> ContentType.VIDEO
            "broadcastevent", "liveblogposting" -> ContentType.LIVE
            else -> ContentType.UNKNOWN
        }
    }

    private fun JsonObject.stringField(key: String): String? {
        return (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
}
