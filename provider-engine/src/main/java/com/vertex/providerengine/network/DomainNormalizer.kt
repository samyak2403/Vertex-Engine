package com.vertex.providerengine.network

import java.net.IDN
import java.net.URI
import java.util.Locale

data class NormalizedUrl(
    val normalizedUrl: String,
    val scheme: String,
    val host: String,
    val port: Int,
    val baseOrigin: String,
    val canonicalDomain: String,
    val providerId: String,
    val requestUrl: String = normalizedUrl
)

object DomainNormalizer {

    fun normalize(rawInput: String, preferHttps: Boolean = true): NormalizedUrl {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "Website URL must not be empty." }

        val withScheme = when {
            trimmed.contains("://") -> trimmed
            trimmed.startsWith("//") -> (if (preferHttps) "https:" else "http:") + trimmed
            else -> (if (preferHttps) "https://" else "http://") + trimmed
        }

        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            throw IllegalArgumentException("Malformed website URL: ${e.message}", e)
        }

        val scheme = uri.scheme?.lowercase(Locale.ROOT)
            ?: throw IllegalArgumentException("Missing URL scheme.")
        val rawHost = uri.host?.trim()?.trimEnd('.')
            ?: throw IllegalArgumentException("Missing or invalid hostname in URL.")

        val asciiHost = try {
            IDN.toASCII(rawHost, IDN.ALLOW_UNASSIGNED).lowercase(Locale.ROOT)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid internationalized hostname: $rawHost", e)
        }

        if (asciiHost.isEmpty()) {
            throw IllegalArgumentException("Hostname cannot be empty.")
        }

        val rawPort = uri.port
        val isDefaultPort = (scheme == "https" && rawPort == 443) || (scheme == "http" && rawPort == 80)
        val effectivePort = if (rawPort == -1 || isDefaultPort) -1 else rawPort
        val portSuffix = if (effectivePort == -1) "" else ":$effectivePort"

        val baseOrigin = "$scheme://$asciiHost$portSuffix"

        val rawPath = uri.rawPath.orEmpty()
        val normalizedPath = when {
            rawPath.isEmpty() || rawPath == "/" -> ""
            else -> rawPath.trimEnd('/')
        }
        val preservedPath = when {
            rawPath.isEmpty() || rawPath == "/" -> ""
            else -> rawPath
        }
        val querySuffix = uri.rawQuery?.takeIf { it.isNotBlank() }?.let { "?$it" }.orEmpty()
        val normalizedUrl = "$baseOrigin$normalizedPath$querySuffix"
        val requestUrl = "$baseOrigin$preservedPath$querySuffix"

        val canonicalDomain = stripCommonSubdomain(asciiHost)
        val providerId = canonicalDomain
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifEmpty { "provider" }

        return NormalizedUrl(
            normalizedUrl = normalizedUrl,
            scheme = scheme,
            host = asciiHost,
            port = effectivePort,
            baseOrigin = baseOrigin,
            canonicalDomain = canonicalDomain,
            providerId = providerId,
            requestUrl = requestUrl
        )
    }

    fun stripCommonSubdomain(host: String): String {
        val lower = host.lowercase(Locale.ROOT).trimEnd('.')
        return when {
            lower.startsWith("www.") && lower.count { it == '.' } >= 2 -> lower.removePrefix("www.")
            lower.startsWith("m.") && lower.count { it == '.' } >= 2 -> lower.removePrefix("m.")
            else -> lower
        }
    }

    fun resolveRelativeUrl(baseUrl: String, candidate: String): String? {
        val cleaned = candidate.trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase(Locale.ROOT)
        if (lower.startsWith("javascript:") ||
            lower.startsWith("data:") ||
            lower.startsWith("mailto:") ||
            lower.startsWith("tel:") ||
            lower.startsWith("#")
        ) {
            return null
        }
        return try {
            val base = URI(sanitizeUriInput(baseUrl))
            val sanitizedCandidate = sanitizeUriInput(cleaned)
            val resolved = base.resolve(sanitizedCandidate).normalize()
            val scheme = resolved.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "https" && scheme != "http") return null
            val host = resolved.rawAuthority?.takeIf { it.isNotBlank() }
                ?: resolved.host?.takeIf { it.isNotBlank() }
                ?: return null
            val asciiHost = try {
                val h = resolved.host ?: host.substringBefore(':')
                IDN.toASCII(h, IDN.ALLOW_UNASSIGNED).lowercase(Locale.ROOT)
            } catch (_: Exception) {
                (resolved.host ?: host).lowercase(Locale.ROOT)
            }
            val port = resolved.port
            val isDefaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
            val portSuffix = if (port == -1 || isDefaultPort) "" else ":$port"
            val rawPath = resolved.rawPath.orEmpty()
            val rawQuery = resolved.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
            "$scheme://$asciiHost$portSuffix$rawPath$rawQuery"
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeUriInput(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                ' ' -> sb.append("%20")
                '|' -> sb.append("%7C")
                '[' -> sb.append("%5B")
                ']' -> sb.append("%5D")
                '{' -> sb.append("%7B")
                '}' -> sb.append("%7D")
                '^' -> sb.append("%5E")
                '`' -> sb.append("%60")
                '\\' -> sb.append('/')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun isSameOriginOrSubdomain(originHost: String, targetHost: String): Boolean {
        val normOrigin = stripCommonSubdomain(originHost)
        val normTarget = stripCommonSubdomain(targetHost)
        return normTarget == normOrigin || normTarget.endsWith(".$normOrigin")
    }
}
