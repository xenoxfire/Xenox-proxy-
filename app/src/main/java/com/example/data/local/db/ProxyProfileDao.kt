package com.example.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ProxyProfileDao {
    @Query("SELECT * FROM proxy_profiles ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<ProxyProfileEntity>>

    @Query("SELECT * FROM proxy_profiles ORDER BY createdAt ASC")
    suspend fun getAll(): List<ProxyProfileEntity>

    @Query("SELECT * FROM proxy_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ProxyProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProxyProfileEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<ProxyProfileEntity>)

    @Query("UPDATE proxy_profiles SET usedBytes = usedBytes + :deltaBytes WHERE id = :id")
    suspend fun addUsedBytes(id: Long, deltaBytes: Long)

    @Query("UPDATE proxy_profiles SET usedBytes = 0 WHERE id = :id")
    suspend fun resetUsedBytes(id: Long)

    @Query("UPDATE proxy_profiles SET manualQuotaMb = :quotaMb WHERE id = :id")
    suspend fun updateManualQuotaMb(id: Long, quotaMb: Long)

    @Query(
        "UPDATE proxy_profiles SET lastTotalBytes = :totalBytes, lastUsedBytesApi = :usedBytesApi, " +
            "lastRemainingBytes = :remainingBytes, lastExpiry = :expiry, lastQuotaCheckedAtMillis = :checkedAt " +
            "WHERE id = :id"
    )
    suspend fun updateQuotaSnapshot(
        id: Long,
        totalBytes: Long?,
        usedBytesApi: Long?,
        remainingBytes: Long?,
        expiry: String?,
        checkedAt: Long
    )

    @Query("DELETE FROM proxy_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM proxy_profiles")
    suspend fun deleteAll()

    @Transaction
    suspend fun replaceAll(entities: List<ProxyProfileEntity>) {
        deleteAll()
        insertAll(entities)
    }
}
