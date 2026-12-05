package com.example.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ProviderRepository
import com.vertex.providerengine.models.Episode
import com.vertex.providerengine.models.MediaMetadata
import com.vertex.providerengine.models.MediaStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    val streams: List<MediaStream> = emptyList(),
    val selectedStream: MediaStream? = null,
    val streamsError: String? = null,
    val streamsWarnings: List<String> = emptyList()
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
                        selectedStream = meta.discoveredStreams.firstOrNull()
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
            _uiState.update {
                it.copy(
                    isLoadingStreams = true,
                    streams = emptyList(),
                    selectedStream = null,
                    streamsError = null,
                    streamsWarnings = emptyList()
                )
            }
            val result = repository.getStreams(providerId, contentUrl)
            if (result.success && result.data != null) {
                val list = result.data!!
                _uiState.update {
                    it.copy(
                        isLoadingStreams = false,
                        streams = list,
                        selectedStream = list.firstOrNull { s -> s.drmInformation?.isProtected != true } ?: list.firstOrNull(),
                        streamsWarnings = result.warnings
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

    fun selectStream(stream: MediaStream) {
        _uiState.update { it.copy(selectedStream = stream) }
    }
}
