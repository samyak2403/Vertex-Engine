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
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.UrlValidationResult
import com.vertex.providerengine.network.UrlValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.coroutines.resume

data class SpaRenderResult(
    val renderedHtml: String,
    val observedJsonEndpoints: List<String> = emptyList(),
    val observedManifestUrls: List<String> = emptyList(),
    val blockedRequestsCount: Int = 0
)

/**
 * Pluggable interface so JVM tests can mock SPA rendering while Android runtime uses
 * the strictly sandboxed headless WebView inspector.
 */
interface SpaPageRenderer {
    suspend fun renderPage(
        url: String,
        policy: NetworkSecurityPolicy,
        userAgent: String,
        timeoutMs: Long = 8_000L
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

        val observedJsonUrls = CopyOnWriteArraySet<String>()
        val observedManifests = CopyOnWriteArraySet<String>()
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
                    mediaPlaybackRequiresUserGesture = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    userAgentString = userAgent
                }
            }

            try {
                CookieManager.getInstance().setAcceptCookie(false)
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
            } catch (_: Exception) {
                // Ignore if WebView cookie manager is unavailable in headless test env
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

                            val lower = reqUrl.substringBefore('?').lowercase(Locale.ROOT)
                            val accept = request?.requestHeaders?.entries
                                ?.firstOrNull { it.key.equals("Accept", ignoreCase = true) }
                                ?.value?.lowercase(Locale.ROOT).orEmpty()

                            when {
                                lower.endsWith(".m3u8") || lower.endsWith(".m3u") || lower.endsWith(".mpd") || lower.endsWith(".mp4") -> {
                                    observedManifests.add(reqUrl)
                                }
                                lower.endsWith(".json") ||
                                    lower.contains("/api/") ||
                                    lower.contains("/graphql") ||
                                    lower.contains("/wp-json/") ||
                                    accept.contains("application/json") -> {
                                    observedJsonUrls.add(reqUrl)
                                }
                                lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                                    lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".woff2") ||
                                    lower.endsWith(".ttf") -> {
                                    // Skip heavy binary asset downloads in headless inspection
                                    return emptyBlockedResponse()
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

                    webView.loadUrl(initialCheck.normalized.normalizedUrl)
                }
            } ?: false

            if (!pageLoaded) return@withContext null

            // Allow brief hydration window for SPA frameworks (React/Next/Nuxt/Vue) to populate DOM nodes
            delay(1_100L)

            val renderedDom = withTimeoutOrNull(2_500L) {
                suspendCancellableCoroutine<String?> { cont ->
                    webView.evaluateJavascript("(function(){return document.documentElement.outerHTML;})()") { rawResult ->
                        val unescaped = decodeEvaluateJsString(rawResult)
                        if (cont.isActive) {
                            cont.resume(unescaped)
                        }
                    }
                }
            }

            if (renderedDom.isNullOrBlank()) return@withContext null

            SpaRenderResult(
                renderedHtml = renderedDom,
                observedJsonEndpoints = observedJsonUrls.toList().take(8),
                observedManifestUrls = observedManifests.toList().take(8),
                blockedRequestsCount = blockedCount
            )
        } catch (_: Exception) {
            null
        } finally {
            try {
                webView?.stopLoading()
                webView?.clearHistory()
                webView?.clearCache(true)
                webView?.destroy()
            } catch (_: Exception) {
            }
        }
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
}
