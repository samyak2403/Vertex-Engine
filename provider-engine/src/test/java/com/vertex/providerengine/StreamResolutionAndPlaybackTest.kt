package com.vertex.providerengine

import com.vertex.providerengine.discovery.MetadataExtractor
import com.vertex.providerengine.discovery.StreamHealthProber
import com.vertex.providerengine.discovery.UniversalStreamResolver
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.network.HttpClientFactory
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.parser.DeepStreamExtractor
import com.vertex.providerengine.playback.HeaderStrategy
import com.vertex.providerengine.playback.MimeOverrideMode
import com.vertex.providerengine.playback.PlaybackErrorKind
import com.vertex.providerengine.playback.PlaybackRecoveryPlanner
import com.vertex.providerengine.playback.RecoveryDecision
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamResolutionAndPlaybackTest {

    private lateinit var server: MockWebServer
    private lateinit var requestManager: RequestManager
    private lateinit var policy: NetworkSecurityPolicy

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val client = HttpClientFactory.create(allowLoopbackForTesting = true)
        requestManager = RequestManager(httpClient = client, cache = null)
        policy = NetworkSecurityPolicy(allowHttp = true, allowLoopbackForTesting = true)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun extensionlessCdnStreamIsPromotedAndEnrichedFromHlsMasterPlaylist() = runBlocking {
        val masterPlaylist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",LANGUAGE="en",URI="/subs/en.vtt"
            #EXT-X-STREAM-INF:BANDWIDTH=2100000,RESOLUTION=1280x720,SUBTITLES="subs"
            /hls/720.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5400000,RESOLUTION=1920x1080,SUBTITLES="subs"
            /hls/1080.m3u8
        """.trimIndent()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/watch/movie-1" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody(
                            """
                            <html><head><title>Orbit Movie</title></head><body>
                            <script>
                              const playerConfig = { file: "/cdn/play/991?token=abc123" };
                            </script>
                            </body></html>
                            """.trimIndent()
                        )
                    "/cdn/play/991?token=abc123" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(masterPlaylist)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val config = ProviderConfig(
            id = "ext_test",
            name = "Extensionless CDN",
            baseUrl = baseUrl,
            normalizedDomain = "localhost",
            allowHttp = true,
            webViewMode = WebViewMode.DISABLED
        )
        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/watch/movie-1",
            config = config,
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        val streams = result.data.orEmpty()
        assertEquals(1, streams.size)
        val stream = streams.first()
        assertEquals(StreamFormat.HLS, stream.format)
        assertEquals(true, stream.isVerified)
        assertEquals("1080p", stream.quality)
        assertEquals(1080, stream.resolutionHeight)
        assertEquals(5400, stream.bitrateKbps)
        assertFalse(stream.isLive)
        assertEquals(1, stream.subtitles.size)
        assertEquals("en", stream.subtitles.first().language)
        assertTrue(stream.subtitles.first().url.endsWith("/subs/en.vtt"))
    }

    @Test
    fun preFlightProbeDemotesDead404AndHtmlMaskedStreamsAndRanksHealthyMp4First() = runBlocking {
        val mp4MagicBytes = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
        )

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/watch/mixed" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody(
                            """
                            <html><head><title>Mixed Mirrors</title></head><body>
                            <script>
                              var s1 = "/dead/stream.m3u8";
                              var s2 = "/fake/html-masked.m3u8";
                              var s3 = "/good/movie-720p.mp4";
                            </script>
                            </body></html>
                            """.trimIndent()
                        )
                    "/dead/stream.m3u8" -> MockResponse().setResponseCode(404)
                    "/fake/html-masked.m3u8" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("<!DOCTYPE html><html><body>Login Required</body></html>")
                    "/good/movie-720p.mp4" -> MockResponse()
                        .setResponseCode(206)
                        .addHeader("Content-Type", "video/mp4")
                        .setBody(Buffer().write(mp4MagicBytes))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val config = ProviderConfig(
            id = "mixed_test",
            name = "Mixed Mirrors",
            baseUrl = baseUrl,
            normalizedDomain = "localhost",
            allowHttp = true,
            webViewMode = WebViewMode.DISABLED
        )
        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/watch/mixed",
            config = config,
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        val streams = result.data.orEmpty()
        assertEquals(3, streams.size)
        // Healthy verified MP4 must beat dead 404 HLS and HTML-masked HLS
        val top = streams.first()
        assertTrue(top.url.endsWith("/good/movie-720p.mp4"))
        assertEquals(true, top.isVerified)
        assertEquals(StreamFormat.MP4, top.format)

        val failedStreams = streams.drop(1)
        assertTrue(failedStreams.all { it.isVerified == false })
    }

    @Test
    fun preFlightProbeAutoHealsStrictOrigin403AndSavesCleanHeaders() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/watch/strict" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "text/html")
                        .setBody("""<html><head><title>Strict CDN</title></head><body><video src="/cdn/strict.m3u8"></video></body></html>""")
                    "/cdn/strict.m3u8" -> {
                        if (request.getHeader("Origin") != null) {
                            MockResponse().setResponseCode(403)
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                                .setBody("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6.0,\nseg1.ts\n#EXT-X-ENDLIST")
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val baseUrl = server.url("/").toString().trimEnd('/')
        val config = ProviderConfig(
            id = "strict_test",
            name = "Strict CDN",
            baseUrl = baseUrl,
            normalizedDomain = "localhost",
            allowHttp = true,
            webViewMode = WebViewMode.DISABLED
        )
        val resolver = UniversalStreamResolver(requestManager, MetadataExtractor())
        val result = resolver.resolveStreams(
            contentUrl = "$baseUrl/watch/strict",
            config = config,
            policy = policy,
            baseHeaders = emptyMap()
        )

        assertTrue(result.success)
        val stream = result.data.orEmpty().first()
        assertEquals(true, stream.isVerified)
        assertFalse(stream.headers.keys.any { it.equals("Origin", ignoreCase = true) })
    }

    @Test
    fun streamHealthProberDetectsLiveHlsDrmAndBinaryMagicFormats() {
        val liveHls = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nchunk_101.ts\n"
        val liveInspection = StreamHealthProber.inspectSampleBytes(
            url = "https://cdn.example.com/live/feed",
            contentType = "application/octet-stream",
            bytes = liveHls.toByteArray()
        )
        assertEquals(StreamFormat.HLS, liveInspection.format)
        assertTrue(liveInspection.isLive)

        val widevineDash = """
            <MPD type="static">
              <Period>
                <AdaptationSet>
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation height="2160" bandwidth="12000000"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val dashInspection = StreamHealthProber.inspectSampleBytes(
            url = "https://cdn.example.com/dash/stream",
            contentType = null,
            bytes = widevineDash.toByteArray()
        )
        assertEquals(StreamFormat.DASH, dashInspection.format)
        assertEquals(2160, dashInspection.maxResolutionHeight)
        assertEquals(true, dashInspection.drmInformation?.isProtected)
        assertEquals("Widevine", dashInspection.drmInformation?.scheme)

        val webmBytes = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte())
        val webmInspection = StreamHealthProber.inspectSampleBytes(
            url = "https://cdn.example.com/raw/video",
            contentType = null,
            bytes = webmBytes
        )
        assertEquals(StreamFormat.WEBM, webmInspection.format)
    }

    @Test
    fun recoveryPlannerHeals403WithCookiesHeadersThenFailsOverPreservingPosition() {
        val primary = MediaStream(
            id = "s1",
            server = "Primary HLS",
            url = "https://cdn1.example.com/master.m3u8",
            format = StreamFormat.HLS,
            headers = mapOf(
                "Referer" to "https://site.example.com/watch/1",
                "Origin" to "https://site.example.com",
                "User-Agent" to "Mozilla/5.0 (Linux; Android 15)"
            )
        )
        val backup = MediaStream(
            id = "s2",
            server = "Backup MP4",
            url = "https://cdn2.example.com/video.mp4",
            format = StreamFormat.MP4,
            headers = mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 15)")
        )

        val planner = PlaybackRecoveryPlanner(listOf(primary, backup), primary)

        // Step 1: Cookie sync
        val d1 = planner.onPlaybackError(PlaybackErrorKind.HTTP_AUTH_OR_FORBIDDEN, httpStatus = 403, currentPositionMs = 45_000L)
        assertTrue(d1 is RecoveryDecision.RetryCurrentStream)
        assertTrue((d1 as RecoveryDecision.RetryCurrentStream).config.syncCookiesBeforeRetry)
        assertEquals(45_000L, d1.config.resumePositionMs)

        // Step 2: Strip Origin
        val d2 = planner.onPlaybackError(PlaybackErrorKind.HTTP_AUTH_OR_FORBIDDEN, httpStatus = 403, currentPositionMs = 45_000L)
        assertTrue(d2 is RecoveryDecision.RetryCurrentStream)
        assertEquals(HeaderStrategy.NO_ORIGIN, (d2 as RecoveryDecision.RetryCurrentStream).config.headerStrategy)
        assertFalse(d2.config.headers.containsKey("Origin"))

        // Step 3: Bare UA only
        val d3 = planner.onPlaybackError(PlaybackErrorKind.HTTP_AUTH_OR_FORBIDDEN, httpStatus = 403, currentPositionMs = 45_000L)
        assertTrue(d3 is RecoveryDecision.RetryCurrentStream)
        assertEquals(HeaderStrategy.BARE_UA_ONLY, (d3 as RecoveryDecision.RetryCurrentStream).config.headerStrategy)
        assertFalse(d3.config.headers.containsKey("Referer"))

        // Step 4: Alternate UA profile
        val d4 = planner.onPlaybackError(PlaybackErrorKind.HTTP_AUTH_OR_FORBIDDEN, httpStatus = 403, currentPositionMs = 45_000L)
        assertTrue(d4 is RecoveryDecision.RetryCurrentStream)
        assertEquals(HeaderStrategy.ALT_USER_AGENT, (d4 as RecoveryDecision.RetryCurrentStream).config.headerStrategy)

        // Step 5: Failover to backup stream preserving 45s position
        val d5 = planner.onPlaybackError(PlaybackErrorKind.HTTP_AUTH_OR_FORBIDDEN, httpStatus = 403, currentPositionMs = 45_000L)
        assertTrue(d5 is RecoveryDecision.FailoverToStream)
        val failover = d5 as RecoveryDecision.FailoverToStream
        assertEquals(backup.url, failover.nextStream.url)
        assertEquals(45_000L, failover.config.resumePositionMs)

        // Step 6: Backup returns 404 -> immediately exhausts cleanly without infinite loops
        val d6 = planner.onPlaybackError(PlaybackErrorKind.HTTP_NOT_FOUND, httpStatus = 404, currentPositionMs = 45_000L)
        assertTrue(d6 is RecoveryDecision.Exhausted)
        assertTrue((d6 as RecoveryDecision.Exhausted).trace.isNotEmpty())
    }

    @Test
    fun recoveryPlannerReprobesMimeAndTogglesChunklessPreparationOnParsingError() {
        val hlsStream = MediaStream(
            id = "hls1",
            server = "HLS Server",
            url = "https://cdn.example.com/stream/123",
            format = StreamFormat.HLS
        )
        val planner = PlaybackRecoveryPlanner(listOf(hlsStream), hlsStream)

        // First disables chunkless preparation
        val d1 = planner.onPlaybackError(PlaybackErrorKind.PARSING_OR_FORMAT, currentPositionMs = 12_000L)
        assertTrue(d1 is RecoveryDecision.RetryCurrentStream)
        assertFalse((d1 as RecoveryDecision.RetryCurrentStream).config.allowChunklessPreparation)

        // Next tries AUTO_DETECT
        val d2 = planner.onPlaybackError(PlaybackErrorKind.PARSING_OR_FORMAT, currentPositionMs = 12_000L)
        assertTrue(d2 is RecoveryDecision.RetryCurrentStream)
        assertEquals(MimeOverrideMode.AUTO_DETECT, (d2 as RecoveryDecision.RetryCurrentStream).config.mimeOverrideMode)

        // Next tries FORCE_DASH
        val d3 = planner.onPlaybackError(PlaybackErrorKind.PARSING_OR_FORMAT, currentPositionMs = 12_000L)
        assertTrue(d3 is RecoveryDecision.RetryCurrentStream)
        assertEquals(MimeOverrideMode.FORCE_DASH, (d3 as RecoveryDecision.RetryCurrentStream).config.mimeOverrideMode)
    }

    @Test
    fun recoveryPlannerImmediatelyFailsOverOn404AndRetriesTwiceOnTransientNetworkDrop() {
        val s1 = MediaStream(id = "1", server = "Mirror 1", url = "https://cdn.example.com/1.m3u8", format = StreamFormat.HLS)
        val s2 = MediaStream(id = "2", server = "Mirror 2", url = "https://cdn.example.com/2.m3u8", format = StreamFormat.HLS)

        // 404 fails over immediately on first error
        val p404 = PlaybackRecoveryPlanner(listOf(s1, s2), s1)
        val decision = p404.onPlaybackError(PlaybackErrorKind.HTTP_NOT_FOUND, httpStatus = 404, currentPositionMs = 30_000L)
        assertTrue(decision is RecoveryDecision.FailoverToStream)
        assertEquals(s2.url, (decision as RecoveryDecision.FailoverToStream).nextStream.url)

        // Transient network drop retries 2 times, then fails over on 3rd error
        val pNet = PlaybackRecoveryPlanner(listOf(s1, s2), s1)
        val n1 = pNet.onPlaybackError(PlaybackErrorKind.NETWORK_TRANSIENT, currentPositionMs = 60_000L)
        val n2 = pNet.onPlaybackError(PlaybackErrorKind.NETWORK_TRANSIENT, currentPositionMs = 60_000L)
        val n3 = pNet.onPlaybackError(PlaybackErrorKind.NETWORK_TRANSIENT, currentPositionMs = 60_000L)
        assertTrue(n1 is RecoveryDecision.RetryCurrentStream)
        assertTrue(n2 is RecoveryDecision.RetryCurrentStream)
        assertTrue(n3 is RecoveryDecision.FailoverToStream)
        assertEquals(60_000L, (n3 as RecoveryDecision.FailoverToStream).config.resumePositionMs)
    }

    @Test
    fun subtitleClassifierAndResolutionAwareRankingWorkCorrectly() {
        val sub = DeepStreamExtractor.classifySubtitleTrack("https://cdn.example.com/subs/movie_en.vtt")
        assertNotNull(sub)
        assertEquals("text/vtt", sub?.mimeType)
        assertEquals("en", sub?.language)

        val lowRes = MediaStream(id = "a", server = "480p", url = "https://a.com/480.m3u8", format = StreamFormat.HLS, quality = "480p", isVerified = true)
        val highRes = MediaStream(id = "b", server = "1080p", url = "https://a.com/1080.m3u8", format = StreamFormat.HLS, quality = "1080p", isVerified = true)
        val failed4k = MediaStream(id = "c", server = "4K Dead", url = "https://a.com/4k.m3u8", format = StreamFormat.HLS, quality = "2160p", isVerified = false)

        val ranked = DeepStreamExtractor.rankStreams(listOf(failed4k, lowRes, highRes))
        assertEquals(listOf("b", "a", "c"), ranked.map { it.id })
    }
}
