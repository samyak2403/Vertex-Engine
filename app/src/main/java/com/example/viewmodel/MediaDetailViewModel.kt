package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProviderRepository
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.parser.DeepStreamExtractor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class StreamViewportMode {
    NATIVE_PLAYER,
    LIVE_SNIFFER
}

data class MediaDetailUiState(
    val isLoadingMetadata: Boolean = false,
    val metadata: MediaMetadata? = null,
    val metadataError: String? = null,
    val isLoadingEpisodes: Boolean = false,
    val episodes: List<Episode> = emptyList(),
    val selectedSeasonNumber: Int? = null,
    val episodesError: String? = null,
    val episodesWarnings: List<String> = emptyList(),
    val isLoadingStreams: Boolean = false,
    val currentProviderId: String = "",
    val currentContentUrl: String = "",
    val allowHttp: Boolean = false,
    val userAgent: String = UserAgentProfile.ANDROID_CHROME.headerValue,
    val streams: List<MediaStream> = emptyList(),
    val selectedStream: MediaStream? = null,
    val viewportMode: StreamViewportMode = StreamViewportMode.NATIVE_PLAYER,
    val activeSnifferUrl: String = "",
    val liveCapturedCount: Int = 0,
    val lastCapturedStream: MediaStream? = null,
    val streamsError: String? = null,
    val streamsWarnings: List<String> = emptyList(),
    val extractionTrace: List<String> = emptyList()
)

class MediaDetailViewModel(
    private val repository: ProviderRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(MediaDetailUiState())
    val uiState: StateFlow<MediaDetailUiState> = _uiState.asStateFlow()

    fun loadMetadata(providerId: String, contentUrl: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingMetadata = true,
                    metadata = null,
                    metadataError = null
                )
            }
            val result = repository.getMetadata(providerId, contentUrl)
            if (result.success && result.data != null) {
                val meta = result.data!!
                _uiState.update {
                    it.copy(
                        isLoadingMetadata = false,
                        metadata = meta,
                        streams = meta.discoveredStreams,
                        selectedStream = meta.discoveredStreams.firstOrNull { s ->
                            DeepStreamExtractor.isPlayableDirectFormat(s.format)
                        } ?: meta.discoveredStreams.firstOrNull()
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingMetadata = false,
                        metadataError = result.error?.message ?: "Unable to load media metadata."
                    )
                }
            }
        }
    }

    fun loadEpisodes(providerId: String, seasonUrl: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingEpisodes = true,
                    episodes = emptyList(),
                    episodesError = null,
                    episodesWarnings = emptyList()
                )
            }
            val result = repository.getEpisodes(providerId, seasonUrl)
            if (result.success && result.data != null) {
                val list = result.data!!
                val firstSeason = list.mapNotNull { it.seasonNumber }.minOrNull()
                _uiState.update {
                    it.copy(
                        isLoadingEpisodes = false,
                        episodes = list,
                        selectedSeasonNumber = firstSeason,
                        episodesWarnings = result.warnings
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingEpisodes = false,
                        episodesError = result.error?.message ?: "Unable to load episodes."
                    )
                }
            }
        }
    }

    fun selectSeasonFilter(seasonNumber: Int?) {
        _uiState.update { it.copy(selectedSeasonNumber = seasonNumber) }
    }

    fun loadStreams(providerId: String, contentUrl: String) {
        viewModelScope.launch {
            val config = repository.getProviderConfig(providerId)
            val allowHttp = config?.allowHttp ?: contentUrl.startsWith("http://", ignoreCase = true)
            val userAgent = config?.userAgentProfile?.headerValue ?: UserAgentProfile.ANDROID_CHROME.headerValue

            _uiState.update {
                it.copy(
                    isLoadingStreams = true,
                    currentProviderId = providerId,
                    currentContentUrl = contentUrl,
                    allowHttp = allowHttp,
                    userAgent = userAgent,
                    streams = emptyList(),
                    selectedStream = null,
                    viewportMode = StreamViewportMode.NATIVE_PLAYER,
                    activeSnifferUrl = contentUrl,
                    liveCapturedCount = 0,
                    lastCapturedStream = null,
                    streamsError = null,
                    streamsWarnings = emptyList(),
                    extractionTrace = emptyList()
                )
            }

            val result = repository.getStreams(providerId, contentUrl)
            if (result.success && result.data != null) {
                val list = result.data!!
                val playable = list.filter { DeepStreamExtractor.isPlayableDirectFormat(it.format) }
                val embeds = list.filter { it.format == StreamFormat.EMBED }
                val bestPlayable = playable.firstOrNull { it.drmInformation?.isProtected != true } ?: playable.firstOrNull()
                val firstEmbed = embeds.firstOrNull()

                val traceLines = result.warnings.filter { it.startsWith("Stage ") }
                val userWarnings = result.warnings.filterNot { it.startsWith("Stage ") }

                val initialMode = if (bestPlayable != null) {
                    StreamViewportMode.NATIVE_PLAYER
                } else if (firstEmbed != null) {
                    // Auto-open discovered iframe player inside Live Sniffer so playback + capture start immediately
                    StreamViewportMode.LIVE_SNIFFER
                } else {
                    StreamViewportMode.NATIVE_PLAYER
                }

                _uiState.update {
                    it.copy(
                        isLoadingStreams = false,
                        streams = list,
                        selectedStream = bestPlayable ?: firstEmbed,
                        viewportMode = initialMode,
                        activeSnifferUrl = firstEmbed?.url ?: contentUrl,
                        streamsWarnings = userWarnings,
                        extractionTrace = traceLines
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingStreams = false,
                        streamsError = result.error?.message ?: "Unable to inspect media streams."
                    )
                }
            }
        }
    }

    fun retryDeepStreamScan() {
        val state = _uiState.value
        if (state.currentProviderId.isNotBlank() && state.currentContentUrl.isNotBlank()) {
            loadStreams(state.currentProviderId, state.currentContentUrl)
        }
    }

    fun setViewportMode(mode: StreamViewportMode) {
        _uiState.update { state ->
            val snifferUrl = state.activeSnifferUrl.ifBlank { state.currentContentUrl }
            state.copy(
                viewportMode = mode,
                activeSnifferUrl = snifferUrl
            )
        }
    }

    fun selectSnifferUrl(url: String) {
        _uiState.update {
            it.copy(
                activeSnifferUrl = url,
                viewportMode = StreamViewportMode.LIVE_SNIFFER
            )
        }
    }

    fun onLiveStreamCaptured(stream: MediaStream) {
        _uiState.update { state ->
            val alreadyExists = state.streams.any { it.url == stream.url }
            val merged = if (alreadyExists) {
                state.streams
            } else {
                DeepStreamExtractor.rankStreams(listOf(stream) + state.streams)
            }
            val nextCount = if (alreadyExists) state.liveCapturedCount else state.liveCapturedCount + 1
            val nextSelected = if (state.selectedStream == null || state.selectedStream.format == StreamFormat.EMBED) {
                stream
            } else {
                state.selectedStream
            }
            state.copy(
                streams = merged,
                selectedStream = nextSelected,
                liveCapturedCount = nextCount,
                lastCapturedStream = stream,
                streamsWarnings = emptyList()
            )
        }
    }

    fun playCapturedInMedia3(stream: MediaStream) {
        _uiState.update {
            it.copy(
                selectedStream = stream,
                viewportMode = StreamViewportMode.NATIVE_PLAYER
            )
        }
    }

    fun selectStream(stream: MediaStream) {
        if (stream.format == StreamFormat.EMBED) {
            _uiState.update {
                it.copy(
                    selectedStream = stream,
                    activeSnifferUrl = stream.url,
                    viewportMode = StreamViewportMode.LIVE_SNIFFER
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    selectedStream = stream,
                    viewportMode = StreamViewportMode.NATIVE_PLAYER
                )
            }
        }
    }
}
