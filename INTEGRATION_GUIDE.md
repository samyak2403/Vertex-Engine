# Vertex Provider Engine — Step-by-Step Integration Guide

This guide explains how to add and use the reusable `:provider-engine` Android library module from this project inside **any other Android (Kotlin / Jetpack Compose / View-based)** project.

`provider-engine` is UI-independent and includes:
- Dynamic website discovery (HTML, JSON-LD, Open Graph, Next.js/Nuxt hydration, RSS/Atom, Sitemaps, WordPress REST, M3U/HLS)
- Universal category & sub-category discovery with category-card detection
- Multi-stage HTTP 404 self-healing (trailing-slash normalization, route prefix healing, live search recovery, WebView SPA fallback)
- 5-stage stream resolver (direct HLS/DASH/MP4, packed JS & script unpacking, recursive iframe unwrapping, headless WebView sniffer)
- Vertex / GitHub `manifest.json` & `.vertex.json` bundle import/export
- Built-in Room SQLite persistence & response caching

---

## 1. Requirements & Compatibility

| Requirement | Value |
| --- | --- |
| **Minimum Android SDK** | `minSdk 24` (Android 7.0+) |
| **Java / JVM Target** | Java 11 (`sourceCompatibility` / `targetCompatibility = JavaVersion.VERSION_11`) |
| **JDK for JitPack Builds** | OpenJDK 21 (configured in `jitpack.yml`) |
| **Language** | Kotlin + Kotlin Coroutines |
| **Required Permissions** | `INTERNET`, `ACCESS_NETWORK_STATE` |

---

## 2. Choose an Integration Method

| Method | Best For | Transitive Deps Auto-Resolved? |
| --- | --- | --- |
| **Method 1: Local Gradle Module** | Full source control, editing parsers, multi-module monorepos | Yes |
| **Method 2: GitHub + JitPack** | Clean versioned dependency shared across separate repos | Yes |
| **Method 3: Compiled `.aar` File** | Offline drop-in binary without copying source code | No (add transitive deps in Step 3.4) |

---

### Method 1: Copy `:provider-engine` as a Local Gradle Module (Fastest)

#### Step 1.1 — Copy the module folder
Copy the entire `provider-engine/` directory from this repository into the root directory of your other Android project:

```text
YourOtherApp/
├── app/
├── provider-engine/      <-- copied here
├── gradle/libs.versions.toml
├── settings.gradle.kts
└── build.gradle.kts
```

#### Step 1.2 — Register the module in `settings.gradle.kts`
Open your other project's root `settings.gradle.kts` and include `:provider-engine`:

```kotlin
include(":app")
include(":provider-engine")
```

#### Step 1.3 — Ensure required plugins and version catalog entries exist
`provider-engine/build.gradle.kts` uses these plugins and libraries from `gradle/libs.versions.toml` (or replace them with direct strings if your project does not use a version catalog):

- **Plugins**: `android-library`, `kotlin-serialization`, `google-devtools-ksp`
- **Libraries**:
  - `kotlinx-coroutines-core` (`org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2`)
  - `kotlinx-coroutines-android` (`org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2`)
  - `kotlinx-serialization-json` (`org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0`)
  - `androidx-core-ktx` (`androidx.core:core-ktx:1.18.0`)
  - `okhttp` (`com.squareup.okhttp3:okhttp:4.10.0`)
  - `jsoup` (`org.jsoup:jsoup:1.18.3`)
  - `androidx-room-runtime`, `androidx-room-ktx`, `androidx-room-compiler` (`androidx.room:room-*:2.7.0`)

Make sure your root `build.gradle.kts` declares the KSP and Kotlin Serialization plugins with `apply false` matching your project's Kotlin version.

#### Step 1.4 — Add the module dependency in `app/build.gradle.kts`

```kotlin
dependencies {
    implementation(project(":provider-engine"))
}
```

Sync Gradle and you are ready for **Section 3 (AndroidManifest Setup)**.

---

### Method 2: Add via GitHub & JitPack (Recommended for Separate Repos)

This repository is already pre-configured for JitPack (`jitpack.yml` + `maven-publish` in `provider-engine/build.gradle.kts`).

#### Step 2.1 — Publish a GitHub release (one-time)
1. Push this project to your GitHub repository (e.g. `https://github.com/<YourUser>/<YourRepo>`).
2. Create a Git tag or GitHub Release (for example `v1.0.0`).
3. Visit `https://jitpack.io/#<YourUser>/<YourRepo>` and verify the build succeeds.
   - Optional local check before pushing:
     ```bash
     gradle :provider-engine:publishReleasePublicationToMavenLocal
     ```

#### Step 2.2 — Add JitPack repository in your other project's `settings.gradle.kts`

```kotlin
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

#### Step 2.3 — Add the dependency in your other project's `app/build.gradle.kts`

```kotlin
dependencies {
    implementation("com.github.<YourUser>.<YourRepo>:provider-engine:v1.0.0")
}
```

> **Note:** Replace `<YourUser>`, `<YourRepo>`, and `v1.0.0` with your actual GitHub username, repository name, and release tag.

---

### Method 3: Export & Drop In a Compiled `.aar` File

#### Step 3.1 — Build the release `.aar` from this project
Run from the root of this project:

```bash
gradle :provider-engine:assembleRelease
```

The generated file will be at:
```text
provider-engine/build/outputs/aar/provider-engine-release.aar
```

#### Step 3.2 — Copy the `.aar` into your other project
Copy `provider-engine-release.aar` into `YourOtherApp/app/libs/provider-engine-release.aar`.

#### Step 3.3 — Add the `.aar` and required transitive dependencies in `app/build.gradle.kts`
Because a local `.aar` does **not** carry Maven POM metadata, you **must** declare its runtime dependencies in your host app's `app/build.gradle.kts`:

```kotlin
dependencies {
    implementation(files("libs/provider-engine-release.aar"))

    // Required transitive dependencies for local .aar usage
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("com.squareup.okhttp3:okhttp:4.10.0")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("androidx.room:room-runtime:2.7.0")
    implementation("androidx.room:room-ktx:2.7.0")
}
```

---

## 3. AndroidManifest, Network Security & Optional Playback Setup

### Step 3.1 — Add required permissions (`app/src/main/AndroidManifest.xml`)

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />

    <application ...>
        ...
    </application>
</manifest>
```

### Step 3.2 — ProGuard / R8
No extra ProGuard rules are needed! `provider-engine` bundles `consumer-rules.pro`, which automatically preserves `kotlinx.serialization` serializers for all engine models when `isMinifyEnabled = true`.

### Step 3.3 — Optional: Media3 ExoPlayer for Playing Extracted Streams
If your other app plays the returned HLS (`.m3u8`), DASH (`.mpd`), or MP4 streams natively, add Media3 to `app/build.gradle.kts`:

```kotlin
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
}
```

---

## 4. Quickstart Kotlin Code

### Step 4.1 — Create a Singleton Engine Instance

Create **one** `VertexProviderEngine` per app process (in your `Application` class or Hilt/Koin/AppContainer) so the OkHttp pool, cookie jar, Room cache, and provider registry are shared everywhere:

```kotlin
package com.yourapp

import android.app.Application
import com.vertex.providerengine.VertexProviderEngine

class MyApplication : Application() {

    lateinit var providerEngine: VertexProviderEngine
        private set

    override fun onCreate() {
        super.onCreate()
        providerEngine = VertexProviderEngine.create(applicationContext)
    }
}
```

### Step 4.2 — Discover Any Website & Save the Provider

Call this inside a coroutine (`viewModelScope.launch` or `lifecycleScope.launch`):

```kotlin
import com.vertex.providerengine.VertexProviderEngine
import com.vertex.providerengine.models.WebViewMode
import com.vertex.providerengine.provider.DiscoveryOptions
import com.vertex.providerengine.provider.Provider

suspend fun addWebsiteProvider(
    engine: VertexProviderEngine,
    websiteUrl: String
): Provider? {
    val options = DiscoveryOptions(
        allowHttp = false, // set true only if the site uses plain HTTP
        webViewMode = WebViewMode.AUTO_SPA_FALLBACK,
        inspectSitemap = true,
        inspectFeeds = true,
        inspectJsonHints = true
    )

    val discoveryResult = engine.discoveryEngine.discover(
        rawUrl = websiteUrl,
        options = options,
        onStageProgress = { stages ->
            // Optional: show live progress in UI
            val latest = stages.lastOrNull()
            println("Discovery stage: ${latest?.stage} -> ${latest?.status}")
        }
    )

    val report = discoveryResult.data ?: return null
    val config = engine.discoveryEngine.toProviderConfig(report, options)

    // Persist in Room and register in memory
    engine.configStore.save(config)
    return engine.registry.registerFromConfig(config)
}
```

### Step 4.3 — Reload Saved Providers on App Restart

```kotlin
suspend fun loadOrGetProvider(
    engine: VertexProviderEngine,
    providerId: String
): Provider? {
    engine.registry.getById(providerId)?.let { return it }
    val savedConfig = engine.configStore.getById(providerId) ?: return null
    return engine.registry.registerFromConfig(savedConfig)
}
```

### Step 4.4 — Browse Catalogs, Categories, Posts & Search

```kotlin
import com.vertex.providerengine.models.MediaPost
import com.vertex.providerengine.provider.Provider

suspend fun browseProvider(provider: Provider) {
    // 1. Load home & discovered categories / genres
    val catalogRes = provider.getCatalog()
    val catalogs = catalogRes.data.orEmpty()
    val genres = catalogs.filter { it.isGenre }
    val sections = catalogs.filterNot { it.isGenre }

    // 2. Load posts for the first category (or pass provider.config.baseUrl for Home)
    val selectedFilter = sections.firstOrNull()?.filter ?: provider.config.baseUrl
    val page1 = provider.getPosts(filter = selectedFilter, page = 1)
    val items: List<MediaPost> = page1.data?.items.orEmpty()

    // 3. Handle category cards vs. single video/movie cards
    for (post in items) {
        if (post.isCategoryCard) {
            // Drill into sub-category videos instead of opening Media Details
            val subVideos = provider.getPosts(filter = post.contentUrl, page = 1)
            println("Category '${post.title}' has ${subVideos.data?.items?.size ?: 0} items")
        } else {
            println("Media item: ${post.title} -> ${post.contentUrl}")
        }
    }

    // 4. Search the website
    val searchRes = provider.search(query = "Action", page = 1)
    println("Search found ${searchRes.data?.items?.size ?: 0} matches")
}
```

### Step 4.5 — Load Media Details (with 404 Recovery), Episodes & Playable Streams

```kotlin
import com.vertex.providerengine.models.StreamFormat
import com.vertex.providerengine.provider.Provider

suspend fun inspectAndPlayItem(
    provider: Provider,
    contentUrl: String,
    fallbackTitle: String
) {
    // 1. Fetch metadata (passing fallbackTitle enables automatic 404 search/route healing)
    val metaRes = provider.getMetadata(contentUrl = contentUrl, fallbackTitle = fallbackTitle)
    val meta = metaRes.data
    if (meta != null) {
        if (meta.isCategoryListing && meta.listingPosts.isNotEmpty()) {
            // Page was actually a category listing; display meta.listingPosts as a grid
            println("Detected category listing with ${meta.listingPosts.size} videos")
            return
        }
        println("Title: ${meta.title} | IMDb: ${meta.imdbId} | Groups: ${meta.linkList.size}")
    }

    // 2. Fetch episodes (for series pages)
    val episodesRes = provider.getEpisodes(seasonUrl = meta?.sourceUrl ?: contentUrl)
    println("Episodes found: ${episodesRes.data?.size ?: 0}")

    // 3. Resolve playable streams (HLS, DASH, MP4, or Web Player EMBED fallback)
    val streamsRes = provider.getStreams(contentUrl = meta?.sourceUrl ?: contentUrl)
    val streams = streamsRes.data.orEmpty()
    val bestDirectStream = streams.firstOrNull {
        it.format in setOf(StreamFormat.HLS, StreamFormat.DASH, StreamFormat.MP4)
    }

    if (bestDirectStream != null) {
        // IMPORTANT: Always attach bestDirectStream.headers (Referer, Origin, User-Agent)
        // to your ExoPlayer / OkHttpDataSource so protected CDNs do not return HTTP 403!
        println("Play URL: ${bestDirectStream.url}")
        println("Headers: ${bestDirectStream.headers}")
    } else {
        val embed = streams.firstOrNull { it.format == StreamFormat.EMBED }
        println("No direct manifest exposed statically; open in WebView: ${embed?.url ?: contentUrl}")
    }
}
```

### Step 4.6 — Pass Required Stream Headers to Media3 ExoPlayer (Optional)

```kotlin
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.vertex.providerengine.VertexProviderEngine
import com.vertex.providerengine.models.MediaStream

fun buildPlayerForStream(
    context: Context,
    engine: VertexProviderEngine,
    stream: MediaStream
): ExoPlayer {
    val dataSourceFactory = OkHttpDataSource.Factory(engine.httpClient)
        .setDefaultRequestProperties(stream.headers)

    return ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .build()
        .apply {
            setMediaItem(MediaItem.fromUri(stream.url))
            prepare()
            playWhenReady = true
        }
}
```

### Step 4.7 — Import External Vertex / GitHub Manifests (Optional)

```kotlin
import com.vertex.providerengine.VertexProviderEngine

suspend fun importFromGitHubManifest(
    engine: VertexProviderEngine,
    manifestOrRepoUrl: String // e.g. "https://github.com/vertex2029/vertex-providers"
) {
    val previewRes = engine.manifestImporter.fetchManifestPreview(manifestOrRepoUrl)
    val entries = previewRes.data?.entries.orEmpty()

    for (entry in entries) {
        val config = engine.manifestImporter.toProviderConfig(entry) ?: continue
        engine.configStore.save(config)
        engine.registry.registerFromConfig(config)
    }
}
```

### Step 4.8 — Register a Custom Site Adapter (Optional)

```kotlin
import com.vertex.providerengine.models.DiscoveryReport
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.provider.DynamicWebsiteProvider
import com.vertex.providerengine.provider.Provider
import com.vertex.providerengine.provider.ProviderAdapter

class MyCustomSiteAdapter : ProviderAdapter {
    override val adapterId = "my_custom_site"
    override val displayName = "My Custom Site"

    override fun supports(normalizedDomain: String, report: DiscoveryReport?): Boolean {
        return normalizedDomain == "media.example.org"
    }

    override fun create(config: ProviderConfig, requestManager: RequestManager): Provider {
        return DynamicWebsiteProvider(config = config, requestManager = requestManager)
    }
}

// Register once right after VertexProviderEngine.create(applicationContext)
// engine.registerAdapter(MyCustomSiteAdapter())
```

---

## 5. Common Troubleshooting

| Issue | Fix |
| --- | --- |
| **`ClassNotFoundException` when using `.aar`** | Add all transitive dependencies listed in **Step 3.3** (`okhttp`, `jsoup`, `room-runtime`, `room-ktx`, `kotlinx-serialization-json`, `kotlinx-coroutines-*`). |
| **HTTP websites rejected with `SECURITY_BLOCKED`** | Set `allowHttp = true` in `DiscoveryOptions` (and ensure your app's `network_security_config.xml` permits cleartext if targeting HTTP-only hosts). |
| **Streams fail with HTTP 403 in ExoPlayer** | Always pass `stream.headers` (`Referer`, `Origin`, `User-Agent`) into `OkHttpDataSource.Factory(engine.httpClient).setDefaultRequestProperties(stream.headers)`. |
| **KSP / Room build error when copying module** | Align `google-devtools-ksp` version in your other project's `libs.versions.toml` with its Kotlin version. |
| **JavaScript-only SPA returns empty posts** | Keep `webViewMode = WebViewMode.AUTO_SPA_FALLBACK` (default) and initialize the engine with `VertexProviderEngine.create(applicationContext)` so `AndroidSandboxedWebViewRenderer` is active. |
| **Unit testing without Android Context** | Use `VertexProviderEngine.createInMemory(allowLoopbackForTesting = true)` with OkHttp `MockWebServer`. |
