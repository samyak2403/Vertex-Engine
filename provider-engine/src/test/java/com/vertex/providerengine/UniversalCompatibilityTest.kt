package com.vertex.providerengine

import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.ResponseMediaKind
import com.vertex.providerengine.network.ResponseParser
import com.vertex.providerengine.parser.DeepStreamExtractor
import com.vertex.providerengine.parser.UniversalDomExtractor
import com.vertex.providerengine.provider.DiscoveryOptions
import com.vertex.providerengine.provider.DynamicWebsiteProvider
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class UniversalCompatibilityTest {

    @Test
    fun decodesInternationalCharsetsFromHeaderAndHtmlMeta() {
        val latinText = "<html><head><title>Película Española — Crème Brûlée</title></head><body>Café</body></html>"
        val latinBytes = latinText.toByteArray(Charset.forName("ISO-8859-1"))
        val decodedHeader = ResponseParser.decodeBody(latinBytes, "text/html; charset=ISO-8859-1")
        assertTrue(decodedHeader.contains("Película Española"))
        assertTrue(decodedHeader.contains("Crème Brûlée"))

        val cyrillicHtml = "<html><head><meta charset=\"windows-1251\"><title>Кино Фильмы</title></head><body>Привет</body></html>"
        val cyrillicBytes = cyrillicHtml.toByteArray(Charset.forName("windows-1251"))
        val decodedMeta = ResponseParser.decodeBody(cyrillicBytes, "text/html")
        assertTrue("Expected windows-1251 meta charset decoding, got: $decodedMeta", decodedMeta.contains("Кино Фильмы"))
    }

    @Test
    fun acceptsMisconfiguredOctetStreamForHlsManifestAndJsonCatalog() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/live/master.m3u8" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/octet-stream")
                        .setBody("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720\n720p.m3u8\n")

                    "/api/catalog" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/octet-stream")
                        .setBody("""{"items":[{"title":"Octet Movie","url":"/watch/octet-movie"}]}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val policy = NetworkSecurityPolicy(allowHttp = true, allowLoopbackForTesting = true)

            val hlsResp = engine.requestManager.get(server.url("/live/master.m3u8").toString(), policy = policy, useCache = false)
            assertTrue("Expected octet-stream HLS manifest to succeed: ${hlsResp.error?.message}", hlsResp.success)
            assertEquals(ResponseMediaKind.HLS_MANIFEST, hlsResp.data?.mediaKind)
            assertTrue(hlsResp.data?.body?.contains("#EXTM3U") == true)

            val jsonResp = engine.requestManager.get(server.url("/api/catalog").toString(), policy = policy, useCache = false)
            assertTrue("Expected octet-stream JSON response to succeed: ${jsonResp.error?.message}", jsonResp.success)
            assertEquals(ResponseMediaKind.JSON, jsonResp.data?.mediaKind)
            assertTrue(jsonResp.data?.body?.contains("Octet Movie") == true)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun followsMetaRefreshAndJsWindowLocationRedirects() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("<html><head><title>Portal</title></head><body><a href='/watch/meta'>Meta</a></body></html>")

                    "/watch/meta" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head><meta http-equiv="refresh" content="0; url=/watch/js-hop" /></head>
                              <body>Redirecting...</body>
                            </html>
                            """.trimIndent()
                        )

                    "/watch/js-hop" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head><script>window.location.replace('/watch/final-destination');</script></head>
                              <body>Loading...</body>
                            </html>
                            """.trimIndent()
                        )

                    "/watch/final-destination" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head>
                                <title>Redirected Cinema Feature</title>
                                <meta property="og:title" content="Redirected Cinema Feature" />
                                <meta property="og:description" content="Loaded cleanly across meta-refresh and JS redirects." />
                              </head>
                              <body>
                                <h1>Redirected Cinema Feature</h1>
                                <video><source src="/streams/feature_1080p.m3u8" type="application/x-mpegURL" /></video>
                              </body>
                            </html>
                            """.trimIndent()
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val discovery = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    inspectSitemap = false,
                    inspectFeeds = false,
                    inspectJsonHints = false
                )
            )
            val config = engine.discoveryEngine.toProviderConfig(
                discovery.data!!,
                DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
            )
            val provider = DynamicWebsiteProvider(
                config = config,
                requestManager = engine.requestManager,
                allowLoopbackForTesting = true
            )

            val meta = provider.getMetadata("$baseUrl/watch/meta")
            assertTrue("Expected meta-refresh + JS redirect chain to resolve", meta.success)
            assertEquals("Redirected Cinema Feature", meta.data?.title)
            assertTrue(meta.data?.sourceUrl?.endsWith("/watch/final-destination") == true)

            val streams = provider.getStreams("$baseUrl/watch/meta")
            assertTrue("Expected stream extraction across redirect chain", streams.success)
            assertTrue(streams.data!!.any { it.format == StreamFormat.HLS && it.url.endsWith("feature_1080p.m3u8") })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rotatesUserAgentAutomaticallyOnHttp403() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ua = request.getHeader("User-Agent").orEmpty()
                if (request.path == "/protected-movie" && ua.contains("Android", ignoreCase = true)) {
                    return MockResponse().setResponseCode(403).setBody("Mobile UA blocked")
                }
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("<html><head><title>Desktop Portal</title></head><body><a href='/protected-movie'>Movie</a></body></html>")

                    "/protected-movie" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head>
                                <title>Desktop Only Feature</title>
                                <meta property="og:title" content="Desktop Only Feature" />
                              </head>
                              <body><h1>Desktop Only Feature</h1></body>
                            </html>
                            """.trimIndent()
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val discovery = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    userAgentProfile = UserAgentProfile.ANDROID_CHROME,
                    inspectSitemap = false,
                    inspectFeeds = false,
                    inspectJsonHints = false
                )
            )
            val config = engine.discoveryEngine.toProviderConfig(
                discovery.data!!,
                DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    userAgentProfile = UserAgentProfile.ANDROID_CHROME
                )
            )
            val provider = DynamicWebsiteProvider(
                config = config,
                requestManager = engine.requestManager,
                allowLoopbackForTesting = true
            )

            val meta = provider.getMetadata("$baseUrl/protected-movie")
            assertTrue("Expected 403 mobile UA to auto-retry with desktop UA", meta.success)
            assertEquals("Desktop Only Feature", meta.data?.title)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun extractsSpaDataHrefOnclickCardsAndNoscriptPosters() {
        val baseUrl = "https://spa-cinema.example.org"
        val html = """
            <html>
              <body>
                <main>
                  <div class="catalog-grid">
                    <div class="movie-card" data-href="/movies/neon-horizon">
                      <img src="data:image/gif;base64,R0lGODlhAQABAAAAACw=" />
                      <noscript><img src="/posters/neon-horizon.jpg" alt="Neon Horizon" /></noscript>
                      <h3>Neon Horizon</h3>
                    </div>
                    <div class="movie-card" onclick="window.location.href='/movies/solar-drift'">
                      <img src="placeholder.png" />
                      <noscript><img src="/posters/solar-drift.webp" alt="Solar Drift" /></noscript>
                      <h3>Solar Drift</h3>
                    </div>
                    <div class="movie-card" data-url="/movies/midnight-pulse">
                      <noscript><img src="/posters/midnight-pulse.jpg" alt="Midnight Pulse" /></noscript>
                      <h3>Midnight Pulse</h3>
                    </div>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, baseUrl)
        val extracted = UniversalDomExtractor.extract(doc, baseUrl)
        assertEquals(3, extracted.posts.size)

        val neon = extracted.posts.firstOrNull { it.title == "Neon Horizon" }
        assertNotNull(neon)
        assertEquals("$baseUrl/movies/neon-horizon", neon?.contentUrl)
        assertEquals("$baseUrl/posters/neon-horizon.jpg", neon?.imageUrl)

        val solar = extracted.posts.firstOrNull { it.title == "Solar Drift" }
        assertNotNull(solar)
        assertEquals("$baseUrl/movies/solar-drift", solar?.contentUrl)
        assertEquals("$baseUrl/posters/solar-drift.webp", solar?.imageUrl)

        val midnight = extracted.posts.firstOrNull { it.title == "Midnight Pulse" }
        assertNotNull(midnight)
        assertEquals("$baseUrl/movies/midnight-pulse", midnight?.contentUrl)
        assertEquals("$baseUrl/posters/midnight-pulse.jpg", midnight?.imageUrl)
    }

    @Test
    fun extractsFromCharCodeObfuscatedUrlsAndJsonSourcesQualityLabels() {
        val baseUrl = "https://player.example.org/watch/99"
        val secretUrl = "https://cdn.example.org/hls/secret_stream.m3u8"
        val charCodes = secretUrl.map { it.code }.joinToString(", ")

        val html = """
            <html>
              <body>
                <script>
                  var hidden = String.fromCharCode($charCodes);
                  jwplayer("v").setup({
                    sources: [
                      { "file": "https://cdn.example.org/v/alpha_main.mp4", "label": "1080p" },
                      { "res": 720, "src": "https://cdn.example.org/v/alpha_mid.mp4" }
                    ]
                  });
                </script>
              </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, baseUrl)
        val result = DeepStreamExtractor.extractFromHtmlAndScripts(doc, html, baseUrl)

        val decodedHls = result.streams.firstOrNull { it.url == secretUrl }
        assertNotNull("Expected String.fromCharCode stream URL to be decoded", decodedHls)
        assertEquals(StreamFormat.HLS, decodedHls?.format)

        val fullHd = result.streams.firstOrNull { it.url == "https://cdn.example.org/v/alpha_main.mp4" }
        assertNotNull(fullHd)
        assertEquals("1080p", fullHd?.quality)

        val hd720 = result.streams.firstOrNull { it.url == "https://cdn.example.org/v/alpha_mid.mp4" }
        assertNotNull(hd720)
        assertEquals("720p", hd720?.quality)
    }

    @Test
    fun handlesInternationalHtmlOverLiveHttpStream() = runTest {
        val server = MockWebServer()
        val cyrillicHtml = "<html><head><meta charset=\"windows-1251\"><title>Новое Кино</title></head><body><h1>Новое Кино</h1></body></html>"
        val bodyBuffer = Buffer().write(cyrillicHtml.toByteArray(Charset.forName("windows-1251")))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html")
                .setBody(bodyBuffer)
        )
        server.start()
        try {
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val policy = NetworkSecurityPolicy(allowHttp = true, allowLoopbackForTesting = true)
            val resp = engine.requestManager.get(server.url("/").toString(), policy = policy, useCache = false)
            assertTrue(resp.success)
            assertTrue(resp.data?.body?.contains("Новое Кино") == true)
        } finally {
            server.shutdown()
        }
    }
}
