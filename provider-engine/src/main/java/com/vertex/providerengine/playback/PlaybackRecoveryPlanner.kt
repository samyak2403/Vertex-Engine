package com.vertex.providerengine.playback

import com.vertex.providerengine.models.MediaStream
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.parser.DeepStreamExtractor

enum class PlaybackErrorKind {
    HTTP_AUTH_OR_FORBIDDEN,
    HTTP_NOT_FOUND,
    HTTP_SERVER_OR_RATE_LIMIT,
    PARSING_OR_FORMAT,
    NETWORK_TRANSIENT,
    DECODER_OR_OTHER
}

enum class HeaderStrategy {
    ORIGINAL,
    NO_ORIGIN,
    BARE_UA_ONLY,
    ALT_USER_AGENT
}

enum class MimeOverrideMode {
    FROM_STREAM_FORMAT,
    FORCE_HLS,
    FORCE_DASH,
    AUTO_DETECT
}

data class PlaybackAttemptConfig(
    val stream: MediaStream,
    val headers: Map<String, String>,
    val headerStrategy: HeaderStrategy = HeaderStrategy.ORIGINAL,
    val mimeOverrideMode: MimeOverrideMode = MimeOverrideMode.FROM_STREAM_FORMAT,
    val allowChunklessPreparation: Boolean = true,
    val syncCookiesBeforeRetry: Boolean = false,
    val retryDelayMs: Long = 0L,
    val resumePositionMs: Long = 0L,
    val attemptNumber: Int = 0,
    val statusLabel: String = ""
)

sealed class RecoveryDecision {
    data class RetryCurrentStream(
        val config: PlaybackAttemptConfig,
        val reason: String
    ) : RecoveryDecision()

    data class FailoverToStream(
        val nextStream: MediaStream,
        val config: PlaybackAttemptConfig,
        val reason: String
    ) : RecoveryDecision()

    data class Exhausted(
        val finalMessage: String,
        val trace: List<String>
    ) : RecoveryDecision()
}

/**
 * Deterministic, loop-free self-healing recovery state machine for Media3 playback.
 *
 * On playback failure, systematically heals:
 * 1. WebView session cookie sync (401/403)
 * 2. Header profile mutations (strip Origin -> bare UA -> alternate UA profile)
 * 3. Format/MIME re-probing (chunkless preparation toggle -> HLS -> DASH -> auto-detect)
 * 4. Bounded transient network retries preserving playback position
 * 5. Automatic failover to the next non-DRM playable stream candidate
 * 6. Clean exhaustion with full diagnostic trace for Live Sniffer escalation
 */
class PlaybackRecoveryPlanner(
    allStreams: List<MediaStream>,
    initialStream: MediaStream
) {
    private val playableCandidates: List<MediaStream> = allStreams
        .filter { DeepStreamExtractor.isPlayableDirectFormat(it.format) && it.drmInformation?.isProtected != true }
        .distinctBy { it.url }

    private val failedStreamUrls = linkedSetOf<String>()
    private val traceEntries = mutableListOf<String>()

    private var activeStream: MediaStream = initialStream
    private var activeConfig: PlaybackAttemptConfig = buildInitialConfig(initialStream, resumePositionMs = 0L)
    private var triedStrategies = linkedSetOf(strategyKey(activeConfig))
    private var cookieSynced = false
    private var transientRetries = 0
    private var attemptsOnCurrentStream = 0

    fun currentConfig(): PlaybackAttemptConfig = activeConfig

    fun traceLog(): List<String> = traceEntries.toList()

    fun failedUrls(): Set<String> = failedStreamUrls.toSet()

    fun onPlaybackReady() {
        // Reset transient retry budget once playback actually renders frames/audio
        transientRetries = 0
    }

    fun onPlaybackError(
        errorKind: PlaybackErrorKind,
        httpStatus: Int? = null,
        currentPositionMs: Long = 0L,
        errorDetail: String? = null
    ): RecoveryDecision {
        val safePosition = currentPositionMs.coerceAtLeast(0L)
        val detailNote = buildString {
            append(activeStream.server)
            append(": ")
            append(errorKind.name)
            if (httpStatus != null) append(" (HTTP $httpStatus)")
            if (!errorDetail.isNullOrBlank()) append(" — ${errorDetail.take(80)}")
        }
        traceEntries.add(detailNote)

        // 404/410 means the stream URL itself is gone — immediately fail over instead of retrying it
        if (errorKind == PlaybackErrorKind.HTTP_NOT_FOUND) {
            return failoverToNextStream(
                resumePositionMs = safePosition,
                exhaustionDetail = "Stream endpoint returned HTTP ${httpStatus ?: 404}."
            )
        }

        if (attemptsOnCurrentStream < MAX_ATTEMPTS_PER_STREAM) {
            val nextAttempt = planNextAttemptForCurrentStream(errorKind, safePosition)
            if (nextAttempt != null) {
                attemptsOnCurrentStream++
                activeConfig = nextAttempt
                triedStrategies.add(strategyKey(nextAttempt))
                traceEntries.add("Auto-heal #${attemptsOnCurrentStream}: ${nextAttempt.statusLabel}")
                return RecoveryDecision.RetryCurrentStream(
                    config = nextAttempt,
                    reason = nextAttempt.statusLabel
                )
            }
        }

        return failoverToNextStream(
            resumePositionMs = safePosition,
            exhaustionDetail = errorDetail ?: "Stream could not be recovered (${errorKind.name})."
        )
    }

    private fun planNextAttemptForCurrentStream(
        errorKind: PlaybackErrorKind,
        resumePositionMs: Long
    ): PlaybackAttemptConfig? {
        return when (errorKind) {
            PlaybackErrorKind.HTTP_AUTH_OR_FORBIDDEN -> {
                if (!cookieSynced) {
                    cookieSynced = true
                    return activeConfig.copy(
                        syncCookiesBeforeRetry = true,
                        retryDelayMs = 150L,
                        resumePositionMs = resumePositionMs,
                        attemptNumber = attemptsOnCurrentStream + 1,
                        statusLabel = "Syncing browser session cookies…"
                    )
                }
                tryNextHeaderStrategy(resumePositionMs)
            }

            PlaybackErrorKind.PARSING_OR_FORMAT -> {
                // First try disabling HLS chunkless preparation if HLS
                val isHlsContext = activeConfig.mimeOverrideMode == MimeOverrideMode.FORCE_HLS ||
                    (activeConfig.mimeOverrideMode == MimeOverrideMode.FROM_STREAM_FORMAT && activeStream.format == StreamFormat.HLS)
                if (isHlsContext && activeConfig.allowChunklessPreparation) {
                    val candidate = activeConfig.copy(
                        allowChunklessPreparation = false,
                        syncCookiesBeforeRetry = false,
                        retryDelayMs = 150L,
                        resumePositionMs = resumePositionMs,
                        attemptNumber = attemptsOnCurrentStream + 1,
                        statusLabel = "Retrying HLS with full segment probing…"
                    )
                    if (strategyKey(candidate) !in triedStrategies) return candidate
                }
                // Next try alternate MIME overrides (HLS <-> DASH <-> Auto-Detect)
                tryNextMimeMode(resumePositionMs)
                    ?: tryNextHeaderStrategy(resumePositionMs)
            }

            PlaybackErrorKind.NETWORK_TRANSIENT,
            PlaybackErrorKind.HTTP_SERVER_OR_RATE_LIMIT -> {
                if (transientRetries < MAX_TRANSIENT_RETRIES) {
                    transientRetries++
                    val delayMs = if (transientRetries == 1) 600L else 1_400L
                    return activeConfig.copy(
                        syncCookiesBeforeRetry = false,
                        retryDelayMs = delayMs,
                        resumePositionMs = resumePositionMs,
                        attemptNumber = attemptsOnCurrentStream + 1,
                        statusLabel = "Reconnecting (attempt $transientRetries/$MAX_TRANSIENT_RETRIES)…"
                    )
                }
                null
            }

            PlaybackErrorKind.DECODER_OR_OTHER -> {
                val isHlsContext = activeConfig.mimeOverrideMode == MimeOverrideMode.FORCE_HLS ||
                    (activeConfig.mimeOverrideMode == MimeOverrideMode.FROM_STREAM_FORMAT && activeStream.format == StreamFormat.HLS)
                if (isHlsContext && activeConfig.allowChunklessPreparation) {
                    val candidate = activeConfig.copy(
                        allowChunklessPreparation = false,
                        syncCookiesBeforeRetry = false,
                        retryDelayMs = 150L,
                        resumePositionMs = resumePositionMs,
                        attemptNumber = attemptsOnCurrentStream + 1,
                        statusLabel = "Switching to deep HLS decoder init…"
                    )
                    if (strategyKey(candidate) !in triedStrategies) return candidate
                }
                if (activeConfig.mimeOverrideMode != MimeOverrideMode.AUTO_DETECT) {
                    val autoCandidate = activeConfig.copy(
                        mimeOverrideMode = MimeOverrideMode.AUTO_DETECT,
                        syncCookiesBeforeRetry = false,
                        retryDelayMs = 150L,
                        resumePositionMs = resumePositionMs,
                        attemptNumber = attemptsOnCurrentStream + 1,
                        statusLabel = "Retrying with automatic format detection…"
                    )
                    if (strategyKey(autoCandidate) !in triedStrategies) return autoCandidate
                }
                null
            }

            PlaybackErrorKind.HTTP_NOT_FOUND -> null
        }
    }

    private fun tryNextHeaderStrategy(resumePositionMs: Long): PlaybackAttemptConfig? {
        val order = listOf(
            HeaderStrategy.NO_ORIGIN to "Retrying without Origin header…",
            HeaderStrategy.BARE_UA_ONLY to "Retrying with clean User-Agent (no Referer)…",
            HeaderStrategy.ALT_USER_AGENT to "Retrying with alternate browser User-Agent…"
        )
        for ((strategy, label) in order) {
            val mutatedHeaders = buildHeadersForStrategy(activeStream.headers, strategy)
            if (mutatedHeaders == activeConfig.headers && strategy != HeaderStrategy.ALT_USER_AGENT) {
                continue
            }
            val candidate = activeConfig.copy(
                headers = mutatedHeaders,
                headerStrategy = strategy,
                syncCookiesBeforeRetry = false,
                retryDelayMs = 200L,
                resumePositionMs = resumePositionMs,
                attemptNumber = attemptsOnCurrentStream + 1,
                statusLabel = label
            )
            if (strategyKey(candidate) !in triedStrategies) {
                return candidate
            }
        }
        return null
    }

    private fun tryNextMimeMode(resumePositionMs: Long): PlaybackAttemptConfig? {
        val candidatesOrder = when (activeStream.format) {
            StreamFormat.HLS -> listOf(
                MimeOverrideMode.AUTO_DETECT to "Re-probing as progressive/auto format…",
                MimeOverrideMode.FORCE_DASH to "Re-probing as DASH manifest…"
            )
            StreamFormat.DASH -> listOf(
                MimeOverrideMode.AUTO_DETECT to "Re-probing with auto container detection…",
                MimeOverrideMode.FORCE_HLS to "Re-probing as HLS playlist…"
            )
            else -> listOf(
                MimeOverrideMode.FORCE_HLS to "Re-probing extensionless stream as HLS…",
                MimeOverrideMode.FORCE_DASH to "Re-probing stream as DASH…",
                MimeOverrideMode.AUTO_DETECT to "Re-probing with auto format detection…"
            )
        }
        for ((mode, label) in candidatesOrder) {
            val candidate = activeConfig.copy(
                mimeOverrideMode = mode,
                syncCookiesBeforeRetry = false,
                retryDelayMs = 150L,
                resumePositionMs = resumePositionMs,
                attemptNumber = attemptsOnCurrentStream + 1,
                statusLabel = label
            )
            if (strategyKey(candidate) !in triedStrategies) {
                return candidate
            }
        }
        return null
    }

    private fun failoverToNextStream(
        resumePositionMs: Long,
        exhaustionDetail: String
    ): RecoveryDecision {
        failedStreamUrls.add(activeStream.url)
        val next = playableCandidates.firstOrNull { candidate ->
            candidate.url !in failedStreamUrls
        }
        if (next != null) {
            activeStream = next
            activeConfig = buildInitialConfig(next, resumePositionMs = resumePositionMs)
            triedStrategies = linkedSetOf(strategyKey(activeConfig))
            cookieSynced = false
            transientRetries = 0
            attemptsOnCurrentStream = 0
            val reason = "Auto-switched to backup stream: ${next.server}"
            traceEntries.add(reason)
            return RecoveryDecision.FailoverToStream(
                nextStream = next,
                config = activeConfig.copy(statusLabel = reason),
                reason = reason
            )
        }
        val finalMsg = "All ${failedStreamUrls.size} playable stream(s) exhausted after auto-healing. $exhaustionDetail"
        traceEntries.add(finalMsg)
        return RecoveryDecision.Exhausted(
            finalMessage = finalMsg,
            trace = traceEntries.toList()
        )
    }

    private fun buildInitialConfig(stream: MediaStream, resumePositionMs: Long): PlaybackAttemptConfig {
        return PlaybackAttemptConfig(
            stream = stream,
            headers = stream.headers,
            headerStrategy = HeaderStrategy.ORIGINAL,
            mimeOverrideMode = MimeOverrideMode.FROM_STREAM_FORMAT,
            allowChunklessPreparation = true,
            syncCookiesBeforeRetry = false,
            retryDelayMs = 0L,
            resumePositionMs = resumePositionMs,
            attemptNumber = 0,
            statusLabel = ""
        )
    }

    private fun strategyKey(config: PlaybackAttemptConfig): String {
        return "${config.headerStrategy.name}|${config.mimeOverrideMode.name}|${config.allowChunklessPreparation}"
    }

    companion object {
        const val MAX_ATTEMPTS_PER_STREAM = 6
        const val MAX_TRANSIENT_RETRIES = 2

        fun buildHeadersForStrategy(
            originalHeaders: Map<String, String>,
            strategy: HeaderStrategy
        ): Map<String, String> {
            return when (strategy) {
                HeaderStrategy.ORIGINAL -> originalHeaders
                HeaderStrategy.NO_ORIGIN -> originalHeaders.filterKeys { !it.equals("Origin", ignoreCase = true) }
                HeaderStrategy.BARE_UA_ONLY -> originalHeaders.filterKeys { it.equals("User-Agent", ignoreCase = true) }
                HeaderStrategy.ALT_USER_AGENT -> {
                    val currentUa = originalHeaders.entries
                        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                        ?.value.orEmpty()
                    val isDesktop = currentUa.contains("Windows NT", ignoreCase = true) ||
                        currentUa.contains("Macintosh", ignoreCase = true)
                    val nextUa = if (isDesktop) {
                        UserAgentProfile.ANDROID_CHROME.headerValue
                    } else {
                        UserAgentProfile.DESKTOP_CHROME.headerValue
                    }
                    val mutated = linkedMapOf<String, String>()
                    originalHeaders.forEach { (k, v) ->
                        if (!k.equals("Origin", ignoreCase = true) && !k.equals("User-Agent", ignoreCase = true)) {
                            mutated[k] = v
                        }
                    }
                    mutated["User-Agent"] = nextUa
                    mutated
                }
            }
        }
    }
}
