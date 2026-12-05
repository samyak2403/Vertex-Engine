package com.example.ui.screens

import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.ui.components.StudioEmptyState
import com.example.ui.components.StudioSectionHeader
import com.example.ui.components.StudioTagChip
import com.example.ui.components.StudioTopBar
import com.example.ui.components.StudioWarningBanner
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryError
import com.example.ui.theme.TelemetryVerified
import com.example.ui.theme.TelemetryWarning
import com.example.viewmodel.MediaDetailUiState
import com.vertex.providerengine.models.MediaStream
import okhttp3.OkHttpClient

@OptIn(UnstableApi::class)
@Composable
fun StreamInfoScreen(
    uiState: MediaDetailUiState,
    mediaTitle: String,
    okHttpClient: OkHttpClient,
    onNavigateBack: () -> Unit,
    onSelectStream: (MediaStream) -> Unit
) {
    val selected = uiState.selectedStream

    Scaffold(
        topBar = {
            StudioTopBar(
                title = stringResource(R.string.streams_title),
                subtitle = mediaTitle.ifBlank { null },
                onNavigateBack = onNavigateBack
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            when {
                uiState.isLoadingStreams -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 860.dp),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // Embedded Media3 ExoPlayer Viewport (for authorized, non-DRM public streams)
                        if (selected != null) {
                            item {
                                if (selected.drmInformation?.isProtected == true) {
                                    Surface(
                                        shape = MaterialTheme.shapes.large,
                                        color = MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(1.dp, TelemetryWarning)
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(20.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Lock,
                                                contentDescription = "DRM Protected",
                                                tint = TelemetryWarning,
                                                modifier = Modifier.size(32.dp)
                                            )
                                            Text(
                                                text = "DRM-Protected Stream Detected",
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Text(
                                                text = selected.drmInformation?.note
                                                    ?: "Vertex Engine inspects DRM metadata only and does not circumvent content protection.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                } else {
                                    EmbeddedMedia3Player(
                                        stream = selected,
                                        okHttpClient = okHttpClient
                                    )
                                }
                            }
                        }

                        if (uiState.streamsWarnings.isNotEmpty()) {
                            item {
                                StudioWarningBanner(message = uiState.streamsWarnings.joinToString("\n"))
                            }
                        }

                        uiState.streamsError?.let { err ->
                            item {
                                StudioWarningBanner(message = err, isError = true)
                            }
                        }

                        if (uiState.streams.isEmpty()) {
                            item {
                                StudioEmptyState(
                                    icon = Icons.Default.VideocamOff,
                                    title = "No Public Authorized Streams Found",
                                    body = "This page did not expose publicly accessible HLS (.m3u8), DASH (.mpd), or direct video media streams. Protected or tokenized streams require the website's official authorized client."
                                )
                            }
                        } else {
                            item {
                                StudioSectionHeader(
                                    title = "Discovered Streams",
                                    trailing = "${uiState.streams.size} AVAILABLE"
                                )
                            }

                            items(uiState.streams, key = { it.id }) { stream ->
                                StreamInspectorCard(
                                    stream = stream,
                                    isSelected = selected?.id == stream.id,
                                    onClick = { onSelectStream(stream) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun EmbeddedMedia3Player(
    stream: MediaStream,
    okHttpClient: OkHttpClient
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var playbackError by remember(stream.url) { mutableStateOf<String?>(null) }

    val exoPlayer = remember(stream.url, stream.headers) {
        val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient).apply {
            if (stream.headers.isNotEmpty()) {
                setDefaultRequestProperties(stream.headers)
            }
        }
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
    }

    LaunchedEffect(exoPlayer, stream.url) {
        playbackError = null
        val mediaItem = MediaItem.fromUri(stream.url)
        exoPlayer.setMediaItem(mediaItem)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = false
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playbackError = "Playback error (${error.errorCodeName}): ${error.message ?: "Stream could not be played."}"
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                exoPlayer.pause()
            }
        }
        exoPlayer.addListener(listener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = Color.Black,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(MaterialTheme.shapes.large)
                    .background(Color.Black)
                    .testTag("embedded_media3_player")
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = true
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) {
                            view.player = exoPlayer
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        playbackError?.let { err ->
            StudioWarningBanner(message = err, isError = true)
        }
    }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamInspectorCard(
    stream: MediaStream,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("stream_card_${stream.id}"),
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayCircle,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(text = stream.server, style = MaterialTheme.typography.titleSmall)
                }

                StudioTagChip(
                    text = if (isSelected) "LOADED" else "SELECT",
                    contentColor = if (isSelected) TelemetryVerified else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StudioTagChip(text = stream.format.name, contentColor = MaterialTheme.colorScheme.primary)
                stream.quality?.let { StudioTagChip(text = it) }
                if (stream.isLive) {
                    StudioTagChip(text = "LIVE", contentColor = TelemetryError)
                }
                if (stream.subtitles.isNotEmpty()) {
                    StudioTagChip(text = "${stream.subtitles.size} SUBTITLES")
                }
                if (stream.drmInformation?.isProtected == true) {
                    StudioTagChip(
                        text = "DRM: ${stream.drmInformation?.scheme ?: "PROTECTED"}",
                        contentColor = TelemetryWarning
                    )
                }
            }

            Text(
                text = stream.url,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                color = MaterialTheme.colorScheme.primary
            )

            if (stream.headers.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "PERMITTED HEADERS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    stream.headers.forEach { (k, v) ->
                        Text(
                            text = "$k: $v",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (stream.subtitles.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Subtitles,
                        contentDescription = "Subtitles",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stream.subtitles.joinToString(", ") { it.label ?: it.language ?: "Track" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
