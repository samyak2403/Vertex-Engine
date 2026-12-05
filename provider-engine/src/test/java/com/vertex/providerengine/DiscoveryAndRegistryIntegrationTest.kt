package com.vertex.providerengine

import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.discovery.SpaRenderResult
import com.vertex.providerengine.models.CatalogItem
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.DiscoveryReport
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.ErrorCode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.PaginatedPosts
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderFeature
import com.vertex.providerengine.models.ProviderInfo
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.models.ProviderStatus
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.provider.DiscoveryOptions
import com.vertex.providerengine.provider.Provider
import com.vertex.providerengine.provider.ProviderAdapter
import com.vertex.providerengine.provider.ProviderCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class DiscoveryAndRegistryIntegrationTest {

    private lateinit var server: MockWebServer
    private lateinit var engine: VertexProviderEngine

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `discovers mock mxplayer-like public website with feeds sitemap json-ld and pagination`() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/", "" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                            <head>
                              <title>MX Public Demo - Watch Free Shows & Movies</title>
                              <meta property="og:site_name" content="MX Public Demo" />
                              <meta property="og:description" content="Publicly inspectable streaming catalog showcase." />
                              <link rel="alternate" type="application/rss+xml" title="Featured Feed" href="/rss.xml" />
                              <link rel="next" href="/?page=2" />
                              <script type="application/ld+json">
                                {
                                  "@context": "https://schema.org",
                                  "@type": "ItemList",
                                  "itemListElement": [
                                    {
                                      "@type": "Movie",
                                      "name": "Monsoon Express",
                                      "url": "$baseUrl/movie/monsoon-express",
                                      "datePublished": "2025-02-14",
                                      "genre": ["Drama"]
                                    }
                                  ]
                                }
                              </script>
                            </head>
                            <body>
                              <nav><a href="/movies">Movies</a><a href="/shows">Shows</a></nav>
                              <form action="/search" method="GET"><input type="search" name="q" /></form>
                            </body>
                            </html>
                            """.trimIndent()
                        )

                    "/?page=2" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html><body>
                              <article><a href="/movie/coastal-wind"><h2>Coastal Wind</h2></a></article>
                            </body></html>
                            """.trimIndent()
                        )

                    "/rss.xml" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/rss+xml")
                        .setBody(
                            """
                            <rss version="2.0"><channel><title>MX Feed</title>
                              <item>
                                <title>City Lights Live</title>
                                <link>$baseUrl/video/city-lights</link>
                                <description>Public live showcase.</description>
                                <enclosure url="$baseUrl/streams/city.m3u8" type="application/vnd.apple.mpegurl" />
                              </item>
                            </channel></rss>
                            """.trimIndent()
                        )

                    "/robots.txt" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/plain")
                        .setBody("User-agent: *\nSitemap: $baseUrl/sitemap.xml\n")

                    "/sitemap.xml" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/xml")
                        .setBody(
                            """
                            <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                              <url><loc>$baseUrl/movie/monsoon-express</loc></url>
                            </urlset>
                            """.trimIndent()
                        )

                    "/movie/monsoon-express" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html><head>
                              <title>Monsoon Express</title>
                              <meta property="og:title" content="Monsoon Express" />
                              <meta property="og:description" content="A scenic railway documentary." />
                            </head><body>
                              <video><source src="$baseUrl/media/monsoon.m3u8" /></video>
                            </body></html>
                            """.trimIndent()
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val observedStageSnapshots = mutableListOf<Int>()
        val result = engine.discoveryEngine.discover(
            rawUrl = baseUrl,
            options = DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true),
            onStageProgress = { snapshots -> observedStageSnapshots.add(snapshots.size) }
        )

        assertTrue("Discovery should succeed on accessible mock site", result.success)
        assertTrue(observedStageSnapshots.isNotEmpty())
        val report = result.data!!
        assertEquals("MX Public Demo", report.providerInfo.name)
        assertEquals(ProviderStatus.ACTIVE, report.providerInfo.status)
        assertTrue(ProviderFeature.JSON_LD in report.providerInfo.supportedFeatures)
        assertTrue(ProviderFeature.RSS_FEED in report.providerInfo.supportedFeatures)
        assertTrue(ProviderFeature.SITEMAP in report.providerInfo.supportedFeatures)
        assertTrue(ProviderFeature.PAGINATION in report.providerInfo.supportedFeatures)
        assertTrue(report.initialPosts.any { it.title == "Monsoon Express" })
        assertTrue(report.initialPosts.any { it.title == "City Lights Live" })

        // Register in ProviderRegistry and exercise Provider interface
        val config = engine.discoveryEngine.toProviderConfig(
            report,
            DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
        )
        val provider = engine.registry.registerFromConfig(config)
        assertNotNull(engine.registry.getById(config.id))
        assertNotNull(engine.registry.selectForUrl(baseUrl))

        val page2 = provider.getPosts(baseUrl, page = 2)
        assertTrue(page2.success)
        assertTrue(page2.data!!.items.any { it.title == "Coastal Wind" })

        val meta = provider.getMetadata("$baseUrl/movie/monsoon-express")
        assertTrue(meta.success)
        assertEquals("Monsoon Express", meta.data!!.title)

        val streams = provider.getStreams("$baseUrl/movie/monsoon-express")
        assertTrue(streams.success)
        assertEquals(1, streams.data!!.size)
        assertEquals("$baseUrl/media/monsoon.m3u8", streams.data.first().url)
    }

    @Test
    fun `blocked endpoint returns meaningful error rather than fabricated content`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))
        val url = server.url("/protected").toString()

        val result = engine.discoveryEngine.discover(
            rawUrl = url,
            options = DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
        )

        assertFalse(result.success)
        assertEquals(ErrorCode.HTTP_ERROR, result.error?.code)
        assertEquals(403, result.error?.httpStatus)
        assertNotNull(result.data)
        assertEquals(ProviderStatus.BLOCKED, result.data!!.providerInfo.status)
        assertTrue(result.data.initialPosts.isEmpty())
    }

    @Test
    fun `rejects unsupported binary content type safely`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/octet-stream")
                .setBody("binary-data")
        )
        val url = server.url("/binary").toString()

        val result = engine.discoveryEngine.discover(
            rawUrl = url,
            options = DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
        )

        assertFalse(result.success)
        assertEquals(ErrorCode.UNSUPPORTED_CONTENT_TYPE, result.error?.code)
    }

    @Test
    fun `supports custom provider adapter registration and selection`() {
        val customAdapter = object : ProviderAdapter {
            override val adapterId: String = "custom_cinema_adapter"
            override val displayName: String = "Custom Cinema Adapter"
            override fun supports(normalizedDomain: String, report: DiscoveryReport?): Boolean =
                normalizedDomain == "cinema.example.org"

            override fun create(config: ProviderConfig, requestManager: RequestManager): Provider {
                return object : Provider {
                    override val info = ProviderInfo(id = config.id, name = config.name, baseUrl = config.baseUrl)
                    override val config = config
                    override val capabilities = ProviderCapabilities()
                    override suspend fun getCatalog() = ProviderResult.ok(emptyList<CatalogItem>(), config.baseUrl)
                    override suspend fun getPosts(filter: String, page: Int) = ProviderResult.ok(PaginatedPosts(), filter)
                    override suspend fun search(query: String, page: Int) = ProviderResult.ok(PaginatedPosts(), query)
                    override suspend fun getMetadata(contentUrl: String) = ProviderResult.ok(MediaMetadata(title = "Custom"), contentUrl)
                    override suspend fun getEpisodes(seasonUrl: String) = ProviderResult.ok(emptyList<Episode>(), seasonUrl)
                    override suspend fun getStreams(contentUrl: String) = ProviderResult.ok(emptyList<MediaStream>(), contentUrl)
                }
            }
        }

        engine.registerAdapter(customAdapter)
        val matched = engine.providerFactory.matchAdapter("cinema.example.org", null)
        assertEquals("custom_cinema_adapter", matched.adapterId)

        val config = ProviderConfig(
            id = "cinema_example_org",
            name = "Cinema Example",
            baseUrl = "https://cinema.example.org",
            normalizedDomain = "cinema.example.org",
            adapterId = matched.adapterId,
            enabled = true
        )
        engine.registry.registerFromConfig(config)
        assertNotNull(engine.registry.selectForUrl("https://www.cinema.example.org/watch/1"))

        engine.registry.unregister("cinema_example_org")
        assertNull(engine.registry.getById("cinema_example_org"))
    }

    @Test
    fun `cancellation aborts in-flight discovery cleanly`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(5, TimeUnit.SECONDS)
                .addHeader("Content-Type", "text/html")
                .setBody("<html><title>Slow</title></html>")
        )
        val url = server.url("/slow").toString()

        val deferred = async {
            engine.discoveryEngine.discover(
                rawUrl = url,
                options = DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
            )
        }
        delay(50)
        deferred.cancel()

        var cancelled = false
        try {
            deferred.await()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue("Discovery coroutine must propagate CancellationException", cancelled)
    }

    @Test
    fun `discovers direct m3u playlist endpoint universally`() = runTest {
        val baseUrl = server.url("/iptv/public.m3u").toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "audio/x-mpegurl")
                    .setBody(
                        """
                        #EXTM3U
                        #EXTINF:-1 group-title="Science",NASA Public TV
                        https://ntv1.akamaized.net/hls/live/2014075/NASA-NTV1-HLS/master.m3u8
                        #EXTINF:-1 group-title="Weather",EarthCam Live
                        https://live.example.com/earthcam/index.m3u8
                        """.trimIndent()
                    )
            }
        }

        val result = engine.discoveryEngine.discover(
            rawUrl = baseUrl,
            options = DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
        )
        assertTrue(result.success)
        val report = result.data!!
        assertTrue(ProviderFeature.M3U_PLAYLIST in report.providerInfo.supportedFeatures)
        assertEquals(2, report.initialPosts.size)
        assertEquals("NASA Public TV", report.initialPosts.first().title)
    }

    @Test
    fun `falls back to sandboxed spa renderer when static html is an empty js shell`() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/", "" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                            <head><title>ClientRenderedSPA</title></head>
                            <body>
                              <div id="root"></div>
                              <script src="/static/js/main.chunk.js"></script>
                              <script src="/static/js/vendor.chunk.js"></script>
                              <script src="/static/js/runtime.js"></script>
                            </body>
                            </html>
                            """.trimIndent()
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val mockSpaRenderer = object : SpaPageRenderer {
            override suspend fun renderPage(
                url: String,
                policy: NetworkSecurityPolicy,
                userAgent: String,
                timeoutMs: Long
            ): SpaRenderResult {
                return SpaRenderResult(
                    renderedHtml = """
                        <!doctype html>
                        <html>
                        <head><title>ClientRenderedSPA</title></head>
                        <body>
                          <div id="root">
                            <div class="spa-grid">
                              <article class="spa-card"><a href="$baseUrl/watch/cyber-dawn"><h3>Cyber Dawn</h3></a></article>
                              <article class="spa-card"><a href="$baseUrl/watch/starlight-run"><h3>Starlight Run</h3></a></article>
                              <article class="spa-card"><a href="$baseUrl/watch/ocean-pulse"><h3>Ocean Pulse</h3></a></article>
                            </div>
                          </div>
                        </body>
                        </html>
                    """.trimIndent(),
                    observedManifestUrls = listOf("$baseUrl/streams/cyber-dawn.m3u8")
                )
            }
        }

        val spaEngine = VertexProviderEngine.createInMemory(
            allowLoopbackForTesting = true,
            spaRenderer = mockSpaRenderer
        )

        val result = spaEngine.discoveryEngine.discover(
            rawUrl = baseUrl,
            options = DiscoveryOptions(
                allowHttp = true,
                allowLoopbackForTesting = true,
                webViewMode = WebViewMode.AUTO_SPA_FALLBACK
            )
        )

        assertTrue(result.success)
        val report = result.data!!
        assertTrue(report.usedWebViewFallback)
        assertTrue(ProviderFeature.WEBVIEW_SPA in report.providerInfo.supportedFeatures)
        assertTrue(report.initialPosts.any { it.title == "Cyber Dawn" })
        assertTrue(report.initialStreams.any { it.url.endsWith("cyber-dawn.m3u8") })
    }

    @Test
    fun `previews custom css selector rules live against target website`() = runTest {
        val baseUrl = server.url("/custom").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html")
                .setBody(
                    """
                    <html><body>
                      <div class="row-entry">
                        <span class="custom-name">Hyperion Archive</span>
                        <a class="watch-btn" href="/v/hyperion">Play</a>
                      </div>
                      <div class="row-entry">
                        <span class="custom-name">Vanguard Protocol</span>
                        <a class="watch-btn" href="/v/vanguard">Play</a>
                      </div>
                    </body></html>
                    """.trimIndent()
                )
        )

        val rules = CustomSelectorRules(
            itemContainerSelector = "div.row-entry",
            titleSelector = "span.custom-name",
            linkSelector = "a.watch-btn"
        )

        val preview = engine.discoveryEngine.previewCustomRules(
            targetUrl = baseUrl,
            rules = rules,
            allowHttp = true,
            allowLoopbackForTesting = true
        )

        assertTrue(preview.success)
        assertEquals(2, preview.data!!.extractedPosts.size)
        assertEquals("Hyperion Archive", preview.data.extractedPosts.first().title)
    }

    @Test
    fun `synthesizes single-file universal bundle exports vertex json and runs all 6 provider tasks`() = runTest {
        val baseUrl = server.url("/").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/", "" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                            <head>
                              <title>Vertex Universal Cinema</title>
                              <meta property="og:site_name" content="Vertex Universal Cinema" />
                              <script type="application/ld+json">
                                {
                                  "@context": "https://schema.org",
                                  "@type": "ItemList",
                                  "itemListElement": [
                                    {
                                      "@type": "TVSeries",
                                      "name": "Orbital Relay",
                                      "url": "$baseUrl/series/orbital-relay"
                                    }
                                  ]
                                }
                              </script>
                            </head>
                            <body>
                              <nav><a href="/series">Series</a></nav>
                            </body>
                            </html>
                            """.trimIndent()
                        )
                    "/series", "/series/orbital-relay" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                            <head>
                              <title>Orbital Relay</title>
                              <script type="application/ld+json">
                                {
                                  "@context": "https://schema.org",
                                  "@type": "TVSeries",
                                  "name": "Orbital Relay",
                                  "url": "$baseUrl/series/orbital-relay",
                                  "description": "Deep space relay engineering series.",
                                  "containsSeason": {
                                    "@type": "TVSeason",
                                    "seasonNumber": 1,
                                    "episode": [
                                      {
                                        "@type": "TVEpisode",
                                        "name": "Signal Dawn",
                                        "episodeNumber": 1,
                                        "url": "$baseUrl/series/orbital-relay"
                                      }
                                    ]
                                  }
                                }
                              </script>
                            </head>
                            <body>
                              <video><source src="$baseUrl/streams/orbital-s1e1.m3u8" /></video>
                            </body>
                            </html>
                            """.trimIndent()
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val discResult = engine.discoveryEngine.discover(
            rawUrl = baseUrl,
            options = DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
        )
        assertTrue(discResult.success)
        val config = engine.discoveryEngine.toProviderConfig(
            discResult.data!!,
            DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
        )
        val provider = engine.registry.registerFromConfig(config)

        // 1. Synthesize single-file UniversalProviderBundle and export .vertex.json + single-file code
        val bundle = engine.taskEngine.synthesizeBundle(config)
        val exportedJson = engine.taskEngine.exportBundleJson(bundle)
        val exportedKotlin = engine.taskEngine.exportSingleFileUniversalCode(bundle)

        assertTrue(exportedJson.contains("vertex-universal-single-file"))
        assertTrue(exportedKotlin.contains("getCatalog()"))
        assertTrue(exportedKotlin.contains("getStreams(contentUrl)"))

        // 2. Re-import .vertex.json and verify SSRF guard rejects loopback when allowLoopbackForTesting = false
        val blockedImport = engine.taskEngine.importBundleJson(exportedJson, allowLoopbackForTesting = false)
        assertFalse("Loopback bundle URL must be blocked when allowLoopbackForTesting is false", blockedImport.success)

        val validImport = engine.taskEngine.importBundleJson(exportedJson, allowLoopbackForTesting = true)
        assertTrue(validImport.success)
        assertEquals("Vertex Universal Cinema", validImport.data!!.name)

        // 3. Execute all 6 provider tasks via the unified pipeline
        val pipelineReport = engine.taskEngine.executeFullPipeline(provider)
        assertEquals(6, pipelineReport.taskReports.size)
        assertTrue(pipelineReport.overallSuccess)
        assertTrue(pipelineReport.taskReports.all { it.rawJsonPreview.isNotBlank() })
    }
}
