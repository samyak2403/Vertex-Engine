package com.vertex.providerengine.provider

import com.vertex.providerengine.discovery.SpaPageRenderer
import com.vertex.providerengine.models.DiscoveryReport
import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.network.RequestManager

interface ProviderAdapter {
    val adapterId: String
    val displayName: String

    fun supports(normalizedDomain: String, report: DiscoveryReport?): Boolean

    fun create(config: ProviderConfig, requestManager: RequestManager): Provider
}

class GenericDynamicAdapter(
    private val spaRenderer: SpaPageRenderer? = null,
    private val allowLoopbackForTesting: Boolean = false
) : ProviderAdapter {
    override val adapterId: String = "generic_dynamic"
    override val displayName: String = "Universal Dynamic Provider Adapter"

    override fun supports(normalizedDomain: String, report: DiscoveryReport?): Boolean = true

    override fun create(config: ProviderConfig, requestManager: RequestManager): Provider {
        return DynamicWebsiteProvider(
            config = config,
            requestManager = requestManager,
            spaRenderer = spaRenderer,
            allowLoopbackForTesting = allowLoopbackForTesting
        )
    }
}

class ProviderFactory(
    private val requestManager: RequestManager,
    private val spaRenderer: SpaPageRenderer? = null,
    private val allowLoopbackForTesting: Boolean = false
) {
    private val customAdapters = mutableListOf<ProviderAdapter>()
    private val fallbackAdapter = GenericDynamicAdapter(
        spaRenderer = spaRenderer,
        allowLoopbackForTesting = allowLoopbackForTesting
    )

    fun registerAdapter(adapter: ProviderAdapter) {
        synchronized(customAdapters) {
            customAdapters.removeAll { it.adapterId == adapter.adapterId }
            customAdapters.add(adapter)
        }
    }

    fun registeredAdapters(): List<ProviderAdapter> = synchronized(customAdapters) {
        customAdapters.toList() + fallbackAdapter
    }

    fun matchAdapter(normalizedDomain: String, report: DiscoveryReport?): ProviderAdapter {
        synchronized(customAdapters) {
            customAdapters.firstOrNull { it.supports(normalizedDomain, report) }?.let { return it }
        }
        return fallbackAdapter
    }

    fun createProvider(config: ProviderConfig): Provider {
        val adapter = synchronized(customAdapters) {
            customAdapters.firstOrNull { it.adapterId == config.adapterId }
                ?: customAdapters.firstOrNull { it.supports(config.normalizedDomain, config.lastReport) }
        } ?: fallbackAdapter
        return adapter.create(config, requestManager)
    }
}
