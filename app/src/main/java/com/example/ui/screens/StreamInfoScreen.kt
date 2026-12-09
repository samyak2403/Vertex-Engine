package com.example.ui.screens

import android.net.Uri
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.ui.components.EndpointFallbackCard
import com.example.ui.components.LiveWebViewStreamSniffer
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
import com.example.viewmodel.StreamViewportMode
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.parser.DeepStreamExtractor
import okhttp3.OkHttpClient

@OptIn(UnstableApi::class)
@Composable
fun StreamInfoScreen(
    uiState: MediaDetailUiState,
    mediaTitle: String,
    okHttpClient: OkHttpClient,
    onNavigateBack: () -> Unit,
    onSelectStream: (MediaStream) -> Unit,
    onSetViewportMode: (StreamViewportMode) -> Unit,
    onSelectSnifferUrl: (String) -> Unit,
    onLiveStreamCaptured: (MediaStream) -> Unit,
    onPlayCapturedInMedia3: (MediaStream) -> Unit,
    onRetryDeepScan: () -> Unit,
    onSyncCookies: (String, String?) -> Unit = { _, _ -> },
    onSearchTitle: (String) -> Unit = {}
) {
    val selected = uiState.selectedStream
    val embedOptions = remember(uiState.streams) {
        uiState.streams.filter { it.format == StreamFormat.EMBED }
    }
    val playableStreams = remember(uiState.streams) {
        uiState.streams.filter { DeepStreamExtractor.isPlayableDirectFormat(it.format) }
    }
    val clipboard = LocalClipboardManager.current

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
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Running 5-Stage Deep Stream & Iframe Resolver…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 860.dp),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // Viewport Mode Switcher: Native Media3 Player <-> Interactive Live WebView Sniffer
                        if (uiState.currentContentUrl.isNotBlank()) {
                            item {
                                SingleChoiceSegmentedButtonRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("stream_viewport_mode_switcher")
                                ) {
                                    SegmentedButton(
                                        selected = uiState.viewportMode == StreamViewportMode.NATIVE_PLAYER,
                                        onClick = { onSetViewportMode(StreamViewportMode.NATIVE_PLAYER) },
                                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                                        modifier = Modifier.testTag("mode_native_player_tab")
                                    ) {
                                        Text(
                                            text = "${stringResource(R.string.stream_mode_native)} (${playableStreams.size})"
                                        )
                                    }
                                    SegmentedButton(
                                        selected = uiState.viewportMode == StreamViewportMode.LIVE_SNIFFER,
                                        onClick = { onSetViewportMode(StreamViewportMode.LIVE_SNIFFER) },
                                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                                        modifier = Modifier.testTag("mode_live_sniffer_tab")
                                    ) {
                                        Text(
                                            text = if (uiState.liveCapturedCount > 0) {
                                                "${stringResource(R.string.stream_mode_sniffer)} • ${uiState.liveCapturedCount}"
                                            } else {
                                                stringResource(R.string.stream_mode_sniffer)
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        // Primary Viewport Area
                        if (uiState.viewportMode == StreamViewportMode.LIVE_SNIFFER && uiState.activeSnifferUrl.isNotBlank()) {
                            item {
                                LiveWebViewStreamSniffer(
                                    targetUrl = uiState.activeSnifferUrl,
                                    pageUrl = uiState.currentContentUrl,
                                    embedOptions = embedOptions,
                                    allowHttp = uiState.allowHttp,
                                    userAgent = uiState.userAgent,
                                    capturedCount = uiState.liveCapturedCount,
                                    lastCapturedStream = uiState.lastCapturedStream,
                                    onSelectSnifferUrl = onSelectSnifferUrl,
                                    onStreamCaptured = onLiveStreamCaptured,
                                    onPlayCapturedInMedia3 = onPlayCapturedInMedia3,
                                    onSyncCookies = onSyncCookies
                                )
                            }
                        } else if (selected != null && DeepStreamExtractor.isPlayableDirectFormat(selected.format)) {
                            item {
                                if (selected.drmInformation?.isProtected == true) {
                                    DrmProtectedViewportCard(stream = selected)
                                } else {
                                    EmbeddedMedia3Player(
                                        stream = selected,
                                        okHttpClient = okHttpClient,
                                        onSwitchToLiveSniffer = {
                                            onSetViewportMode(StreamViewportMode.LIVE_SNIFFER)
                                        }
                                    )
                                }
                            }
                        }

                        if (uiState.streamsWarnings.isNotEmpty()) {
                            item {
                                StudioWarningBanner(message = uiState.streamsWarnings.joinToString("\n"))
                            }
                        }

                        val showStreamFallbackCard = uiState.streamsError != null &&
                            playableStreams.isEmpty() &&
                            uiState.viewportMode != StreamViewportMode.LIVE_SNIFFER

                        if (uiState.streamsError != null && !showStreamFallbackCard) {
                            item {
                                StudioWarningBanner(message = uiState.streamsError, isError = true)
                            }
                        }

                        // Action Recovery Bar or Unified Fallback Card when no direct playable stream is resolved yet
                        if (showStreamFallbackCard) {
                            item {
                                EndpointFallbackCard(
                                    errorMessage = uiState.streamsError!!,
                                    targetUrl = uiState.currentContentUrl.takeIf { it.isNotBlank() },
                                    title = stringResource(R.string.fallback_streams_unavailable_title),
                                    onOpenLiveBrowser = if (uiState.currentContentUrl.isNotBlank()) {
                                        { onSetViewportMode(StreamViewportMode.LIVE_SNIFFER) }
                                    } else {
                                        null
                                    },
                                    onSearchProvider = { onSearchTitle(mediaTitle) },
                                    onRetry = onRetryDeepScan,
                                    testTagPrefix = "streams_fallback"
                                )
                            }
                        } else if (playableStreams.isEmpty()) {
                            item {
                                if (uiState.viewportMode != StreamViewportMode.LIVE_SNIFFER) {
                                    StudioEmptyState(
                                        icon = Icons.Default.VideocamOff,
                                        title = "No Direct Stream Found Yet",
                                        body = "This website loads its video stream dynamically after pressing Play or inside a JS player. Launch the built-in Live Sniffer to tap Play and capture the stream URL automatically."
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (uiState.viewportMode != StreamViewportMode.LIVE_SNIFFER && uiState.currentContentUrl.isNotBlank()) {
                                        Button(
                                            onClick = { onSetViewportMode(StreamViewportMode.LIVE_SNIFFER) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("launch_live_sniffer_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Radar,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = stringResource(R.string.stream_launch_sniffer),
                                                modifier = Modifier.padding(start = 6.dp)
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = onRetryDeepScan,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("retry_deep_scan_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.stream_retry_deep_scan),
                                            modifier = Modifier.padding(start = 6.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Discovered & Live-Captured Streams List
                        if (uiState.streams.isNotEmpty()) {
                            item {
                                StudioSectionHeader(
                                    title = "Discovered & Captured Streams",
                                    trailing = "${playableStreams.size} DIRECT • ${embedOptions.size} EMBED"
                                )
                            }

                            items(uiState.streams, key = { it.id + "|" + it.url }) { stream ->
                                StreamInspectorCard(
                                    stream = stream,
                                    isSelected = selected?.url == stream.url,
                                    onClick = { onSelectStream(stream) },
                                    onCopyUrl = { clipboard.setText(AnnotatedString(stream.url)) }
                                )
                            }
                        }

                        // Extraction Diagnostics Trace Card
                        if (uiState.extractionTrace.isNotEmpty()) {
                            item {
                                ExtractionTraceCard(traceLines = uiState.extractionTrace)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrmProtectedViewportCard(stream: MediaStream) {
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
                text = stream.drmInformation?.note
                    ?: "Vertex Engine inspects DRM metadata only and does not circumvent content protection.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun EmbeddedMedia3Player(
    stream: MediaStream,
    okHttpClient: OkHttpClient,
    onSwitchToLiveSniffer: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var playbackError by remember(stream.url) { mutableStateOf<String?>(null) }

    val exoPlayer = remember(stream.url, stream.headers) {
        val userAgentHeader = stream.headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
        val nonUaHeaders = stream.headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }

        val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient).apply {
            if (!userAgentHeader.isNullOrBlank()) {
                setUserAgent(userAgentHeader)
            }
            if (nonUaHeaders.isNotEmpty()) {
                setDefaultRequestProperties(nonUaHeaders)
            }
        }
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
    }

    LaunchedEffect(exoPlayer, stream.url, stream.subtitles) {
        playbackError = null
        val builder = MediaItem.Builder().setUri(stream.url)
        when (stream.format) {
            StreamFormat.HLS -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            StreamFormat.DASH -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
            else -> Unit
        }
        if (stream.subtitles.isNotEmpty()) {
            val subtitleConfigs = stream.subtitles.map { track ->
                val mime = track.mimeType ?: if (track.url.contains(".srt", ignoreCase = true)) {
                    MimeTypes.APPLICATION_SUBRIP
                } else {
                    MimeTypes.TEXT_VTT
                }
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(track.url))
                    .setMimeType(mime)
                    .setLanguage(track.language)
                    .setLabel(track.label)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
            }
            builder.setSubtitleConfigurations(subtitleConfigs)
        }
        exoPlayer.setMediaItem(builder.build())
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playbackError = "Playback error (${error.errorCodeName}): ${error.message ?: "Stream could not be played directly."}"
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioWarningBanner(message = err, isError = true)
                OutlinedButton(
                    onClick = onSwitchToLiveSniffer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("playback_error_open_sniffer_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Radar,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Try Live WebView Sniffer & Capture Fresh Token",
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StreamInspectorCard(
    stream: MediaStream,
    isSelected: Boolean,
    onClick: () -> Unit,
    onCopyUrl: () -> Unit
) {
    val isEmbed = stream.format == StreamFormat.EMBED
    val isLiveSniffed = stream.sourceOrigin.equals("LIVE_SNIFF", ignoreCase = true)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("stream_card_${stream.id}"),
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = when {
                isSelected -> MaterialTheme.colorScheme.primary
                isLiveSniffed -> TelemetryVerified.copy(alpha = 0.65f)
                else -> MaterialTheme.colorScheme.outlineVariant
            }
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (isEmbed) Icons.Default.OpenInBrowser else Icons.Default.PlayCircle,
                        contentDescription = null,
                        tint = when {
                            isSelected -> MaterialTheme.colorScheme.primary
                            isEmbed -> TelemetryWarning
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = stream.server,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onCopyUrl,
                        modifier = Modifier.testTag("copy_stream_url_${stream.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = stringResource(R.string.stream_copy_url),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StudioTagChip(
                        text = when {
                            isEmbed -> stringResource(R.string.stream_open_embed).uppercase()
                            isSelected -> "LOADED"
                            else -> "PLAY"
                        },
                        contentColor = when {
                            isSelected -> TelemetryVerified
                            isEmbed -> TelemetryWarning
                            else -> MaterialTheme.colorScheme.primary
                        }
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StudioTagChip(
                    text = stream.format.name,
                    contentColor = if (isEmbed) TelemetryWarning else MaterialTheme.colorScheme.primary
                )
                stream.sourceOrigin?.let { origin ->
                    StudioTagChip(
                        text = origin.replace('_', ' '),
                        contentColor = if (isLiveSniffed) TelemetryVerified else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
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
                        text = "ATTACHED PLAYBACK HEADERS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    stream.headers.forEach { (k, v) ->
                        Text(
                            text = "$k: $v",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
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

@Composable
private fun ExtractionTraceCard(traceLines: List<String>) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Terminal,
                    contentDescription = "Extraction trace",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Extraction Pipeline Trace",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            traceLines.forEach { line ->
                Text(
                    text = "• $line",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
