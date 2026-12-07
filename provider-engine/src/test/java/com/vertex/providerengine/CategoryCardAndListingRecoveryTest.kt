package com.vertex.providerengine

import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.parser.HtmlParser
import com.vertex.providerengine.parser.UniversalCategoryExtractor
import com.vertex.providerengine.provider.DiscoveryOptions
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryCardAndListingRecoveryTest {

    @Test
    fun classifiesCategoryUrlsAccuratelyWithoutFlaggingVideoWatchPages() {
        // Category & listing URLs
        assertTrue(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/cat/30"))
        assertTrue(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/category/action"))
        assertTrue(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/categories"))
        assertTrue(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/genre/sci-fi"))
        assertTrue(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/movies/hindi"))
        assertTrue(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/movies/2025"))
        assertTrue(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/videos/trending"))
        assertTrue(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/browse?cat=14"))

        // Single video / movie / episode watch URLs must NOT be flagged as categories
        assertFalse(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/watch/iron-sky"))
        assertFalse(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/video/98765/epic-trailer"))
        assertFalse(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/movie/inception-2010"))
        assertFalse(UniversalCategoryExtractor.looksLikeCategoryUrl("https://site.example.org/episode/s01e01"))
        assertFalse(UniversalCategoryExtractor.looksLikeCategoryUrl("https://cdn.example.org/hls/master.m3u8"))
    }

    @Test
    fun marksCategoryDirectoryCardsWithIsCategoryAndCountBadge() {
        val baseUrl = "https://tube.example.org/categories"
        val html = """
            <!doctype html>
            <html>
              <head><title>Categories</title></head>
              <body>
                <main>
                  <div class="categories-list">
                    <div class="cat-card">
                      <a href="/cat/30">
                        <img src="/thumbs/cat30.jpg" alt="Action Clips" />
                        <h3 class="title">Action Clips</h3>
                        <span class="count">142 videos</span>
                      </a>
                    </div>
                    <div class="cat-card">
                      <a href="/cat/45">
                        <img src="/thumbs/cat45.jpg" alt="Sci-Fi Reels" />
                        <h3 class="title">Sci-Fi Reels</h3>
                        <span class="count">89 videos</span>
                      </a>
                    </div>
                    <div class="cat-card">
                      <a href="/movies/comedy">
                        <img src="/thumbs/comedy.jpg" alt="Comedy" />
                        <h3 class="title">Comedy</h3>
                        <span class="count">54</span>
                      </a>
                    </div>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()

        val bundle = HtmlParser.parse(html, baseUrl)
        assertEquals(3, bundle.extractedPosts.size)
        bundle.extractedPosts.forEach { post ->
            assertTrue("Expected ${post.contentUrl} to be flagged as category card", post.isCategoryCard)
            assertEquals(ContentType.CATEGORY, post.contentType)
        }
        val cat30 = bundle.extractedPosts.first { it.contentUrl.endsWith("/cat/30") }
        assertEquals("Action Clips", cat30.title)
        assertEquals(142, cat30.itemCount)
    }

    @Test
    fun drillsFromCategoriesDirectoryIntoCat30VideosAndAutoRecoversMediaDetails() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head><title>ClipHub</title></head>
                              <body>
                                <header>
                                  <nav>
                                    <a href="/categories">Categories</a>
                                    <a href="/movies/action">Action Movies</a>
                                  </nav>
                                </header>
                                <main>
                                  <div class="video-grid">
                                    <article class="video-card"><a href="/video/101"><img src="/t/101.jpg"/><h3>Solar Flare</h3></a></article>
                                    <article class="video-card"><a href="/video/102"><img src="/t/102.jpg"/><h3>Neon Drift</h3></a></article>
                                  </div>
                                </main>
                              </body>
                            </html>
                        """.trimIndent())

                    "/categories" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head><title>Categories</title></head>
                              <body>
                                <main>
                                  <div class="categories-grid">
                                    <div class="category-card"><a href="/cat/30"><img src="/t/c30.jpg"/><h3>Adventure</h3><span class="count">25</span></a></div>
                                    <div class="category-card"><a href="/cat/40"><img src="/t/c40.jpg"/><h3>Documentary</h3><span class="count">18</span></a></div>
                                  </div>
                                </main>
                              </body>
                            </html>
                        """.trimIndent())

                    "/cat/30" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head>
                                <title>Categories</title>
                                <meta name="description" content="Watch free adventure videos in this category." />
                              </head>
                              <body>
                                <main>
                                  <div class="video-grid">
                                    <div class="video-card"><a href="/video/201"><img src="/t/201.jpg"/><h3 class="video-title">Alpine Escape</h3></a></div>
                                    <div class="video-card"><a href="/video/202"><img src="/t/202.jpg"/><h3 class="video-title">Desert Storm</h3></a></div>
                                    <div class="video-card"><a href="/video/203"><img src="/t/203.jpg"/><h3 class="video-title">Ocean Quest</h3></a></div>
                                  </div>
                                </main>
                              </body>
                            </html>
                        """.trimIndent())

                    "/video/201" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head><title>Alpine Escape</title></head>
                              <body>
                                <h1>Alpine Escape</h1>
                                <video controls><source src="/hls/alpine_1080p.m3u8" type="application/x-mpegURL"/></video>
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
            assertTrue(discovery.success)
            val config = engine.discoveryEngine.toProviderConfig(
                discovery.data!!,
                DiscoveryOptions(allowHttp = true, allowLoopbackForTesting = true)
            )
            val provider = engine.registry.registerFromConfig(config)

            // 1. Open /categories -> cards are flagged as category cards
            val catDirRes = provider.getPosts("$baseUrl/categories", page = 1)
            assertTrue(catDirRes.success)
            val catDirPosts = catDirRes.data!!.items
            val cat30Card = catDirPosts.firstOrNull { it.contentUrl.endsWith("/cat/30") }
            assertTrue("Should find /cat/30 card", cat30Card != null)
            assertTrue("/cat/30 card must be marked isCategoryCard", cat30Card!!.isCategoryCard)

            // 2. Drill into /cat/30 -> returns actual video cards (NOT category cards)
            val cat30VideosRes = provider.getPosts(cat30Card.contentUrl, page = 1)
            assertTrue(cat30VideosRes.success)
            val cat30Videos = cat30VideosRes.data!!.items
            assertEquals(3, cat30Videos.size)
            assertTrue(cat30Videos.none { it.isCategoryCard })
            val alpine = cat30Videos.first { it.title == "Alpine Escape" }

            // 3. Even if MediaDetails is opened directly on /cat/30, MetadataExtractor auto-detects listing!
            val cat30MetaRes = provider.getMetadata("$baseUrl/cat/30")
            assertTrue(cat30MetaRes.success)
            val cat30Meta = cat30MetaRes.data!!
            assertTrue("MediaDetails on /cat/30 must auto-detect category listing", cat30Meta.isCategoryListing)
            assertEquals(3, cat30Meta.listingPosts.size)
            assertTrue(cat30Meta.listingPosts.any { it.title == "Alpine Escape" })

            // 4. Opening a real video (/video/201) must NOT be flagged as category listing and plays HLS!
            val videoMetaRes = provider.getMetadata(alpine.contentUrl)
            assertTrue(videoMetaRes.success)
            assertFalse("Single video page must not be flagged as category listing", videoMetaRes.data!!.isCategoryListing)

            val streamsRes = provider.getStreams(alpine.contentUrl)
            assertTrue(streamsRes.success)
            assertTrue(streamsRes.data!!.any { it.format == StreamFormat.HLS && it.url.endsWith("alpine_1080p.m3u8") })
        } finally {
            server.shutdown()
        }
    }
}
