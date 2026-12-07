package com.vertex.providerengine

import com.vertex.providerengine.discovery.MetadataExtractor
import com.vertex.providerengine.discovery.ObservedMediaRequest
import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.discovery.SpaRenderResult
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.PaginationInfo
import com.vertex.providerengine.models.PaginationStrategy
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.SessionCookieJar
import com.vertex.providerengine.parser.PaginationParser
import com.vertex.providerengine.provider.DiscoveryOptions
import com.vertex.providerengine.provider.DynamicWebsiteProvider
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class BugHunterRegressionTest {

    @Test
    fun playbackHttpClientFollows302CdnRedirectsWithSharedCookies() {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/play/token" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "/cdn/edge/master.m3u8")

                    "/cdn/edge/master.m3u8" -> {
                        val cookie = request.getHeader("Cookie").orEmpty()
                        if (cookie.contains("session_ok=1")) {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                                .setBody("#EXTM3U\n#EXT-X-VERSION:3\n")
                        } else {
                            MockResponse().setResponseCode(403).setBody("Missing session cookie")
                        }
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val baseUrl = server.url("/").toString()
            engine.requestManager.syncWebViewCookies(baseUrl, "session_ok=1")

            val req = Request.Builder().url(server.url("/play/token")).build()
            engine.playbackHttpClient.newCall(req).execute().use { resp ->
                assertEquals("Playback client must follow 302 CDN redirect with shared cookies", 200, resp.code)
                assertTrue(resp.body?.string().orEmpty().contains("#EXTM3U"))
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sessionCookieJarHandlesMalformedCookiesAndSharesWwwWithSubdomains() {
        val jar = SessionCookieJar()
        // Includes a malformed cookie name with control char alongside a valid cf_clearance cookie
        jar.syncFromWebView(
            pageUrl = "https://www.cinema.example.org/watch/1",
            cookieHeader = "bad\u0007name=oops; cf_clearance=valid_token_123; sid=abc"
        )

        val apexCookies = jar.loadForRequest("https://cinema.example.org/api/v1".toHttpUrl())
        assertTrue(apexCookies.any { it.name == "cf_clearance" && it.value == "valid_token_123" })
        assertTrue(apexCookies.any { it.name == "sid" && it.value == "abc" })

        val cdnCookies = jar.loadForRequest("https://cdn.cinema.example.org/hls/stream.m3u8".toHttpUrl())
        assertTrue(cdnCookies.any { it.name == "cf_clearance" && it.value == "valid_token_123" })
    }

    @Test
    fun requestManagerSetsAccurateSecFetchSiteForSameOriginVsCrossSite() = runTest {
        val server = MockWebServer()
        val capturedSecFetchSites = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                capturedSecFetchSites.add(request.getHeader("Sec-Fetch-Site").orEmpty())
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/html")
                    .setBody("<html><body>OK</body></html>")
            }
        }
        server.start()
        try {
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val policy = NetworkSecurityPolicy(allowHttp = true, allowLoopbackForTesting = true)
            val target = server.url("/embed").toString()
            val sameOriginRef = server.url("/").toString()

            engine.requestManager.get(target, policy = policy, customHeaders = emptyMap(), useCache = false)
            engine.requestManager.get(target, policy = policy, customHeaders = mapOf("Referer" to sameOriginRef), useCache = false)
            engine.requestManager.get(target, policy = policy, customHeaders = mapOf("Referer" to "https://other-site.example.org/watch/1"), useCache = false)

            assertEquals(listOf("none", "same-origin", "cross-site"), capturedSecFetchSites)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun categoryPaginationIsNotHijackedByHomepageNextPageUrl() = runTest {
        // Unit check on PaginationParser directly
        val homepagePagination = PaginationInfo(
            supported = true,
            strategy = PaginationStrategy.PATH_SEGMENT,
            nextPageUrl = "https://site.example.org/page/2"
        )
        val catPage2 = PaginationParser.buildPageUrl("https://site.example.org/cat/30", 2, homepagePagination)
        assertEquals("https://site.example.org/cat/30/page/2", catPage2)

        // End-to-end check on DynamicWebsiteProvider following category-specific cursor pagination
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head><title>Hub</title><link rel="next" href="/page/2" /></head>
                              <body>
                                <nav><a href="/cat/30">Action</a></nav>
                                <main><div class="grid">
                                  <article class="card"><a href="/v/home-1"><img src="/h1.jpg"/><h3>Home One</h3></a></article>
                                </div></main>
                              </body>
                            </html>
                            """.trimIndent()
                        )

                    "/cat/30" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head><title>Action</title><link rel="next" href="/cat/30?cursor=page_two_token" /></head>
                              <body>
                                <main><div class="grid">
                                  <article class="card"><a href="/v/act-1"><img src="/a1.jpg"/><h3>Action Page 1</h3></a></article>
                                </div></main>
                              </body>
                            </html>
                            """.trimIndent()
                        )

                    "/cat/30?cursor=page_two_token" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head><title>Action Page 2</title></head>
                              <body>
                                <main><div class="grid">
                                  <article class="card"><a href="/v/act-2"><img src="/a2.jpg"/><h3>Action Page 2</h3></a></article>
                                </div></main>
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

            val p1 = provider.getPosts("$baseUrl/cat/30", page = 1)
            assertTrue(p1.success)
            assertEquals("Action Page 1", p1.data?.items?.firstOrNull()?.title)

            val p2 = provider.getPosts("$baseUrl/cat/30", page = 2)
            assertTrue("Category page 2 must follow category cursor, not homepage /page/2", p2.success)
            assertEquals("Action Page 2", p2.data?.items?.firstOrNull()?.title)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deduplicatePostsPreservesDistinctUrlsWithSameTitleAndMergesDuplicateUrls() {
        val input = listOf(
            MediaPost(id = "1", title = "Episode 1", contentUrl = "https://site.example.org/show-a/ep-1"),
            MediaPost(id = "2", title = "Episode 1", contentUrl = "https://site.example.org/show-b/ep-1"),
            MediaPost(
                id = "3",
                title = "Episode 1",
                contentUrl = "https://site.example.org/show-a/ep-1/",
                imageUrl = "https://site.example.org/posters/ep1.jpg",
                description = "Pilot episode"
            )
        )
        val deduped = DynamicWebsiteProvider.deduplicatePosts(input)
        assertEquals("Distinct URLs sharing 'Episode 1' title must both be preserved", 2, deduped.size)
        val showA = deduped.first { it.contentUrl.contains("/show-a/") }
        assertEquals("https://site.example.org/posters/ep1.jpg", showA.imageUrl)
        assertEquals("Pilot episode", showA.description)
    }

    @Test
    fun stage2WebViewRecoveryPreservesObservedStreamsWithoutRunningTwice() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path == "/") {
                    MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html").setBody("<html><head><title>Home</title></head><body>Hi</body></html>")
                } else {
                    MockResponse().setResponseCode(503).setBody("Just a moment... Checking your browser")
                }
            }
        }
        server.start()
        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val renderCalls = AtomicInteger(0)
            val singleUseRenderer = object : SpaPageRenderer {
                override suspend fun renderPage(
                    url: String,
                    policy: NetworkSecurityPolicy,
                    userAgent: String,
                    timeoutMs: Long
                ): SpaRenderResult {
                    renderCalls.incrementAndGet()
                    return SpaRenderResult(
                        renderedHtml = "<html><head><title>Protected Video</title></head><body><div id='player'></div></body></html>",
                        observedMediaRequests = listOf(
                            ObservedMediaRequest(
                                url = "$baseUrl/hls/single_use_token.m3u8",
                                headers = mapOf("Referer" to url),
                                sourcePageUrl = url
                            )
                        ),
                        finalUrl = url
                    )
                }
            }

            val engine = VertexProviderEngine.createInMemory(
                allowLoopbackForTesting = true,
                spaRenderer = singleUseRenderer
            )
            val discovery = engine.discoveryEngine.discover(
                rawUrl = baseUrl,
                options = DiscoveryOptions(
                    allowHttp = true,
                    allowLoopbackForTesting = true,
                    webViewMode = WebViewMode.AUTO_SPA_FALLBACK,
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
                    webViewMode = WebViewMode.AUTO_SPA_FALLBACK
                )
            )
            val provider = DynamicWebsiteProvider(
                config = config,
                requestManager = engine.requestManager,
                spaRenderer = singleUseRenderer,
                allowLoopbackForTesting = true
            )

            renderCalls.set(0)
            val streams = provider.getStreams("$baseUrl/watch/protected")
            assertTrue(streams.success)
            assertTrue(streams.data!!.any { it.url.endsWith("single_use_token.m3u8") })
            assertEquals("WebView must only be invoked once when Stage 2 already captured the stream", 1, renderCalls.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun embedIframeMetaRefreshAnd403UaRotationResolveStreams() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val ua = request.getHeader("User-Agent").orEmpty()
                return when (request.path) {
                    "/" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("<html><head><title>Hub</title></head><body>Home</body></html>")

                    "/watch/77" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("<html><head><title>Film 77</title></head><body><iframe src='/embed/hop'></iframe></body></html>")

                    "/embed/hop" -> {
                        if (ua.contains("Android", ignoreCase = true)) {
                            MockResponse().setResponseCode(403).setBody("Desktop only embed")
                        } else {
                            MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                                .setBody("<html><head><meta http-equiv='refresh' content='0; url=/embed/real-player'></head><body>Redirecting</body></html>")
                        }
                    }

                    "/embed/real-player" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("<html><body><script>var hls = '/cdn/video77_1080p.m3u8';</script></body></html>")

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

            val streams = provider.getStreams("$baseUrl/watch/77")
            assertTrue(streams.success)
            assertTrue(
                "Expected recursive embed resolver to rotate UA on 403 and follow meta-refresh to .m3u8",
                streams.data!!.any { it.format == StreamFormat.HLS && it.url.endsWith("video77_1080p.m3u8") }
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun bareVideoPageWithoutTitleExtractsMetadataAndMovieTitled404IsNotTreatedAsSoft404() = runTest {
        val extractor = MetadataExtractor()
        val bareHtml = "<html><body><video><source src='https://cdn.example.org/v/clip.mp4' type='video/mp4'/></video></body></html>"
        val bareBundle = extractor.extractFromHtml(bareHtml, "https://site.example.org/watch/midnight-run")
        assertNotNull("Bare video page without <title>/<h1> should synthesize slug title", bareBundle)
        assertEquals("Midnight run", bareBundle?.metadata?.title)
        assertEquals(1, bareBundle?.streams?.size)

        // Real movie literally titled "Error 404" with >8 KB of <head> CSS before <video>
        val server = MockWebServer()
        val bigHeadPadding = "/* ${"a".repeat(9000)} */"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("<html><head><title>Cinema</title></head><body>Home</body></html>")

                    "/movie/error-404" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head>
                                <title>Error 404 (2024)</title>
                                <style>$bigHeadPadding</style>
                              </head>
                              <body>
                                <h1>Error 404</h1>
                                <video controls><source src="/hls/error404.m3u8" type="application/x-mpegURL" /></video>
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

            val meta = provider.getMetadata("$baseUrl/movie/error-404")
            assertTrue("Movie titled 'Error 404' with real <video> past 8 KB must NOT be treated as soft 404", meta.success)
            assertTrue(meta.data?.title?.contains("Error 404") == true)
            assertTrue(meta.data?.discoveredStreams?.any { it.url.endsWith("error404.m3u8") } == true)
        } finally {
            server.shutdown()
        }
    }
}
