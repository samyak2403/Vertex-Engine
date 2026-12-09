package com.vertex.providerengine

import com.vertex.providerengine.discovery.MetadataExtractor
import com.vertex.providerengine.discovery.UniversalStreamResolver
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.HttpClientFactory
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import com.vertex.providerengine.parser.DeepStreamExtractor
import com.vertex.providerengine.parser.PackedJsUnpacker
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.jsoup.Jsoup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class MultiHopStreamResolutionTest {

    private lateinit var server: MockWebServer
    private lateinit var requestManager: RequestManager
    private lateinit var policy: NetworkSecurityPolicy

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val client = HttpClientFactory.create(allowLoopbackForTesting = true)
        requestManager = RequestManager(httpClient = client, cache = null)
        policy = NetworkSecurityPolicy(allowHttp = true, allowLoopbackForTesting = true)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun fiveHopChainFromQualityLinkThroughBase64RedirectAndPostFormToDirectMkvStream() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val gatewayTarget = "$baseUrl/hop/gateway"
        val encodedGateway = Base64.getUrlEncoder().withoutPadding().encodeToString(gatewayTarget.toByteArray(Charsets.UTF_8))

        // EBML (Matroska / MKV) header magic bytes
        val mkvSampleBytes = byteArrayOf(
            0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(),
            0x9F.toByte(), 0x42, 0x86.toByte(), 0x81.toByte(),
            0x01, 0x42, 0xF7.toByte(), 0x81.toByte()
        )
        val postReceived = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/movie/cosmos" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html><head><title>Cosmos Documentary (2025)</title></head><body>
                            <article>
                              <h1>Cosmos Documentary (2025)</h1>
                              <div class="downloads">
                                <h3>1080p WEB-DL</h3>
                                <a href="/go?r=$encodedGateway">1080p Fast Server</a>
                              </div>
                            </article>
                            </body></html>
                            """.trimIndent()
                        )
                    "/hop/gateway" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html><head><title>Mirror Gateway</title></head><body>
                            <form method="post" action="/hop/token-exchange">
                              <input type="hidden" name="op" value="download2" />
                              <input type="hidden" name="token" value="tok_98765" />
                              <button type="submit">Generate Direct Link</button>
                            </form>
                            </body></html>
                            """.trimIndent()
                        )
                    "/hop/token-exchange" -> {
                        if (request.method == "POST") {
                            val body = request.body.readUtf8()
                            if (body.contains("op=download2") && body.contains("token=tok_98765")) {
                                postReceived.incrementAndGet()
                                MockResponse()
                                    .setResponseCode(200)
                                    .addHeader("Content-Type", "text/html; charset=utf-8")
                                    .setBody(
                                        """
                                        <html><body>
                                          <a href="/hop/cdn-redirect">Direct Download 1080p</a>
                                        </body></html>
                                        """.trimIndent()
                                    )
                            } else {
                                MockResponse().setResponseCode(400)
                            }
                        } else {
                            MockResponse().setResponseCode(405)
                        }
                    }
                    "/hop/cdn-redirect" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "$baseUrl/media/final-stream")
                    "/media/final-stream" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "video/x-matroska")
                        .addHeader("Content-Disposition", "attachment; filename=\"Cosmos.2025.1080p.mkv\"")
                        .setBody(Buffer().write(mkvSampleBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val config = testConfig(baseUrl)
        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/movie/cosmos",
            config = config,
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        assertEquals(1, postReceived.get())
        val playable = result.data.orEmpty().filter { DeepStreamExtractor.isPlayableDirectFormat(it.format) }
        assertTrue("Expected at least 1 playable stream, got: ${result.data}", playable.isNotEmpty())
        val best = playable.first()
        assertEquals("$baseUrl/media/final-stream", best.url)
        assertEquals(true, best.isVerified)
        assertEquals("1080p", best.quality)
    }

    @Test
    fun stage2DirectOctetStreamWithContentDispositionAttachmentPromotesToPlayableStream() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val mp4FtypBytes = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
        )

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/dl/direct-link" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "$baseUrl/cdn/blob?id=42")
                    "/cdn/blob?id=42" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/octet-stream")
                        .addHeader("Content-Disposition", "attachment; filename=\"Nature.720p.mp4\"")
                        .setBody(Buffer().write(mp4FtypBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/dl/direct-link",
            config = testConfig(baseUrl),
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        val streams = result.data.orEmpty()
        assertEquals(1, streams.size)
        val stream = streams.first()
        assertEquals(StreamFormat.MP4, stream.format)
        assertEquals(true, stream.isVerified)
        assertEquals("720p", stream.quality)
        assertEquals("$baseUrl/cdn/blob?id=42", stream.url)
    }

    @Test
    fun jsonMirrorApiHopResolvesToBinaryVideoStream() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val mp4FtypBytes = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte()
        )

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/watch/json-backed" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html><head><title>Ocean Deep</title></head><body>
                              <button onclick="window.open('/api/mirror/99')">1080p Fast Server</button>
                            </body></html>
                            """.trimIndent()
                        )
                    "/api/mirror/99" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"status":"ok","download_url":"$baseUrl/cdn/stream-bin"}""")
                    "/cdn/stream-bin" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "video/mp4")
                        .setBody(Buffer().write(mp4FtypBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/watch/json-backed",
            config = testConfig(baseUrl),
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        val playable = result.data.orEmpty().filter { DeepStreamExtractor.isPlayableDirectFormat(it.format) }
        assertTrue(playable.isNotEmpty())
        assertEquals("$baseUrl/cdn/stream-bin", playable.first().url)
        assertEquals(StreamFormat.MP4, playable.first().format)
        assertEquals(true, playable.first().isVerified)
    }

    @Test
    fun linkAggregatorWithInteractiveMirrorsReturnsLabeledEmbedChipsInsteadOfEmpty() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/movie/interactive-mirrors" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html><head><title>Solaris (2024)</title></head><body>
                            <article>
                              <h1>Solaris (2024)</h1>
                              <p><a href="/mirror/server-a">1080p Cloud Mirror</a></p>
                              <p><a href="/mirror/server-b">720p Fast Server</a></p>
                            </article>
                            </body></html>
                            """.trimIndent()
                        )
                    "/mirror/server-a", "/mirror/server-b" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("<html><body><div id='countdown'>Click button after timer</div></body></html>")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/movie/interactive-mirrors",
            config = testConfig(baseUrl),
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        val streams = result.data.orEmpty()
        assertTrue("Expected interactive mirror chips, got empty list", streams.size >= 2)
        assertTrue(streams.all { it.format == StreamFormat.EMBED })
        assertTrue(streams.any { it.url.endsWith("/mirror/server-a") && it.quality == "1080p" })
        assertTrue(streams.any { it.url.endsWith("/mirror/server-b") && it.quality == "720p" })
    }

    @Test
    fun sameUrlPostGatewayFormIsSubmittedAndResolvesVideo() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val mp4FtypBytes = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
        )

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/file/abc123" -> {
                        if (request.method == "POST") {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "text/html; charset=utf-8")
                                .setBody("""<html><body><a href="$baseUrl/cdn/abc123.mp4">Download Now</a></body></html>""")
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "text/html; charset=utf-8")
                                .setBody(
                                    """
                                    <html><head><title>File Host</title></head><body>
                                    <form method="post" action="">
                                      <input type="hidden" name="op" value="download2" />
                                      <input type="hidden" name="id" value="abc123" />
                                      <button type="submit">Proceed to Download</button>
                                    </form>
                                    </body></html>
                                    """.trimIndent()
                                )
                        }
                    }
                    "/cdn/abc123.mp4" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "video/mp4")
                        .setBody(Buffer().write(mp4FtypBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/file/abc123",
            config = testConfig(baseUrl),
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        val playable = result.data.orEmpty().filter { DeepStreamExtractor.isPlayableDirectFormat(it.format) }
        assertTrue(playable.isNotEmpty())
        assertEquals("$baseUrl/cdn/abc123.mp4", playable.first().url)
        assertEquals(true, playable.first().isVerified)
    }

    @Test
    fun securityGuardrailsNeverAutoSubmitLoginOrCaptchaFormsAndBlockPrivateTargets() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')
        val loginHits = AtomicInteger(0)
        val captchaHits = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/movie/guarded" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html><head><title>Guarded Page</title></head><body>
                            <form method="post" action="/auth/login">
                              <input type="hidden" name="token" value="abc" />
                              <input type="password" name="password" value="secret" />
                              <button type="submit">Continue</button>
                            </form>
                            <form method="post" action="/verify-recaptcha">
                              <input type="hidden" name="g-recaptcha-response" value="fake" />
                              <button type="submit">Verify</button>
                            </form>
                            <form method="get" action="/search">
                              <input type="text" name="s" value="" />
                              <button type="submit">Search</button>
                            </form>
                            </body></html>
                            """.trimIndent()
                        )
                    "/auth/login" -> {
                        loginHits.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody("login")
                    }
                    "/verify-recaptcha" -> {
                        captchaHits.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody("captcha")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/movie/guarded",
            config = testConfig(baseUrl),
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        assertEquals("Login form must never be auto-submitted", 0, loginHits.get())
        assertEquals("CAPTCHA form must never be auto-submitted", 0, captchaHits.get())

        // Verify strict SSRF policy blocks private/loopback decoded redirect targets
        val prodPolicy = NetworkSecurityPolicy(allowHttp = false, allowLoopbackForTesting = false)
        val ssrfB64 = Base64.getUrlEncoder().withoutPadding().encodeToString("http://127.0.0.1:8080/admin.mp4".toByteArray())
        val decoded = PackedJsUnpacker.extractQueryRedirectTarget("https://public.example/go?r=$ssrfB64")
        assertEquals("http://127.0.0.1:8080/admin.mp4", decoded)
        assertFalse(UrlValidator.validate(decoded!!, prodPolicy) is UrlValidationResult.Valid)

        // Verify Jsoup form extractor directly rejects auth/search forms
        val doc = Jsoup.parse(
            """<form method="post" action="/signin"><input type="password" name="pw"/><button>Download</button></form>""",
            "https://public.example/item"
        )
        val hops = PackedJsUnpacker.extractRedirectHopCandidates(doc, doc.outerHtml(), "https://public.example/item")
        assertTrue(hops.isEmpty())
    }

    @Test
    fun redirectLoopTerminatesCleanlyWithinHopBudget() = runBlocking {
        val baseUrl = server.url("/").toString().trimEnd('/')

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/loop/a" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("""<html><body><a href="/loop/b">Fast Server 1080p</a></body></html>""")
                    "/loop/b" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("""<html><body><a href="/loop/a">Fast Server 1080p</a></body></html>""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/loop/a",
            config = testConfig(baseUrl),
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        assertTrue(server.requestCount <= 6)
    }

    private fun testConfig(baseUrl: String): ProviderConfig {
        return ProviderConfig(
            id = "multihop_test",
            name = "Multi-Hop Test",
            baseUrl = baseUrl,
            normalizedDomain = "localhost",
            allowHttp = true,
            webViewMode = WebViewMode.DISABLED
        )
    }
}
