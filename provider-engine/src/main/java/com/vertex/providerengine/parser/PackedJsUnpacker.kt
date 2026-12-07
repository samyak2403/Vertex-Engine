package com.vertex.providerengine.parser

import com.vertex.providerengine.network.DomainNormalizer
import org.jsoup.nodes.Document
import java.util.Locale

/**
 * Pure-Kotlin safe de-obfuscator & multi-hop redirect extractor for public video players.
 * Supports:
 * 1. Dean Edwards `eval(function(p,a,c,k,e,d){...}('...', radix, count, '...'.split('|')))` unpacking
 * 2. Hex escape decoding (`\x68\x74\x74\x70...`)
 * 3. Meta-refresh, JS `window.location` redirects, and intermediate "Watch / Server / Continue" hop pages
 * Zero JavaScript execution is performed.
 */
object PackedJsUnpacker {

    private const val BASE62_ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

    private val PACKED_BLOCK_REGEX = Regex(
        """eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*[dr]\s*\).*?\}\s*\(\s*(['"])(.*?)\1\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(['"])(.*?)\5\s*\.split\s*\(\s*['"]\|['"]\s*\)""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    private val WORD_TOKEN_REGEX = Regex("""\b[0-9a-zA-Z]+\b""")

    private val HEX_ESCAPE_REGEX = Regex("""\\x([0-9a-fA-F]{2})""")

    private val META_REFRESH_URL_REGEX = Regex(
        """url\s*=\s*['"]?([^'";\s>]+)['"]?""",
        RegexOption.IGNORE_CASE
    )

    private val JS_LOCATION_REDIRECT_REGEX = Regex(
        """(?:window\.|top\.|self\.)?location(?:\.href)?\s*(?:=|\.(?:replace|assign)\s*\()\s*["']((?:https?:)?//[^"'\s<>]{6,1200}|/[^"'\s<>]{3,800})["']""",
        RegexOption.IGNORE_CASE
    )

    private val HOP_BUTTON_HINTS = listOf(
        "watch now", "watch online", "play video", "play now", "stream now", "continue",
        "proceed", "generate link", "direct link", "instant", "fast server", "mirror",
        "server 1", "server 2", "server 3", "hd server", "cloud", "g-direct", "v-cloud",
        "hubcloud", "gdflix", "gofile", "pixeldrain", "streamwish", "filemoon", "dood",
        "mixdrop", "open player", "click here to watch"
    )

    /**
     * Finds and safely unpacks all Dean Edwards packed JS blocks in the input text.
     */
    fun unpackAll(input: String): List<String> {
        if (!input.contains("eval(", ignoreCase = true) || !input.contains(".split(")) {
            return emptyList()
        }
        val unpackedList = mutableListOf<String>()
        PACKED_BLOCK_REGEX.findAll(input).take(6).forEach { match ->
            val rawPayload = unescapeJsString(match.groupValues[2])
            val radix = match.groupValues[3].toIntOrNull()?.coerceIn(2, 62) ?: return@forEach
            val count = match.groupValues[4].toIntOrNull()?.coerceIn(0, 10_000) ?: return@forEach
            val symtab = unescapeJsString(match.groupValues[6]).split('|')
            if (rawPayload.isBlank() || symtab.isEmpty()) return@forEach

            val dict = HashMap<String, String>(count.coerceAtLeast(symtab.size))
            for (i in 0 until minOf(count, symtab.size)) {
                val word = symtab[i]
                if (word.isNotEmpty()) {
                    dict[encodeBase(i, radix)] = word
                }
            }

            val decoded = WORD_TOKEN_REGEX.replace(rawPayload) { token ->
                dict[token.value] ?: token.value
            }
            if (decoded.isNotBlank()) {
                unpackedList.add(decoded)
            }
        }
        return unpackedList
    }

    /**
     * Decodes `\xNN` hex-escaped string payloads frequently used in obfuscated player configs.
     */
    fun decodeHexEscapes(input: String): String {
        if (!input.contains("\\x")) return input
        return HEX_ESCAPE_REGEX.replace(input) { m ->
            val code = m.groupValues[1].toIntOrNull(16)
            if (code != null && code in 32..126) code.toChar().toString() else m.value
        }
    }

    /**
     * Extracts safe multi-hop redirect candidates (meta refresh, JS location redirect,
     * and intermediate watch/server buttons) for recursive stream resolution.
     */
    fun extractRedirectHopCandidates(
        document: Document,
        unescapedHtml: String,
        baseUrl: String
    ): List<EmbedCandidate> {
        val candidates = mutableListOf<EmbedCandidate>()

        // 1. <meta http-equiv="refresh" content="0;url=...">
        document.select("meta[http-equiv~=(?i)refresh][content]").forEach { meta ->
            val content = meta.attr("content")
            val target = META_REFRESH_URL_REGEX.find(content)?.groupValues?.getOrNull(1)?.trim() ?: return@forEach
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, target) ?: return@forEach
            if (!resolved.equals(baseUrl, ignoreCase = true)) {
                candidates.add(
                    EmbedCandidate(
                        url = resolved,
                        label = "Redirect Target",
                        parentUrl = baseUrl,
                        priority = 11
                    )
                )
            }
        }

        // 2. JavaScript window.location / location.replace redirects
        JS_LOCATION_REDIRECT_REGEX.findAll(unescapedHtml).take(6).forEachIndexed { idx, match ->
            val raw = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (raw.isEmpty() || raw.contains("login", true) || raw.contains("adblock", true)) return@forEachIndexed
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, raw) ?: return@forEachIndexed
            if (!resolved.equals(baseUrl, ignoreCase = true)) {
                candidates.add(
                    EmbedCandidate(
                        url = resolved,
                        label = "JS Redirect ${idx + 1}",
                        parentUrl = baseUrl,
                        priority = 9
                    )
                )
            }
        }

        // 3. Intermediate "Watch / Stream / Fast Server / Continue" buttons on wrapper pages
        document.select("a[href], button[data-url], button[data-href]").forEachIndexed { idx, el ->
            val raw = el.attr("href").ifBlank { el.attr("data-url") }.ifBlank { el.attr("data-href") }.trim()
            if (raw.isEmpty() || raw.startsWith("#") || raw.startsWith("javascript:", true)) return@forEachIndexed
            val text = el.text().replace(Regex("""\s+"""), " ").trim()
            val lowerText = text.lowercase(Locale.ROOT)
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, raw) ?: return@forEachIndexed
            val lowerUrl = resolved.lowercase(Locale.ROOT)

            val matchesHopHint = HOP_BUTTON_HINTS.any { hint ->
                lowerText.contains(hint) || lowerUrl.contains(hint.replace(" ", ""))
            }
            if (!matchesHopHint) return@forEachIndexed
            if (lowerUrl.contains("login") || lowerUrl.contains("register") || lowerUrl.contains("telegram") || lowerUrl.contains("discord")) {
                return@forEachIndexed
            }

            candidates.add(
                EmbedCandidate(
                    url = resolved,
                    label = text.takeIf { it.length in 2..40 } ?: "Server Hop ${idx + 1}",
                    parentUrl = baseUrl,
                    priority = 6
                )
            )
        }

        return candidates.distinctBy { it.url }.take(6)
    }

    private fun encodeBase(value: Int, radix: Int): String {
        if (value == 0) return "0"
        var n = value
        val sb = StringBuilder()
        while (n > 0) {
            sb.append(BASE62_ALPHABET[n % radix])
            n /= radix
        }
        return sb.reverse().toString()
    }

    private fun unescapeJsString(raw: String): String {
        return raw
            .replace("\\'", "'")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\/", "/")
    }
}
