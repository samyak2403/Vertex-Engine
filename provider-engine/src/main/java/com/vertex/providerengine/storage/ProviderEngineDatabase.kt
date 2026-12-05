package com.vertex.providerengine.storage

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "provider_configs")
data class ProviderConfigEntity(
    @PrimaryKey val id: String,
    val name: String,
    val normalizedDomain: String,
    val enabled: Boolean,
    val updatedAt: Long,
    val payloadJson: String
)

@Entity(tableName = "provider_cache")
data class CachedResponseEntity(
    @PrimaryKey val cacheKey: String,
    val finalUrl: String,
    val statusCode: Int,
    val contentType: String?,
    val mediaKind: String,
    val body: String,
    val headersJson: String,
    val byteSize: Int,
    val storedAt: Long,
    val expiresAt: Long
)

@Dao
interface ProviderConfigDao {
    @Query("SELECT * FROM provider_configs ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ProviderConfigEntity>>

    @Query("SELECT * FROM provider_configs ORDER BY updatedAt DESC")
    suspend fun getAll(): List<ProviderConfigEntity>

    @Query("SELECT * FROM provider_configs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProviderConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProviderConfigEntity)

    @Query("DELETE FROM provider_configs WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface CachedResponseDao {
    @Query("SELECT * FROM provider_cache WHERE cacheKey = :key LIMIT 1")
    suspend fun getByKey(key: String): CachedResponseEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedResponseEntity)

    @Query("DELETE FROM provider_cache WHERE cacheKey = :key")
    suspend fun deleteByKey(key: String)

    @Query("DELETE FROM provider_cache WHERE expiresAt <= :now")
    suspend fun deleteExpired(now: Long)

    @Query("DELETE FROM provider_cache")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM provider_cache WHERE expiresAt > :now")
    suspend fun countValid(now: Long): Int
}

@Database(
    entities = [ProviderConfigEntity::class, CachedResponseEntity::class],
    version = 1,
    exportSchema = false
)
abstract class ProviderEngineDatabase : RoomDatabase() {
    abstract fun providerConfigDao(): ProviderConfigDao
    abstract fun cachedResponseDao(): CachedResponseDao

    companion object {
        @Volatile
        private var INSTANCE: ProviderEngineDatabase? = null

        fun getInstance(context: Context): ProviderEngineDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ProviderEngineDatabase::class.java,
                    "vertex_provider_engine.db"
                ).fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
