package com.example.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ProxyProfileEntity::class],
    version = 3,
    exportSchema = false
)
abstract class XenoxDatabase : RoomDatabase() {
    abstract fun proxyProfileDao(): ProxyProfileDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN usageApiUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN encryptedUsageApiKey TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN usageApiKeyHeader TEXT NOT NULL DEFAULT 'Authorization'")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN usageTotalField TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN usageUsedField TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN usageExpiryField TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN usageUnit TEXT NOT NULL DEFAULT 'MB'")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN manualQuotaMb INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN usedBytes INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN providerName TEXT NOT NULL DEFAULT 'Custom API'")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN encryptedUsageCustomHeaders TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN usageRemainingField TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN lastTotalBytes INTEGER")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN lastUsedBytesApi INTEGER")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN lastRemainingBytes INTEGER")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN lastExpiry TEXT")
                db.execSQL("ALTER TABLE proxy_profiles ADD COLUMN lastQuotaCheckedAtMillis INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
