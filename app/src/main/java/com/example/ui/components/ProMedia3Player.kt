package com.example.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.Uri
import android.webkit.CookieManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.R
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryError
import com.example.ui.theme.TelemetryVerified
import com.example.ui.theme.TelemetryWarning
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.playback.MimeOverrideMode
import com.vertex.providerengine.playback.PlaybackAttemptConfig
import com.vertex.providerengine.playback.PlaybackErrorKind
import com.vertex.providerengine.playback.PlaybackRecoveryPlanner
import com.vertex.providerengine.playback.RecoveryDecision
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

private enum class ProPlayerSheet {
    NONE,
    QUALITY,
    TRACKS,
    SPEED
}

private data class VideoQualityOption(
    val id: String,
    val label: String,
    val detail: String,
    val height: Int,
    val bitrate: Int,
    val group: Tracks.Group,
    val trackIndex: Int,
    val isSelected: Boolean
)

private data class TrackChoiceOption(
    val id: String,
    val label: String,
    val detail: String?,
    val group: Tracks.Group,
    val trackIndex: Int,
    val isSelected: Boolean
)

private val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

@OptIn(UnstableApi::class)
@Composable
fun ProMedia3Player(
    stream: MediaStream,
    allPlayableStreams: List<MediaStream>,
    mediaTitle: String,
    sourcePageUrl: String,
    okHttpClient: OkHttpClient,
    onSwitchToLiveSniffer: () -> Unit,
    onFailoverStreamSelected: (MediaStream) -> Unit,
    onSyncCookies: (String, String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    val latestOnFailover by rememberUpdatedState(onFailoverStreamSelected)
    val latestOnSyncCookies by rememberUpdatedState(onSyncCookies)

    // Dynamic per-attempt headers applied transparently on the shared OkHttpClient
    val activeHeadersRef = remember { AtomicReference<Map<String, String>>(emptyMap()) }
    val dynamicOkHttpClient = remember(okHttpClient) {
        okHttpClient.newBuilder()
            .addInterceptor { chain ->
                val customHeaders = activeHeadersRef.get()
                if (customHeaders.isEmpty()) {
                    chain.proceed(chain.request())
                } else {
                    val reqBuilder = chain.request().newBuilder()
                    customHeaders.forEach { (key, value) ->
                        if (key.isNotBlank() && value.isNotBlank()) {
                            reqBuilder.header(key, value)
                        }
                    }
                    chain.proceed(reqBuilder.build())
                }
            }
            .build()
    }

    val dataSourceFactory = remember(dynamicOkHttpClient) {
        OkHttpDataSource.Factory(dynamicOkHttpClient)
    }

    val trackSelector = remember(context) {
        DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setAllowVideoMixedMimeTypeAdaptiveness(true)
                    .setAllowAudioMixedMimeTypeAdaptiveness(true)
                    .setAllowVideoNonSeamlessAdaptiveness(true)
            )
        }
    }

    val exoPlayer = remember(context, dataSourceFactory, trackSelector) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 50_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000
            )
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
    }

    // Recovery planner & state
    var planner by remember { mutableStateOf(PlaybackRecoveryPlanner(allPlayableStreams, stream)) }
    var recoveryStatusText by remember { mutableStateOf<String?>(null) }
    var recoverySuccessBadge by remember { mutableStateOf<String?>(null) }
    var exhaustedError by remember { mutableStateOf<String?>(null) }
    var recoveryTrace by remember { mutableStateOf<List<String>>(emptyList()) }
    var retryJob by remember { mutableStateOf<Job?>(null) }
    var lastLoadedStreamUrl by remember { mutableStateOf<String?>(null) }
    var manualRestartToken by remember { mutableIntStateOf(0) }

    // Pro controls & telemetry state
    var activeSheet by remember { mutableStateOf(ProPlayerSheet.NONE) }
    var isFullscreen by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var bufferedPercent by remember { mutableIntStateOf(0) }
    var playbackState by remember { mutableIntStateOf(Player.STATE_IDLE) }
    var isPlaying by remember { mutableStateOf(false) }
    var activeResolutionLabel by remember { mutableStateOf<String?>(null) }
    var videoOptions by remember { mutableStateOf<List<VideoQualityOption>>(emptyList()) }
    var audioOptions by remember { mutableStateOf<List<TrackChoiceOption>>(emptyList()) }
    var subtitleOptions by remember { mutableStateOf<List<TrackChoiceOption>>(emptyList()) }
    var subtitlesDisabled by remember { mutableStateOf(false) }
    var isVideoAuto by remember { mutableStateOf(true) }

    fun applyAttemptConfig(config: PlaybackAttemptConfig) {
        activeHeadersRef.set(config.headers)
        if (config.syncCookiesBeforeRetry) {
            try {
                val cm = CookieManager.getInstance()
                cm.getCookie(config.stream.url)?.takeIf { it.isNotBlank() }?.let {
                    latestOnSyncCookies(config.stream.url, it)
                }
                if (sourcePageUrl.isNotBlank()) {
                    cm.getCookie(sourcePageUrl)?.takeIf { it.isNotBlank() }?.let {
                        latestOnSyncCookies(sourcePageUrl, it)
                    }
                }
            } catch (_: Exception) {
            }
        }
        val mediaSource = buildMediaSourceForAttempt(dataSourceFactory, config)
        exoPlayer.setMediaSource(mediaSource, config.resumePositionMs)
        exoPlayer.playbackParameters = PlaybackParameters(playbackSpeed)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    // Load when user picks a new stream or taps Retry Healing
    LaunchedEffect(stream.url, stream.headers, manualRestartToken) {
        // If failover already loaded this exact stream URL inside the same planner session, don't reset the planner
        if (lastLoadedStreamUrl == stream.url && manualRestartToken == 0) {
            return@LaunchedEffect
        }
        retryJob?.cancel()
        lastLoadedStreamUrl = stream.url
        exhaustedError = null
        recoveryStatusText = null
        recoverySuccessBadge = null
        recoveryTrace = emptyList()
        planner = PlaybackRecoveryPlanner(allPlayableStreams, stream)
        applyAttemptConfig(planner.currentConfig())
    }

    // Live buffer & resolution telemetry polling while player is active
    LaunchedEffect(exoPlayer) {
        while (true) {
            delay(1_000L)
            bufferedPercent = exoPlayer.bufferedPercentage.coerceIn(0, 100)
            val vf = exoPlayer.videoFormat
            if (vf != null && vf.height > 0) {
                activeResolutionLabel = "${vf.height}p"
            }
        }
    }

    // Attach ExoPlayer listener & lifecycle pause handling
    DisposableEffect(exoPlayer, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                playbackState = state
                if (state == Player.STATE_READY) {
                    planner.onPlaybackReady()
                    if (recoveryStatusText != null) {
                        recoverySuccessBadge = "Recovered playback"
                        recoveryStatusText = null
                    }
                    exhaustedError = null
                    val vf = exoPlayer.videoFormat
                    if (vf != null && vf.height > 0) {
                        activeResolutionLabel = "${vf.height}p"
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onTracksChanged(tracks: Tracks) {
                val parsed = parsePlayerTracks(tracks, exoPlayer.trackSelectionParameters)
                videoOptions = parsed.videoOptions
                audioOptions = parsed.audioOptions
                subtitleOptions = parsed.subtitleOptions
                isVideoAuto = parsed.isVideoAuto
                subtitlesDisabled = parsed.subtitlesDisabled
            }

            override fun onPlayerError(error: PlaybackException) {
                val (kind, httpStatus) = classifyPlaybackException(error)
                val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val decision = planner.onPlaybackError(
                    errorKind = kind,
                    httpStatus = httpStatus,
                    currentPositionMs = currentPos,
                    errorDetail = "${error.errorCodeName}: ${error.message.orEmpty()}"
                )
                recoveryTrace = planner.traceLog()

                when (decision) {
                    is RecoveryDecision.RetryCurrentStream -> {
                        recoverySuccessBadge = null
                        recoveryStatusText = "Auto-healing: ${decision.reason}"
                        exhaustedError = null
                        retryJob?.cancel()
                        retryJob = coroutineScope.launch {
                            if (decision.config.retryDelayMs > 0L) {
                                delay(decision.config.retryDelayMs)
                            }
                            applyAttemptConfig(decision.config)
                        }
                    }

                    is RecoveryDecision.FailoverToStream -> {
                        recoverySuccessBadge = null
                        recoveryStatusText = decision.reason
                        exhaustedError = null
                        lastLoadedStreamUrl = decision.nextStream.url
                        latestOnFailover(decision.nextStream)
                        retryJob?.cancel()
                        retryJob = coroutineScope.launch {
                            delay(150L)
                            applyAttemptConfig(decision.config)
                        }
                    }

                    is RecoveryDecision.Exhausted -> {
                        recoveryStatusText = null
                        recoverySuccessBadge = null
                        exhaustedError = decision.finalMessage
                        recoveryTrace = decision.trace
                    }
                }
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
            retryJob?.cancel()
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    val resizeLabel = when (resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> stringResource(R.string.player_resize_zoom)
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> stringResource(R.string.player_resize_fill)
        else -> stringResource(R.string.player_resize_fit)
    }

    val activeQualityText = if (isVideoAuto) {
        activeResolutionLabel?.let { "Auto ($it)" } ?: "Auto"
    } else {
        videoOptions.firstOrNull { it.isSelected }?.label ?: activeResolutionLabel ?: "Auto"
    }

    val speedText = if (playbackSpeed == 1.0f) "1x" else "${playbackSpeed}x"

    // Fullscreen immersive landscape dialog sharing the exact same ExoPlayer instance
    if (isFullscreen) {
        FullscreenPlayerDialog(
            exoPlayer = exoPlayer,
            mediaTitle = mediaTitle.ifBlank { stream.server },
            resizeMode = resizeMode,
            activeQualityText = activeQualityText,
            speedText = speedText,
            resizeLabel = resizeLabel,
            recoveryStatusText = recoveryStatusText,
            keepScreenOn = isPlaying || playbackState == Player.STATE_BUFFERING,
            onOpenQuality = { activeSheet = ProPlayerSheet.QUALITY },
            onOpenTracks = { activeSheet = ProPlayerSheet.TRACKS },
            onOpenSpeed = { activeSheet = ProPlayerSheet.SPEED },
            onCycleResize = { resizeMode = nextResizeMode(resizeMode) },
            onExitFullscreen = { isFullscreen = false }
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Inline 16:9 Media3 Viewport (only hosts PlayerView when not in fullscreen so Surface handoff is clean)
        Surface(
            shape = MaterialTheme.shapes.large,
            color = Color.Black,
            border = BorderStroke(
                width = 1.dp,
                color = when {
                    recoveryStatusText != null -> TelemetryWarning
                    exhaustedError != null -> TelemetryError
                    else -> MaterialTheme.colorScheme.outline
                }
            )
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(MaterialTheme.shapes.large)
                        .background(Color.Black)
                        .testTag("embedded_media3_player")
                ) {
                    if (!isFullscreen) {
                        AndroidView(
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    player = exoPlayer
                                    useController = true
                                    this.resizeMode = resizeMode
                                    keepScreenOn = isPlaying || playbackState == Player.STATE_BUFFERING
                                }
                            },
                            update = { view ->
                                if (view.player !== exoPlayer) {
                                    view.player = exoPlayer
                                }
                                if (view.resizeMode != resizeMode) {
                                    view.resizeMode = resizeMode
                                }
                                view.keepScreenOn = isPlaying || playbackState == Player.STATE_BUFFERING
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.player_playing_fullscreen),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.7f)
                            )
                        }
                    }

                    // Top-left Auto-Healing / Recovered floating telemetry pill
                    androidx.compose.animation.AnimatedVisibility(
                        visible = recoveryStatusText != null || recoverySuccessBadge != null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                    ) {
                        val isHealing = recoveryStatusText != null
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = Color.Black.copy(alpha = 0.78f),
                            border = BorderStroke(
                                1.dp,
                                if (isHealing) TelemetryWarning else TelemetryVerified
                            ),
                            modifier = Modifier.testTag("player_recovery_status_pill")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (isHealing) Icons.Default.AutoFixHigh else Icons.Default.Check,
                                    contentDescription = null,
                                    tint = if (isHealing) TelemetryWarning else TelemetryVerified,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = recoveryStatusText ?: recoverySuccessBadge.orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Slim Buffer Health Indicator Bar
                if (playbackState == Player.STATE_BUFFERING || bufferedPercent in 1..99) {
                    LinearProgressIndicator(
                        progress = { bufferedPercent / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = Color.White.copy(alpha = 0.12f)
                    )
                }
            }
        }

        // Pro Player Control & Telemetry Strip
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Live Stream Telemetry Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StudioTagChip(
                            text = stream.format.name,
                            contentColor = MaterialTheme.colorScheme.primary
                        )
                        (activeResolutionLabel ?: stream.quality)?.let { res ->
                            StudioTagChip(
                                text = res,
                                contentColor = TelemetryVerified
                            )
                        }
                        if (stream.isLive) {
                            StudioTagChip(text = "LIVE", contentColor = TelemetryError)
                        }
                        val stateLabel = when {
                            recoveryStatusText != null -> "HEALING"
                            playbackState == Player.STATE_BUFFERING -> "BUFFERING"
                            isPlaying -> "PLAYING"
                            playbackState == Player.STATE_READY -> "PAUSED"
                            else -> "READY"
                        }
                        StudioTagChip(
                            text = stateLabel,
                            contentColor = when (stateLabel) {
                                "HEALING", "BUFFERING" -> TelemetryWarning
                                "PLAYING" -> TelemetryVerified
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }

                    Text(
                        text = "BUF $bufferedPercent%",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Scrollable Pro Control Chips (48dp touch height via FilterChip)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = !isVideoAuto,
                        onClick = { activeSheet = ProPlayerSheet.QUALITY },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.HighQuality,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(activeQualityText) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("player_quality_button")
                    )

                    FilterChip(
                        selected = !subtitlesDisabled && subtitleOptions.any { it.isSelected },
                        onClick = { activeSheet = ProPlayerSheet.TRACKS },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Subtitles,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            val subCount = subtitleOptions.size + stream.subtitles.size
                            Text(
                                if (subCount > 0) {
                                    stringResource(R.string.player_tracks_label)
                                } else {
                                    stringResource(R.string.player_audio_subs_short)
                                }
                            )
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("player_tracks_button")
                    )

                    FilterChip(
                        selected = playbackSpeed != 1.0f,
                        onClick = { activeSheet = ProPlayerSheet.SPEED },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Speed,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(speedText) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("player_speed_button")
                    )

                    FilterChip(
                        selected = resizeMode != AspectRatioFrameLayout.RESIZE_MODE_FIT,
                        onClick = { resizeMode = nextResizeMode(resizeMode) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.AspectRatio,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(resizeLabel) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("player_resize_button")
                    )

                    FilterChip(
                        selected = isFullscreen,
                        onClick = { isFullscreen = true },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Fullscreen,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(stringResource(R.string.player_fullscreen_label)) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("player_fullscreen_button")
                    )
                }
            }
        }

        // Exhausted Playback Diagnostic & Recovery Card
        exhaustedError?.let { err ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, TelemetryError.copy(alpha = 0.7f)),
                modifier = Modifier.testTag("player_exhausted_recovery_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StudioWarningBanner(message = err, isError = true)

                    if (recoveryTrace.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "SELF-HEALING RECOVERY LOG",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            recoveryTrace.takeLast(5).forEach { entry ->
                                Text(
                                    text = "• $entry",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onSwitchToLiveSniffer,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("playback_error_open_sniffer_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Radar,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.player_open_sniffer_token),
                                modifier = Modifier.padding(start = 6.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        OutlinedButton(
                            onClick = { manualRestartToken++ },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("playback_error_retry_healing_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.details_retry_action),
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // Material 3 Modal Bottom Sheets for Quality, Audio/Subtitles, and Speed
    if (activeSheet != ProPlayerSheet.NONE) {
        ProPlayerBottomSheets(
            activeSheet = activeSheet,
            videoOptions = videoOptions,
            isVideoAuto = isVideoAuto,
            audioOptions = audioOptions,
            subtitleOptions = subtitleOptions,
            subtitlesDisabled = subtitlesDisabled,
            currentSpeed = playbackSpeed,
            onDismiss = { activeSheet = ProPlayerSheet.NONE },
            onSelectAutoQuality = {
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .build()
                isVideoAuto = true
                activeSheet = ProPlayerSheet.NONE
            },
            onSelectVideoQuality = { opt ->
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.trackIndex))
                    .build()
                isVideoAuto = false
                activeSheet = ProPlayerSheet.NONE
            },
            onSelectAudioTrack = { opt ->
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.trackIndex))
                    .build()
                activeSheet = ProPlayerSheet.NONE
            },
            onDisableSubtitles = {
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                subtitlesDisabled = true
                activeSheet = ProPlayerSheet.NONE
            },
            onSelectSubtitleTrack = { opt ->
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.trackIndex))
                    .build()
                subtitlesDisabled = false
                activeSheet = ProPlayerSheet.NONE
            },
            onSelectSpeed = { speed ->
                playbackSpeed = speed
                exoPlayer.playbackParameters = PlaybackParameters(speed)
                activeSheet = ProPlayerSheet.NONE
            }
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun FullscreenPlayerDialog(
    exoPlayer: ExoPlayer,
    mediaTitle: String,
    resizeMode: Int,
    activeQualityText: String,
    speedText: String,
    resizeLabel: String,
    recoveryStatusText: String?,
    keepScreenOn: Boolean,
    onOpenQuality: () -> Unit,
    onOpenTracks: () -> Unit,
    onOpenSpeed: () -> Unit,
    onCycleResize: () -> Unit,
    onExitFullscreen: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    DisposableEffect(activity) {
        val originalOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val window = activity?.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insetsController?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())

        onDispose {
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
            activity?.requestedOrientation = originalOrientation
        }
    }

    Dialog(
        onDismissRequest = onExitFullscreen,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        BackHandler(onBack = onExitFullscreen)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .testTag("fullscreen_media3_dialog")
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = true
                        this.resizeMode = resizeMode
                        this.keepScreenOn = keepScreenOn
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) {
                        view.player = exoPlayer
                    }
                    if (view.resizeMode != resizeMode) {
                        view.resizeMode = resizeMode
                    }
                    view.keepScreenOn = keepScreenOn
                },
                modifier = Modifier.fillMaxSize()
            )

            // Top translucent control strip for fullscreen quick controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mediaTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    recoveryStatusText?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.labelSmall,
                            color = TelemetryWarning,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FullscreenOverlayPill(text = activeQualityText, onClick = onOpenQuality)
                    FullscreenOverlayPill(text = "CC", onClick = onOpenTracks)
                    FullscreenOverlayPill(text = speedText, onClick = onOpenSpeed)
                    FullscreenOverlayPill(text = resizeLabel, onClick = onCycleResize)
                    IconButton(
                        onClick = onExitFullscreen,
                        modifier = Modifier.testTag("exit_fullscreen_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.FullscreenExit,
                            contentDescription = stringResource(R.string.player_exit_fullscreen),
                            tint = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FullscreenOverlayPill(
    text: String,
    onClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = Color.Black.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.28f)),
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White
            )
        }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ProPlayerBottomSheets(
    activeSheet: ProPlayerSheet,
    videoOptions: List<VideoQualityOption>,
    isVideoAuto: Boolean,
    audioOptions: List<TrackChoiceOption>,
    subtitleOptions: List<TrackChoiceOption>,
    subtitlesDisabled: Boolean,
    currentSpeed: Float,
    onDismiss: () -> Unit,
    onSelectAutoQuality: () -> Unit,
    onSelectVideoQuality: (VideoQualityOption) -> Unit,
    onSelectAudioTrack: (TrackChoiceOption) -> Unit,
    onDisableSubtitles: () -> Unit,
    onSelectSubtitleTrack: (TrackChoiceOption) -> Unit,
    onSelectSpeed: (Float) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (activeSheet) {
                ProPlayerSheet.QUALITY -> {
                    Text(
                        text = stringResource(R.string.player_sheet_quality_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    SelectableSheetRow(
                        title = stringResource(R.string.player_quality_auto),
                        subtitle = "Adaptive bitrate based on network speed",
                        isSelected = isVideoAuto,
                        onClick = onSelectAutoQuality,
                        testTag = "quality_option_auto"
                    )
                    if (videoOptions.isEmpty()) {
                        Text(
                            text = "Single-rendition stream (no alternate video qualities reported).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    } else {
                        videoOptions.forEach { option ->
                            SelectableSheetRow(
                                title = option.label,
                                subtitle = option.detail,
                                isSelected = !isVideoAuto && option.isSelected,
                                onClick = { onSelectVideoQuality(option) },
                                testTag = "quality_option_${option.id}"
                            )
                        }
                    }
                }

                ProPlayerSheet.TRACKS -> {
                    Text(
                        text = stringResource(R.string.player_sheet_subtitles_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    SelectableSheetRow(
                        title = stringResource(R.string.player_subtitles_off),
                        subtitle = null,
                        isSelected = subtitlesDisabled || subtitleOptions.none { it.isSelected },
                        onClick = onDisableSubtitles,
                        testTag = "subtitle_option_off"
                    )
                    if (subtitleOptions.isEmpty()) {
                        Text(
                            text = "No embedded or external subtitle tracks detected for this stream.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        subtitleOptions.forEach { opt ->
                            SelectableSheetRow(
                                title = opt.label,
                                subtitle = opt.detail,
                                isSelected = !subtitlesDisabled && opt.isSelected,
                                onClick = { onSelectSubtitleTrack(opt) },
                                testTag = "subtitle_option_${opt.id}"
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.player_sheet_audio_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    if (audioOptions.isEmpty()) {
                        Text(
                            text = "Default audio track active.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        audioOptions.forEach { opt ->
                            SelectableSheetRow(
                                title = opt.label,
                                subtitle = opt.detail,
                                isSelected = opt.isSelected,
                                onClick = { onSelectAudioTrack(opt) },
                                testTag = "audio_option_${opt.id}"
                            )
                        }
                    }
                }

                ProPlayerSheet.SPEED -> {
                    Text(
                        text = stringResource(R.string.player_sheet_speed_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        PLAYBACK_SPEEDS.forEach { speed ->
                            FilterChip(
                                selected = currentSpeed == speed,
                                onClick = { onSelectSpeed(speed) },
                                label = { Text("${speed}x") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("speed_option_$speed")
                            )
                        }
                    }
                }

                ProPlayerSheet.NONE -> Unit
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SelectableSheetRow(
    title: String,
    subtitle: String?,
    isSelected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else Color.Transparent,
        border = BorderStroke(
            width = 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
private fun buildMediaSourceForAttempt(
    dataSourceFactory: OkHttpDataSource.Factory,
    config: PlaybackAttemptConfig
): MediaSource {
    val stream = config.stream
    val itemBuilder = MediaItem.Builder().setUri(stream.url)

    val effectiveMime = when (config.mimeOverrideMode) {
        MimeOverrideMode.FORCE_HLS -> MimeTypes.APPLICATION_M3U8
        MimeOverrideMode.FORCE_DASH -> MimeTypes.APPLICATION_MPD
        MimeOverrideMode.AUTO_DETECT -> null
        MimeOverrideMode.FROM_STREAM_FORMAT -> when (stream.format) {
            StreamFormat.HLS -> MimeTypes.APPLICATION_M3U8
            StreamFormat.DASH -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }
    if (effectiveMime != null) {
        itemBuilder.setMimeType(effectiveMime)
    }

    if (stream.subtitles.isNotEmpty()) {
        val subtitleConfigs = stream.subtitles.map { track ->
            val mime = track.mimeType ?: when {
                track.url.contains(".srt", ignoreCase = true) -> MimeTypes.APPLICATION_SUBRIP
                track.url.contains(".ttml", ignoreCase = true) -> MimeTypes.APPLICATION_TTML
                else -> MimeTypes.TEXT_VTT
            }
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(track.url))
                .setMimeType(mime)
                .setLanguage(track.language)
                .setLabel(track.label)
                .build()
        }
        itemBuilder.setSubtitleConfigurations(subtitleConfigs)
    }

    val mediaItem = itemBuilder.build()

    // For HLS without chunkless preparation, use explicit HlsMediaSource.Factory when no external subtitles need merging
    return when {
        effectiveMime == MimeTypes.APPLICATION_M3U8 && !config.allowChunklessPreparation && stream.subtitles.isEmpty() -> {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(false)
                .createMediaSource(mediaItem)
        }
        effectiveMime == MimeTypes.APPLICATION_MPD && stream.subtitles.isEmpty() -> {
            DashMediaSource.Factory(dataSourceFactory)
                .createMediaSource(mediaItem)
        }
        else -> {
            DefaultMediaSourceFactory(dataSourceFactory)
                .createMediaSource(mediaItem)
        }
    }
}

@OptIn(UnstableApi::class)
private fun classifyPlaybackException(error: PlaybackException): Pair<PlaybackErrorKind, Int?> {
    var cause: Throwable? = error.cause
    while (cause != null) {
        if (cause is HttpDataSource.InvalidResponseCodeException) {
            val code = cause.responseCode
            val kind = when {
                code == 404 || code == 410 -> PlaybackErrorKind.HTTP_NOT_FOUND
                code in setOf(400, 401, 403, 406) -> PlaybackErrorKind.HTTP_AUTH_OR_FORBIDDEN
                code == 429 || code in 500..599 -> PlaybackErrorKind.HTTP_SERVER_OR_RATE_LIMIT
                else -> PlaybackErrorKind.NETWORK_TRANSIENT
            }
            return kind to code
        }
        cause = cause.cause
    }

    val kind = when (error.errorCode) {
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> PlaybackErrorKind.PARSING_OR_FORMAT

        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> PlaybackErrorKind.HTTP_AUTH_OR_FORBIDDEN

        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> PlaybackErrorKind.NETWORK_TRANSIENT

        else -> PlaybackErrorKind.DECODER_OR_OTHER
    }
    return kind to null
}

private data class ParsedTracksResult(
    val videoOptions: List<VideoQualityOption>,
    val audioOptions: List<TrackChoiceOption>,
    val subtitleOptions: List<TrackChoiceOption>,
    val isVideoAuto: Boolean,
    val subtitlesDisabled: Boolean
)

@OptIn(UnstableApi::class)
private fun parsePlayerTracks(
    tracks: Tracks,
    params: androidx.media3.common.TrackSelectionParameters
): ParsedTracksResult {
    val video = mutableListOf<VideoQualityOption>()
    val audio = mutableListOf<TrackChoiceOption>()
    val text = mutableListOf<TrackChoiceOption>()

    tracks.groups.forEachIndexed { gIdx, group ->
        when (group.type) {
            C.TRACK_TYPE_VIDEO -> {
                for (tIdx in 0 until group.length) {
                    if (!group.isTrackSupported(tIdx)) continue
                    val fmt = group.getTrackFormat(tIdx)
                    val h = fmt.height.takeIf { it > 0 } ?: 0
                    val bw = fmt.bitrate.takeIf { it > 0 } ?: 0
                    val label = if (h > 0) "${h}p" else "Video ${tIdx + 1}"
                    val detail = buildString {
                        if (fmt.width > 0 && h > 0) append("${fmt.width}×$h")
                        if (bw > 0) {
                            if (isNotEmpty()) append(" • ")
                            append(
                                if (bw >= 1_000_000) {
                                    "${"%.1f".format(Locale.US, bw / 1_000_000.0)} Mbps"
                                } else {
                                    "${bw / 1000} kbps"
                                }
                            )
                        }
                    }.ifBlank { "Adaptive video track" }

                    video.add(
                        VideoQualityOption(
                            id = "${gIdx}_$tIdx",
                            label = label,
                            detail = detail,
                            height = h,
                            bitrate = bw,
                            group = group,
                            trackIndex = tIdx,
                            isSelected = group.isTrackSelected(tIdx)
                        )
                    )
                }
            }

            C.TRACK_TYPE_AUDIO -> {
                for (tIdx in 0 until group.length) {
                    if (!group.isTrackSupported(tIdx)) continue
                    val fmt = group.getTrackFormat(tIdx)
                    val label = fmt.label?.takeIf { it.isNotBlank() }
                        ?: fmt.language?.let { Locale(it).displayLanguage }?.takeIf { it.isNotBlank() }
                        ?: "Audio Track ${audio.size + 1}"
                    val detail = buildString {
                        fmt.language?.takeIf { it.isNotBlank() }?.let { append(it.uppercase(Locale.ROOT)) }
                        if (fmt.channelCount > 0) {
                            if (isNotEmpty()) append(" • ")
                            append("${fmt.channelCount}ch")
                        }
                        if (fmt.bitrate > 0) {
                            if (isNotEmpty()) append(" • ")
                            append("${fmt.bitrate / 1000} kbps")
                        }
                    }.takeIf { it.isNotBlank() }

                    audio.add(
                        TrackChoiceOption(
                            id = "a_${gIdx}_$tIdx",
                            label = label,
                            detail = detail,
                            group = group,
                            trackIndex = tIdx,
                            isSelected = group.isTrackSelected(tIdx)
                        )
                    )
                }
            }

            C.TRACK_TYPE_TEXT -> {
                for (tIdx in 0 until group.length) {
                    if (!group.isTrackSupported(tIdx)) continue
                    val fmt = group.getTrackFormat(tIdx)
                    val label = fmt.label?.takeIf { it.isNotBlank() }
                        ?: fmt.language?.let { Locale(it).displayLanguage }?.takeIf { it.isNotBlank() }
                        ?: "Subtitle ${text.size + 1}"
                    val detail = fmt.language?.uppercase(Locale.ROOT)
                    text.add(
                        TrackChoiceOption(
                            id = "t_${gIdx}_$tIdx",
                            label = label,
                            detail = detail,
                            group = group,
                            trackIndex = tIdx,
                            isSelected = group.isTrackSelected(tIdx)
                        )
                    )
                }
            }
        }
    }

    val hasVideoOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_VIDEO }
    val subtitlesDisabled = C.TRACK_TYPE_TEXT in params.disabledTrackTypes

    return ParsedTracksResult(
        videoOptions = video.sortedWith(compareByDescending<VideoQualityOption> { it.height }.thenByDescending { it.bitrate }),
        audioOptions = audio,
        subtitleOptions = text,
        isVideoAuto = !hasVideoOverride,
        subtitlesDisabled = subtitlesDisabled
    )
}

@OptIn(UnstableApi::class)
private fun nextResizeMode(current: Int): Int = when (current) {
    AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
