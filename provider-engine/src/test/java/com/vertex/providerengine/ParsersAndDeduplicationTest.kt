package com.vertex.providerengine

import com.vertex.providerengine.discovery.MetadataExtractor
import com.vertex.providerengine.models.ContentType
import com.vertex.providerengine.models.CustomSelectorRules
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.parser.HtmlParser
import com.vertex.providerengine.parser.HydrationStateExtractor
import com.vertex.providerengine.parser.JsonParser
import com.vertex.providerengine.parser.M3uPlaylistParser
import com.vertex.providerengine.parser.PaginationParser
import com.vertex.providerengine.parser.UniversalDomExtractor
import com.vertex.providerengine.provider.DynamicWebsiteProvider
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsersAndDeduplicationTest {

    @Test
    fun `parses structured json catalog with pagination and streams`() {
        val sampleJson = """
            {
              "page": 1,
              "totalPages": 3,
              "next": "/api/catalog?page=2",
              "items": [
                {
                  "id": "m1",
                  "title": "Orbital Horizon",
                  "description": "Deep space documentary.",
                  "url": "/watch/orbital-horizon",
                  "posterUrl": "/img/orbital.jpg",
                  "releaseYear": 2025,
                  "rating": "8.4",
                  "language": "English",
                  "contentType": "movie",
                  "genres": ["Documentary", "Sci-Fi"],
                  "hlsUrl": "https://cdn.example.com/streams/orbital/master.m3u8"
                }
              ]
            }
        """.trimIndent()

        val result = JsonParser.parsePayload(sampleJson, "https://media.example.com/api/catalog")
        assertTrue(result.validJson)
        assertEquals(1, result.posts.size)
        val post = result.posts.first()
        assertEquals("Orbital Horizon", post.title)
        assertEquals("https://media.example.com/watch/orbital-horizon", post.contentUrl)
        assertEquals("https://media.example.com/img/orbital.jpg", post.imageUrl)
        assertEquals(2025, post.releaseYear)
        assertEquals(ContentType.MOVIE, post.contentType)
        assertTrue(result.hasNextPage)
        assertEquals("https://media.example.com/api/catalog?page=2", result.nextPageUrl)
        assertEquals(1, result.streams.size)
        assertEquals(StreamFormat.HLS, result.streams.first().format)
    }

    @Test
    fun `handles invalid json gracefully without crashing`() {
        val result = JsonParser.parsePayload("{ not valid json", "https://example.com/api")
        assertFalse(result.validJson)
        assertNotNull(result.error)
        assertTrue(result.posts.isEmpty())
    }

    @Test
    fun `parses html open graph json-ld search forms feeds and pagination`() {
        val html = """
            <!doctype html>
            <html lang="en">
            <head>
              <title>StreamVault — Free Public Films</title>
              <meta property="og:site_name" content="StreamVault" />
              <meta property="og:title" content="StreamVault Public Catalog" />
              <meta property="og:description" content="Curated open-license cinema and series." />
              <meta property="og:image" content="/assets/hero.png" />
              <link rel="icon" href="/favicon.png" />
              <link rel="alternate" type="application/rss+xml" title="Latest Releases" href="/feed.xml" />
              <link rel="next" href="/catalog?page=2" />
              <script type="application/ld+json">
                {
                  "@context": "https://schema.org",
                  "@type": "WebSite",
                  "name": "StreamVault",
                  "potentialAction": {
                    "@type": "SearchAction",
                    "target": "https://streamvault.example.com/search?q={search_term_string}"
                  }
                }
              </script>
              <script type="application/ld+json">
                {
                  "@context": "https://schema.org",
                  "@type": "TVSeries",
                  "name": "Signal Zero",
                  "url": "https://streamvault.example.com/series/signal-zero",
                  "description": "A broadcast engineering thriller.",
                  "datePublished": "2024-09-10",
                  "genre": ["Thriller", "Drama"],
                  "director": {"@type": "Person", "name": "Elena Vance"},
                  "actor": [{"@type": "Person", "name": "Marcus Cole"}],
                  "duration": "PT48M",
                  "containsSeason": {
                    "@type": "TVSeason",
                    "seasonNumber": 1,
                    "episode": [
                      {
                        "@type": "TVEpisode",
                        "name": "Pilot Frequency",
                        "episodeNumber": 1,
                        "url": "/series/signal-zero/s1e1",
                        "duration": "PT46M"
                      }
                    ]
                  }
                }
              </script>
            </head>
            <body>
              <nav>
                <a href="/movies">Movies</a>
                <a href="/shows">Shows</a>
              </nav>
              <form action="/search" method="GET">
                <input type="search" name="q" />
              </form>
              <video>
                <source src="https://cdn.example.com/signal-zero/trailer.mp4" />
              </video>
            </body>
            </html>
        """.trimIndent()

        val bundle = HtmlParser.parse(html, "https://streamvault.example.com/")
        assertEquals("StreamVault", bundle.openGraph.siteName)
        assertEquals("https://streamvault.example.com/favicon.png", bundle.openGraph.logo)
        assertEquals(1, bundle.alternateFeeds.size)
        assertTrue(bundle.searchEndpoints.isNotEmpty())
        assertTrue(bundle.categoryCatalogs.any { it.title == "Movies" })
        assertTrue(bundle.extractedStreams.any { it.format == StreamFormat.MP4 })

        val pagination = PaginationParser.parseHtmlPagination(bundle.document, "https://streamvault.example.com/")
        assertTrue(pagination.supported)
        assertEquals("https://streamvault.example.com/catalog?page=2", pagination.nextPageUrl)

        val detail = MetadataExtractor().extractFromHtml(html, "https://streamvault.example.com/series/signal-zero")
        assertNotNull(detail)
        assertEquals("Signal Zero", detail!!.metadata.title)
        assertEquals("Elena Vance", detail.metadata.director)
        assertEquals(listOf("Marcus Cole"), detail.metadata.cast)
        assertEquals("48m", detail.metadata.duration)
        assertNull(detail.metadata.country) // Never fabricated when absent!
        assertEquals(1, detail.episodes.size)
        assertEquals("Pilot Frequency", detail.episodes.first().title)
    }

    @Test
    fun `deduplicates posts by normalized url and title-year`() {
        val posts = listOf(
            MediaPost(id = "1", title = "Night Shift", contentUrl = "https://example.com/movies/night-shift", releaseYear = 2024),
            MediaPost(id = "2", title = "Night Shift", contentUrl = "https://example.com/movies/night-shift/", releaseYear = 2024),
            MediaPost(id = "3", title = "night shift", contentUrl = "https://example.com/alt/night-shift", releaseYear = 2024),
            MediaPost(id = "4", title = "Solar Drift", contentUrl = "https://example.com/movies/solar-drift", releaseYear = 2025)
        )
        val deduped = DynamicWebsiteProvider.deduplicatePosts(posts)
        assertEquals(2, deduped.size)
        assertEquals("Night Shift", deduped[0].title)
        assertEquals("Solar Drift", deduped[1].title)
    }

    @Test
    fun `parses m3u channel playlist and hls master manifest`() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-logo="https://cdn.example.com/news.png" group-title="News",Global News 24
            https://live.example.com/news/index.m3u8
            #EXTINF:-1 tvg-logo="https://cdn.example.com/cinema.png" group-title="Movies",Open Cinema HD
            https://live.example.com/cinema/stream.m3u8
        """.trimIndent()

        val channelResult = M3uPlaylistParser.parse(m3u, "https://iptv.example.com/channels.m3u")
        assertFalse(channelResult.isMasterHlsManifest)
        assertEquals(2, channelResult.posts.size)
        assertEquals("Global News 24", channelResult.posts[0].title)
        assertEquals("https://cdn.example.com/news.png", channelResult.posts[0].imageUrl)
        assertEquals(ContentType.LIVE, channelResult.posts[0].contentType)
        assertTrue(channelResult.categories.any { it.title == "News" })
        assertTrue(channelResult.categories.any { it.title == "Movies" })
        assertEquals(2, channelResult.streams.size)

        val masterHls = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080
            1080p/chunklist.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            720p/chunklist.m3u8
        """.trimIndent()

        val masterResult = M3uPlaylistParser.parse(masterHls, "https://cdn.example.com/vod/master.m3u8")
        assertTrue(masterResult.isMasterHlsManifest)
        assertEquals(1, masterResult.posts.size)
        assertTrue(masterResult.streams.any { it.quality == "1920x1080" && it.url == "https://cdn.example.com/vod/1080p/chunklist.m3u8" })
    }

    @Test
    fun `extracts nextjs and redux hydration state from spa html`() {
        val html = """
            <!doctype html>
            <html>
            <body>
              <div id="__next"></div>
              <script id="__NEXT_DATA__" type="application/json">
                {
                  "props": {
                    "pageProps": {
                      "shows": [
                        {
                          "id": "nx-101",
                          "title": "Quantum Relay",
                          "slug": "/show/quantum-relay",
                          "poster": "/posters/quantum.webp",
                          "releaseYear": 2025,
                          "contentType": "series"
                        }
                      ]
                    }
                  }
                }
              </script>
              <script>
                window.__INITIAL_STATE__ = {"featured":[{"id":"rx-2","title":"Echoes of Mars","url":"/movie/echoes-of-mars"}]};
              </script>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, "https://spa.example.com/")
        val hydration = HydrationStateExtractor.extract(doc, "https://spa.example.com/")
        assertTrue(hydration.detectedStateKeys.any { it.contains("__NEXT_DATA__") })
        assertTrue(hydration.detectedStateKeys.any { it.contains("Redux") })
        assertTrue(hydration.posts.any { it.title == "Quantum Relay" && it.contentUrl == "https://spa.example.com/show/quantum-relay" })
        assertTrue(hydration.posts.any { it.title == "Echoes of Mars" && it.contentUrl == "https://spa.example.com/movie/echoes-of-mars" })
    }

    @Test
    fun `extracts repeating dom card clusters and custom css rules with lazy images`() {
        val html = """
            <!doctype html>
            <html>
            <body>
              <div class="media-grid">
                <div class="poster-box">
                  <a href="/watch/aurora-protocol" title="Aurora Protocol (2024)">
                    <img data-src="/thumbs/aurora.jpg" alt="Aurora Protocol" />
                    <span class="card-name">Aurora Protocol (2024)</span>
                  </a>
                </div>
                <div class="poster-box">
                  <a href="/watch/velvet-station" title="Velvet Station">
                    <img data-lazy-src="/thumbs/velvet.jpg" alt="Velvet Station" />
                    <span class="card-name">Velvet Station</span>
                  </a>
                </div>
                <div class="poster-box">
                  <a href="/watch/neon-harbor" title="Neon Harbor">
                    <img srcset="/thumbs/neon-1x.jpg 1x, /thumbs/neon-2x.jpg 2x" alt="Neon Harbor" />
                    <span class="card-name">Neon Harbor</span>
                  </a>
                </div>
              </div>
            </body>
            </html>
        """.trimIndent()

        val doc = Jsoup.parse(html, "https://grid.example.com/")
        val autoResult = UniversalDomExtractor.extract(doc, "https://grid.example.com/")
        assertNotNull(autoResult.detectedClusterSelector)
        assertEquals(3, autoResult.posts.size)
        assertEquals("https://grid.example.com/thumbs/aurora.jpg", autoResult.posts[0].imageUrl)
        assertEquals(2024, autoResult.posts[0].releaseYear)
        assertEquals("https://grid.example.com/thumbs/neon-1x.jpg", autoResult.posts[2].imageUrl)

        val customRules = CustomSelectorRules(
            itemContainerSelector = "div.poster-box",
            titleSelector = "span.card-name",
            linkSelector = "a",
            imageSelector = "img"
        )
        val customResult = UniversalDomExtractor.applyCustomCssRules(doc, "https://grid.example.com/", customRules)
        assertTrue(customResult.usedCustomSelectors)
        assertEquals(3, customResult.posts.size)
        assertEquals("Velvet Station", customResult.posts[1].title)
    }

    @Test
    fun `parses custom json dot path rules and wordpress rendered objects`() {
        val wpAndNestedJson = """
            {
              "data": {
                "catalog": {
                  "nodes": [
                    {
                      "id": 901,
                      "title": { "rendered": "Arctic Expedition" },
                      "excerpt": { "rendered": "<p>Polar research chronicle.</p>" },
                      "link": "https://wp.example.com/posts/arctic-expedition",
                      "jetpack_featured_media_url": "https://wp.example.com/wp-content/uploads/arctic.jpg"
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val rules = CustomSelectorRules(jsonItemsPath = "data.catalog.nodes")
        val parsed = JsonParser.parsePayload(wpAndNestedJson, "https://wp.example.com/wp-json/wp/v2/posts", rules)
        assertTrue(parsed.validJson)
        assertEquals(1, parsed.posts.size)
        assertEquals("Arctic Expedition", parsed.posts[0].title)
        assertEquals("Polar research chronicle.", parsed.posts[0].description)
        assertEquals("https://wp.example.com/wp-content/uploads/arctic.jpg", parsed.posts[0].imageUrl)
    }
}
