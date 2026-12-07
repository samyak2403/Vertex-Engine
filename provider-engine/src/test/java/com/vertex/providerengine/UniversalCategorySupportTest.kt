package com.vertex.providerengine

import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.discovery.SpaRenderResult
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.parser.HtmlParser
import com.vertex.providerengine.parser.UniversalCategoryExtractor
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

class UniversalCategorySupportTest {

    @Test
    fun extractsCategoriesFromNavGenresSelectHeadingsAndHydrationJson() {
        val baseUrl = "https://cinema.example.org"
        val html = """
            <!doctype html>
            <html>
              <head>
                <title>Cinema Portal</title>
                <script id="__NEXT_DATA__" type="application/json">
                  {
                    "props": {
                      "pageProps": {
                        "genres": [
                          {"name": "Cyberpunk", "slug": "cyberpunk", "count": 42},
                          {"name": "Mystery", "url": "/genre/mystery", "count": 19}
                        ]
                      }
                    }
                  }
                </script>
              </head>
              <body>
                <header>
                  <nav>
                    <a href="/">Home</a>
                    <a href="/movies">Movies</a>
                    <a href="/series">TV Series</a>
                    <a href="/login">Sign In</a>
                    <a href="/dmca">DMCA</a>
                  </nav>
                </header>
                <main>
                  <div class="genre-list">
                    <a href="/genre/action">Action <span class="count">120</span></a>
                    <a href="/genre/comedy">Comedy (85)</a>
                  </div>
                  <select name="country" class="country-filter">
                    <option value="">All Countries</option>
                    <option value="/country/japan">Japan</option>
                    <option value="/country/korea">Korea</option>
                  </select>
                  <section class="home-section">
                    <div class="section-header">
                      <h2>Trending Anime</h2>
                      <a href="/anime/trending">View All</a>
                    </div>
                    <div class="card-grid">
                      <article class="card"><a href="/watch/ep-1"><img src="/img/a.jpg"/><h3>Sky Blade</h3></a></article>
                      <article class="card"><a href="/watch/ep-2"><img src="/img/b.jpg"/><h3>Star Forge</h3></a></article>
                    </div>
                  </section>
                </main>
              </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, baseUrl)
        val categories = UniversalCategoryExtractor.extractFromDocument(doc, html, baseUrl)
        val titles = categories.map { it.title }

        assertTrue("Should extract nav category Movies", titles.contains("Movies"))
        assertTrue("Should extract nav category TV Series", titles.contains("TV Series"))
        assertTrue("Should extract genre Action", titles.contains("Action"))
        assertTrue("Should extract genre Comedy", titles.contains("Comedy"))
        assertTrue("Should extract select option Japan", titles.contains("Japan"))
        assertTrue("Should extract section heading Trending Anime", titles.contains("Trending Anime"))
        assertTrue("Should extract hydration genre Cyberpunk", titles.contains("Cyberpunk"))
        assertFalse("Should exclude Login boilerplate", titles.any { it.equals("Sign In", true) })
        assertFalse("Should exclude DMCA boilerplate", titles.any { it.equals("DMCA", true) })

        val action = categories.first { it.title == "Action" }
        assertEquals(120, action.itemCount)

        // Verify inline section heading enrichment onto posts
        val bundle = HtmlParser.parse(html, baseUrl)
        val skyBlade = bundle.extractedPosts.firstOrNull { it.title.contains("Sky Blade") }
        assertEquals("Trending Anime", skyBlade?.category)
    }

    @Test
    fun parsesWordPressRestCategoriesWithCountsAndFilterUrls() {
        val rawJson = """
            [
              {"id": 1, "name": "Uncategorized", "slug": "uncategorized", "count": 5, "link": "https://wp.example.org/category/uncategorized/"},
              {"id": 12, "name": "Action &amp; Adventure", "slug": "action-adventure", "count": 34, "link": "https://wp.example.org/category/action-adventure/"},
              {"id": 15, "name": "Empty Cat", "slug": "empty-cat", "count": 0, "link": "https://wp.example.org/category/empty-cat/"},
              {"id": 19, "name": "Sci-Fi", "slug": "sci-fi", "count": 68, "link": "https://wp.example.org/category/sci-fi/"}
            ]
        """.trimIndent()

        val cats = UniversalCategoryExtractor.parseWordPressCategoriesJson(
            rawJson = rawJson,
            baseUrl = "https://wp.example.org",
            postsApiBaseUrl = "https://wp.example.org/wp-json/wp/v2/posts?_embed=1"
        )

        assertEquals(2, cats.size)
        assertEquals("Sci-Fi", cats[0].title)
        assertEquals(68, cats[0].itemCount)
        assertTrue(cats[0].filter.contains("categories=19"))
        assertEquals("Action & Adventure", cats[1].title)
    }

    @Test
    fun endToEndCategoryClickLoadsSubCategoriesVideosAndDirectStream() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head><title>AllStream Hub</title></head>
                              <body>
                                <header>
                                  <nav>
                                    <a href="/movies">Movies</a>
                                    <a href="/js-category">JS Exclusives</a>
                                  </nav>
                                </header>
                                <main>
                                  <section class="row">
                                    <h2>Featured Picks</h2>
                                    <article class="card"><a href="/video/alpha"><img src="/p/1.jpg"/><h3>Alpha Dawn</h3></a></article>
                                    <article class="card"><a href="/video/beta"><img src="/p/2.jpg"/><h3>Beta Horizon</h3></a></article>
                                  </section>
                                </main>
                              </body>
                            </html>
                        """.trimIndent())

                    "/movies" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head><title>Movies</title></head>
                              <body>
                                <main>
                                  <div class="subcat-filters">
                                    <a href="/movies/action">Action</a>
                                    <a href="/movies/thriller">Thriller</a>
                                  </div>
                                  <div class="movies-grid">
                                    <article class="movie-card"><a href="/video/iron-sky"><img src="/p/iron.jpg"/><h3>Iron Sky</h3></a></article>
                                    <article class="movie-card"><a href="/video/glass-city"><img src="/p/glass.jpg"/><h3>Glass City</h3></a></article>
                                  </div>
                                  <a rel="next" href="/movies?page=2">Next</a>
                                </main>
                              </body>
                            </html>
                        """.trimIndent())

                    "/movies/action" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head><title>Action Movies</title></head>
                              <body>
                                <main>
                                  <div class="movies-grid">
                                    <article class="movie-card"><a href="/video/hyper-drive"><img src="/p/hyper.jpg"/><h3>Hyper Drive</h3></a></article>
                                  </div>
                                </main>
                              </body>
                            </html>
                        """.trimIndent())

                    "/js-category" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("<html><body><div id=\"root\"></div><script src=\"/bundle.js\"></script></body></html>")

                    "/video/hyper-drive" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head><title>Hyper Drive</title></head>
                              <body>
                                <video controls>
                                  <source src="/hls/hyper_1080p.m3u8" type="application/x-mpegURL" />
                                </video>
                              </body>
                            </html>
                        """.trimIndent())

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
                        renderedHtml = """
                            <html><body><main>
                              <div class="movies-grid">
                                <article class="movie-card"><a href="/video/spa-film"><img src="/p/spa.jpg"/><h3>SPA Exclusive Film</h3></a></article>
                              </div>
                            </main></body></html>
                        """.trimIndent(),
                        finalUrl = url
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
            assertTrue(discovery.success)
            val config = engine.discoveryEngine.toProviderConfig(
                discovery.data!!,
                DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
            )
            val provider = engine.registry.registerFromConfig(config)

            // 1. Fetch categories: Home must be first, followed by Movies & JS Exclusives
            val catalogRes = provider.getCatalog()
            assertTrue(catalogRes.success)
            val catalogs = catalogRes.data!!
            assertTrue(catalogs.first().isHome)
            val moviesCat = catalogs.first { it.title == "Movies" }
            val jsCat = catalogs.first { it.title == "JS Exclusives" }

            // 2. Click "Movies" category -> returns videos + sub-categories + next page
            val moviesPostsRes = provider.getPosts(moviesCat.filter, page = 1)
            assertTrue(moviesPostsRes.success)
            val moviesPage = moviesPostsRes.data!!
            assertTrue(moviesPage.items.any { it.title == "Iron Sky" })
            assertTrue(moviesPage.hasNextPage)
            assertTrue("Should auto-discover Action sub-category", moviesPage.subCategories.any { it.title == "Action" })
            assertTrue("Should auto-discover Thriller sub-category", moviesPage.subCategories.any { it.title == "Thriller" })

            // 3. Click "Action" sub-category -> returns Action video -> open stream
            val actionSub = moviesPage.subCategories.first { it.title == "Action" }
            val actionPostsRes = provider.getPosts(actionSub.filter, page = 1)
            assertTrue(actionPostsRes.success)
            val hyperDrive = actionPostsRes.data!!.items.first { it.title == "Hyper Drive" }

            val streamRes = provider.getStreams(hyperDrive.contentUrl)
            assertTrue(streamRes.success)
            assertTrue(streamRes.data!!.any { it.format == StreamFormat.HLS && it.url.endsWith("hyper_1080p.m3u8") })

            // 4. Click JS-only category -> automatically recovers via Chromium WebView fallback
            val jsCatRes = provider.getPosts(jsCat.filter, page = 1)
            assertTrue(jsCatRes.success)
            assertTrue(jsCatRes.data!!.items.any { it.title == "SPA Exclusive Film" })
        } finally {
            server.shutdown()
        }
    }
}
