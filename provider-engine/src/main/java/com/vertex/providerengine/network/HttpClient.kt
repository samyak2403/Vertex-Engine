package com.vertex.providerengine.network

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class SecurityBlockedException(message: String) : IOException(message)

class PayloadTooLargeException(message: String) : IOException(message)

class UnsupportedContentTypeException(message: String) : IOException(message)

class SafeDnsResolver(
    private val allowLoopbackForTesting: Boolean = false,
    private val delegate: Dns = Dns.SYSTEM
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty()) {
            throw IOException("DNS returned no addresses for $hostname")
        }
        val safe = addresses.filter { UrlValidator.isPublicAddress(it, allowLoopbackForTesting) }
        if (safe.isEmpty() || safe.size != addresses.size) {
            throw SecurityBlockedException(
                "DNS resolution for '$hostname' resolved to a private, loopback, or reserved address and was blocked."
            )
        }
        return safe
    }
}

/**
 * Thread-safe, per-host in-memory session CookieJar shared across redirects, OkHttp fetches,
 * and cookies synchronized from WebView fallback renders.
 */
class SessionCookieJar : CookieJar {
    private val store = ConcurrentHashMap<String, ConcurrentHashMap<String, Cookie>>()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val hostMap = store.computeIfAbsent(url.host.lowercase()) { ConcurrentHashMap() }
        val now = System.currentTimeMillis()
        for (cookie in cookies) {
            val key = "${cookie.name}|${cookie.path}"
            if (cookie.expiresAt < now) {
                hostMap.remove(key)
            } else {
                hostMap[key] = cookie
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val result = mutableListOf<Cookie>()
        val targetHost = url.host.lowercase()

        for ((storedHost, cookieMap) in store) {
            if (targetHost != storedHost && !targetHost.endsWith(".$storedHost")) continue
            val iterator = cookieMap.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val cookie = entry.value
                if (cookie.expiresAt < now) {
                    iterator.remove()
                } else if (cookie.matches(url)) {
                    result.add(cookie)
                }
            }
        }
        return result
    }

    fun syncFromWebView(pageUrl: String, cookieHeader: String?) {
        if (cookieHeader.isNullOrBlank()) return
        val httpUrl = pageUrl.toHttpUrlOrNull() ?: return
        val primaryHost = httpUrl.host.lowercase()
        val targetHosts = buildList {
            add(primaryHost)
            // Share www.example.com cookies with apex/sibling subdomains (api.example.com, cdn.example.com)
            if (primaryHost.startsWith("www.")) {
                val apex = primaryHost.removePrefix("www.")
                if (apex.contains('.')) add(apex)
            }
        }
        cookieHeader.split(';').forEach { pair ->
            val trimmed = pair.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) return@forEach
            val name = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (name.isEmpty()) return@forEach
            for (domainHost in targetHosts) {
                try {
                    val cookie = Cookie.Builder()
                        .name(name)
                        .value(value)
                        .domain(domainHost)
                        .path("/")
                        .apply { if (httpUrl.isHttps) secure() }
                        .build()
                    val hostMap = store.computeIfAbsent(domainHost) { ConcurrentHashMap() }
                    hostMap["$name|/"] = cookie
                } catch (_: IllegalArgumentException) {
                    // Skip malformed individual cookies without aborting remaining valid session cookies
                }
            }
        }
    }

    fun clear() {
        store.clear()
    }
}

object HttpClientFactory {

    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    fun create(
        connectTimeoutSeconds: Long = 12L,
        readTimeoutSeconds: Long = 20L,
        writeTimeoutSeconds: Long = 12L,
        allowLoopbackForTesting: Boolean = false,
        customDns: Dns = Dns.SYSTEM,
        cookieJar: CookieJar = SessionCookieJar()
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .dns(SafeDnsResolver(allowLoopbackForTesting = allowLoopbackForTesting, delegate = customDns))
            .cookieJar(cookieJar)
            // Redirects are validated hop-by-hop inside RequestManager
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Derives a Media3 / ExoPlayer-safe OkHttpClient that shares the engine's connection pool,
     * SafeDnsResolver, and SessionCookieJar while following 301/302/307/308 CDN redirects
     * and validating every redirect hop against UrlValidator to prevent SSRF.
     */
    fun createPlaybackClient(
        baseClient: OkHttpClient,
        allowHttp: Boolean = true,
        allowLoopbackForTesting: Boolean = false
    ): OkHttpClient {
        val policy = NetworkSecurityPolicy(
            allowHttp = allowHttp,
            allowLoopbackForTesting = allowLoopbackForTesting
        )
        return baseClient.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val reqUrl = chain.request().url.toString()
                val validation = UrlValidator.validate(reqUrl, policy)
                if (validation is UrlValidationResult.Invalid) {
                    throw SecurityBlockedException("Blocked playback request to '$reqUrl': ${validation.reason}")
                }
                chain.proceed(chain.request())
            }
            .build()
    }
}
