package com.vertex.providerengine.discovery

import com.vertex.providerengine.models.DrmInformation
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.SubtitleTrack
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.parser.DeepStreamExtractor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale

/**
 * Fast, bounded, SSRF-validated pre-flight stream verifier & manifest enricher.
 *
 * Responsibilities:
 * 1. Verifies top candidate streams with bounded Range/GET byte probes.
 * 2. Detects true media formats for extensionless CDN URLs via HTTP Content-Type & magic bytes.
 * 3. Rejects HTML error/login pages masquerading as streams.
 * 4. Parses HLS master playlists (#EXT-X-STREAM-INF, #EXT-X-MEDIA, #EXT-X-KEY, #EXT-X-ENDLIST)
 *    and DASH MPDs (<Representation>, <ContentProtection>, type="dynamic") for real resolution,
 *    bitrate, live status, DRM scheme, and external subtitle tracks.
 * 5. Preserves discovered streams as unverified (isVerified = null) when a host is unreachable
 *    in offline/sandbox tests, while demoting confirmed HTTP 404/410/HTML failures.
 */
class StreamHealthProber(
    private val requestManager: RequestManager
) {

    data class ManifestInspection(
        val format: StreamFormat,
        val isHtmlErrorPage: Boolean = false,
        val maxResolutionHeight: Int? = null,
        val maxBitrateKbps: Int? = null,
        val isLive: Boolean = false,
        val drmInformation: DrmInformation? = null,
        val subtitles: List<SubtitleTrack> = emptyList()
    )

    suspend fun probeAndEnrichStreams(
        streams: List<MediaStream>,
        extensionlessCandidates: List<String>,
        sourcePageUrl: String,
        userAgent: String,
        policy: NetworkSecurityPolicy
    ): Pair<List<MediaStream>, List<String>> = coroutineScope {
        val traceNotes = mutableListOf<String>()
        val probeSemaphore = Semaphore(MAX_CONCURRENT_PROBES)

        // 1. Probe extensionless CDN candidates first to promote genuine HLS/DASH/MP4 endpoints
        val promotedExtensionless = extensionlessCandidates
            .distinct()
            .take(MAX_EXTENSIONLESS_PROBES)
            .map { candidateUrl ->
                async {
                    probeSemaphore.withPermit {
                        probeExtensionlessCandidate(
                            candidateUrl = candidateUrl,
                            sourcePageUrl = sourcePageUrl,
                            userAgent = userAgent,
                            policy = policy
                        )
                    }
                }
            }
            .awaitAll()
            .filterNotNull()

        if (promotedExtensionless.isNotEmpty()) {
            traceNotes.add("Stage 5 (Pre-Flight Probe): promoted ${promotedExtensionless.size} extensionless stream URL(s).")
        }

        val combined = (streams + promotedExtensionless).distinctBy { it.url }
        val toProbe = combined.take(MAX_STREAM_PROBES)
        val remainder = combined.drop(MAX_STREAM_PROBES)

        val probed = toProbe.map { stream ->
            async {
                probeSemaphore.withPermit {
                    if (stream.isVerified != null) {
                        stream
                    } else {
                        probeExistingStream(stream, policy)
                    }
                }
            }
        }.awaitAll()

        val verifiedCount = probed.count { it.isVerified == true }
        val failedCount = probed.count { it.isVerified == false }
        if (toProbe.isNotEmpty()) {
            traceNotes.add(
                "Stage 5 (Stream Health Probe): checked ${toProbe.size} stream(s) — $verifiedCount verified, $failedCount failed/rejected."
            )
        }

        (probed + remainder) to traceNotes
    }

    private suspend fun probeExtensionlessCandidate(
        candidateUrl: String,
        sourcePageUrl: String,
        userAgent: String,
        policy: NetworkSecurityPolicy
    ): MediaStream? {
        val headers = DeepStreamExtractor.buildPlaybackHeaders(sourcePageUrl, userAgent)
        val probe = requestManager.probeStreamHead(
            url = candidateUrl,
            policy = policy,
            customHeaders = headers
        )
        if (!probe.reachedServer || probe.statusCode !in 200..299) return null

        val inspected = inspectSampleBytes(
            url = probe.finalUrl,
            contentType = probe.contentType,
            bytes = probe.sampleBytes,
            fallbackFormat = StreamFormat.UNKNOWN,
            contentDisposition = probe.contentDisposition
        )
        if (inspected.isHtmlErrorPage || !DeepStreamExtractor.isPlayableDirectFormat(inspected.format)) {
            return null
        }

        val quality = inspected.maxResolutionHeight?.let { "${it}p" }
            ?: DeepStreamExtractor.inferQualityFromUrl(probe.finalUrl)
            ?: extractFilenameFromDisposition(probe.contentDisposition)?.let { DeepStreamExtractor.inferQualityFromUrl(it) }

        return MediaStream(
            id = "probed_ext_${probe.finalUrl.hashCode()}",
            server = "Verified ${inspected.format.name} CDN",
            url = probe.finalUrl,
            quality = quality,
            format = inspected.format,
            headers = probe.effectiveHeaders.ifEmpty { headers },
            subtitles = inspected.subtitles,
            isLive = inspected.isLive,
            drmInformation = inspected.drmInformation,
            sourceOrigin = "DIRECT",
            isVerified = true,
            verifiedHttpStatus = probe.statusCode,
            resolutionHeight = inspected.maxResolutionHeight,
            bitrateKbps = inspected.maxBitrateKbps,
            probeNote = "Verified extensionless ${inspected.format.name} (HTTP ${probe.statusCode})"
        )
    }

    private suspend fun probeExistingStream(
        stream: MediaStream,
        policy: NetworkSecurityPolicy
    ): MediaStream {
        val probe = requestManager.probeStreamHead(
            url = stream.url,
            policy = policy,
            customHeaders = stream.headers
        )

        // Network/DNS timeout or offline test host: preserve stream without penalizing it
        if (!probe.reachedServer || probe.statusCode == null) {
            return stream
        }

        if (probe.statusCode !in 200..299) {
            return stream.copy(
                isVerified = false,
                verifiedHttpStatus = probe.statusCode,
                probeNote = when (probe.statusCode) {
                    401, 403 -> "HTTP ${probe.statusCode} — header/token required"
                    404, 410 -> "HTTP ${probe.statusCode} — endpoint unavailable"
                    else -> "HTTP ${probe.statusCode}"
                }
            )
        }

        val inspected = inspectSampleBytes(
            url = probe.finalUrl,
            contentType = probe.contentType,
            bytes = probe.sampleBytes,
            fallbackFormat = stream.format,
            contentDisposition = probe.contentDisposition
        )

        if (inspected.isHtmlErrorPage) {
            return stream.copy(
                isVerified = false,
                verifiedHttpStatus = probe.statusCode,
                probeNote = "Server returned HTML page instead of media"
            )
        }

        val resolvedFormat = if (DeepStreamExtractor.isPlayableDirectFormat(inspected.format)) {
            inspected.format
        } else {
            stream.format
        }
        val mergedSubtitles = (stream.subtitles + inspected.subtitles).distinctBy { it.url }
        val resolvedHeight = inspected.maxResolutionHeight
            ?: stream.resolutionHeight
            ?: DeepStreamExtractor.parseResolutionHeight(stream.quality)
        val resolvedQuality = inspected.maxResolutionHeight?.let { "${it}p" } ?: stream.quality
        val mergedHeaders = if (probe.effectiveHeaders.isNotEmpty()) probe.effectiveHeaders else stream.headers
        val mergedDrm = inspected.drmInformation ?: stream.drmInformation

        return stream.copy(
            url = probe.finalUrl.ifBlank { stream.url },
            format = resolvedFormat,
            quality = resolvedQuality,
            headers = mergedHeaders,
            subtitles = mergedSubtitles,
            isLive = stream.isLive || inspected.isLive,
            drmInformation = mergedDrm,
            isVerified = true,
            verifiedHttpStatus = probe.statusCode,
            resolutionHeight = resolvedHeight,
            bitrateKbps = inspected.maxBitrateKbps ?: stream.bitrateKbps,
            probeNote = buildString {
                append("Verified HTTP ${probe.statusCode}")
                resolvedHeight?.let { append(" • ${it}p") }
                inspected.maxBitrateKbps?.let { kbps ->
                    if (kbps >= 1000) {
                        append(" • ${"%.1f".format(Locale.US, kbps / 1000.0)} Mbps")
                    } else {
                        append(" • $kbps kbps")
                    }
                }
            }
        )
    }

    /**
     * Probes a URL whose regular HTML fetch failed with UNSUPPORTED_CONTENT_TYPE or PAYLOAD_TOO_LARGE
     * (commonly a direct 302 redirect to a large MKV/MP4/WebM file or CDN video attachment).
     * Returns a verified direct [MediaStream] if real playable video/audio/manifest bytes are confirmed.
     */
    suspend fun probeDirectBinaryStream(
        candidateUrl: String,
        serverLabel: String,
        sourcePageUrl: String,
        userAgent: String,
        policy: NetworkSecurityPolicy,
        existingHeaders: Map<String, String> = emptyMap(),
        originTag: String = "DIRECT"
    ): MediaStream? {
        val headers = DeepStreamExtractor.buildPlaybackHeaders(sourcePageUrl, userAgent, existingHeaders)
        val probe = requestManager.probeStreamHead(
            url = candidateUrl,
            policy = policy,
            customHeaders = headers
        )
        if (!probe.reachedServer || probe.statusCode !in 200..299) return null

        val inspected = inspectSampleBytes(
            url = probe.finalUrl,
            contentType = probe.contentType,
            bytes = probe.sampleBytes,
            fallbackFormat = StreamFormat.UNKNOWN,
            contentDisposition = probe.contentDisposition
        )
        if (inspected.isHtmlErrorPage || !DeepStreamExtractor.isPlayableDirectFormat(inspected.format)) {
            return null
        }

        val dispositionFile = extractFilenameFromDisposition(probe.contentDisposition)
        val quality = inspected.maxResolutionHeight?.let { "${it}p" }
            ?: DeepStreamExtractor.inferQualityFromUrl(probe.finalUrl)
            ?: dispositionFile?.let { DeepStreamExtractor.inferQualityFromUrl(it) }
            ?: DeepStreamExtractor.inferQualityFromUrl(serverLabel)
        val resolvedHeight = inspected.maxResolutionHeight ?: DeepStreamExtractor.parseResolutionHeight(quality)

        return MediaStream(
            id = "bin_stream_${probe.finalUrl.hashCode()}",
            server = serverLabel.ifBlank { "Direct ${inspected.format.name} Stream" },
            url = probe.finalUrl,
            quality = quality,
            format = inspected.format,
            headers = probe.effectiveHeaders.ifEmpty { headers },
            subtitles = inspected.subtitles,
            isLive = inspected.isLive,
            drmInformation = inspected.drmInformation,
            sourceOrigin = originTag,
            isVerified = true,
            verifiedHttpStatus = probe.statusCode,
            resolutionHeight = resolvedHeight,
            bitrateKbps = inspected.maxBitrateKbps,
            probeNote = buildString {
                append("Verified Direct ${inspected.format.name} (HTTP ${probe.statusCode})")
                dispositionFile?.takeIf { it.isNotBlank() }?.let { append(" • ${it.take(32)}") }
            }
        )
    }

    companion object {
        private const val MAX_CONCURRENT_PROBES = 3
        private const val MAX_STREAM_PROBES = 6
        private const val MAX_EXTENSIONLESS_PROBES = 4

        private val DISPOSITION_FILENAME_STAR_REGEX = Regex("""filename\*\s*=\s*(?:UTF-8''|utf-8'')?([^;\s]+)""", RegexOption.IGNORE_CASE)
        private val DISPOSITION_FILENAME_REGEX = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)

        fun extractFilenameFromDisposition(contentDisposition: String?): String? {
            if (contentDisposition.isNullOrBlank()) return null
            val star = DISPOSITION_FILENAME_STAR_REGEX.find(contentDisposition)?.groupValues?.getOrNull(1)?.trim()
            if (!star.isNullOrBlank()) {
                return try {
                    java.net.URLDecoder.decode(star, "UTF-8")
                } catch (_: Exception) {
                    star
                }
            }
            return DISPOSITION_FILENAME_REGEX.find(contentDisposition)?.groupValues?.getOrNull(1)?.trim()
        }

        private val HLS_RESOLUTION_REGEX = Regex("""RESOLUTION\s*=\s*(\d{2,5})x(\d{2,5})""", RegexOption.IGNORE_CASE)
        private val HLS_BANDWIDTH_REGEX = Regex("""(?:AVERAGE-)?BANDWIDTH\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)
        private val HLS_SUBTITLE_URI_REGEX = Regex("""URI\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
        private val HLS_ATTR_NAME_REGEX = Regex("""NAME\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
        private val HLS_ATTR_LANG_REGEX = Regex("""LANGUAGE\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
        private val DASH_HEIGHT_REGEX = Regex("""height\s*=\s*["'](\d{2,5})["']""", RegexOption.IGNORE_CASE)
        private val DASH_BANDWIDTH_REGEX = Regex("""bandwidth\s*=\s*["'](\d+)["']""", RegexOption.IGNORE_CASE)

        fun inspectSampleBytes(
            url: String,
            contentType: String?,
            bytes: ByteArray,
            fallbackFormat: StreamFormat = StreamFormat.UNKNOWN,
            contentDisposition: String? = null
        ): ManifestInspection {
            val mimeLower = contentType?.lowercase(Locale.ROOT).orEmpty()
            val textSample = if (bytes.isNotEmpty()) {
                String(bytes, 0, minOf(bytes.size, 16_384), Charsets.UTF_8)
            } else {
                ""
            }
            val trimmedStart = textSample.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            val lowerHead = trimmedStart.take(512).lowercase(Locale.ROOT)

            // 1. Reject HTML error/login/Cloudflare interstitials masquerading as streams
            val looksLikeHtml = lowerHead.startsWith("<!doctype html") ||
                lowerHead.startsWith("<html") ||
                lowerHead.startsWith("<head") ||
                (mimeLower.contains("text/html") && !trimmedStart.startsWith("#EXTM3U") && !lowerHead.contains("<mpd"))
            if (looksLikeHtml) {
                return ManifestInspection(format = StreamFormat.UNKNOWN, isHtmlErrorPage = true)
            }

            // 2. HLS Master or Media Playlist (#EXTM3U)
            if (trimmedStart.startsWith("#EXTM3U")) {
                return parseHlsPlaylist(url, textSample)
            }

            // 3. DASH MPD XML (<MPD)
            if (lowerHead.contains("<mpd")) {
                return parseDashManifest(textSample)
            }

            // 4. Binary media container magic bytes (MP4/MOV, WebM/MKV, Audio)
            val magicFormat = detectBinaryMagicFormat(bytes)
            if (magicFormat != StreamFormat.UNKNOWN) {
                return ManifestInspection(format = magicFormat)
            }

            // 5. HTTP Content-Type MIME fallback
            val mimeFormat = DeepStreamExtractor.classifyStreamFormat(url, contentType)
            if (DeepStreamExtractor.isPlayableDirectFormat(mimeFormat)) {
                return ManifestInspection(format = mimeFormat)
            }

            // 6. Content-Disposition attachment filename fallback (e.g. filename="Movie.1080p.mkv" served as octet-stream)
            val dispositionFilename = extractFilenameFromDisposition(contentDisposition)
            if (!dispositionFilename.isNullOrBlank()) {
                val dispositionFormat = DeepStreamExtractor.classifyStreamFormat(dispositionFilename)
                if (DeepStreamExtractor.isPlayableDirectFormat(dispositionFormat)) {
                    return ManifestInspection(format = dispositionFormat)
                }
            }

            return ManifestInspection(format = fallbackFormat)
        }

        private fun detectBinaryMagicFormat(bytes: ByteArray): StreamFormat {
            if (bytes.size >= 8) {
                val boxType = String(bytes, 4, 4, Charsets.ISO_8859_1)
                if (boxType == "ftyp" || boxType == "moov" || boxType == "mdat" || boxType == "free" || boxType == "wide") {
                    return StreamFormat.MP4
                }
            }
            if (bytes.size >= 4) {
                // EBML header (WebM / Matroska)
                if (bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
                    bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
                ) {
                    return StreamFormat.WEBM
                }
                val prefix4 = String(bytes, 0, 4, Charsets.ISO_8859_1)
                if (prefix4.startsWith("ID3") || prefix4 == "OggS" || prefix4 == "fLaC" || prefix4 == "RIFF") {
                    return StreamFormat.AUDIO
                }
                // Raw MP3 frame sync (0xFF 0xFB / 0xFF 0xF3 / 0xFF 0xF2)
                if (bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xE0) == 0xE0) {
                    return StreamFormat.AUDIO
                }
            }
            return StreamFormat.UNKNOWN
        }

        private fun parseHlsPlaylist(baseUrl: String, manifest: String): ManifestInspection {
            var maxHeight: Int? = null
            var maxBandwidthBps: Long? = null
            val subtitles = mutableListOf<SubtitleTrack>()
            var hasEndList = false
            var isVodType = false
            var hasMediaSegments = false
            var isMaster = false
            var drmInfo: DrmInformation? = null

            manifest.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                when {
                    line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true) -> {
                        isMaster = true
                        HLS_RESOLUTION_REGEX.find(line)?.groupValues?.getOrNull(2)?.toIntOrNull()?.let { h ->
                            if (maxHeight == null || h > maxHeight!!) maxHeight = h
                        }
                        HLS_BANDWIDTH_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { bw ->
                            if (maxBandwidthBps == null || bw > maxBandwidthBps!!) maxBandwidthBps = bw
                        }
                    }
                    line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) &&
                        line.contains("TYPE=SUBTITLES", ignoreCase = true) -> {
                        val rawUri = HLS_SUBTITLE_URI_REGEX.find(line)?.groupValues?.getOrNull(1)
                        val resolved = rawUri?.let { DomainNormalizer.resolveRelativeUrl(baseUrl, it) }
                        if (!resolved.isNullOrBlank()) {
                            val name = HLS_ATTR_NAME_REGEX.find(line)?.groupValues?.getOrNull(1)
                            val lang = HLS_ATTR_LANG_REGEX.find(line)?.groupValues?.getOrNull(1)
                            subtitles.add(
                                SubtitleTrack(
                                    url = resolved,
                                    language = lang,
                                    label = name ?: lang ?: "HLS Subtitle",
                                    mimeType = if (resolved.contains(".srt", ignoreCase = true)) {
                                        "application/x-subrip"
                                    } else {
                                        "text/vtt"
                                    }
                                )
                            )
                        }
                    }
                    line.startsWith("#EXT-X-KEY:", ignoreCase = true) ||
                        line.startsWith("#EXT-X-SESSION-KEY:", ignoreCase = true) -> {
                        val lower = line.lowercase(Locale.ROOT)
                        val scheme = when {
                            lower.contains("edef8ba9") || lower.contains("widevine") -> "Widevine"
                            lower.contains("9a04f079") || lower.contains("playready") -> "PlayReady"
                            lower.contains("com.apple.streamingkeydelivery") || lower.contains("fairplay") -> "FairPlay"
                            else -> null
                        }
                        if (scheme != null) {
                            drmInfo = DrmInformation(
                                isProtected = true,
                                scheme = scheme,
                                note = "Detected $scheme DRM in HLS playlist."
                            )
                        }
                    }
                    line.startsWith("#EXT-X-ENDLIST", ignoreCase = true) -> hasEndList = true
                    line.contains("#EXT-X-PLAYLIST-TYPE:VOD", ignoreCase = true) -> isVodType = true
                    line.startsWith("#EXTINF:", ignoreCase = true) -> hasMediaSegments = true
                }
            }

            val isLive = !isMaster && hasMediaSegments && !hasEndList && !isVodType
            return ManifestInspection(
                format = StreamFormat.HLS,
                maxResolutionHeight = maxHeight,
                maxBitrateKbps = maxBandwidthBps?.div(1000L)?.toInt(),
                isLive = isLive,
                drmInformation = drmInfo,
                subtitles = subtitles.distinctBy { it.url }
            )
        }

        private fun parseDashManifest(mpd: String): ManifestInspection {
            val lower = mpd.lowercase(Locale.ROOT)
            val isLive = lower.contains("type=\"dynamic\"") || lower.contains("type='dynamic'")
            var maxHeight: Int? = null
            var maxBandwidthBps: Long? = null

            DASH_HEIGHT_REGEX.findAll(mpd).forEach { match ->
                match.groupValues.getOrNull(1)?.toIntOrNull()?.let { h ->
                    if (maxHeight == null || h > maxHeight!!) maxHeight = h
                }
            }
            DASH_BANDWIDTH_REGEX.findAll(mpd).forEach { match ->
                match.groupValues.getOrNull(1)?.toLongOrNull()?.let { bw ->
                    if (maxBandwidthBps == null || bw > maxBandwidthBps!!) maxBandwidthBps = bw
                }
            }

            val drmInfo = when {
                lower.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed") || lower.contains("widevine") -> {
                    DrmInformation(isProtected = true, scheme = "Widevine", note = "Detected Widevine DRM in DASH MPD.")
                }
                lower.contains("9a04f079-9840-4286-ab92-e65be0885f95") || lower.contains("playready") -> {
                    DrmInformation(isProtected = true, scheme = "PlayReady", note = "Detected PlayReady DRM in DASH MPD.")
                }
                else -> null
            }

            return ManifestInspection(
                format = StreamFormat.DASH,
                maxResolutionHeight = maxHeight,
                maxBitrateKbps = maxBandwidthBps?.div(1000L)?.toInt(),
                isLive = isLive,
                drmInformation = drmInfo
            )
        }
    }
}
