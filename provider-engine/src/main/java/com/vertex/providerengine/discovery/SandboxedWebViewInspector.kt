package com.vertex.providerengine.discovery

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import com.vertex.providerengine.parser.DeepStreamExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.coroutines.resume

data class ObservedMediaRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeHint: String? = null,
    val sourcePageUrl: String? = null
)

data class SpaRenderResult(
    val renderedHtml: String,
    val observedJsonEndpoints: List<String> = emptyList(),
    val observedManifestUrls: List<String> = emptyList(),
    val observedMediaRequests: List<ObservedMediaRequest> = emptyList(),
    val discoveredEmbedUrls: List<String> = emptyList(),
    val blockedRequestsCount: Int = 0,
    val finalUrl: String? = null,
    val cookieHeader: String? = null
)

/**
 * Pluggable interface so JVM tests can mock SPA rendering while Android runtime uses
 * the strictly sandboxed headless WebView inspector & network media sniffer.
 */
interface SpaPageRenderer {
    suspend fun renderPage(
        url: String,
        policy: NetworkSecurityPolicy,
        userAgent: String,
        timeoutMs: Long = 10_000L
    ): SpaRenderResult?
}

class AndroidSandboxedWebViewRenderer(
    private val appContext: Context
) : SpaPageRenderer {

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun renderPage(
        url: String,
        policy: NetworkSecurityPolicy,
        userAgent: String,
        timeoutMs: Long
    ): SpaRenderResult? = withContext(Dispatchers.Main) {
        val initialCheck = UrlValidator.validate(url, policy)
        if (initialCheck !is UrlValidationResult.Valid) {
            return@withContext null
        }

        val normalizedPageUrl = initialCheck.normalized.requestUrl
        val observedJsonUrls = CopyOnWriteArraySet<String>()
        val observedMediaMap = ConcurrentHashMap<String, ObservedMediaRequest>()
        val discoveredEmbeds = CopyOnWriteArraySet<String>()
        var blockedCount = 0
        var webView: WebView? = null

        try {
            webView = WebView(appContext).apply {
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    allowFileAccess = false
                    allowContentAccess = false
                    setSupportZoom(false)
                    setSupportMultipleWindows(false)
                    javaScriptCanOpenWindowsAutomatically = false
                    // Allow HTML5/HLS players to auto-initialize stream requests during headless sniff
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = if (policy.allowHttp) {
                        WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    } else {
                        WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                    cacheMode = WebSettings.LOAD_DEFAULT
                    userAgentString = userAgent
                }
            }

            try {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
            } catch (_: Exception) {
                // Ignore if WebView cookie manager is unavailable
            }

            val pageLoaded = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    webView.webViewClient = object : WebViewClient() {

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val target = request?.url?.toString().orEmpty()
                            val valid = UrlValidator.validate(target, policy)
                            return if (valid is UrlValidationResult.Valid) {
                                false
                            } else {
                                blockedCount++
                                true
                            }
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString().orEmpty()
                            val validation = UrlValidator.validate(reqUrl, policy)
                            if (validation !is UrlValidationResult.Valid) {
                                blockedCount++
                                return emptyBlockedResponse()
                            }

                            val headersMap = request?.requestHeaders.orEmpty()
                            val accept = headersMap.entries
                                .firstOrNull { it.key.equals("Accept", ignoreCase = true) }
                                ?.value?.lowercase(Locale.ROOT).orEmpty()

                            val format = DeepStreamExtractor.classifyStreamFormat(reqUrl, accept)
                            if (DeepStreamExtractor.isPlayableDirectFormat(format)) {
                                val sanitizedHeaders = extractPlaybackHeadersFromRequest(
                                    requestHeaders = headersMap,
                                    fallbackPageUrl = normalizedPageUrl,
                                    fallbackUserAgent = userAgent
                                )
                                observedMediaMap.putIfAbsent(
                                    reqUrl,
                                    ObservedMediaRequest(
                                        url = reqUrl,
                                        headers = sanitizedHeaders,
                                        mimeHint = accept.takeIf { it.isNotBlank() },
                                        sourcePageUrl = normalizedPageUrl
                                    )
                                )
                            } else {
                                val lower = reqUrl.substringBefore('?').lowercase(Locale.ROOT)
                                when {
                                    lower.endsWith(".json") ||
                                        lower.contains("/api/") ||
                                        lower.contains("/graphql") ||
                                        lower.contains("/wp-json/") ||
                                        accept.contains("application/json") -> {
                                        observedJsonUrls.add(reqUrl)
                                    }
                                    lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                                        lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".woff2") ||
                                        lower.endsWith(".ttf") || lower.endsWith(".svg") -> {
                                        return emptyBlockedResponse()
                                    }
                                }
                            }
                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                        }

                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                            super.onPageFinished(view, finishedUrl)
                            if (cont.isActive) {
                                cont.resume(true)
                            }
                        }
                    }

                    webView.loadUrl(normalizedPageUrl)
                }
            } ?: false

            if (!pageLoaded) return@withContext null

            // Allow hydration + JS challenge settlement (up to ~4.5s if interstitial detected)
            var renderedDom: String? = null
            val maxWaitSteps = 8
            for (step in 0 until maxWaitSteps) {
                delay(500L)
                if (step == 1) {
                    // Trigger IntersectionObserver / lazy-loaded SPA cards & embeds
                    webView.evaluateJavascript("(function(){try{window.scrollTo(0, 600);}catch(e){}})()", null)
                }
                if (observedMediaMap.isNotEmpty() && step >= 2) break
                if (step >= 2) {
                    val sample = withTimeoutOrNull(1_500L) {
                        suspendCancellableCoroutine<String?> { cont ->
                            webView.evaluateJavascript("(function(){return document.documentElement ? document.documentElement.outerHTML : '';})()") { rawResult ->
                                if (cont.isActive) cont.resume(decodeEvaluateJsString(rawResult))
                            }
                        }
                    }
                    if (!sample.isNullOrBlank()) {
                        renderedDom = sample
                        val stillChallenge = com.vertex.providerengine.network.RequestManager.isLikelyChallengePage(sample)
                        if (!stillChallenge && sample.length > 1_200) {
                            break
                        }
                    }
                }
            }

            // Read-only DOM + Resource Timing probe for video/source/iframe/JS-loaded streams
            val probeJson = withTimeoutOrNull(2_000L) {
                suspendCancellableCoroutine<String?> { cont ->
                    webView.evaluateJavascript(DOM_AND_MEDIA_PROBE_JS) { raw ->
                        if (cont.isActive) {
                            cont.resume(decodeEvaluateJsString(raw))
                        }
                    }
                }
            }
            if (!probeJson.isNullOrBlank()) {
                parseMediaProbeResult(
                    probeJson = probeJson,
                    baseUrl = normalizedPageUrl,
                    userAgent = userAgent,
                    policy = policy,
                    observedMediaMap = observedMediaMap,
                    discoveredEmbeds = discoveredEmbeds
                )
            }

            if (renderedDom.isNullOrBlank()) {
                renderedDom = withTimeoutOrNull(2_500L) {
                    suspendCancellableCoroutine<String?> { cont ->
                        webView.evaluateJavascript("(function(){return document.documentElement ? document.documentElement.outerHTML : '';})()") { rawResult ->
                            val unescaped = decodeEvaluateJsString(rawResult)
                            if (cont.isActive) {
                                cont.resume(unescaped)
                            }
                        }
                    }
                }
            }

            val resolvedFinalUrl = webView.url?.takeIf { it.startsWith("http") } ?: normalizedPageUrl
            val cookieHeader = try {
                CookieManager.getInstance().getCookie(resolvedFinalUrl)
            } catch (_: Exception) {
                null
            }

            val mediaRequests = observedMediaMap.values.toList().take(20)
            if (renderedDom.isNullOrBlank() && mediaRequests.isEmpty()) return@withContext null

            SpaRenderResult(
                renderedHtml = renderedDom.orEmpty(),
                observedJsonEndpoints = observedJsonUrls.toList().take(10),
                observedManifestUrls = mediaRequests.map { it.url },
                observedMediaRequests = mediaRequests,
                discoveredEmbedUrls = discoveredEmbeds.toList().take(10),
                blockedRequestsCount = blockedCount,
                finalUrl = resolvedFinalUrl,
                cookieHeader = cookieHeader
            )
        } catch (_: Exception) {
            null
        } finally {
            try {
                webView?.stopLoading()
                webView?.clearHistory()
                webView?.destroy()
            } catch (_: Exception) {
            }
        }
    }

    private fun parseMediaProbeResult(
        probeJson: String,
        baseUrl: String,
        userAgent: String,
        policy: NetworkSecurityPolicy,
        observedMediaMap: ConcurrentHashMap<String, ObservedMediaRequest>,
        discoveredEmbeds: CopyOnWriteArraySet<String>
    ) {
        try {
            val obj = JSONObject(probeJson)
            val mediaArray = obj.optJSONArray("mediaUrls") ?: JSONArray()
            for (i in 0 until mediaArray.length()) {
                val raw = mediaArray.optString(i).trim()
                val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, raw) ?: continue
                if (UrlValidator.validate(resolved, policy) !is UrlValidationResult.Valid) continue
                val format = DeepStreamExtractor.classifyStreamFormat(resolved)
                if (DeepStreamExtractor.isPlayableDirectFormat(format)) {
                    observedMediaMap.putIfAbsent(
                        resolved,
                        ObservedMediaRequest(
                            url = resolved,
                            headers = DeepStreamExtractor.buildPlaybackHeaders(baseUrl, userAgent),
                            sourcePageUrl = baseUrl
                        )
                    )
                }
            }
            val iframeArray = obj.optJSONArray("iframes") ?: JSONArray()
            for (i in 0 until iframeArray.length()) {
                val raw = iframeArray.optString(i).trim()
                val resolved = DomainNormalizer.resolveRelativeUrl(baseUrl, raw) ?: continue
                if (UrlValidator.validate(resolved, policy) is UrlValidationResult.Valid) {
                    discoveredEmbeds.add(resolved)
                }
            }
        } catch (_: Exception) {
            // Ignore malformed JS probe payloads gracefully
        }
    }

    private fun extractPlaybackHeadersFromRequest(
        requestHeaders: Map<String, String>,
        fallbackPageUrl: String,
        fallbackUserAgent: String
    ): Map<String, String> {
        val allowed = linkedMapOf<String, String>()
        requestHeaders.forEach { (k, v) ->
            val lower = k.lowercase(Locale.ROOT)
            if (lower == "referer" || lower == "origin" || lower == "user-agent") {
                if (v.isNotBlank()) allowed[k] = v
            }
        }
        return DeepStreamExtractor.buildPlaybackHeaders(
            sourcePageUrl = fallbackPageUrl,
            userAgent = fallbackUserAgent,
            existingHeaders = allowed
        )
    }

    private fun decodeEvaluateJsString(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            JSONTokener(raw).nextValue()?.toString()
        } catch (_: Exception) {
            raw.trim('"')
        }
    }

    private fun emptyBlockedResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            403,
            "Blocked by Vertex Security Policy",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    companion object {
        private val DOM_AND_MEDIA_PROBE_JS = """
            (function() {
              try {
                var media = [];
                var iframes = [];
                var seen = {};
                function addMedia(u) {
                  if (!u || typeof u !== 'string') return;
                  var t = u.trim();
                  if (!t || t.indexOf('blob:') === 0 || t.indexOf('data:') === 0) return;
                  if (!seen[t]) { seen[t] = 1; media.push(t); }
                }
                function addIframe(s) {
                  if (!s || typeof s !== 'string') return;
                  var t = s.trim();
                  if (!t || t.indexOf('about:') === 0 || t.indexOf('javascript:') === 0) return;
                  if (!seen['if:' + t]) { seen['if:' + t] = 1; iframes.push(t); }
                }
                function scanRoot(root, depth) {
                  if (!root || depth > 3) return;
                  try {
                    root.querySelectorAll('video, audio, source').forEach(function(el) {
                      addMedia(el.currentSrc || el.src || el.getAttribute('data-src') || el.getAttribute('data-file') || el.getAttribute('data-hls'));
                    });
                    root.querySelectorAll('iframe, embed').forEach(function(el) {
                      addIframe(el.src || el.getAttribute('data-src') || el.getAttribute('data-embed') || el.getAttribute('data-lazy-src'));
                      try {
                        if (el.tagName === 'IFRAME' && el.contentDocument) {
                          scanRoot(el.contentDocument, depth + 1);
                        }
                      } catch (crossOriginErr) {}
                    });
                    var allEls = root.querySelectorAll('*');
                    for (var i = 0; i < allEls.length && i < 600; i++) {
                      if (allEls[i].shadowRoot) {
                        scanRoot(allEls[i].shadowRoot, depth + 1);
                      }
                    }
                  } catch (scanErr) {}
                }
                scanRoot(document, 0);
                try {
                  if (typeof window.jwplayer === 'function') {
                    var jw = window.jwplayer();
                    if (jw && typeof jw.getPlaylist === 'function') {
                      var pl = jw.getPlaylist() || [];
                      for (var p = 0; p < pl.length; p++) {
                        addMedia(pl[p].file);
                        var srcs = pl[p].sources || [];
                        for (var s = 0; s < srcs.length; s++) addMedia(srcs[s].file || srcs[s].src);
                      }
                    }
                  }
                } catch (jwErr) {}
                try {
                  if (window.videojs && typeof window.videojs.getAllPlayers === 'function') {
                    var vjsPlayers = window.videojs.getAllPlayers() || [];
                    for (var v = 0; v < vjsPlayers.length; v++) {
                      if (typeof vjsPlayers[v].currentSrc === 'function') addMedia(vjsPlayers[v].currentSrc());
                      if (typeof vjsPlayers[v].currentSources === 'function') {
                        var vs = vjsPlayers[v].currentSources() || [];
                        for (var k = 0; k < vs.length; k++) addMedia(vs[k].src);
                      }
                    }
                  }
                } catch (vjsErr) {}
                try {
                  if (window.player) {
                    if (typeof window.player.source === 'string') addMedia(window.player.source);
                    if (window.player.source && window.player.source.sources) {
                      window.player.source.sources.forEach(function(it) { addMedia(it.src || it.file); });
                    }
                    if (typeof window.player.currentSrc === 'function') addMedia(window.player.currentSrc());
                  }
                } catch (plyrErr) {}
                if (window.performance && performance.getEntriesByType) {
                  performance.getEntriesByType('resource').forEach(function(e) {
                    if (e && e.name) addMedia(e.name);
                  });
                }
                return JSON.stringify({ mediaUrls: media.slice(0, 100), iframes: iframes.slice(0, 20) });
              } catch (err) {
                return JSON.stringify({ mediaUrls: [], iframes: [] });
              }
            })();
        """.trimIndent()
    }
}
