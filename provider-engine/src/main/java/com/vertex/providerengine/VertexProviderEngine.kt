package com.vertex.providerengine

import android.content.Context
import com.vertex.providerengine.discovery.AndroidSandboxedWebViewRenderer
import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.network.HttpClientFactory
import com.vertex.providerengine.network.RequestManager
import com.vertex.providerengine.provider.ProviderAdapter
import com.vertex.providerengine.provider.ProviderDiscoveryEngine
import com.vertex.providerengine.provider.ProviderFactory
import com.vertex.providerengine.provider.ProviderRegistry
import com.vertex.providerengine.provider.UniversalProviderTaskEngine
import com.vertex.providerengine.provider.VertexManifestImporter
import com.vertex.providerengine.storage.InMemoryProviderCache
import com.vertex.providerengine.storage.InMemoryProviderConfigStore
import com.vertex.providerengine.storage.ProviderCache
import com.vertex.providerengine.storage.ProviderConfigStore
import com.vertex.providerengine.storage.ProviderEngineDatabase
import com.vertex.providerengine.storage.RoomProviderCache
import com.vertex.providerengine.storage.RoomProviderConfigStore
import okhttp3.OkHttpClient

/**
 * Main reusable library entry point for embedding :provider-engine into any Android application.
 */
class VertexProviderEngine private constructor(
    val httpClient: OkHttpClient,
    val playbackHttpClient: OkHttpClient,
    val cache: ProviderCache,
    val configStore: ProviderConfigStore,
    val requestManager: RequestManager,
    val providerFactory: ProviderFactory,
    val registry: ProviderRegistry,
    val discoveryEngine: ProviderDiscoveryEngine,
    val taskEngine: UniversalProviderTaskEngine = UniversalProviderTaskEngine(),
    val manifestImporter: VertexManifestImporter = VertexManifestImporter(requestManager, taskEngine)
) {
    fun registerAdapter(adapter: ProviderAdapter) {
        providerFactory.registerAdapter(adapter)
    }

    companion object {
        fun create(context: Context): VertexProviderEngine {
            val appContext = context.applicationContext
            val db = ProviderEngineDatabase.getInstance(appContext)
            val cache = RoomProviderCache(db.cachedResponseDao())
            val configStore = RoomProviderConfigStore(db.providerConfigDao())
            val httpClient = HttpClientFactory.create()
            val playbackHttpClient = HttpClientFactory.createPlaybackClient(httpClient, allowHttp = true)
            val requestManager = RequestManager(httpClient = httpClient, cache = cache)
            val spaRenderer = AndroidSandboxedWebViewRenderer(appContext)
            val factory = ProviderFactory(
                requestManager = requestManager,
                spaRenderer = spaRenderer
            )
            val registry = ProviderRegistry(factory = factory)
            val discovery = ProviderDiscoveryEngine(
                requestManager = requestManager,
                providerFactory = factory,
                spaRenderer = spaRenderer
            )
            val taskEngine = UniversalProviderTaskEngine()
            val manifestImporter = VertexManifestImporter(
                requestManager = requestManager,
                taskEngine = taskEngine
            )
            return VertexProviderEngine(
                httpClient = httpClient,
                playbackHttpClient = playbackHttpClient,
                cache = cache,
                configStore = configStore,
                requestManager = requestManager,
                providerFactory = factory,
                registry = registry,
                discoveryEngine = discovery,
                taskEngine = taskEngine,
                manifestImporter = manifestImporter
            )
        }

        fun createInMemory(
            allowLoopbackForTesting: Boolean = false,
            spaRenderer: SpaPageRenderer? = null
        ): VertexProviderEngine {
            val cache = InMemoryProviderCache()
            val configStore = InMemoryProviderConfigStore()
            val httpClient = HttpClientFactory.create(allowLoopbackForTesting = allowLoopbackForTesting)
            val playbackHttpClient = HttpClientFactory.createPlaybackClient(
                baseClient = httpClient,
                allowHttp = true,
                allowLoopbackForTesting = allowLoopbackForTesting
            )
            val requestManager = RequestManager(httpClient = httpClient, cache = cache)
            val factory = ProviderFactory(
                requestManager = requestManager,
                spaRenderer = spaRenderer,
                allowLoopbackForTesting = allowLoopbackForTesting
            )
            val registry = ProviderRegistry(factory = factory)
            val discovery = ProviderDiscoveryEngine(
                requestManager = requestManager,
                providerFactory = factory,
                spaRenderer = spaRenderer
            )
            val taskEngine = UniversalProviderTaskEngine()
            val manifestImporter = VertexManifestImporter(
                requestManager = requestManager,
                taskEngine = taskEngine,
                allowLoopbackForTesting = allowLoopbackForTesting
            )
            return VertexProviderEngine(
                httpClient = httpClient,
                playbackHttpClient = playbackHttpClient,
                cache = cache,
                configStore = configStore,
                requestManager = requestManager,
                providerFactory = factory,
                registry = registry,
                discoveryEngine = discovery,
                taskEngine = taskEngine,
                manifestImporter = manifestImporter
            )
        }
    }
}
