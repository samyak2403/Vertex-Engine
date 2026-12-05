package com.vertex.providerengine.parser

import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.MediaStream
import org.jsoup.nodes.Document
import java.util.Locale

data class HydrationExtractionResult(
    val detectedStateKeys: List<String> = emptyList(),
    val posts: List<MediaPost> = emptyList(),
    val streams: List<MediaStream> = emptyList()
)

/**
 * Extracts structured content from client-side SPA hydration and state script blocks
 * (__NEXT_DATA__, Next.js App Router __next_f, __NUXT__, __INITIAL_STATE__,
 * __REMIX_CONTEXT__, __APOLLO_STATE__, and application/json scripts) without executing arbitrary JS.
 */
object HydrationStateExtractor {

    private val STATE_ASSIGNMENT_PATTERNS = listOf(
        "Next.js Hydration" to Regex("""window\.__NEXT_DATA__\s*=\s*(\{.+?\})\s*;?\s*(?:</script>|$)""", RegexOption.DOT_MATCHES_ALL),
        "Redux / Initial State" to Regex("""window\.__INITIAL_STATE__\s*=\s*(\{.+?\})\s*;?\s*(?:</script>|$)""", RegexOption.DOT_MATCHES_ALL),
        "Preloaded State" to Regex("""window\.__PRELOADED_STATE__\s*=\s*(\{.+?\})\s*;?\s*(?:</script>|$)""", RegexOption.DOT_MATCHES_ALL),
        "Remix Context" to Regex("""window\.__REMIX_CONTEXT__\s*=\s*(\{.+?\})\s*;?\s*(?:</script>|$)""", RegexOption.DOT_MATCHES_ALL),
        "Apollo GraphQL Cache" to Regex("""window\.__APOLLO_STATE__\s*=\s*(\{.+?\})\s*;?\s*(?:</script>|$)""", RegexOption.DOT_MATCHES_ALL),
        "Nuxt State" to Regex("""window\.__NUXT__\s*=\s*(\{.+?\})\s*;?\s*(?:</script>|$)""", RegexOption.DOT_MATCHES_ALL)
    )

    fun extract(
        document: Document,
        baseUrl: String,
        customRules: CustomSelectorRules = CustomSelectorRules()
    ): HydrationExtractionResult {
        val detectedKeys = linkedSetOf<String>()
        val posts = mutableListOf<MediaPost>()
        val streams = mutableListOf<MediaStream>()

        // 1. Standard JSON script tags (<script id="__NEXT_DATA__">, <script type="application/json">)
        document.select("script#__NEXT_DATA__, script#__NUXT_DATA__, script[type=application/json], script[type=application/state+json]")
            .forEach { script ->
                val raw = script.data().trim()
                if (raw.length in 10..900_000 && (raw.startsWith("{") || raw.startsWith("["))) {
                    val id = script.id().ifBlank { "Embedded JSON State" }
                    val parsed = JsonParser.parsePayload(raw, baseUrl, customRules)
                    if (parsed.validJson && (parsed.posts.isNotEmpty() || parsed.streams.isNotEmpty())) {
                        detectedKeys.add(id)
                        posts.addAll(parsed.posts)
                        streams.addAll(parsed.streams)
                    }
                }
            }

        // 2. Inline window.__STATE__ assignments and Next.js App Router self.__next_f.push
        for (script in document.select("script:not([src])")) {
            val data = script.data()
            if (data.length < 30 || data.length > 900_000) continue

            for ((label, regex) in STATE_ASSIGNMENT_PATTERNS) {
                val match = regex.find(data) ?: continue
                val jsonCandidate = match.groupValues[1].trim()
                val parsed = JsonParser.parsePayload(jsonCandidate, baseUrl, customRules)
                if (parsed.validJson && (parsed.posts.isNotEmpty() || parsed.streams.isNotEmpty())) {
                    detectedKeys.add(label)
                    posts.addAll(parsed.posts)
                    streams.addAll(parsed.streams)
                }
            }

            // Next.js App Router Flight chunks: self.__next_f.push([1,"..."])
            if (data.contains("__next_f.push")) {
                extractNextFlightJsonObjects(data, baseUrl, customRules).let { (flightPosts, flightStreams) ->
                    if (flightPosts.isNotEmpty() || flightStreams.isNotEmpty()) {
                        detectedKeys.add("Next.js App Router Flight")
                        posts.addAll(flightPosts)
                        streams.addAll(flightStreams)
                    }
                }
            }
        }

        return HydrationExtractionResult(
            detectedStateKeys = detectedKeys.toList(),
            posts = posts.distinctBy { "${it.contentUrl}|${it.title.lowercase(Locale.ROOT)}" }.take(100),
            streams = streams.distinctBy { it.url }
        )
    }

    private fun extractNextFlightJsonObjects(
        scriptText: String,
        baseUrl: String,
        customRules: CustomSelectorRules
    ): Pair<List<MediaPost>, List<MediaStream>> {
        val posts = mutableListOf<MediaPost>()
        val streams = mutableListOf<MediaStream>()
        val unescaped = scriptText
            .replace("\\\"", "\"")
            .replace("\\\\/", "/")

        val objectRegex = Regex("""\{[^{}]{20,1200}\}""")
        objectRegex.findAll(unescaped).take(80).forEach { match ->
            val candidate = match.value
            if (candidate.contains("\"title\"") || candidate.contains("\"name\"") || candidate.contains(".m3u8")) {
                val parsed = JsonParser.parsePayload(candidate, baseUrl, customRules)
                if (parsed.validJson) {
                    posts.addAll(parsed.posts)
                    streams.addAll(parsed.streams)
                }
            }
        }
        return posts to streams
    }
}
