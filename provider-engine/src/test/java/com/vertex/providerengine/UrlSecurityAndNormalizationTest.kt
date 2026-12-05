package com.vertex.providerengine

import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.SafeDnsResolver
import com.vertex.providerengine.network.SecurityBlockedException
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class UrlSecurityAndNormalizationTest {

    @Test
    fun `normalizes bare domain with https and strips www`() {
        val result = DomainNormalizer.normalize("  www.MXPlayer.in:443/shows/  ")
        assertEquals("https", result.scheme)
        assertEquals("www.mxplayer.in", result.host)
        assertEquals("https://www.mxplayer.in", result.baseOrigin)
        assertEquals("https://www.mxplayer.in/shows", result.normalizedUrl)
        assertEquals("mxplayer.in", result.canonicalDomain)
        assertEquals("mxplayer_in", result.providerId)
    }

    @Test
    fun `validates standard public https url`() {
        val res = UrlValidator.validate("https://www.mxplayer.in")
        assertTrue(res is UrlValidationResult.Valid)
        val valid = res as UrlValidationResult.Valid
        assertEquals("mxplayer.in", valid.normalized.canonicalDomain)
    }

    @Test
    fun `blocks http by default and allows when explicitly permitted`() {
        val blocked = UrlValidator.validate("http://example.com")
        assertTrue(blocked is UrlValidationResult.Invalid)
        assertTrue((blocked as UrlValidationResult.Invalid).isSecurityViolation)

        val allowed = UrlValidator.validate(
            "http://example.com",
            NetworkSecurityPolicy(allowHttp = true)
        )
        assertTrue(allowed is UrlValidationResult.Valid)
    }

    @Test
    fun `blocks loopback private link-local metadata and unsafe schemes`() {
        val dangerousUrls = listOf(
            "https://127.0.0.1/api",
            "https://localhost/admin",
            "https://10.0.0.1/internal",
            "https://172.16.0.5/secret",
            "https://192.168.1.10/router",
            "https://169.254.169.254/latest/meta-data/",
            "https://[::1]/loopback",
            "https://service.internal/data",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "https://user:pass@example.com/private",
            "https://example.com:22/ssh"
        )
        dangerousUrls.forEach { badUrl ->
            val res = UrlValidator.validate(badUrl)
            assertTrue("Expected blocked for $badUrl", res is UrlValidationResult.Invalid)
        }
    }

    @Test
    fun `enforces domain allowlist and same origin rules`() {
        val policy = NetworkSecurityPolicy(
            allowedDomains = setOf("mxplayer.in"),
            requireSameOrigin = true,
            originHost = "www.mxplayer.in"
        )
        assertTrue(UrlValidator.validate("https://api.mxplayer.in/public", policy) is UrlValidationResult.Valid)
        assertTrue(UrlValidator.validate("https://evil.example.com/public", policy) is UrlValidationResult.Invalid)
    }

    @Test
    fun `safe dns resolver blocks dns rebinding to private address`() {
        val maliciousDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                listOf(InetAddress.getByName("127.0.0.1"))
        }
        val resolver = SafeDnsResolver(allowLoopbackForTesting = false, delegate = maliciousDns)
        var threwSecurity = false
        try {
            resolver.lookup("rebind.example.com")
        } catch (_: SecurityBlockedException) {
            threwSecurity = true
        }
        assertTrue("SafeDnsResolver must block DNS rebinding to loopback", threwSecurity)
    }

    @Test
    fun `relative url resolver blocks javascript and data schemes`() {
        assertNull(DomainNormalizer.resolveRelativeUrl("https://example.com", "javascript:void(0)"))
        assertNull(DomainNormalizer.resolveRelativeUrl("https://example.com", "data:text/html,hi"))
        assertEquals(
            "https://example.com/movies/123",
            DomainNormalizer.resolveRelativeUrl("https://example.com/catalog/", "/movies/123")
        )
        assertFalse(DomainNormalizer.isSameOriginOrSubdomain("example.com", "notexample.com"))
    }
}
