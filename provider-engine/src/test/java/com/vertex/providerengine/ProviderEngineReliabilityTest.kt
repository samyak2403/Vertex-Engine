package com.vertex.providerengine

import com.vertex.providerengine.discovery.MetadataExtractor
import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.discovery.SpaRenderResult
import com.vertex.providerengine.models.ProviderStatus
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.parser.HtmlParser
import com.vertex.providerengine.parser.UniversalDomExtractor
import com.vertex.providerengine.provider.DiscoveryOptions
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderEngineReliabilityTest {

    @Test
    fun discoveryRecoversFromHttp403ViaWebViewSyncsCookiesAndProbesSearchRoute() = runTest {
        val server = MockWebServer()
        var receivedSearchCookie: String? = null
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val cookie = request.getHeader("Cookie").orEmpty()
                return when {
                    request.path == "/" || request.path.isNullOrEmpty() -> {
                        if (!cookie.contains("cf_clearance=ok123")) {
                            MockResponse()
                                .setResponseCode(403)
                                .addHeader("Content-Type", "text/html")
                                .setBody("<html><title>Just a moment...</title><body>Checking your browser</body></html>")
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "text/html")
                                .setBody(sampleStreamingHomeHtml())
                        }
                    }

                    request.path?.startsWith("/?s=") == true -> {
                        receivedSearchCookie = cookie
                        if (!cookie.contains("cf_clearance=ok123")) {
                            MockResponse().setResponseCode(403)
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "text/html")
                                .setBody("""
                                    <html>
                                      <head><title>Search Results</title></head>
                                      <body>
                                        <main>
                                          <div class="movies-grid">
                                            <article class="movie-card">
                                              <a href="/movie/cyber-runner">
                                                <img src="/static/blank.gif" data-src="/posters/cyber.jpg" alt="Cyber Runner" />
                                                <h3>Cyber Runner (2025)</h3>
                                              </a>
                                            </article>
                                          </div>
                                        </main>
                                      </body>
                                    </html>
                                """.trimIndent())
                        }
                    }

                    else -> MockResponse().setResponseCode(404)
                }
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
                        renderedHtml = sampleStreamingHomeHtml(),
                        finalUrl = url,
                        cookieHeader = "cf_clearance=ok123; session_id=abc"
                    )
                }
            }

            val engine = VertexProviderEngine.createInMemory(
                allowLoopbackForTesting = true,
                spaRenderer = fakeSpa
            )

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

            assertTrue("Discovery should recover from HTTP 403 via WebView", discovery.success)
            val report = discovery.data!!
            assertTrue(report.usedWebViewFallback)
            assertEquals(ProviderStatus.ACTIVE, report.providerInfo.status)
            assertTrue("Should extract real movie posts", report.initialPosts.size >= 3)

            // Verify boilerplate nav links (Login, DMCA) were filtered from catalogs
            val catalogTitles = report.catalogs.map { it.title.lowercase() }
            assertTrue(catalogTitles.contains("movies"))
            assertFalse(catalogTitles.contains("login"))
            assertFalse(catalogTitles.contains("dmca"))

            // Register provider and run search — verifies WebView cookie synced into OkHttp SessionCookieJar
            val config = engine.discoveryEngine.toProviderConfig(report, DiscoveryOptions(allowHttp = true))
            val provider = engine.registry.registerFromConfig(config)
            val searchResult = provider.search("cyber", page = 1)

            assertTrue(searchResult.success)
            assertTrue("Expected synced WebView cookie on OkHttp search", receivedSearchCookie?.contains("cf_clearance=ok123") == true)
            assertTrue(searchResult.data!!.items.any { it.title.contains("Cyber Runner") })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun domExtractorSkipsNavFooterChromeAndPrefersLazyPostersOverPlaceholders() {
        val baseUrl = "https://stream.example.org"
        val doc = Jsoup.parse(sampleStreamingHomeHtml(), baseUrl)
        val result = UniversalDomExtractor.extract(doc, baseUrl)

        val titles = result.posts.map { it.title }
        assertTrue(titles.contains("Neon Drift"))
        assertTrue(titles.contains("Orbital Echo"))
        assertTrue(titles.contains("Solaris Nights"))
        assertFalse("Header nav links must not leak into posts", titles.any { it.equals("Login", true) || it.equals("DMCA", true) })
        assertFalse("Footer links must not leak into posts", titles.any { it.equals("Privacy Policy", true) || it.equals("Terms of Service", true) })

        val neon = result.posts.first { it.title == "Neon Drift" }
        assertEquals("https://stream.example.org/posters/neon-drift.jpg", neon.imageUrl)
    }

    @Test
    fun metadataExtractorDetectsSxeAndNumericEpisodeGrids() {
        val baseUrl = "https://stream.example.org/series/starfall"
        val html = """
            <html>
              <head><title>Starfall</title></head>
              <body>
                <h1>Starfall</h1>
                <div class="episode-list">
                  <a href="/watch/starfall-s01e01" title="Pilot">S01E01 - Pilot</a>
                  <a href="/watch/starfall-1x02">1x02 Awakening</a>
                  <a href="/watch/starfall-ep-3" data-episode="3" data-season="1">Episode 3</a>
                  <a href="/watch/starfall-4">4</a>
                </div>
              </body>
            </html>
        """.trimIndent()

        val extracted = MetadataExtractor().extractFromHtml(html, baseUrl)
        assertTrue(extracted != null)
        val episodes = extracted!!.episodes
        assertEquals(4, episodes.size)
        assertEquals(1, episodes[0].seasonNumber)
        assertEquals(1, episodes[0].episodeNumber)
        assertEquals(1, episodes[1].seasonNumber)
        assertEquals(2, episodes[1].episodeNumber)
        assertEquals(3, episodes[2].episodeNumber)
        assertEquals(4, episodes[3].episodeNumber)
    }

    private fun sampleStreamingHomeHtml(): String = """
        <!doctype html>
        <html>
          <head><title>StreamHub — Free Movies & Shows</title></head>
          <body>
            <header class="site-header">
              <nav class="navbar">
                <ul>
                  <li><a href="/">Home</a></li>
                  <li><a href="/movies">Movies</a></li>
                  <li><a href="/tv-shows">TV Shows</a></li>
                  <li><a href="/anime">Anime</a></li>
                  <li><a href="/login">Login</a></li>
                  <li><a href="/dmca">DMCA</a></li>
                </ul>
              </nav>
            </header>
            <main>
              <section class="movies-grid">
                <div class="movie-card">
                  <a href="/movie/neon-drift">
                    <img src="/static/blank.gif" data-src="/posters/neon-drift.jpg" alt="Neon Drift" />
                    <h3 class="card-title">Neon Drift</h3>
                    <span class="year">2024</span>
                  </a>
                </div>
                <div class="movie-card">
                  <a href="/movie/orbital-echo">
                    <img src="/static/placeholder.png" data-original="/posters/orbital-echo.jpg" alt="Orbital Echo" />
                    <h3 class="card-title">Orbital Echo</h3>
                    <span class="year">2023</span>
                  </a>
                </div>
                <div class="movie-card">
                  <a href="/movie/solaris-nights">
                    <img src="/static/loading.svg" data-lazy-src="/posters/solaris-nights.jpg" alt="Solaris Nights" />
                    <h3 class="card-title">Solaris Nights</h3>
                    <span class="year">2025</span>
                  </a>
                </div>
              </section>
            </main>
            <footer class="site-footer">
              <ul>
                <li><a href="/privacy">Privacy Policy</a></li>
                <li><a href="/terms">Terms of Service</a></li>
                <li><a href="/contact">Contact Us</a></li>
                <li><a href="/about">About Us</a></li>
              </ul>
            </footer>
          </body>
        </html>
    """.trimIndent()
}
