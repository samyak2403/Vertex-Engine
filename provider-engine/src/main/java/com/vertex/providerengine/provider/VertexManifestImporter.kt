package com.vertex.providerengine.provider

import com.vertex.providerengine.models.ErrorCode
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.models.ProviderInfo
import com.vertex.providerengine.models.ProviderResult
import com.vertex.providerengine.models.ProviderStatus
import com.vertex.providerengine.models.UniversalProviderBundle
import com.vertex.providerengine.models.UserAgentProfile
import com.vertex.providerengine.network.DomainNormalizer
import com.vertex.providerengine.network.NetworkSecurityPolicy
import com.vertex.providerengine.network.RequestManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

@Serializable
data class ManifestProviderEntry(
    val id: String,
    val displayName: String,
    val value: String,
    val baseUrl: String? = null,
    val type: String = "global",
    val icon: String? = null,
    val version: String? = null,
    val disabled: Boolean = false,
    val sourceManifestUrl: String = "",
    val bundledConfig: UniversalProviderBundle? = null
)

data class ManifestImportPreview(
    val resolvedManifestUrl: String,
    val entries: List<ManifestProviderEntry>,
    val warnings: List<String> = emptyList()
)

/**
 * Fetches and parses Vertex/Vega `manifest.json`, `providers.json`, `.vertex.json` single-file bundles,
 * and GitHub repository URLs (auto-resolving raw `manifest.json` on main/master branches).
 */
class VertexManifestImporter(
    private val requestManager: RequestManager,
    private val taskEngine: UniversalProviderTaskEngine = UniversalProviderTaskEngine(),
    private val allowLoopbackForTesting: Boolean = false
) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun fetchManifestPreview(
        rawUrl: String,
        allowHttp: Boolean = false
    ): ProviderResult<ManifestImportPreview> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return ProviderResult.failure(
                code = ErrorCode.INVALID_URL,
                message = "Enter a manifest.json, .vertex.json, or GitHub repository URL.",
                source = rawUrl
            )
        }

        val candidateUrls = resolveManifestCandidateUrls(trimmed)
        val policy = NetworkSecurityPolicy(
            allowHttp = allowHttp,
            allowLoopbackForTesting = allowLoopbackForTesting
        )
        val headers = mapOf(
            "User-Agent" to UserAgentProfile.ANDROID_CHROME.headerValue,
            "Accept" to "application/json, text/plain, */*"
        )

        var lastError: com.vertex.providerengine.models.ProviderError? = null
        val warnings = mutableListOf<String>()

        for (candidate in candidateUrls) {
            val res = requestManager.get(
                url = candidate,
                policy = policy,
                customHeaders = headers,
                useCache = false
            )
            if (!res.success || res.data == null) {
                lastError = res.error
                continue
            }

            val finalUrl = res.data.finalUrl
            val body = res.data.body.trim()
            if (!body.startsWith("{") && !body.startsWith("[")) {
                warnings.add("$finalUrl did not return JSON.")
                continue
            }

            val parsed = parseManifestJson(body, finalUrl)
            if (parsed.isNotEmpty()) {
                return ProviderResult.ok(
                    data = ManifestImportPreview(
                        resolvedManifestUrl = finalUrl,
                        entries = parsed,
                        warnings = warnings
                    ),
                    source = finalUrl,
                    warnings = warnings
                )
            }
        }

        return ProviderResult.failure(
            code = lastError?.code ?: ErrorCode.PARSE_ERROR,
            message = lastError?.message ?: "No valid Vertex/Vega manifest.json or .vertex.json providers found at $trimmed.",
            source = trimmed,
            httpStatus = lastError?.httpStatus,
            url = trimmed
        )
    }

    fun parseManifestJson(rawJson: String, sourceUrl: String): List<ManifestProviderEntry> {
        // 1. Check if it is a single-file UniversalProviderBundle (.vertex.json)
        if (rawJson.contains("\"bundleFormat\"") && rawJson.contains("\"providerInfo\"")) {
            val imported = taskEngine.importBundleJson(rawJson)
            if (imported.success && imported.data != null) {
                val bundle = try {
                    json.decodeFromString(UniversalProviderBundle.serializer(), rawJson)
                } catch (_: Exception) {
                    null
                }
                val cfg = imported.data
                return listOf(
                    ManifestProviderEntry(
                        id = cfg.id,
                        displayName = cfg.name,
                        value = cfg.id,
                        baseUrl = cfg.baseUrl,
                        type = "universal-bundle",
                        icon = cfg.lastReport?.providerInfo?.logo,
                        version = bundle?.schemaVersion,
                        disabled = !cfg.enabled,
                        sourceManifestUrl = sourceUrl,
                        bundledConfig = bundle
                    )
                )
            }
        }

        val root = try {
            json.parseToJsonElement(rawJson)
        } catch (_: Exception) {
            return emptyList()
        }

        val itemsArray: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> {
                listOf("providers", "items", "data", "list", "plugins", "extensions")
                    .firstNotNullOfOrNull { key -> root[key] as? JsonArray }
                    ?: JsonArray(listOf(root))
            }
            else -> return emptyList()
        }

        val entries = mutableListOf<ManifestProviderEntry>()
        itemsArray.forEachIndexed { idx, el ->
            val obj = el as? JsonObject ?: return@forEachIndexed
            val displayName = firstString(obj, "display_name", "displayName", "name", "title", "value")
                ?: return@forEachIndexed
            val value = firstString(obj, "value", "id", "slug", "key")
                ?: displayName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "provider_$idx" }
            val rawBaseUrl = firstString(obj, "baseUrl", "base_url", "url", "host", "domain", "site", "homepage")
            val normalizedBaseUrl = rawBaseUrl?.let { normalizePossibleUrl(it) }
            val type = firstString(obj, "type", "category", "region") ?: "global"
            val icon = firstString(obj, "icon", "logo", "image")
            val version = firstString(obj, "version", "ver")
            val disabled = firstBoolean(obj, "disabled") ?: false

            entries.add(
                ManifestProviderEntry(
                    id = "manifest_${value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_]+"), "_")}",
                    displayName = displayName,
                    value = value,
                    baseUrl = normalizedBaseUrl,
                    type = type,
                    icon = icon,
                    version = version,
                    disabled = disabled,
                    sourceManifestUrl = sourceUrl
                )
            )
        }

        return entries.distinctBy { it.value.lowercase(Locale.ROOT) }
    }

    /**
     * Converts a manifest entry into a ready-to-save ProviderConfig.
     */
    fun toProviderConfig(entry: ManifestProviderEntry, allowHttp: Boolean = false): ProviderConfig? {
        if (entry.bundledConfig != null) {
            val bundleJson = taskEngine.exportBundleJson(entry.bundledConfig)
            return taskEngine.importBundleJson(bundleJson).data
        }
        val url = entry.baseUrl?.takeIf { it.isNotBlank() } ?: return null
        val normalized = try {
            DomainNormalizer.normalize(url)
        } catch (_: Exception) {
            return null
        }
        val providerInfo = ProviderInfo(
            id = normalized.providerId,
            name = entry.displayName,
            baseUrl = normalized.baseOrigin,
            normalizedDomain = normalized.canonicalDomain,
            logo = entry.icon,
            description = "Imported from Vertex manifest (${entry.type})",
            status = ProviderStatus.PARTIAL
        )
        return ProviderConfig(
            id = normalized.providerId,
            name = entry.displayName,
            baseUrl = normalized.baseOrigin,
            normalizedDomain = normalized.canonicalDomain,
            adapterId = "generic_dynamic",
            enabled = !entry.disabled,
            allowHttp = allowHttp || normalized.scheme == "http",
            lastReport = com.vertex.providerengine.models.DiscoveryReport(
                providerInfo = providerInfo,
                normalizedBaseUrl = normalized.baseOrigin,
                adapterId = "generic_dynamic",
                isSupported = true
            )
        )
    }

    companion object {
        private val GITHUB_REPO_REGEX = Regex(
            """^https?://(?:www\.)?github\.com/([^/\s]+)/([^/\s#?]+?)(?:\.git)?(?:/tree/([^/\s#?]+))?/?$""",
            RegexOption.IGNORE_CASE
        )

        private val GITHUB_BLOB_REGEX = Regex(
            """^https?://(?:www\.)?github\.com/([^/\s]+)/([^/\s]+)/blob/([^/\s]+)/(.+)$""",
            RegexOption.IGNORE_CASE
        )

        fun resolveManifestCandidateUrls(rawUrl: String): List<String> {
            val trimmed = rawUrl.trim()
            val blobMatch = GITHUB_BLOB_REGEX.matchEntire(trimmed)
            if (blobMatch != null) {
                val (owner, repo, branch, path) = blobMatch.destructured
                return listOf("https://raw.githubusercontent.com/$owner/$repo/$branch/$path")
            }

            val repoMatch = GITHUB_REPO_REGEX.matchEntire(trimmed)
            if (repoMatch != null) {
                val owner = repoMatch.groupValues[1]
                val repo = repoMatch.groupValues[2]
                val explicitBranch = repoMatch.groupValues[3].takeIf { it.isNotBlank() }
                val branches = listOfNotNull(explicitBranch, "main", "master").distinct()
                val filenames = listOf("manifest.json", "providers.json", "vertex.json")
                return branches.flatMap { branch ->
                    filenames.map { file ->
                        "https://raw.githubusercontent.com/$owner/$repo/$branch/$file"
                    }
                }
            }

            val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                trimmed
            } else {
                "https://$trimmed"
            }
            return listOf(withScheme)
        }

        private fun normalizePossibleUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val candidate = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                trimmed
            } else if (trimmed.contains('.') && !trimmed.contains(' ')) {
                "https://$trimmed"
            } else {
                return null
            }
            return try {
                DomainNormalizer.normalize(candidate).normalizedUrl
            } catch (_: Exception) {
                null
            }
        }

        private fun firstString(obj: JsonObject, vararg keys: String): String? {
            for (k in keys) {
                val v = (obj[k] as? JsonPrimitive)?.contentOrNull?.trim()
                if (!v.isNullOrBlank()) return v
            }
            return null
        }

        private fun firstBoolean(obj: JsonObject, vararg keys: String): Boolean? {
            for (k in keys) {
                val v = (obj[k] as? JsonPrimitive)?.booleanOrNull
                if (v != null) return v
            }
            return null
        }
    }
}
