package com.vertex.providerengine

import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.discovery.SpaRenderResult
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.DomainNormalizer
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
import org.junit.Assert.assertTrue
import org.junit.Test

class Metadata404RecoveryTest {

    @Test
    fun hydrationBareSlugIsReconciledToVerifiedDomLinkWithout404() {
        val baseUrl = "https://cinema.example.org"
        val html = """
            <!doctype html>
            <html>
              <head>
                <title>Cinema Home</title>
                <script id="__NEXT_DATA__" type="application/json">
                  {
                    "props": {
                      "pageProps": {
                        "movies": [
                          {
                            "id": "m1",
                            "title": "The Man with the Bag",
                            "slug": "the-man-with-the-bag",
                            "year": 2026,
                            "rating": "8.1",
                            "description": "When Santa's magic bag is stolen, he recruits a reformed thief to get it back.",
                            "poster": "/posters/the-man-with-the-bag.jpg"
                          }
                        ]
                      }
                    }
                  }
                </script>
              </head>
              <body>
                <main>
                  <div class="movie-grid">
                    <article class="movie-card">
                      <a href="/movies/the-man-with-the-bag">
                        <img src="/posters/the-man-with-the-bag.jpg" alt="The Man with the Bag" />
                        <h3>The Man with the Bag</h3>
                      </a>
                    </article>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val bundle = HtmlParser.parse(html, baseUrl)
        val movie = bundle.extractedPosts.firstOrNull { it.title == "The Man with the Bag" }
        assertTrue("Movie should be extracted", movie != null)
        assertEquals(
            "Must use verified DOM link /movies/the-man-with-the-bag instead of bare /the-man-with-the-bag",
            "https://cinema.example.org/movies/the-man-with-the-bag",
            movie!!.contentUrl
        )
        // Rich metadata from hydration JSON must still be merged onto the verified DOM card
        assertEquals(2026, movie.releaseYear)
        assertEquals("8.1", movie.rating)
    }

    @Test
    fun resolveRelativeUrlPreservesPercentEncodingAndHandlesSpaces() {
        val encoded = DomainNormalizer.resolveRelativeUrl(
            "https://cinema.example.org/catalog/",
            "/movies/The%20Man%20with%20the%20Bag?ref=a%3Ab"
        )
        assertEquals(
            "https://cinema.example.org/movies/The%20Man%20with%20the%20Bag?ref=a%3Ab",
            encoded
        )

        val withSpaces = DomainNormalizer.resolveRelativeUrl(
            "https://cinema.example.org",
            "/movies/The Man with the Bag"
        )
        assertEquals(
            "https://cinema.example.org/movies/The%20Man%20with%20the%20Bag",
            withSpaces
        )
    }

    @Test
    fun getMetadataAndGetStreamsAutoRecoverFromBareSlugAndTrailingSlash404() = runTest {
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
                              <head><title>StreamVault</title></head>
                              <body>
                                <div class="grid">
                                  <div class="card"><a href="/movie/other-film"><img src="/p/1.jpg"/><h3>Other Film</h3></a></div>
                                </div>
                              </body>
                            </html>
                            """.trimIndent()
                        )

                    // Bare slug returns 404, real route /movie/the-man-with-the-bag returns 200
                    "/movie/the-man-with-the-bag" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head>
                                <title>The Man with the Bag</title>
                                <meta property="og:title" content="The Man with the Bag" />
                                <meta property="og:description" content="Action comedy heist feature film." />
                              </head>
                              <body>
                                <h1>The Man with the Bag</h1>
                                <video controls><source src="/hls/bag_1080p.m3u8" type="application/x-mpegURL" /></video>
                              </body>
                            </html>
                            """.trimIndent()
                        )

                    // Trailing-slash-sensitive route
                    "/watch/trailing-only/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head><title>Trailing Only Film</title></head>
                              <body><h1>Trailing Only Film</h1><p>Requires trailing slash on server.</p></body>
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
            val provider = engine.registry.registerFromConfig(config)

            // 1. Bare slug 404 auto-heals to /movie/the-man-with-the-bag
            val metaRes = provider.getMetadata("$baseUrl/the-man-with-the-bag", "The Man with the Bag")
            assertTrue("Expected 404 bare slug to auto-recover", metaRes.success)
            assertEquals("The Man with the Bag", metaRes.data?.title)
            assertTrue(metaRes.data?.sourceUrl?.endsWith("/movie/the-man-with-the-bag") == true)

            // 2. Streams on bare slug 404 also auto-heals and extracts the HLS stream!
            val streamsRes = provider.getStreams("$baseUrl/the-man-with-the-bag")
            assertTrue("Expected streams to auto-recover from 404", streamsRes.success)
            assertTrue(streamsRes.data!!.any { it.format == StreamFormat.HLS && it.url.endsWith("bag_1080p.m3u8") })

            // 3. Trailing-slash 404 auto-heals from /watch/trailing-only -> /watch/trailing-only/
            val trailingRes = provider.getMetadata("$baseUrl/watch/trailing-only", "Trailing Only Film")
            assertTrue("Expected trailing-slash 404 to auto-recover", trailingRes.success)
            assertEquals("Trailing Only Film", trailingRes.data?.title)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun getMetadataAutoRecoversViaLiveProviderSearchWhenUrlMoved() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path == "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head><title>Portal</title></head>
                              <body>
                                <form action="/search" method="GET"><input type="search" name="q" /></form>
                              </body>
                            </html>
                            """.trimIndent()
                        )

                    path.startsWith("/search") -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head><title>Search Results</title></head>
                              <body>
                                <div class="results">
                                  <article class="card">
                                    <a href="/watch/9988/the-man-with-the-bag">
                                      <img src="/img/bag.jpg" />
                                      <h3>The Man with the Bag</h3>
                                    </a>
                                  </article>
                                </div>
                              </body>
                            </html>
                            """.trimIndent()
                        )

                    path == "/watch/9988/the-man-with-the-bag" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html>
                              <head>
                                <title>The Man with the Bag (2026)</title>
                                <meta property="og:title" content="The Man with the Bag" />
                                <meta property="og:description" content="Recovered via live provider search." />
                              </head>
                              <body><h1>The Man with the Bag</h1></body>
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
            val provider = engine.registry.registerFromConfig(config)

            // Completely moved/stale URL 404s -> recovers automatically via /search?q=The+Man+with+the+Bag
            val res = provider.getMetadata("$baseUrl/legacy/old-path/item-42", "The Man with the Bag")
            assertTrue("Expected moved URL 404 to recover via search", res.success)
            assertEquals("The Man with the Bag", res.data?.title)
            assertTrue(res.data?.sourceUrl?.endsWith("/watch/9988/the-man-with-the-bag") == true)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun getMetadataAutoRecoversFake404SpaRouteViaWebViewRenderer() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path == "/") {
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("<html><head><title>SPA Site</title></head><body><div id='root'></div></body></html>")
                } else {
                    // Client-side SPA route returns HTTP 404 to static OkHttp client
                    MockResponse().setResponseCode(404).setBody("Not Found")
                }
            }
        }
        server.start()

        try {
            val baseUrl = server.url("/").toString().trimEnd('/')
            val fakeSpaRenderer = object : SpaPageRenderer {
                override suspend fun renderPage(
                    url: String,
                    policy: NetworkSecurityPolicy,
                    userAgent: String,
                    timeoutMs: Long
                ): SpaRenderResult {
                    return SpaRenderResult(
                        renderedHtml = """
                            <html>
                              <head>
                                <title>The Man with the Bag</title>
                                <meta property="og:title" content="The Man with the Bag" />
                                <meta property="og:description" content="Rendered client-side in WebView." />
                              </head>
                              <body><h1>The Man with the Bag</h1></body>
                            </html>
                        """.trimIndent(),
                        finalUrl = url
                    )
                }
            }

            val engine = VertexProviderEngine.createInMemory(
                allowLoopbackForTesting = true,
                spaRenderer = fakeSpaRenderer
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
                spaRenderer = fakeSpaRenderer,
                allowLoopbackForTesting = true
            )

            val res = provider.getMetadata("$baseUrl/app/title/the-man-with-the-bag", "The Man with the Bag")
            assertTrue("Expected SPA fake-404 route to recover via WebView renderer", res.success)
            assertEquals("The Man with the Bag", res.data?.title)
            assertEquals("Rendered client-side in WebView.", res.data?.description)
        } finally {
            server.shutdown()
        }
    }
}
