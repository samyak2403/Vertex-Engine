package com.vertex.providerengine.network

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale

data class NetworkSecurityPolicy(
    val allowHttp: Boolean = false,
    val allowedDomains: Set<String> = emptySet(),
    val requireSameOrigin: Boolean = false,
    val originHost: String? = null,
    val maxRedirects: Int = 8,
    val maxResponseBytes: Long = 8_388_608L, // 8 MB safe hard cap for modern media catalogs
    val maxHtmlBytes: Long = 8_388_608L,     // 8 MB HTML cap
    val maxJsonBytes: Long = 5_242_880L,     // 5 MB JSON cap
    val allowLoopbackForTesting: Boolean = false
)

sealed class UrlValidationResult {
    data class Valid(val normalized: NormalizedUrl) : UrlValidationResult()
    data class Invalid(val reason: String, val isSecurityViolation: Boolean = false) : UrlValidationResult()
}

object UrlValidator {

    private val BLOCKED_HOSTNAMES = setOf(
        "localhost",
        "localhost.localdomain",
        "ip6-localhost",
        "ip6-loopback",
        "metadata.google.internal",
        "metadata"
    )

    private val BLOCKED_TLDS = listOf(
        ".localhost",
        ".local",
        ".internal",
        ".home.arpa",
        ".lan",
        ".localdomain"
    )

    private val ALLOWED_PORTS = setOf(-1, 80, 443, 8080, 8443)

    fun validate(
        rawUrl: String,
        policy: NetworkSecurityPolicy = NetworkSecurityPolicy()
    ): UrlValidationResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return UrlValidationResult.Invalid("URL cannot be blank.")
        }
        if (trimmed.length > 2048) {
            return UrlValidationResult.Invalid("URL exceeds maximum safe length (2048 characters).", isSecurityViolation = true)
        }
        if (trimmed.any { it.isISOControl() || it == ' ' }) {
            return UrlValidationResult.Invalid("URL contains invalid control or whitespace characters.", isSecurityViolation = true)
        }

        // Check raw scheme before normalization if present
        if (trimmed.contains("://")) {
            val rawScheme = trimmed.substringBefore("://").lowercase(Locale.ROOT)
            if (rawScheme != "https" && rawScheme != "http") {
                return UrlValidationResult.Invalid(
                    "Unsupported URL scheme '$rawScheme'. Only HTTPS (or explicitly permitted HTTP) is allowed.",
                    isSecurityViolation = true
                )
            }
        } else if (trimmed.contains(":") && !trimmed.contains(".")) {
            val possibleScheme = trimmed.substringBefore(":").lowercase(Locale.ROOT)
            if (possibleScheme in setOf("javascript", "data", "file", "content", "intent", "ftp", "mailto", "tel")) {
                return UrlValidationResult.Invalid(
                    "Disallowed URL scheme '$possibleScheme'.",
                    isSecurityViolation = true
                )
            }
        }

        // Reject embedded credentials (user:pass@host)
        val probeUri = try {
            val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
            URI(withScheme)
        } catch (e: Exception) {
            return UrlValidationResult.Invalid("Invalid URL syntax: ${e.message}")
        }
        if (!probeUri.userInfo.isNullOrEmpty()) {
            return UrlValidationResult.Invalid(
                "URLs with embedded credentials are blocked for security.",
                isSecurityViolation = true
            )
        }

        val normalized = try {
            DomainNormalizer.normalize(trimmed, preferHttps = !policy.allowHttp || !trimmed.lowercase(Locale.ROOT).startsWith("http://"))
        } catch (e: Exception) {
            return UrlValidationResult.Invalid(e.message ?: "Unable to normalize URL.")
        }

        if (normalized.scheme == "http" && !policy.allowHttp) {
            return UrlValidationResult.Invalid(
                "HTTP is blocked by default. Use HTTPS or explicitly enable HTTP fallback for this provider.",
                isSecurityViolation = true
            )
        }

        if (normalized.scheme != "https" && normalized.scheme != "http") {
            return UrlValidationResult.Invalid(
                "Only HTTPS and explicitly permitted HTTP schemes are supported.",
                isSecurityViolation = true
            )
        }

        if (!policy.allowLoopbackForTesting && normalized.port !in ALLOWED_PORTS) {
            return UrlValidationResult.Invalid(
                "Non-standard port ${normalized.port} is restricted by network security policy.",
                isSecurityViolation = true
            )
        }

        val hostCheck = validateHostName(normalized.host, policy.allowLoopbackForTesting)
        if (hostCheck != null) {
            return UrlValidationResult.Invalid(hostCheck, isSecurityViolation = true)
        }

        if (policy.allowedDomains.isNotEmpty()) {
            val matchedAllowlist = policy.allowedDomains.any { allowed ->
                DomainNormalizer.isSameOriginOrSubdomain(allowed, normalized.host)
            }
            if (!matchedAllowlist) {
                return UrlValidationResult.Invalid(
                    "Host '${normalized.host}' is outside the configured domain allowlist.",
                    isSecurityViolation = true
                )
            }
        }

        if (policy.requireSameOrigin && !policy.originHost.isNullOrBlank()) {
            if (!DomainNormalizer.isSameOriginOrSubdomain(policy.originHost, normalized.host)) {
                return UrlValidationResult.Invalid(
                    "Cross-origin request to '${normalized.host}' blocked (expected '${policy.originHost}').",
                    isSecurityViolation = true
                )
            }
        }

        return UrlValidationResult.Valid(normalized)
    }

    fun validateHostName(host: String, allowLoopbackForTesting: Boolean = false): String? {
        val lower = host.lowercase(Locale.ROOT).trim('[', ']')
        if (lower.isEmpty()) return "Hostname is empty."

        if (!allowLoopbackForTesting) {
            if (lower in BLOCKED_HOSTNAMES || BLOCKED_TLDS.any { lower.endsWith(it) }) {
                return "Access to local or internal hostname '$lower' is blocked."
            }
        }

        // Check numeric IP literals directly without triggering DNS
        if (isIpLiteral(lower)) {
            val address = parseNumericIp(lower)
                ?: return "Invalid numeric IP literal '$lower'."
            if (!isPublicAddress(address, allowLoopbackForTesting)) {
                return "Access to private, loopback, or reserved IP address '$lower' is blocked."
            }
        } else {
            // Require a valid public-looking domain label structure unless loopback testing
            if (!allowLoopbackForTesting && !lower.contains('.')) {
                return "Single-label internal hostnames ('$lower') are not permitted."
            }
            val labelRegex = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
            val labels = lower.split('.')
            if (labels.any { !labelRegex.matches(it) }) {
                return "Hostname '$lower' contains invalid characters."
            }
        }

        return null
    }

    fun isPublicAddress(address: InetAddress, allowLoopbackForTesting: Boolean = false): Boolean {
        if (allowLoopbackForTesting && address.isLoopbackAddress) {
            return true
        }
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }

        return when (address) {
            is Inet4Address -> isPublicIpv4(address.address)
            is Inet6Address -> isPublicIpv6(address.address)
            else -> false
        }
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF

        return when {
            b0 == 0 -> false                                    // 0.0.0.0/8 current network
            b0 == 10 -> false                                   // 10.0.0.0/8 RFC1918
            b0 == 100 && b1 in 64..127 -> false                 // 100.64.0.0/10 CGNAT
            b0 == 127 -> false                                  // 127.0.0.0/8 loopback
            b0 == 169 && b1 == 254 -> false                     // 169.254.0.0/16 link-local & cloud metadata
            b0 == 172 && b1 in 16..31 -> false                  // 172.16.0.0/12 RFC1918
            b0 == 192 && b1 == 0 && b2 == 0 -> false            // 192.0.0.0/24 IETF protocol assignments
            b0 == 192 && b1 == 0 && b2 == 2 -> false            // 192.0.2.0/24 TEST-NET-1
            b0 == 192 && b1 == 168 -> false                     // 192.168.0.0/16 RFC1918
            b0 == 198 && b1 in 18..19 -> false                  // 198.18.0.0/15 benchmark
            b0 == 198 && b1 == 51 && b2 == 100 -> false         // 198.51.100.0/24 TEST-NET-2
            b0 == 203 && b1 == 0 && b2 == 113 -> false          // 203.0.113.0/24 TEST-NET-3
            b0 >= 224 -> false                                  // Multicast & reserved (224.0.0.0+)
            else -> true
        }
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF

        // Unique local addresses fc00::/7
        if ((first and 0xFE) == 0xFC) return false
        // Link-local fe80::/10
        if (first == 0xFE && (second and 0xC0) == 0x80) return false
        // Multicast ff00::/8
        if (first == 0xFF) return false
        // IPv4-mapped ::ffff:0:0/96
        val isIpv4Mapped = (0..9).all { bytes[it] == 0.toByte() } &&
            bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
        if (isIpv4Mapped) {
            return isPublicIpv4(bytes.copyOfRange(12, 16))
        }
        // Documentation 2001:db8::/32
        if (first == 0x20 && second == 0x01 &&
            (bytes[2].toInt() and 0xFF) == 0x0D &&
            (bytes[3].toInt() and 0xFF) == 0xB8
        ) {
            return false
        }
        return true
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true // IPv6 literal
        val ipv4Regex = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
        if (ipv4Regex.matches(host)) return true
        // Also catch octal/hex/decimal single-integer IP encodings (e.g. 2130706433 or 0x7f000001)
        if (host.all { it.isDigit() } || host.startsWith("0x")) return true
        return false
    }

    private fun parseNumericIp(literal: String): InetAddress? {
        return try {
            // Standard dotted IPv4 check
            val parts = literal.split('.')
            if (parts.size == 4 && parts.all { it.isNotEmpty() && it.all { ch -> ch.isDigit() } }) {
                val nums = parts.map { it.toIntOrNull() ?: return null }
                if (nums.any { it !in 0..255 }) return null
                InetAddress.getByAddress(ByteArray(4) { i -> nums[i].toByte() })
            } else if (literal.contains(':')) {
                InetAddress.getByName(literal)
            } else {
                // Reject ambiguous decimal/hex/octal IP obfuscations outright
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}
