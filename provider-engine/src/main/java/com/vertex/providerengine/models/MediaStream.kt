package com.vertex.providerengine.models

import kotlinx.serialization.Serializable

@Serializable
enum class StreamFormat {
    HLS,
    DASH,
    MP4,
    WEBM,
    AUDIO,
    EMBED,
    UNKNOWN
}

@Serializable
data class SubtitleTrack(
    val url: String,
    val language: String? = null,
    val label: String? = null,
    val mimeType: String? = null
)

@Serializable
data class DrmInformation(
    val isProtected: Boolean = false,
    val scheme: String? = null,
    val note: String? = null
)

@Serializable
data class MediaStream(
    val id: String,
    val server: String,
    val url: String,
    val quality: String? = null,
    val format: StreamFormat = StreamFormat.UNKNOWN,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val isLive: Boolean = false,
    val drmInformation: DrmInformation? = null,
    val sourceOrigin: String? = null,
    val isVerified: Boolean? = null,
    val verifiedHttpStatus: Int? = null,
    val resolutionHeight: Int? = null,
    val bitrateKbps: Int? = null,
    val probeNote: String? = null
)
