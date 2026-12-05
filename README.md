# Vertex Engine — Dynamic Media Provider Engine for Android

A production-ready, reusable Android library module (`:provider-engine`) and Jetpack Compose Material 3 inspection & playback application inspired by the [Vertex Providers](https://github.com/vertex2029/vertex-providers) architecture.

Vertex Engine never relies on hardcoded website URLs, fixed HTML selectors, or fabricated sample media. Users can enter any public website URL (for example `https://www.mxplayer.in` or any other public media website) to validate, inspect, discover public data sources, normalize content into typed models, browse catalogs, and play compatible authorized HLS/DASH/MP4 streams via Media3 ExoPlayer.

---

## Architecture Overview

- **`:provider-engine` (Reusable Android Library Module)** — Completely UI-independent and embeddable in any Android app.
  - `provider/`: `Provider`, `ProviderRegistry`, `ProviderDiscoveryEngine`, `ProviderFactory`, `ProviderCapabilities`, `DynamicWebsiteProvider`
  - `network/`: `HttpClientFactory` (`SafeDnsResolver`), `RequestManager`, `ResponseParser`, `UrlValidator`, `DomainNormalizer`
  - `discovery/`: `WebsiteInspector`, `JsonApiDiscovery`, `HtmlDiscovery`, `MetadataExtractor`, `SitemapDiscovery`, `FeedDiscovery`
  - `models/`: `ProviderInfo`, `CatalogItem`, `MediaPost`, `MediaMetadata`, `Episode`, `MediaStream`, `ProviderResult`, `DiscoveryReport`, `ProviderConfig`
  - `parser/`: `JsonParser`, `HtmlParser`, `JsonLdParser`, `OpenGraphParser`, `PaginationParser`
  - `storage/`: `ProviderConfigStore`, `ProviderCache`, `ProviderEngineDatabase` (Room SQLite)
- **`:app` (Jetpack Compose Material 3 Client)** — 11 adaptive screens with Technical Studio Dark & Light themes, MVVM `ViewModel` + `StateFlow`, Room persistence, and embedded Media3 ExoPlayer.

---

## Installation Instructions

### Option A: Consume via JitPack (`https://docs.jitpack.io/`)

1. Add the JitPack repository in your root `settings.gradle.kts`:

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

2. Add the `:provider-engine` dependency in your module's `build.gradle.kts` (replace `<User>`, `<Repo>`, and `<Tag>` with your GitHub coordinates and release tag, e.g. `v1.0.0`):

```kotlin
dependencies {
    implementation("com.github.<User>.<Repo>:provider-engine:<Tag>")
}
```

3. Ensure your `AndroidManifest.xml` declares `INTERNET` and `ACCESS_NETWORK_STATE`.

### Publishing Your Own Release on JitPack

This repository is pre-configured for JitPack Android library publishing:
- Root `jitpack.yml` selects `openjdk21` and runs `./gradlew :provider-engine:publishReleasePublicationToMavenLocal`.
- `provider-engine/build.gradle.kts` applies `maven-publish` and publishes the `release` AAR variant with a sources JAR (`withSourcesJar()`).

To publish a release:
1. Verify locally:
   ```bash
   gradle :provider-engine:publishReleasePublicationToMavenLocal
   ```
2. Push your repository to GitHub and create a Git tag or GitHub Release (for example `v1.0.0`).
3. Visit `https://jitpack.io/#<User>/<Repo>` to trigger and inspect the build.

### Option B: Local Gradle Module

1. Add `:provider-engine` to your `settings.gradle.kts`:

```kotlin
include(":app")
include(":provider-engine")
```

2. Depend on the library in your app module's `build.gradle.kts`:

```kotlin
dependencies {
    implementation(project(":provider-engine"))
}
```

3. Ensure your `AndroidManifest.xml` declares `INTERNET` and `ACCESS_NETWORK_STATE`.

---

## Integration Examples

### 1. Initializing the Engine & Running Dynamic Discovery

```kotlin
val engine = VertexProviderEngine.create(applicationContext)

val result = engine.discoveryEngine.discover(
    rawUrl = "https://www.mxplayer.in",
    options = DiscoveryOptions(
        allowHttp = false,
        inspectSitemap = true,
        inspectFeeds = true
    ),
    onStageProgress = { stages ->
        // Observe real-time pipeline stages in StateFlow / UI
    }
)

if (result.success && result.data != null) {
    val report = result.data!!
    val config = engine.discoveryEngine.toProviderConfig(report)
    engine.configStore.save(config)
    val provider = engine.registry.registerFromConfig(config)

    val catalog = provider.getCatalog()
    val firstPage = provider.getPosts(filter = config.baseUrl, page = 1)
}
```

### 2. Adding a Custom Site Adapter Without Modifying the Engine

```kotlin
class MyCustomAdapter : ProviderAdapter {
    override val adapterId = "my_custom_site"
    override val displayName = "My Custom Public Site"

    override fun supports(normalizedDomain: String, report: DiscoveryReport?): Boolean {
        return normalizedDomain == "media.example.org"
    }

    override fun create(config: ProviderConfig, requestManager: RequestManager): Provider {
        return DynamicWebsiteProvider(config = config, requestManager = requestManager)
    }
}

engine.registerAdapter(MyCustomAdapter())
```

---

## Security Safeguards

All user-entered and discovered URLs are treated as untrusted:
- **HTTPS-first policy**: HTTP is blocked unless explicitly enabled per provider.
- **Private & loopback network blocking**: Rejects `localhost`, `127.0.0.0/8`, `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `169.254.0.0/16`, IPv6 loopback/ULA/link-local, and `.local`/`.internal` hostnames.
- **DNS rebinding protection**: `SafeDnsResolver` validates every resolved IP address before opening a socket.
- **Hop-by-hop redirect validation**: Automatic OkHttp redirects are disabled; every redirect target is re-validated against scheme, host, and HTTPS downgrade rules.
- **Bounded responses & safe parsing**: Strict content-type allowlists, response/HTML/JSON byte caps, request timeouts, bounded retries, concurrency limits, and zero arbitrary JavaScript execution.
- **Authorized public media only**: No credential harvesting, no access-control bypass, and no DRM circumvention.

---

## Running Unit Tests

```bash
gradle :provider-engine:testDebugUnitTest
gradle :app:testDebugUnitTest
```
