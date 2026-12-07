package com.vertex.providerengine

import com.vertex.providerengine.discovery.MetadataExtractor
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.parser.PackedJsUnpacker
import com.vertex.providerengine.parser.UniversalCategoryExtractor
import com.vertex.providerengine.parser.VertexMetaLinkExtractor
import com.vertex.providerengine.provider.DiscoveryOptions
import com.vertex.providerengine.provider.VertexManifestImporter
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VertexParityFeaturesTest {

    @Test
    fun extractsImdbIdReleaseTagsAndStructuredLinkListGroups() {
        val baseUrl = "https://vertexcinema.example.org"
        val html = """
            <!doctype html>
            <html>
              <head>
                <title>Inception (2010) 4K 1080p Dual Audio WEB-DL</title>
                <meta property="og:title" content="Inception (2010)" />
                <meta property="og:description" content="A thief who steals corporate secrets through dream-sharing technology." />
              </head>
              <body>
                <article class="movie-detail">
                  <div class="meta-bar">
                    <a href="https://www.imdb.com/title/tt1375666/">IMDb 8.8/10</a>
                    <div class="genre-list">
                      <a href="/genre/sci-fi">Sci-Fi</a>
                      <a href="/genre/thriller">Thriller</a>
                    </div>
                  </div>
                  <div class="download-links">
                    <h3>4K 2160p HDR Dual Audio [12.4 GB]</h3>
                    <div class="server-buttons">
                      <a class="btn" href="https://cdn.example.org/watch/inception-4k-hub">HubCloud</a>
                      <a class="btn" href="https://cdn.example.org/watch/inception-4k-gd">GDFlix</a>
                    </div>
                    <h3>1080p BluRay x265 [2.4 GB]</h3>
                    <div class="server-buttons">
                      <a class="btn" href="https://cdn.example.org/watch/inception-1080-fast">FastStream</a>
                    </div>
                    <h3>Season 1 Complete 720p</h3>
                    <div class="server-buttons">
                      <a class="btn" href="/series/inception-bonus/season-1/episodes">All Episodes</a>
                    </div>
                  </div>
                </article>
              </body>
            </html>
        """.trimIndent()

        val bundle = MetadataExtractor().extractFromHtml(html, "$baseUrl/movie/inception")
        assertNotNull(bundle)
        val meta = bundle!!.metadata

        assertEquals("tt1375666", meta.imdbId)
        assertTrue("Should extract 4K tag", meta.tags.any { it.contains("4K", ignoreCase = true) })
        assertTrue("Should extract 1080p tag", meta.tags.any { it.contains("1080p", ignoreCase = true) })
        assertTrue("Should extract Dual Audio tag", meta.tags.any { it.contains("Dual Audio", ignoreCase = true) })
        assertTrue("Should extract genre Sci-Fi", meta.genres.any { it.equals("Sci-Fi", ignoreCase = true) })
        assertTrue("Should extract rating 8.8", meta.rating?.contains("8.8") == true)

        assertTrue("Should extract multiple linkList groups", meta.linkList.size >= 2)
        val fourKGroup = meta.linkList.firstOrNull { it.quality.equals("4K", ignoreCase = true) }
        assertNotNull("Should have 4K quality group", fourKGroup)
        assertTrue("4K group should have direct server links", fourKGroup!!.directLinks.size >= 2)
        assertTrue(fourKGroup.directLinks.any { it.title.contains("HubCloud", ignoreCase = true) })

        val seasonGroup = meta.linkList.firstOrNull { it.episodesLink != null }
        assertNotNull("Should detect Season episodesLink group", seasonGroup)
        assertTrue(seasonGroup!!.episodesLink!!.endsWith("/series/inception-bonus/season-1/episodes"))

        // Direct extractor sanity check
        val directImdb = VertexMetaLinkExtractor.extractImdbId(Jsoup.parse(html, baseUrl), html)
        assertEquals("tt1375666", directImdb)
    }

    @Test
    fun unpacksDeanEdwardsPackedJsAndResolvesMultiHopRedirectStream() = runTest {
        // Test pure-Kotlin Dean Edwards p,a,c,k,e,d unpacker directly
        val packed = "eval(function(p,a,c,k,e,d){e=function(c){return c.toString(36)};if(!''.replace(/^/,String)){while(c--){d[c.toString(a)]=k[c]||c.toString(a)}k=[function(e){return d[e]}];e=function(){return'\\\\w+'};c=1};while(c--){if(k[c]){p=p.replace(new RegExp('\\\\b'+e(c)+'\\\\b','g'),k[c])}}return p}('0 1=\"2://3.4.5/6/7.8\";',9,9,'var|streamUrl|https|cdn|example|org|hls|master|m3u8'.split('|'),0,{}))"
        val unpackedList = PackedJsUnpacker.unpackAll(packed)
        assertEquals(1, unpackedList.size)
        assertTrue(
            "Unpacked script should reveal HLS URL: ${unpackedList.first()}",
            unpackedList.first().contains("https://cdn.example.org/hls/master.m3u8")
        )

        // Test hex-escaped URL decoding
        val hexDecoded = PackedJsUnpacker.decodeHexEscapes("""\x68\x74\x74\x70\x73://stream.example.org/live.m3u8""")
        assertTrue(hexDecoded.startsWith("https://stream.example.org/live.m3u8"))

        // Test end-to-end multi-hop unwrapping via MockWebServer:
        // /watch/movie -> meta refresh -> /hop/gateway -> packed JS player -> /hls/final_1080p.m3u8
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val base = server.url("/").toString().trimEnd('/')
                return when (request.path) {
                    "/" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("<html><head><title>HopTest</title></head><body><a href=\"/watch/movie\">Movie</a></body></html>")

                    "/watch/movie" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head>
                                <meta http-equiv="refresh" content="0;url=$base/hop/gateway" />
                              </head>
                              <body>Redirecting to video server...</body>
                            </html>
                        """.trimIndent())

                    "/hop/gateway" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <body>
                                <script>
                                  eval(function(p,a,c,k,e,d){return p}('var player={file:"$base/0/1.2"};',3,3,'hls|final_1080p|m3u8'.split('|'),0,{}))
                                </script>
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

            val streamsRes = provider.getStreams("$baseUrl/watch/movie")
            assertTrue(streamsRes.success)
            val streams = streamsRes.data.orEmpty()
            assertTrue(
                "Expected multi-hop unpacked HLS stream, got: ${streams.map { it.url }}",
                streams.any { it.format == StreamFormat.HLS && it.url.endsWith("/hls/final_1080p.m3u8") }
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun separatesCatalogAndGenreBucketsUniversally() {
        val baseUrl = "https://catalogsplit.example.org"
        val html = """
            <html>
              <body>
                <header>
                  <nav>
                    <a href="/movies">Movies</a>
                    <a href="/tv-series">TV Series</a>
                  </nav>
                </header>
                <aside class="genre-list">
                  <a href="/genre/action">Action</a>
                  <a href="/genre/horror">Horror</a>
                  <a href="/genre/animation">Animation</a>
                </aside>
              </body>
            </html>
        """.trimIndent()
        val doc = Jsoup.parse(html, baseUrl)
        val items = UniversalCategoryExtractor.extractFromDocument(doc, html, baseUrl)

        val movies = items.first { it.title == "Movies" }
        val action = items.first { it.title == "Action" }
        val horror = items.first { it.title == "Horror" }

        assertFalse("Movies should be in Catalog bucket", movies.isGenreBucket)
        assertTrue("Action should be in Genres bucket", action.isGenreBucket)
        assertTrue("Horror should be in Genres bucket", horror.isGenreBucket)
    }

    @Test
    fun autoHealsProviderOriginOnDomainRedirect() = runTest {
        val serverB = MockWebServer()
        var serverBHitsOnMetadata = 0
        serverB.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/", "/home" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("""
                            <html>
                              <head><title>New Mirror</title></head>
                              <body>
                                <div class="movies">
                                  <article class="card"><a href="/movie/migrated-title"><img src="/img/m.jpg"/><h3>Migrated Title</h3></a></article>
                                </div>
                              </body>
                            </html>
                        """.trimIndent())

                    "/movie/migrated-title" -> {
                        serverBHitsOnMetadata++
                        MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                            .setBody("""
                                <html>
                                  <head>
                                    <title>Migrated Title</title>
                                    <meta property="og:title" content="Migrated Title" />
                                  </head>
                                  <body><a href="https://www.imdb.com/title/tt9999999/">IMDb</a></body>
                                </html>
                            """.trimIndent())
                    }

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        serverB.start()

        val serverA = MockWebServer()
        var serverAHitsAfterInitial = 0
        val serverBBase = serverB.url("/").toString().trimEnd('/')
        serverA.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/" -> MockResponse().setResponseCode(200).addHeader("Content-Type", "text/html")
                        .setBody("<html><head><title>Old Domain</title></head><body><a href=\"/home\">Home</a></body></html>")

                    "/home" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "$serverBBase/home")

                    else -> {
                        serverAHitsAfterInitial++
                        MockResponse().setResponseCode(410)
                    }
                }
            }
        }
        serverA.start()

        try {
            val serverABase = serverA.url("/").toString().trimEnd('/')
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val discovery = engine.discoveryEngine.discover(
                rawUrl = serverABase,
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

            // Fetch /home on old origin -> redirects to serverB -> activeBaseUrl auto-heals to serverB
            val postsRes = provider.getPosts("$serverABase/home", page = 1, forceRefresh = true)
            assertTrue(postsRes.success)
            assertTrue(postsRes.data!!.items.any { it.title == "Migrated Title" })

            // Now call getMetadata using the OLD domain URL; engine must rewrite it to serverB automatically!
            val metaRes = provider.getMetadata("$serverABase/movie/migrated-title")
            assertTrue(metaRes.success)
            assertEquals("tt9999999", metaRes.data?.imdbId)
            assertEquals("Metadata call should have healed to new mirror origin", 1, serverBHitsOnMetadata)
            assertEquals("Old domain should not be hit after healing", 0, serverAHitsAfterInitial)
        } finally {
            serverA.shutdown()
            serverB.shutdown()
        }
    }

    @Test
    fun resolvesGitHubUrlsAndImportsVertexManifestJson() = runTest {
        // 1. Verify GitHub URL to raw.githubusercontent.com resolution
        val repoCandidates = VertexManifestImporter.resolveManifestCandidateUrls(
            "https://github.com/vertex2029/vertex-providers"
        )
        assertTrue(
            repoCandidates.contains("https://raw.githubusercontent.com/vertex2029/vertex-providers/main/manifest.json")
        )
        assertTrue(
            repoCandidates.contains("https://raw.githubusercontent.com/vertex2029/vertex-providers/master/manifest.json")
        )

        val blobCandidates = VertexManifestImporter.resolveManifestCandidateUrls(
            "https://github.com/vertex2029/vertex-providers/blob/main/manifest.json"
        )
        assertEquals(
            listOf("https://raw.githubusercontent.com/vertex2029/vertex-providers/main/manifest.json"),
            blobCandidates
        )

        // 2. Fetch and parse a Vertex/Vega manifest.json via MockWebServer
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""
                    [
                      {
                        "display_name": "CineVerse Global",
                        "value": "cineverse",
                        "baseUrl": "https://cineverse.example.org",
                        "type": "global",
                        "version": "1.4"
                      },
                      {
                        "display_name": "AnimePulse",
                        "value": "animepulse",
                        "url": "animepulse.example.net",
                        "type": "anime",
                        "disabled": false
                      }
                    ]
                """.trimIndent())
        )
        server.start()
        try {
            val manifestUrl = server.url("/manifest.json").toString()
            val engine = VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)
            val previewRes = engine.manifestImporter.fetchManifestPreview(manifestUrl, allowHttp = true)

            assertTrue("Manifest fetch should succeed: ${previewRes.error?.message}", previewRes.success)
            val entries = previewRes.data!!.entries
            assertEquals(2, entries.size)
            assertEquals("CineVerse Global", entries[0].displayName)
            assertEquals("https://cineverse.example.org", entries[0].baseUrl)
            assertEquals("https://animepulse.example.net", entries[1].baseUrl)

            val config = engine.manifestImporter.toProviderConfig(entries[0])
            assertNotNull(config)
            assertEquals("CineVerse Global", config!!.name)
            assertEquals("https://cineverse.example.org", config.baseUrl)
        } finally {
            server.shutdown()
        }
    }
}
