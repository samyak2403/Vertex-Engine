package com.example.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.TelemetryVerified
import com.vertex.providerengine.discovery.StreamHealthProber
import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import com.vertex.providerengine.parser.DeepStreamExtractor
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LiveWebViewStreamSniffer(
    targetUrl: String,
    pageUrl: String,
    embedOptions: List<MediaStream>,
    allowHttp: Boolean,
    userAgent: String,
    capturedCount: Int,
    lastCapturedStream: MediaStream?,
    onSelectSnifferUrl: (String) -> Unit,
    onStreamCaptured: (MediaStream) -> Unit,
    onPlayCapturedInMedia3: (MediaStream) -> Unit,
    onSyncCookies: (url: String, cookieHeader: String?) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val latestOnStreamCaptured by rememberUpdatedState(onStreamCaptured)
    val latestOnSyncCookies by rememberUpdatedState(onSyncCookies)
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val policy = remember(allowHttp) { NetworkSecurityPolicy(allowHttp = allowHttp) }
    val seenUrls = remember(targetUrl) { CopyOnWriteArraySet<String>() }
    val capturedSubtitles = remember(targetUrl) {
        java.util.concurrent.ConcurrentHashMap<String, com.vertex.providerengine.models.SubtitleTrack>()
    }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var currentLoadedUrl by remember(targetUrl) { mutableStateOf(targetUrl) }

    // Periodic lightweight DOM & Resource Timing probe while the user interacts with the player
    LaunchedEffect(webViewRef, targetUrl) {
        while (true) {
            delay(2_200L)
            val wv = webViewRef ?: continue
            try {
                val cookie = CookieManager.getInstance().getCookie(currentLoadedUrl)
                if (!cookie.isNullOrBlank()) {
                    latestOnSyncCookies(currentLoadedUrl, cookie)
                }
            } catch (_: Exception) {
            }
            wv.evaluateJavascript(LIVE_MEDIA_PROBE_JS) { raw ->
                val decoded = decodeJsString(raw) ?: return@evaluateJavascript
                try {
                    val arr = JSONArray(decoded)
                    for (i in 0 until arr.length()) {
                        val candidate = arr.optString(i).trim()
                        val resolved = DomainNormalizer.resolveRelativeUrl(currentLoadedUrl, candidate) ?: continue
                        if (!seenUrls.add(resolved)) continue
                        if (UrlValidator.validate(resolved, policy) !is UrlValidationResult.Valid) continue
                        val format = DeepStreamExtractor.classifyStreamFormat(resolved)
                        if (DeepStreamExtractor.isPlayableDirectFormat(format)) {
                            try {
                                val streamCookie = CookieManager.getInstance().getCookie(resolved)
                                if (!streamCookie.isNullOrBlank()) {
                                    latestOnSyncCookies(resolved, streamCookie)
                                }
                            } catch (_: Exception) {
                            }
                            val captured = MediaStream(
                                id = "live_dom_${resolved.hashCode()}",
                                server = "Live Captured ${format.name}",
                                url = resolved,
                                quality = DeepStreamExtractor.inferQualityFromUrl(resolved),
                                format = format,
                                headers = DeepStreamExtractor.buildPlaybackHeaders(
                                    sourcePageUrl = currentLoadedUrl,
                                    userAgent = userAgent
                                ),
                                subtitles = capturedSubtitles.values.toList(),
                                sourceOrigin = "LIVE_SNIFF"
                            )
                            latestOnStreamCaptured(captured)
                        } else {
                            DeepStreamExtractor.classifySubtitleTrack(resolved)?.let { sub ->
                                capturedSubtitles.putIfAbsent(resolved, sub)
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
                webViewRef = null
            } catch (_: Exception) {
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Sniffer Control Header Strip
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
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
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    if (capturedCount > 0) TelemetryVerified else MaterialTheme.colorScheme.primary
                                )
                        )
                        Icon(
                            imageVector = Icons.Default.Radar,
                            contentDescription = stringResource(R.string.stream_sniffer_active_desc),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (capturedCount > 0) {
                                    "SNIFFING LIVE • $capturedCount CAPTURED"
                                } else {
                                    stringResource(R.string.stream_sniffer_waiting)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (capturedCount > 0) TelemetryVerified else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = currentLoadedUrl,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = {
                                if (webViewRef?.canGoBack() == true) {
                                    webViewRef?.goBack()
                                }
                            },
                            modifier = Modifier.testTag("sniffer_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.stream_sniffer_back)
                            )
                        }
                        IconButton(
                            onClick = { webViewRef?.reload() },
                            modifier = Modifier.testTag("sniffer_reload_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.stream_sniffer_reload)
                            )
                        }
                    }
                }

                // Quick-switch horizontal strip between Main Page & discovered Embed/Mirror Links
                if (embedOptions.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (pageUrl.isNotBlank()) {
                            item(key = "sniffer_main_page") {
                                FilterChip(
                                    selected = targetUrl == pageUrl,
                                    onClick = { onSelectSnifferUrl(pageUrl) },
                                    label = { Text(stringResource(R.string.stream_sniffer_main_page)) },
                                    modifier = Modifier.testTag("sniffer_source_main_page")
                                )
                            }
                        }
                        itemsIndexed(
                            items = embedOptions,
                            key = { idx, embed -> "${embed.url}_$idx" }
                        ) { idx, embed ->
                            FilterChip(
                                selected = targetUrl == embed.url,
                                onClick = { onSelectSnifferUrl(embed.url) },
                                label = {
                                    Text(
                                        text = embed.server.take(28),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag("sniffer_source_embed_$idx")
                            )
                        }
                    }
                }
            }
        }

        // Interactive WebView Viewport (16:10 taller aspect ratio for easy Play-button tapping)
        Surface(
            shape = MaterialTheme.shapes.large,
            color = Color.Black,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 10f)
                        .clip(MaterialTheme.shapes.large)
                        .background(Color.Black)
                        .testTag("live_webview_stream_sniffer")
                ) {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    mediaPlaybackRequiresUserGesture = false
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    setSupportMultipleWindows(false)
                                    javaScriptCanOpenWindowsAutomatically = false
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                    mixedContentMode = if (allowHttp) {
                                        WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    } else {
                                        WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    }
                                    userAgentString = userAgent
                                }

                                try {
                                    CookieManager.getInstance().setAcceptCookie(true)
                                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                                } catch (_: Exception) {
                                }

                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                    }
                                }

                                // Intercept direct MKV/MP4/WebM/attachment downloads triggered inside Live Sniffer
                                setDownloadListener { downloadUrl, _, contentDisposition, mimetype, _ ->
                                    if (downloadUrl.isNullOrBlank()) return@setDownloadListener
                                    if (UrlValidator.validate(downloadUrl, policy) !is UrlValidationResult.Valid) {
                                        return@setDownloadListener
                                    }
                                    val dispositionFile = StreamHealthProber.extractFilenameFromDisposition(contentDisposition)
                                    val classified = DeepStreamExtractor.classifyStreamFormat(downloadUrl, mimetype)
                                        .takeIf { DeepStreamExtractor.isPlayableDirectFormat(it) }
                                        ?: dispositionFile?.let { DeepStreamExtractor.classifyStreamFormat(it) }
                                            ?.takeIf { DeepStreamExtractor.isPlayableDirectFormat(it) }
                                        ?: run {
                                            val mimeLower = mimetype.orEmpty().lowercase(Locale.ROOT)
                                            if (mimeLower.startsWith("video/") || mimeLower.contains("octet-stream")) {
                                                StreamFormat.MP4
                                            } else {
                                                StreamFormat.UNKNOWN
                                            }
                                        }

                                    if (DeepStreamExtractor.isPlayableDirectFormat(classified) && seenUrls.add(downloadUrl)) {
                                        val downloadCookie = try {
                                            CookieManager.getInstance().getCookie(downloadUrl)
                                        } catch (_: Exception) {
                                            null
                                        }
                                        val pageCookie = try {
                                            CookieManager.getInstance().getCookie(currentLoadedUrl)
                                        } catch (_: Exception) {
                                            null
                                        }
                                        val quality = dispositionFile?.let { DeepStreamExtractor.inferQualityFromUrl(it) }
                                            ?: DeepStreamExtractor.inferQualityFromUrl(downloadUrl)
                                        val captured = MediaStream(
                                            id = "live_dl_${downloadUrl.hashCode()}",
                                            server = dispositionFile?.take(28)?.ifBlank { null }
                                                ?: "Direct ${classified.name} Stream",
                                            url = downloadUrl,
                                            quality = quality,
                                            format = classified,
                                            headers = DeepStreamExtractor.buildPlaybackHeaders(
                                                sourcePageUrl = currentLoadedUrl,
                                                userAgent = userAgent
                                            ),
                                            subtitles = capturedSubtitles.values.toList(),
                                            sourceOrigin = "LIVE_SNIFF"
                                        )
                                        mainHandler.post {
                                            if (!pageCookie.isNullOrBlank()) {
                                                latestOnSyncCookies(currentLoadedUrl, pageCookie)
                                            }
                                            if (!downloadCookie.isNullOrBlank()) {
                                                latestOnSyncCookies(downloadUrl, downloadCookie)
                                            }
                                            latestOnStreamCaptured(captured)
                                        }
                                    }
                                }

                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val nextUrl = request?.url?.toString().orEmpty()
                                        if (UrlValidator.validate(nextUrl, policy) !is UrlValidationResult.Valid) {
                                            return true
                                        }
                                        // Block obvious pop-under ad redirects while keeping genuine navigations
                                        val lower = nextUrl.lowercase(Locale.ROOT)
                                        if (AD_REDIRECT_TOKENS.any { lower.contains(it) }) {
                                            return true
                                        }
                                        return false
                                    }

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        super.onPageStarted(view, url, favicon)
                                        if (!url.isNullOrBlank()) {
                                            currentLoadedUrl = url
                                        }
                                        try {
                                            view?.evaluateJavascript(LIVE_NET_HOOK_INIT_JS, null)
                                        } catch (_: Exception) {
                                        }
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        val finishedUrl = url?.takeIf { it.startsWith("http") } ?: currentLoadedUrl
                                        if (finishedUrl.isNotBlank()) {
                                            currentLoadedUrl = finishedUrl
                                            try {
                                                val cookie = CookieManager.getInstance().getCookie(finishedUrl)
                                                if (!cookie.isNullOrBlank()) {
                                                    mainHandler.post {
                                                        latestOnSyncCookies(finishedUrl, cookie)
                                                    }
                                                }
                                            } catch (_: Exception) {
                                            }
                                        }
                                    }

                                    override fun shouldInterceptRequest(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): WebResourceResponse? {
                                        val reqUrl = request?.url?.toString().orEmpty()
                                        if (UrlValidator.validate(reqUrl, policy) !is UrlValidationResult.Valid) {
                                            return WebResourceResponse(
                                                "text/plain",
                                                "UTF-8",
                                                403,
                                                "Blocked by Vertex Security Policy",
                                                emptyMap(),
                                                ByteArrayInputStream(ByteArray(0))
                                            )
                                        }

                                        val reqHeaders = request?.requestHeaders.orEmpty()
                                        val accept = reqHeaders.entries
                                            .firstOrNull { it.key.equals("Accept", ignoreCase = true) }
                                            ?.value
                                        val format = DeepStreamExtractor.classifyStreamFormat(reqUrl, accept)

                                        if (DeepStreamExtractor.isPlayableDirectFormat(format) && seenUrls.add(reqUrl)) {
                                            val allowedHeaders = linkedMapOf<String, String>()
                                            reqHeaders.forEach { (k, v) ->
                                                val lk = k.lowercase(Locale.ROOT)
                                                if ((lk == "referer" || lk == "origin" || lk == "user-agent") && v.isNotBlank()) {
                                                    allowedHeaders[k] = v
                                                }
                                            }
                                            val playbackHeaders = DeepStreamExtractor.buildPlaybackHeaders(
                                                sourcePageUrl = currentLoadedUrl,
                                                userAgent = userAgent,
                                                existingHeaders = allowedHeaders
                                            )
                                            val streamCookie = try {
                                                CookieManager.getInstance().getCookie(reqUrl)
                                            } catch (_: Exception) {
                                                null
                                            }
                                            val captured = MediaStream(
                                                id = "live_net_${reqUrl.hashCode()}",
                                                server = "Live Captured ${format.name}",
                                                url = reqUrl,
                                                quality = DeepStreamExtractor.inferQualityFromUrl(reqUrl),
                                                format = format,
                                                headers = playbackHeaders,
                                                subtitles = capturedSubtitles.values.toList(),
                                                sourceOrigin = "LIVE_SNIFF"
                                            )
                                            mainHandler.post {
                                                if (!streamCookie.isNullOrBlank()) {
                                                    latestOnSyncCookies(reqUrl, streamCookie)
                                                }
                                                latestOnStreamCaptured(captured)
                                            }
                                        } else {
                                            DeepStreamExtractor.classifySubtitleTrack(reqUrl, accept)?.let { sub ->
                                                capturedSubtitles.putIfAbsent(reqUrl, sub)
                                            }
                                        }

                                        return super.shouldInterceptRequest(view, request)
                                    }
                                }

                                if (UrlValidator.validate(targetUrl, policy) is UrlValidationResult.Valid) {
                                    loadUrl(targetUrl, mapOf("Referer" to pageUrl.ifBlank { targetUrl }))
                                }
                                webViewRef = this
                            }
                        },
                        update = { view ->
                            webViewRef = view
                            if (view.tag != targetUrl && UrlValidator.validate(targetUrl, policy) is UrlValidationResult.Valid) {
                                view.tag = targetUrl
                                currentLoadedUrl = targetUrl
                                view.loadUrl(targetUrl, mapOf("Referer" to pageUrl.ifBlank { targetUrl }))
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // Instant One-Tap Promotion Banner when a live stream is intercepted
        AnimatedVisibility(
            visible = lastCapturedStream != null,
            enter = fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut()
        ) {
            lastCapturedStream?.let { captured ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, TelemetryVerified)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "Stream Captured (${captured.format.name}${captured.quality?.let { " • $it" } ?: ""})",
                                style = MaterialTheme.typography.titleSmall,
                                color = TelemetryVerified
                            )
                            Text(
                                text = captured.url,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Button(
                            onClick = { onPlayCapturedInMedia3(captured) },
                            modifier = Modifier.testTag("play_captured_in_media3_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.stream_play_in_media3),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun decodeJsString(raw: String?): String? {
    if (raw.isNullOrBlank() || raw == "null") return null
    return try {
        JSONTokener(raw).nextValue()?.toString()
    } catch (_: Exception) {
        raw.trim('"')
    }
}

private val AD_REDIRECT_TOKENS = listOf(
    "popads.", "exoclick.", "propellerads.", "doubleclick.net", "googlesyndication.",
    "adservice.google", "taboola.com", "outbrain.com", "mgid.com", "clickadu.", "juicyads."
)

private val LIVE_NET_HOOK_INIT_JS = """
    (function() {
      try {
        if (window.__vertexLiveHookInstalled) return;
        window.__vertexLiveHookInstalled = true;
        window.__vertexLiveObservedUrls = window.__vertexLiveObservedUrls || [];
        function rec(u) {
          if (!u || typeof u !== 'string') return;
          if (window.__vertexLiveObservedUrls.length < 120 && window.__vertexLiveObservedUrls.indexOf(u) === -1) {
            window.__vertexLiveObservedUrls.push(u);
          }
        }
        if (window.fetch) {
          var origFetch = window.fetch;
          window.fetch = function(input) {
            try {
              var u = typeof input === 'string' ? input : (input && input.url ? input.url : '');
              rec(u);
            } catch (e) {}
            return origFetch.apply(this, arguments);
          };
        }
        if (window.XMLHttpRequest && XMLHttpRequest.prototype && XMLHttpRequest.prototype.open) {
          var origOpen = XMLHttpRequest.prototype.open;
          XMLHttpRequest.prototype.open = function(method, url) {
            try { rec(typeof url === 'string' ? url : String(url || '')); } catch (e) {}
            return origOpen.apply(this, arguments);
          };
        }
      } catch (err) {}
    })();
""".trimIndent()

private val LIVE_MEDIA_PROBE_JS = """
    (function() {
      try {
        var found = [];
        var seen = {};
        function addUrl(u) {
          if (!u || typeof u !== 'string') return;
          var t = u.trim();
          if (!t || t.indexOf('blob:') === 0 || t.indexOf('data:') === 0) return;
          if (!seen[t]) { seen[t] = 1; found.push(t); }
        }
        function scanRoot(root, depth) {
          if (!root || depth > 3) return;
          try {
            root.querySelectorAll('video, audio, source, track').forEach(function(el) {
              addUrl(el.currentSrc || el.src || el.getAttribute('data-src') || el.getAttribute('data-file') || el.getAttribute('data-hls'));
            });
            root.querySelectorAll('iframe').forEach(function(fr) {
              try {
                if (fr.contentDocument) scanRoot(fr.contentDocument, depth + 1);
              } catch (xErr) {}
            });
            var allEls = root.querySelectorAll('*');
            for (var i = 0; i < allEls.length && i < 500; i++) {
              if (allEls[i].shadowRoot) scanRoot(allEls[i].shadowRoot, depth + 1);
            }
          } catch (sErr) {}
        }
        scanRoot(document, 0);
        try {
          if (Array.isArray(window.__vertexLiveObservedUrls)) {
            window.__vertexLiveObservedUrls.forEach(addUrl);
          }
        } catch (hkErr) {}
        try {
          if (typeof window.jwplayer === 'function') {
            var jw = window.jwplayer();
            if (jw && typeof jw.getPlaylist === 'function') {
              (jw.getPlaylist() || []).forEach(function(item) {
                addUrl(item.file);
                (item.sources || []).forEach(function(s) { addUrl(s.file || s.src); });
                (item.tracks || []).forEach(function(t) { addUrl(t.file || t.src); });
              });
            }
          }
        } catch (jwErr) {}
        try {
          if (window.videojs && typeof window.videojs.getAllPlayers === 'function') {
            (window.videojs.getAllPlayers() || []).forEach(function(pl) {
              if (typeof pl.currentSrc === 'function') addUrl(pl.currentSrc());
              if (typeof pl.currentSources === 'function') {
                (pl.currentSources() || []).forEach(function(s) { addUrl(s.src); });
              }
            });
          }
        } catch (vjsErr) {}
        try {
          if (window.player) {
            if (typeof window.player.source === 'string') addUrl(window.player.source);
            if (typeof window.player.url === 'string') addUrl(window.player.url);
            if (window.player.source && window.player.source.sources) {
              window.player.source.sources.forEach(function(s) { addUrl(s.src || s.file); });
            }
            if (typeof window.player.currentSrc === 'function') addUrl(window.player.currentSrc());
            if (typeof window.player.getAssetUri === 'function') addUrl(window.player.getAssetUri());
          }
        } catch (pErr) {}
        try {
          if (window.art && typeof window.art.url === 'string') addUrl(window.art.url);
          if (window.Artplayer && Array.isArray(window.Artplayer.instances)) {
            window.Artplayer.instances.forEach(function(inst) { if (inst && inst.url) addUrl(inst.url); });
          }
          if (window.hls && window.hls.url) addUrl(window.hls.url);
          if (window.dashPlayer && typeof window.dashPlayer.getSource === 'function') addUrl(window.dashPlayer.getSource());
        } catch (extErr) {}
        if (window.performance && performance.getEntriesByType) {
          performance.getEntriesByType('resource').forEach(function(e) {
            if (e && e.name) addUrl(e.name);
          });
        }
        return JSON.stringify(found.slice(0, 100));
      } catch (err) {
        return '[]';
      }
    })();
""".trimIndent()
