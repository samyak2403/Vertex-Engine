package com.vertex.providerengine.storage

import com.vertex.providerengine.models.ProviderConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface ProviderConfigStore {
    fun observeAll(): Flow<List<ProviderConfig>>
    suspend fun getAll(): List<ProviderConfig>
    suspend fun getById(id: String): ProviderConfig?
    suspend fun save(config: ProviderConfig)
    suspend fun delete(id: String)
    suspend fun setEnabled(id: String, enabled: Boolean)
}

class InMemoryProviderConfigStore : ProviderConfigStore {
    private val items = MutableStateFlow<List<ProviderConfig>>(emptyList())

    override fun observeAll(): Flow<List<ProviderConfig>> = items.asStateFlow()

    override suspend fun getAll(): List<ProviderConfig> = items.value

    override suspend fun getById(id: String): ProviderConfig? =
        items.value.firstOrNull { it.id == id }

    override suspend fun save(config: ProviderConfig) {
        items.update { current ->
            val filtered = current.filterNot { it.id == config.id }
            listOf(config) + filtered
        }
    }

    override suspend fun delete(id: String) {
        items.update { current -> current.filterNot { it.id == id } }
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        items.update { current ->
            current.map { if (it.id == id) it.copy(enabled = enabled) else it }
        }
    }
}

class RoomProviderConfigStore(
    private val dao: ProviderConfigDao,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) : ProviderConfigStore {

    override fun observeAll(): Flow<List<ProviderConfig>> {
        return dao.observeAll().map { entities ->
            entities.mapNotNull { entity ->
                try {
                    json.decodeFromString<ProviderConfig>(entity.payloadJson)
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    override suspend fun getAll(): List<ProviderConfig> {
        return dao.getAll().mapNotNull { entity ->
            try {
                json.decodeFromString<ProviderConfig>(entity.payloadJson)
            } catch (_: Exception) {
                null
            }
        }
    }

    override suspend fun getById(id: String): ProviderConfig? {
        val entity = dao.getById(id) ?: return null
        return try {
            json.decodeFromString<ProviderConfig>(entity.payloadJson)
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun save(config: ProviderConfig) {
        dao.upsert(
            ProviderConfigEntity(
                id = config.id,
                name = config.name,
                normalizedDomain = config.normalizedDomain,
                enabled = config.enabled,
                updatedAt = System.currentTimeMillis(),
                payloadJson = json.encodeToString(config)
            )
        )
    }

    override suspend fun delete(id: String) {
        dao.deleteById(id)
    }

    override suspend fun setEnabled(id: String, enabled: Boolean) {
        val existing = getById(id) ?: return
        save(existing.copy(enabled = enabled))
    }
}
