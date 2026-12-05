package com.vertex.providerengine.storage

import com.vertex.providerengine.network.HttpFetchResponse
import com.vertex.providerengine.network.ResponseMediaKind
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

interface ProviderCache {
    suspend fun get(key: String): HttpFetchResponse?
    suspend fun put(key: String, response: HttpFetchResponse, ttlMs: Long)
    suspend fun remove(key: String)
    suspend fun clearAll()
    suspend fun count(): Int
}

class InMemoryProviderCache(
    private val maxEntries: Int = 100
) : ProviderCache {
    private data class Entry(val response: HttpFetchResponse, val expiresAt: Long)

    private val store = ConcurrentHashMap<String, Entry>()

    override suspend fun get(key: String): HttpFetchResponse? {
        val entry = store[key] ?: return null
        if (System.currentTimeMillis() > entry.expiresAt) {
            store.remove(key)
            return null
        }
        return entry.response
    }

    override suspend fun put(key: String, response: HttpFetchResponse, ttlMs: Long) {
        if (store.size >= maxEntries) {
            val now = System.currentTimeMillis()
            store.entries.removeIf { it.value.expiresAt <= now }
            if (store.size >= maxEntries) {
                store.keys.firstOrNull()?.let { store.remove(it) }
            }
        }
        store[key] = Entry(response, System.currentTimeMillis() + ttlMs)
    }

    override suspend fun remove(key: String) {
        store.remove(key)
    }

    override suspend fun clearAll() {
        store.clear()
    }

    override suspend fun count(): Int = store.size
}

class RoomProviderCache(
    private val dao: CachedResponseDao,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : ProviderCache {

    override suspend fun get(key: String): HttpFetchResponse? {
        val now = System.currentTimeMillis()
        val entity = dao.getByKey(key) ?: return null
        if (entity.expiresAt <= now) {
            dao.deleteByKey(key)
            return null
        }
        val headersMap = try {
            json.decodeFromString<Map<String, String>>(entity.headersJson)
        } catch (_: Exception) {
            emptyMap()
        }
        val kind = try {
            ResponseMediaKind.valueOf(entity.mediaKind)
        } catch (_: Exception) {
            ResponseMediaKind.HTML
        }
        return HttpFetchResponse(
            finalUrl = entity.finalUrl,
            statusCode = entity.statusCode,
            contentType = entity.contentType,
            mediaKind = kind,
            body = entity.body,
            headers = headersMap,
            byteSize = entity.byteSize,
            fromCache = true
        )
    }

    override suspend fun put(key: String, response: HttpFetchResponse, ttlMs: Long) {
        val now = System.currentTimeMillis()
        dao.deleteExpired(now)
        dao.upsert(
            CachedResponseEntity(
                cacheKey = key,
                finalUrl = response.finalUrl,
                statusCode = response.statusCode,
                contentType = response.contentType,
                mediaKind = response.mediaKind.name,
                body = response.body,
                headersJson = json.encodeToString(response.headers),
                byteSize = response.byteSize,
                storedAt = now,
                expiresAt = now + ttlMs
            )
        )
    }

    override suspend fun remove(key: String) {
        dao.deleteByKey(key)
    }

    override suspend fun clearAll() {
        dao.clearAll()
    }

    override suspend fun count(): Int = dao.countValid(System.currentTimeMillis())
}
