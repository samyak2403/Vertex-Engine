package com.vertex.providerengine

import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.discovery.SpaRenderResult
import com.vertex.providerengine.models.PaginationInfo
import com.vertex.providerengine.models.PaginationStrategy
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.parser.HtmlParser
import com.vertex.providerengine.provider.DiscoveryOptions
import com.vertex.providerengine.provider.DynamicWebsiteProvider
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Universal404EliminationTest {

    @Test
    fun htmlBaseHrefResolvesRelativeLinksAndCategoriesWithout404() {
        val html = """
            <!doctype html>
            <html>
              <head>
                <title>Base Href Cinema</title>
                <base href="/en/app/" />
              </head>
              <body>
                <nav>
                  <a href="cat/sci-fi">Sci-Fi</a>
                  <a href="cat/drama">Drama</a>
                </nav>
                <main class="grid">
                  <article class="card"><a href="watch/aurora-drift"><img src="img/aurora.jpg" /><h3>Aurora Drift</h3></a></article>
                  <article class="card"><a href="watch/neon-harbor"><img src="img/neon.jpg" /><h3>Neon Harbor</h3></a></article>
                  <article class="card"><a href="watch/solar-echo"><img src="img/solar.jpg" /><h3>Solar Echo</h3></a></article>
                </main>
              </body>
            </html>
        """.trimIndent()

        val bundle = HtmlParser.parse(html, "https://cinema.example.com/landing")
        assertEquals("https://cinema.example.com/en/app/", bundle.effectiveBaseUrl)
        assertTrue(
            "Expected posts to resolve against <base href='/en/app/'>",
            bundle.extractedPosts.any { it.contentUrl == "https://cinema.example.com/en/app/watch/aurora-drift" }
        )
        assertTrue(
            "Expected categories to resolve against <base href='/en/app/'>",
            bundle.categoryCatalogs.any { it.filter == "https://cinema.example.com/en/app/cat/sci-fi" }
        )
    }

    @Test
    fun discoveryRecoversFromDeepLink404ViaRootOriginFallback() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                              <head><title>Atlas Cinema</title></head>
                              <body>
                                <div class="movies">
                                  <article class="card"><a href="/movie/iron-horizon"><img src="/img/1.jpg" /><h3>Iron Horizon</h3></a></article>
                                  <article class="card"><a href="/movie/glass-harbor"><img src="/img/2.jpg" /><h3>Glass Harbor</h3></a></article>
                                  <article class="card"><a href="/movie/amber-sky"><img src="/img/3.jpg" /><h3>Amber Sky</h3></a></article>
                                </div>
                              </body>
                            </html>
                            """.trimIndent()
                        )
                    else -> MockResponse().setResponseCode(404).setBody("<html><head><title>404 Not Found</title></head><body>Gone</body></html>")
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val result = engine.discoveryEngine.discover(
                rawUrl = "$baseUrl/stale-deleted-landing-page",
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    inspectFeeds = false,
                    inspectSitemap = false,
                    inspectJsonHints = false,
                    webViewMode = WebViewMode.DISABLED
                )
            )
            assertTrue("Expected discovery to recover from dead deep link via root origin: ${result.error}", result.success)
            assertTrue("Expected initial posts from recovered root", result.data!!.initialPosts.size >= 3)
            assertTrue(result.warnings.any { it.contains("404", ignoreCase = true) })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun discoveryRecoversSpaRoute404ViaHeadlessWebView() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setResponseCode(404).setBody("<html><head><title>404</title></head><body>SPA route</body></html>")
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val fakeSpa = object : SpaPageRenderer {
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
                              <head><title>SPA Hub</title></head>
                              <body>
                                <section class="cards">
                                  <article class="card"><a href="/watch/nova-1"><img src="/1.jpg" /><h3>Nova One</h3></a></article>
                                  <article class="card"><a href="/watch/nova-2"><img src="/2.jpg" /><h3>Nova Two</h3></a></article>
                                  <article class="card"><a href="/watch/nova-3"><img src="/3.jpg" /><h3>Nova Three</h3></a></article>
                                </section>
                              </body>
                            </html>
                        """.trimIndent(),
                        finalUrl = url
                    )
                }
            }
            val engine = VertexProviderEngine.createInMemory(
                allowLoopbackForTesting = true,
                spaRenderer = fakeSpa
            )
            val result = engine.discoveryEngine.discover(
                rawUrl = "$baseUrl/spa-route/",
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    inspectFeeds = false,
                    inspectSitemap = false,
                    inspectJsonHints = false,
                    webViewMode = WebViewMode.AUTO_SPA_FALLBACK
                )
            )
            assertTrue("Expected SPA discovery recovery via WebView: ${result.error}", result.success)
            assertTrue(result.data!!.initialPosts.size >= 3)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun catalogAndCategoryGetPostsAutoHealsHtmlSuffixAndCategoryPrefix404() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                              <head><title>Prefix Hub</title></head>
                              <body>
                                <div class="grid">
                                  <article class="card"><a href="/movie/alpha"><img src="/a.jpg" /><h3>Alpha</h3></a></article>
                                  <article class="card"><a href="/movie/beta"><img src="/b.jpg" /><h3>Beta</h3></a></article>
                                  <article class="card"><a href="/movie/gamma"><img src="/c.jpg" /><h3>Gamma</h3></a></article>
                                </div>
                              </body>
                            </html>
                            """.trimIndent()
                        )
                    "/category/action" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                              <head><title>Action Movies</title></head>
                              <body>
                                <div class="grid">
                                  <article class="card"><a href="/movie/thunder-run"><img src="/t.jpg" /><h3>Thunder Run</h3></a></article>
                                  <article class="card"><a href="/movie/steel-dawn"><img src="/s.jpg" /><h3>Steel Dawn</h3></a></article>
                                  <article class="card"><a href="/movie/night-raid"><img src="/n.jpg" /><h3>Night Raid</h3></a></article>
                                </div>
                              </body>
                            </html>
                            """.trimIndent()
                        )
                    "/genre/thriller.html" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                              <head><title>Thriller Movies</title></head>
                              <body>
                                <div class="grid">
                                  <article class="card"><a href="/movie/silent-signal"><img src="/1.jpg" /><h3>Silent Signal</h3></a></article>
                                  <article class="card"><a href="/movie/cold-trace"><img src="/2.jpg" /><h3>Cold Trace</h3></a></article>
                                  <article class="card"><a href="/movie/blind-echo"><img src="/3.jpg" /><h3>Blind Echo</h3></a></article>
                                </div>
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
            val disc = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    inspectFeeds = false,
                    inspectSitemap = false,
                    inspectJsonHints = false,
                    webViewMode = WebViewMode.DISABLED
                )
            )
            val config = engine.discoveryEngine.toProviderConfig(disc.data!!, DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true))
            val provider = engine.registry.registerFromConfig(config)

            val prefixRes = provider.getPosts("$baseUrl/action", page = 1)
            assertTrue("Expected /action 404 to auto-heal to /category/action: ${prefixRes.error}", prefixRes.success)
            assertTrue(prefixRes.data!!.items.any { it.title == "Thunder Run" })

            val htmlSuffixRes = provider.getPosts("$baseUrl/genre/thriller", page = 1)
            assertTrue("Expected /genre/thriller 404 to auto-heal to /genre/thriller.html: ${htmlSuffixRes.error}", htmlSuffixRes.success)
            assertTrue(htmlSuffixRes.data!!.items.any { it.title == "Silent Signal" })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun paginationPage2AutoHealsAlternatePatternAndStopsCleanlyAtEndOfList() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/", "/movies" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                              <head><title>Movies Page 1</title></head>
                              <body>
                                <div class="grid">
                                  <article class="card"><a href="/watch/m1"><img src="/1.jpg" /><h3>Movie One</h3></a></article>
                                  <article class="card"><a href="/watch/m2"><img src="/2.jpg" /><h3>Movie Two</h3></a></article>
                                  <article class="card"><a href="/watch/m3"><img src="/3.jpg" /><h3>Movie Three</h3></a></article>
                                </div>
                              </body>
                            </html>
                            """.trimIndent()
                        )
                    "/movies?p=2" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <!doctype html>
                            <html>
                              <head><title>Movies Page 2</title></head>
                              <body>
                                <div class="grid">
                                  <article class="card"><a href="/watch/m4"><img src="/4.jpg" /><h3>Movie Four</h3></a></article>
                                  <article class="card"><a href="/watch/m5"><img src="/5.jpg" /><h3>Movie Five</h3></a></article>
                                  <article class="card"><a href="/watch/m6"><img src="/6.jpg" /><h3>Movie Six</h3></a></article>
                                </div>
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
            val disc = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    inspectFeeds = false,
                    inspectSitemap = false,
                    inspectJsonHints = false,
                    webViewMode = WebViewMode.DISABLED
                )
            )
            // Force a wrong PATH_SEGMENT strategy so primary guess (/movies/page/2) returns 404
            val wrongReport = disc.data!!.copy(
                paginationInfo = PaginationInfo(supported = true, strategy = PaginationStrategy.PATH_SEGMENT)
            )
            val config = engine.discoveryEngine.toProviderConfig(
                wrongReport,
                DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true, webViewMode = WebViewMode.DISABLED)
            )
            val provider = engine.registry.registerFromConfig(config)

            // Page 2: /movies/page/2 -> 404 -> auto-heals to /movies?p=2
            val page2 = provider.getPosts("$baseUrl/movies", page = 2)
            assertTrue("Expected Page 2 to heal via ?p=2: ${page2.error}", page2.success)
            assertTrue(page2.data!!.items.any { it.title == "Movie Four" })

            // Page 3: 404 everywhere -> graceful end of pagination (NO 404 error!)
            val page3 = provider.getPosts("$baseUrl/movies", page = 3)
            assertTrue("Expected Page 3 past end of catalog to succeed gracefully without HTTP 404 error", page3.success)
            assertTrue(page3.data!!.items.isEmpty())
            assertFalse(page3.data!!.hasNextPage)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fakeWaf404RecoversViaCleanHeadersAndAlternateUserAgent() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val hasReferer = !request.getHeader("Referer").isNullOrBlank()
                val ua = request.getHeader("User-Agent").orEmpty()
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("<html><head><title>WAF Cinema</title></head><body><a href='/watch/secret'>Secret</a></body></html>")
                    "/watch/secret" -> {
                        // Simulate strict CDN/WAF returning fake 404 when Referer is attached or Android UA is sent
                        if (hasReferer || ua.contains("Android", ignoreCase = true)) {
                            MockResponse().setResponseCode(404).setBody("Fake 404")
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "text/html; charset=utf-8")
                                .setBody(
                                    """
                                    <html>
                                      <head>
                                        <title>Secret Vault</title>
                                        <meta property="og:title" content="Secret Vault" />
                                        <meta property="og:description" content="Recovered after fake WAF 404." />
                                      </head>
                                      <body>
                                        <video src="$requestBasePlaceholder/cdn/secret.m3u8"></video>
                                      </body>
                                    </html>
                                    """.trimIndent().replace(requestBasePlaceholder, "http://127.0.0.1:${server.port}")
                                )
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val disc = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    userAgentProfile = UserAgentProfile.ANDROID_CHROME,
                    inspectFeeds = false,
                    inspectSitemap = false,
                    inspectJsonHints = false,
                    webViewMode = WebViewMode.DISABLED
                )
            )
            val config = engine.discoveryEngine.toProviderConfig(
                disc.data!!,
                DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    userAgentProfile = UserAgentProfile.ANDROID_CHROME,
                    webViewMode = WebViewMode.DISABLED
                )
            )
            val provider = engine.registry.registerFromConfig(config)

            val meta = provider.getMetadata("$baseUrl/watch/secret")
            assertTrue("Expected fake WAF 404 to heal via clean headers + Desktop UA: ${meta.error}", meta.success)
            assertEquals("Secret Vault", meta.data!!.title)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun episodesGetEpisodesAutoHeals404ViaSeriesPrefixAndHtmlSuffix() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("<html><head><title>Series Hub</title></head><body><a href='/series/starlight.html'>Starlight</a></body></html>")
                    "/series/starlight.html" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html>
                              <head><title>Starlight Chronicles</title></head>
                              <body>
                                <div class="episode-list">
                                  <a href="/watch/starlight-s01e01">S01E01 Pilot</a>
                                  <a href="/watch/starlight-s01e02">S01E02 Drift</a>
                                </div>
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
            val disc = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    inspectFeeds = false,
                    inspectSitemap = false,
                    inspectJsonHints = false,
                    webViewMode = WebViewMode.DISABLED
                )
            )
            val config = engine.discoveryEngine.toProviderConfig(
                disc.data!!,
                DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true, webViewMode = WebViewMode.DISABLED)
            )
            val provider = engine.registry.registerFromConfig(config)

            val epRes = provider.getEpisodes("$baseUrl/starlight")
            assertTrue("Expected getEpisodes 404 to auto-heal to /series/starlight.html: ${epRes.error}", epRes.success)
            assertEquals(2, epRes.data!!.size)
            assertEquals(1, epRes.data!![0].episodeNumber)
            assertEquals(2, epRes.data!![1].episodeNumber)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun streamsGetStreamsAutoHealsHardAndSoft404ViaFallbackTitleLiveSearch() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html>
                              <head><title>Stream Portal</title></head>
                              <body>
                                <form action="/search" method="GET"><input type="search" name="q" /></form>
                                <article class="card"><a href="/watch/other-film"><img src="/o.jpg" /><h3>Other Film</h3></a></article>
                              </body>
                            </html>
                            """.trimIndent()
                        )
                    path.startsWith("/search") && path.contains("Midnight", ignoreCase = true) -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html>
                              <head><title>Search Results</title></head>
                              <body>
                                <div class="results">
                                  <article class="card"><a href="/watch/midnight-runner-hd"><img src="/mr.jpg" /><h3>Midnight Runner</h3></a></article>
                                </div>
                              </body>
                            </html>
                            """.trimIndent()
                        )
                    path == "/watch/midnight-runner-hd" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html>
                              <head><title>Midnight Runner</title></head>
                              <body>
                                <video controls><source src="http://127.0.0.1:${server.port}/hls/midnight-runner.m3u8" type="application/x-mpegURL" /></video>
                              </body>
                            </html>
                            """.trimIndent()
                        )
                    path == "/soft-404-page" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("<html><head><title>404 Page Not Found</title></head><body>Sorry, this video was moved.</body></html>")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val disc = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    inspectFeeds = false,
                    inspectSitemap = false,
                    inspectJsonHints = false,
                    webViewMode = WebViewMode.DISABLED
                )
            )
            val config = engine.discoveryEngine.toProviderConfig(
                disc.data!!,
                DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true, webViewMode = WebViewMode.DISABLED)
            )
            val provider = engine.registry.registerFromConfig(config)

            // 1. Hard HTTP 404 on opaque broken ID -> recovered via fallbackTitle live search!
            val hardRes = provider.getStreams("$baseUrl/broken/old-id-999", fallbackTitle = "Midnight Runner")
            assertTrue("Expected hard 404 stream URL to heal via fallbackTitle search: ${hardRes.error}", hardRes.success)
            assertTrue(hardRes.data!!.any { it.format == StreamFormat.HLS && it.url.endsWith("midnight-runner.m3u8") })

            // 2. Soft 404 (HTTP 200 with <title>404 Page Not Found</title>) -> recovered via fallbackTitle live search!
            val softRes = provider.getStreams("$baseUrl/soft-404-page", fallbackTitle = "Midnight Runner")
            assertTrue("Expected soft-404 stream URL to heal via fallbackTitle search: ${softRes.error}", softRes.success)
            assertTrue(softRes.data!!.any { it.format == StreamFormat.HLS && it.url.endsWith("midnight-runner.m3u8") })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun urlHelperFunctionsNormalizeWwwHtmlLowercaseAndProtectLoopback() {
        assertEquals("https://www.example.com/movies/action", DynamicWebsiteProvider.toggleWwwHostUrl("https://example.com/movies/action"))
        assertEquals("https://example.com/movies/action", DynamicWebsiteProvider.toggleWwwHostUrl("https://www.example.com/movies/action"))
        assertNull(DynamicWebsiteProvider.toggleWwwHostUrl("http://127.0.0.1:8080/movies"))
        assertNull(DynamicWebsiteProvider.toggleWwwHostUrl("http://localhost:8080/movies"))

        assertEquals("https://example.com/movies/action.html", DynamicWebsiteProvider.toggleHtmlExtensionUrl("https://example.com/movies/action"))
        assertEquals("https://example.com/movies/action", DynamicWebsiteProvider.toggleHtmlExtensionUrl("https://example.com/movies/action.html"))
        assertEquals("https://example.com/movies/action?sort=new", DynamicWebsiteProvider.toggleHtmlExtensionUrl("https://example.com/movies/action.htm?sort=new"))

        assertEquals("https://example.com/movies/action?Key=Val", DynamicWebsiteProvider.lowercasePathUrl("https://example.com/Movies/Action?Key=Val"))
        assertNull(DynamicWebsiteProvider.lowercasePathUrl("https://example.com/movies/action"))
    }

    @Test
    fun truePermanent404ReturnsStructuredErrorAfterExhaustingRecovery() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("<html><head><title>Portal</title></head><body><a href='/watch/alive'>Alive</a></body></html>")
                    else -> MockResponse().setResponseCode(404).setBody("Not found")
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val disc = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    inspectFeeds = false,
                    inspectSitemap = false,
                    inspectJsonHints = false,
                    webViewMode = WebViewMode.DISABLED
                )
            )
            val config = engine.discoveryEngine.toProviderConfig(
                disc.data!!,
                DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true, webViewMode = WebViewMode.DISABLED)
            )
            val provider = engine.registry.registerFromConfig(config)

            val res = provider.getMetadata("$baseUrl/completely-deleted-forever-xyz")
            assertFalse(res.success)
            assertEquals(404, res.error?.httpStatus)
        } finally {
            server.shutdown()
        }
    }

    companion object {
        private const val requestBasePlaceholder = "__BASE__"
    }
}
