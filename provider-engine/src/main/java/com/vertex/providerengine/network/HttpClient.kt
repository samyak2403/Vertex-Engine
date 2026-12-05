package com.vertex.providerengine.network

import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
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

object HttpClientFactory {

    const val DEFAULT_USER_AGENT = "VertexProviderEngine/1.0 (Android; +https://github.com/vertex2029/vertex-providers)"

    fun create(
        connectTimeoutSeconds: Long = 10L,
        readTimeoutSeconds: Long = 15L,
        writeTimeoutSeconds: Long = 10L,
        allowLoopbackForTesting: Boolean = false,
        customDns: Dns = Dns.SYSTEM
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .dns(SafeDnsResolver(allowLoopbackForTesting = allowLoopbackForTesting, delegate = customDns))
            // Redirects are validated hop-by-hop inside RequestManager
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSeconds, TimeUnit.SECONDS)
            .build()
    }
}
