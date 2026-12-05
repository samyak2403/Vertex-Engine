package com.vertex.providerengine

import com.vertex.providerengine.discovery.MetadataExtractor
import com.vertex.providerengine.discovery.ObservedMediaRequest
import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.discovery.SpaRenderResult
import com.vertex.providerengine.discovery.UniversalStreamResolver
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.parser.DeepStreamExtractor
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class UniversalStreamResolverTest {

    @Test
    fun deepExtractorFindsEscapedProtocolRelativeBase64AndUrlEncodedStreams() {
        val b64Url = Base64.getEncoder().encodeToString("https://cdn.example.org/decoded/stream_720p.m3u8".toByteArray())
        val html = """
            <html>
              <head><title>Sample Video</title></head>
              <body>
                <script>
                  var jwConfig = {
                    sources: [
                      { file: "https:\/\/edge.example.org\/hls\/master_1080p.m3u8?token=abc&amp;sig=1" },
                      { src: "//mirror.example.org/dash/manifest.mpd" }
                    ],
                    fallback: "/media/local_480p.mp4",
                    subtitles: "https://edge.example.org/subs/en.vtt"
                  };
                  var hidden = atob("$b64Url");
                  var encoded = decodeURIComponent("https%3A%2F%2Fbackup.example.org%2Fvideo%2Fclip.webm");
                </script>
                <iframe src="https://player.example.org/embed/12345" title="Server 1"></iframe>
                <iframe src="https://www.googletagmanager.com/ns.html?id=GTM-123"></iframe>
              </body>
            </html>
        """.trimIndent()

        val baseUrl = "https://watch.example.org/movies/sample"
        val doc = Jsoup.parse(html, baseUrl)
        val result = DeepStreamExtractor.extractFromHtmlAndScripts(
            document = doc,
            rawHtml = html,
            baseUrl = baseUrl,
            userAgent = UserAgentProfile.ANDROID_CHROME.headerValue
        )

        val urls = result.streams.map { it.url }.toSet()
        assertTrue(urls.contains("https://edge.example.org/hls/master_1080p.m3u8?token=abc&sig=1"))
        assertTrue(urls.contains("https://mirror.example.org/dash/manifest.mpd"))
        assertTrue(urls.contains("https://watch.example.org/media/local_480p.mp4"))
        assertTrue(urls.contains("https://cdn.example.org/decoded/stream_720p.m3u8"))
        assertTrue(urls.contains("https://backup.example.org/video/clip.webm"))

        // Subtitles & playback headers attached
        assertTrue(result.subtitles.any { it.url == "https://edge.example.org/subs/en.vtt" })
        val firstStream = result.streams.first()
        assertEquals(baseUrl, firstStream.headers["Referer"])
        assertEquals("https://watch.example.org", firstStream.headers["Origin"])
        assertEquals(UserAgentProfile.ANDROID_CHROME.headerValue, firstStream.headers["User-Agent"])

        // Valid player iframe kept, GTM analytics iframe blocked
        assertEquals(1, result.embedCandidates.size)
        assertEquals("https://player.example.org/embed/12345", result.embedCandidates.first().url)
    }

    @Test
    fun recursiveIframeResolverFollowsTwoNestedEmbedsAndPropagatesReferer() = runTest {
        val server = MockWebServer()
        var innerEmbedReferer: String? = null
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/watch/demo" -> MockResponse()
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("""
                            <html>
                              <head><title>Demo Movie</title></head>
                              <body>
                                <div class="player-wrap">
                                  <iframe src="/embed/outer" title="Primary Embed"></iframe>
                                </div>
                              </body>
                            </html>
                        """.trimIndent())

                    "/embed/outer" -> MockResponse()
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("""
                            <html>
                              <body>
                                <iframe data-src="/player/inner" title="Inner Video Host"></iframe>
                              </body>
                            </html>
                        """.trimIndent())

                    "/player/inner" -> {
                        innerEmbedReferer = request.getHeader("Referer")
                        MockResponse()
                            .addHeader("Content-Type", "text/html; charset=utf-8")
                            .setBody("""
                                <html>
                                  <body>
                                    <script>
                                      hls.loadSource("/cdn/final_1080p.m3u8?exp=999");
                                    </script>
                                  </body>
                                </html>
                            """.trimIndent())
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val policy = NetworkSecurityPolicy(allowHttp = true, allowLoopbackForTesting = true)
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val resolver = UniversalStreamResolver(
                requestManager = engine.requestManager,
                metadataExtractor = MetadataExtractor(),
                spaRenderer = null
            )

            val config = ProviderConfig(
                id = "test_recursive",
                name = "Test Recursive",
                normalizedDomain = server.hostName,
                baseUrl = baseUrl,
                allowHttp = true,
                webViewMode = WebViewMode.DISABLED
            )

            val result = resolver.resolveStreams(
                contentUrl = "$baseUrl/watch/demo",
                config = config,
                policy = policy,
                baseHeaders = emptyMap()
            )

            assertTrue(result.success)
            val streams = result.data.orEmpty()
            val hls = streams.firstOrNull { it.format == StreamFormat.HLS }
            assertTrue("Expected recursive HLS stream to be resolved", hls != null)
            assertEquals("$baseUrl/cdn/final_1080p.m3u8?exp=999", hls!!.url)
            assertEquals("IFRAME", hls.sourceOrigin)
            assertEquals("1080p", hls.quality)
            assertEquals("$baseUrl/embed/outer", innerEmbedReferer)
            assertEquals("$baseUrl/player/inner", hls.headers["Referer"])
            assertEquals(baseUrl, hls.headers["Origin"])
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun headlessSnifferCapturesMediaHeadersAndProvidesEmbedFallback() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/watch/spa" -> MockResponse()
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("""
                            <html>
                              <head><title>SPA Video</title></head>
                              <body>
                                <div id="root"></div>
                                <iframe src="/embed/js-only" title="JS Player"></iframe>
                              </body>
                            </html>
                        """.trimIndent())

                    "/embed/js-only" -> MockResponse()
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("<html><body><div id='player'>Loading...</div></body></html>")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val policy = NetworkSecurityPolicy(allowHttp = true, allowLoopbackForTesting = true)
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)

            val fakeSpa = object : SpaPageRenderer {
                override suspend fun renderPage(
                    url: String,
                    policy: NetworkSecurityPolicy,
                    userAgent: String,
                    timeoutMs: Long
                ): SpaRenderResult {
                    return if (url.endsWith("/embed/js-only")) {
                        SpaRenderResult(
                            renderedHtml = "<html><body><video></video></body></html>",
                            observedMediaRequests = listOf(
                                ObservedMediaRequest(
                                    url = "$baseUrl/hls/sniffed_live.m3u8?sig=xyz",
                                    headers = mapOf(
                                        "Referer" to "$baseUrl/embed/js-only",
                                        "Origin" to baseUrl
                                    ),
                                    mimeHint = "application/vnd.apple.mpegurl",
                                    sourcePageUrl = url
                                )
                            )
                        )
                    } else {
                        SpaRenderResult(renderedHtml = "<html><body><div id='root'></div></body></html>")
                    }
                }
            }

            val resolver = UniversalStreamResolver(
                requestManager = engine.requestManager,
                metadataExtractor = MetadataExtractor(),
                spaRenderer = fakeSpa
            )

            val config = ProviderConfig(
                id = "test_spa_sniff",
                name = "Test SPA Sniff",
                normalizedDomain = server.hostName,
                baseUrl = baseUrl,
                allowHttp = true,
                webViewMode = WebViewMode.AUTO_SPA_FALLBACK
            )

            val result = resolver.resolveStreams(
                contentUrl = "$baseUrl/watch/spa",
                config = config,
                policy = policy,
                baseHeaders = emptyMap()
            )

            assertTrue(result.success)
            val streams = result.data.orEmpty()
            val sniffed = streams.firstOrNull { it.format == StreamFormat.HLS }
            assertTrue("Expected sniffed HLS stream from embed iframe", sniffed != null)
            assertEquals("$baseUrl/hls/sniffed_live.m3u8?sig=xyz", sniffed!!.url)
            assertEquals("HEADLESS_SNIFF", sniffed.sourceOrigin)
            assertEquals("$baseUrl/embed/js-only", sniffed.headers["Referer"])

            // Also keeps EMBED fallback entry for Live Sniffer switching
            val embed = streams.firstOrNull { it.format == StreamFormat.EMBED }
            assertTrue("Expected EMBED fallback entry to be preserved", embed != null)
            assertEquals("$baseUrl/embed/js-only", embed!!.url)
        } finally {
            server.shutdown()
        }
    }
}
