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

    private val ONCLICK_URL_REGEX = Regex(
        """(?:window\.open|location\.href\s*=|location\.(?:assign|replace)|openLink|goTo)\s*\(?\s*['"]((?:https?:)?//[^'"\s<>]{6,1200}|/[^'"\s<>]{3,800})['"]""",
        RegexOption.IGNORE_CASE
    )

    private val HOP_BUTTON_HINTS = listOf(
        "watch now", "watch online", "play video", "play now", "stream now", "continue",
        "proceed", "generate link", "direct link", "instant", "fast server", "mirror",
        "server 1", "server 2", "server 3", "hd server", "cloud", "open player",
        "click here to watch", "click to continue", "download", "direct download",
        "fast download", "instant download", "get link", "go to link", "start download",
        "verify", "file server", "watch online"
    )

    private val QUALITY_HOP_REGEX = Regex(
        """\b(480p|720p|1080p|1440p|2160p|4k|fhd|uhd|hevc|web-dl|bluray|dual audio)\b""",
        RegexOption.IGNORE_CASE
    )

    private val REDIRECT_QUERY_KEYS = setOf(
        "r", "url", "link", "id", "go", "to", "redirect", "target", "u", "l", "dest", "next", "dl", "file"
    )

    private val NON_MEDIA_NAV_TOKENS = listOf(
        "login", "signin", "sign-in", "register", "signup", "sign-up", "logout",
        "telegram", "discord", "whatsapp", "facebook.com", "twitter.com", "x.com",
        "instagram.com", "/category/", "/tag/", "/genre/", "/author/", "/page/",
        "/privacy", "/terms", "/dmca", "/contact", "/about", "mailto:", "tel:"
    )

    private val UNSAFE_FORM_TOKENS = listOf(
        "login", "signin", "sign-in", "sign_in", "register", "signup", "sign-up",
        "password", "passwd", "auth", "oauth", "sso", "captcha", "recaptcha",
        "hcaptcha", "turnstile", "cf-chl", "comment", "reply", "search",
        "subscribe", "newsletter", "checkout", "payment", "billing", "credit",
        "donate", "contact", "report", "wp-login", "wp-comments"
    )

    private val SAFE_GATEWAY_FORM_HINTS = listOf(
        "download", "direct", "continue", "proceed", "verify", "generate", "link",
        "watch", "stream", "play", "server", "mirror", "get", "go", "file", "video",
        "token", "hash", "op", "rand", "code", "id"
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
     * Inspects URL query parameters (`?r=`, `?url=`, `?link=`, `?id=`, `?go=`, `?redirect=`, etc.)
     * for URL-encoded or Base64-encoded destination URLs (e.g., `?r=aHR0cHM6Ly8...`).
     */
    fun extractQueryRedirectTarget(url: String): String? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isBlank()) return null
        val pairs = query.split('&')
        for (pair in pairs) {
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val key = pair.substring(0, eqIdx).trim().lowercase(Locale.ROOT)
            if (key !in REDIRECT_QUERY_KEYS) continue
            val rawVal = pair.substring(eqIdx + 1).trim()
            if (rawVal.length < 8) continue

            val urlDecoded = decodeUrlLenient(rawVal)
            if (urlDecoded.startsWith("http://", ignoreCase = true) ||
                urlDecoded.startsWith("https://", ignoreCase = true)
            ) {
                val doubleDecoded = if (urlDecoded.contains("%3A%2F%2F", ignoreCase = true)) {
                    decodeUrlLenient(urlDecoded)
                } else {
                    urlDecoded
                }
                if (!DeepStreamExtractor.isBlockedEmbedUrl(doubleDecoded)) {
                    return doubleDecoded
                }
            }

            // Try Base64 decoding (standard or URL-safe)
            val candidateB64 = urlDecoded.trim()
            if (candidateB64.length >= 16 && candidateB64.all {
                    it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "+/=_-"
                }
            ) {
                val decoded = DeepStreamExtractor.decodeBase64Utf8(candidateB64)?.trim()
                if (!decoded.isNullOrBlank()) {
                    val unwrapped = if (decoded.contains("%3A%2F%2F", ignoreCase = true)) {
                        decodeUrlLenient(decoded)
                    } else {
                        decoded
                    }
                    if ((unwrapped.startsWith("http://", ignoreCase = true) ||
                            unwrapped.startsWith("https://", ignoreCase = true)) &&
                        !DeepStreamExtractor.isBlockedEmbedUrl(unwrapped)
                    ) {
                        return unwrapped
                    }
                }
            }
        }
        return null
    }

    /**
     * Extracts safe multi-hop redirect candidates (meta refresh, JS location redirects,
     * query-parameter redirects, onclick/data-redirect targets, safe non-auth public forms,
     * and intermediate watch/quality/download buttons) for recursive stream resolution.
     */
    fun extractRedirectHopCandidates(
        document: Document,
        unescapedHtml: String,
        baseUrl: String
    ): List<EmbedCandidate> {
        val candidates = mutableListOf<EmbedCandidate>()

        // 0. If the current page URL itself encodes a query redirect target, surface it immediately
        extractQueryRedirectTarget(baseUrl)?.let { decodedTarget ->
            if (!decodedTarget.equals(baseUrl, ignoreCase = true)) {
                candidates.add(
                    EmbedCandidate(
                        url = decodedTarget,
                        label = "Decoded Redirect Target",
                        parentUrl = baseUrl,
                        priority = 12
                    )
                )
            }
        }

        // 1. <meta http-equiv="refresh" content="0;url=...">
        document.select("meta[http-equiv~=(?i)refresh][content]").forEach { meta ->
            val content = meta.attr("content")
            val target = META_REFRESH_URL_REGEX.find(content)?.groupValues?.getOrNull(1)?.trim() ?: return@forEach
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, target) ?: return@forEach
            if (!resolved.equals(baseUrl, ignoreCase = true) && !DeepStreamExtractor.isBlockedEmbedUrl(resolved)) {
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
            if (!resolved.equals(baseUrl, ignoreCase = true) && !DeepStreamExtractor.isBlockedEmbedUrl(resolved)) {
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

        // 3. Safe public non-authentication <form> gateways (hidden-token GET/POST download/mirror pages)
        extractSafeGatewayFormCandidates(document, baseUrl, candidates)

        // 4. Elements with onclick="window.open(...)" / onclick="location.href=..." or data-redirect/data-link
        document.select("[onclick], [data-redirect], [data-link], [data-target]").forEachIndexed { idx, el ->
            val rawCandidates = buildList {
                val onclick = el.attr("onclick").trim()
                if (onclick.isNotEmpty()) {
                    ONCLICK_URL_REGEX.findAll(onclick).forEach { m ->
                        m.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
                listOf("data-redirect", "data-link", "data-target").forEach { attr ->
                    val v = el.attr(attr).trim()
                    if (v.startsWith("http://", true) || v.startsWith("https://", true) || v.startsWith("//") || v.startsWith("/")) {
                        add(v)
                    }
                }
            }
            val labelText = el.text().replace(Regex("""\s+"""), " ").trim()
            rawCandidates.forEach { rawUrl ->
                val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, rawUrl) ?: return@forEach
                val lowerUrl = resolved.lowercase(Locale.ROOT)
                if (resolved.equals(baseUrl, ignoreCase = true) ||
                    DeepStreamExtractor.isBlockedEmbedUrl(resolved) ||
                    NON_MEDIA_NAV_TOKENS.any { lowerUrl.contains(it) }
                ) {
                    return@forEach
                }
                val decodedRedirect = extractQueryRedirectTarget(resolved)
                if (decodedRedirect != null && !decodedRedirect.equals(baseUrl, ignoreCase = true)) {
                    candidates.add(
                        EmbedCandidate(
                            url = decodedRedirect,
                            label = labelText.takeIf { it.length in 2..40 } ?: "Action Link ${idx + 1}",
                            parentUrl = baseUrl,
                            priority = 9
                        )
                    )
                }
                candidates.add(
                    EmbedCandidate(
                        url = resolved,
                        label = labelText.takeIf { it.length in 2..40 } ?: "Action Hop ${idx + 1}",
                        parentUrl = baseUrl,
                        priority = 7
                    )
                )
            }
        }

        // 5. Intermediate "Watch / Stream / Quality / Download / Fast Server / Continue" buttons on wrapper pages
        document.select("a[href], button[data-url], button[data-href]").forEachIndexed { idx, el ->
            if (isInsideNavChrome(el)) return@forEachIndexed
            val raw = el.attr("href").ifBlank { el.attr("data-url") }.ifBlank { el.attr("data-href") }.trim()
            if (raw.isEmpty() || raw.startsWith("#") || raw.startsWith("javascript:", true)) return@forEachIndexed
            val text = el.text().replace(Regex("""\s+"""), " ").trim()
            val lowerText = text.lowercase(Locale.ROOT)
            val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, raw) ?: return@forEachIndexed
            val lowerUrl = resolved.lowercase(Locale.ROOT)
            if (resolved.equals(baseUrl, ignoreCase = true) || DeepStreamExtractor.isBlockedEmbedUrl(resolved)) {
                return@forEachIndexed
            }
            if (NON_MEDIA_NAV_TOKENS.any { lowerUrl.contains(it) }) {
                return@forEachIndexed
            }

            val matchesHopHint = HOP_BUTTON_HINTS.any { hint ->
                lowerText.contains(hint) || lowerUrl.contains(hint.replace(" ", ""))
            }
            val matchesQualityHint = QUALITY_HOP_REGEX.containsMatchIn(text) ||
                QUALITY_HOP_REGEX.containsMatchIn(el.parent()?.text()?.take(120).orEmpty())
            val decodedQueryRedirect = extractQueryRedirectTarget(resolved)

            if (!matchesHopHint && !matchesQualityHint && decodedQueryRedirect == null) {
                return@forEachIndexed
            }

            val label = text.takeIf { it.length in 2..44 } ?: "Server Hop ${idx + 1}"
            if (decodedQueryRedirect != null && !decodedQueryRedirect.equals(baseUrl, ignoreCase = true)) {
                candidates.add(
                    EmbedCandidate(
                        url = decodedQueryRedirect,
                        label = label,
                        parentUrl = baseUrl,
                        priority = 9
                    )
                )
            }
            candidates.add(
                EmbedCandidate(
                    url = resolved,
                    label = label,
                    parentUrl = baseUrl,
                    priority = if (matchesHopHint) 7 else 6
                )
            )
        }

        return candidates
            .filterNot { it.formPostFields.isNullOrEmpty() && it.url.equals(baseUrl, ignoreCase = true) }
            .sortedByDescending { it.priority }
            .distinctBy { it.url to (it.formPostFields?.entries?.sortedBy { e -> e.key }?.joinToString("&") { e -> "${e.key}=${e.value}" } ?: "") }
            .take(12)
    }

    private fun extractSafeGatewayFormCandidates(
        document: Document,
        baseUrl: String,
        out: MutableList<EmbedCandidate>
    ) {
        document.select("form").take(6).forEachIndexed { idx, form ->
            // Strict safety check: never auto-submit forms with password, email, file upload, or textarea fields
            if (form.select("input[type~=(?i)(password|email|file|tel)], textarea").isNotEmpty()) {
                return@forEachIndexed
            }

            val rawAction = form.attr("action").trim()
            val method = form.attr("method").trim().lowercase(Locale.ROOT).ifBlank { "get" }
            val submitText = form.select("button, input[type=submit]").text()
                .ifBlank { form.selectFirst("input[type=submit]")?.attr("value").orEmpty() }
                .replace(Regex("""\s+"""), " ")
                .trim()
            val formFingerprint = buildString {
                append(rawAction).append(' ')
                append(form.id()).append(' ')
                append(form.className()).append(' ')
                append(form.attr("name")).append(' ')
                append(submitText).append(' ')
                form.select("input").forEach { inp ->
                    append(inp.attr("name")).append(' ')
                    append(inp.attr("id")).append(' ')
                    append(inp.attr("placeholder")).append(' ')
                }
            }.lowercase(Locale.ROOT)

            if (UNSAFE_FORM_TOKENS.any { formFingerprint.contains(it) }) {
                return@forEachIndexed
            }

            // Collect safe non-empty hidden / pre-filled / submit inputs
            val fields = linkedMapOf<String, String>()
            var hasEmptyEditableTextInput = false
            form.select("input").forEach { input ->
                val name = input.attr("name").trim()
                val type = input.attr("type").trim().lowercase(Locale.ROOT).ifBlank { "text" }
                val value = input.attr("value")
                when (type) {
                    "hidden" -> if (name.isNotEmpty()) fields[name] = value
                    "submit" -> if (name.isNotEmpty() && value.isNotEmpty()) fields[name] = value
                    "checkbox", "radio" -> if (name.isNotEmpty() && input.hasAttr("checked")) fields[name] = value.ifBlank { "on" }
                    "text", "search" -> {
                        if (name.equals("s", true) || name.equals("q", true) || name.contains("search", true)) {
                            hasEmptyEditableTextInput = true
                        } else if (value.isNotBlank() && name.isNotEmpty()) {
                            fields[name] = value
                        } else {
                            hasEmptyEditableTextInput = true
                        }
                    }
                }
            }
            // Reject forms expecting manual user text entry (e.g., search boxes, CAPTCHA text inputs)
            if (hasEmptyEditableTextInput) return@forEachIndexed

            val hasGatewayHint = SAFE_GATEWAY_FORM_HINTS.any { formFingerprint.contains(it) }
            if (!hasGatewayHint && fields.isEmpty()) return@forEachIndexed

            val targetActionUrl = if (rawAction.isBlank() || rawAction == "#") {
                baseUrl
            } else {
                DomainNormalizer.resolveRelativeUrl(baseUrl, rawAction) ?: return@forEachIndexed
            }
            if (DeepStreamExtractor.isBlockedEmbedUrl(targetActionUrl)) return@forEachIndexed

            val label = submitText.takeIf { it.length in 2..40 } ?: "Gateway Form ${idx + 1}"
            if (method == "post") {
                // Allow POST to same URL only if there are hidden form fields to submit
                if (targetActionUrl.equals(baseUrl, ignoreCase = true) && fields.isEmpty()) {
                    return@forEachIndexed
                }
                out.add(
                    EmbedCandidate(
                        url = targetActionUrl,
                        label = label,
                        parentUrl = baseUrl,
                        priority = 8,
                        formPostFields = fields
                    )
                )
            } else {
                val querySuffix = fields.entries.joinToString("&") { (k, v) ->
                    "${java.net.URLEncoder.encode(k, "UTF-8")}=${java.net.URLEncoder.encode(v, "UTF-8")}"
                }
                val finalGetUrl = if (querySuffix.isBlank()) {
                    targetActionUrl
                } else {
                    val sep = if (targetActionUrl.contains('?')) '&' else '?'
                    "$targetActionUrl$sep$querySuffix"
                }
                if (!finalGetUrl.equals(baseUrl, ignoreCase = true)) {
                    out.add(
                        EmbedCandidate(
                            url = finalGetUrl,
                            label = label,
                            parentUrl = baseUrl,
                            priority = 7
                        )
                    )
                }
            }
        }
    }

    private fun isInsideNavChrome(el: org.jsoup.nodes.Element): Boolean {
        return el.parents().take(5).any { p ->
            val tag = p.tagName().lowercase(Locale.ROOT)
            tag == "nav" || tag == "header" || tag == "footer"
        }
    }

    private fun decodeUrlLenient(value: String): String {
        return try {
            java.net.URLDecoder.decode(value, "UTF-8")
        } catch (_: Exception) {
            value
        }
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
