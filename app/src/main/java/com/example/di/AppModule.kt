package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.data.local.db.ProxyProfileDao
import com.example.data.local.db.XenoxDatabase
import com.example.data.repository.InstalledAppsRepositoryImpl
import com.example.data.repository.LogRepositoryImpl
import com.example.data.repository.ProxyProfileRepositoryImpl
import com.example.data.repository.SettingsRepositoryImpl
import com.example.domain.repository.InstalledAppsRepository
import com.example.domain.repository.LogRepository
import com.example.domain.repository.ProxyProfileRepository
import com.example.domain.repository.SettingsRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): XenoxDatabase =
        Room.databaseBuilder(context, XenoxDatabase::class.java, "xenox_proxy.db")
            .addMigrations(XenoxDatabase.MIGRATION_1_2, XenoxDatabase.MIGRATION_2_3)
            .build()

    @Provides
    fun provideProxyProfileDao(db: XenoxDatabase): ProxyProfileDao = db.proxyProfileDao()

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindProxyProfileRepository(impl: ProxyProfileRepositoryImpl): ProxyProfileRepository

    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: SettingsRepositoryImpl): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindLogRepository(impl: LogRepositoryImpl): LogRepository

    @Binds
    @Singleton
    abstract fun bindInstalledAppsRepository(impl: InstalledAppsRepositoryImpl): InstalledAppsRepository
}
