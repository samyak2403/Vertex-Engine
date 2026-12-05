package com.vertex.providerengine.provider

import com.vertex.providerengine.models.ProviderConfig
import com.vertex.providerengine.network.DomainNormalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamic registry for managing, discovering, and selecting active Provider instances at runtime.
 */
class ProviderRegistry(
    private val factory: ProviderFactory
) {
    private val providerMap = ConcurrentHashMap<String, Provider>()
    private val _providers = MutableStateFlow<List<Provider>>(emptyList())
    val providers: StateFlow<List<Provider>> = _providers.asStateFlow()

    fun register(provider: Provider) {
        providerMap[provider.info.id] = provider
        publish()
    }

    fun registerFromConfig(config: ProviderConfig): Provider {
        val provider = factory.createProvider(config)
        providerMap[config.id] = provider
        publish()
        return provider
    }

    fun syncConfigs(configs: List<ProviderConfig>) {
        val activeIds = configs.map { it.id }.toSet()
        providerMap.keys.retainAll(activeIds)
        configs.forEach { config ->
            providerMap[config.id] = factory.createProvider(config)
        }
        publish()
    }

    fun unregister(providerId: String) {
        providerMap.remove(providerId)
        publish()
    }

    fun getById(providerId: String): Provider? = providerMap[providerId]

    fun selectForUrl(url: String): Provider? {
        val normalizedHost = try {
            DomainNormalizer.normalize(url).canonicalDomain
        } catch (_: Exception) {
            return null
        }
        return providerMap.values.firstOrNull { provider ->
            provider.config.enabled &&
                DomainNormalizer.isSameOriginOrSubdomain(provider.config.normalizedDomain, normalizedHost)
        }
    }

    fun activeProviders(): List<Provider> = _providers.value.filter { it.config.enabled }

    fun clear() {
        providerMap.clear()
        publish()
    }

    private fun publish() {
        _providers.update {
            providerMap.values.sortedByDescending { it.config.lastSuccessfulDiscovery ?: 0L }
        }
    }
}
