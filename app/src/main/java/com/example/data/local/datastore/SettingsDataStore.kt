package com.example.data.local.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.AppSettings
import com.example.domain.model.PerAppMode
import com.example.domain.model.ThemeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.xenoxDataStore: DataStore<Preferences> by preferencesDataStore(name = "xenox_settings")

@Singleton
class SettingsDataStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val SELECTED_PROFILE_ID = longPreferencesKey("selected_profile_id")
        val PER_APP_MODE = stringPreferencesKey("per_app_mode")
        val SELECTED_PACKAGES = stringSetPreferencesKey("selected_packages")
        val FLOATING_BUBBLE_ENABLED = booleanPreferencesKey("floating_bubble_enabled")
        val BUBBLE_X = intPreferencesKey("bubble_x")
        val BUBBLE_Y = intPreferencesKey("bubble_y")
        val START_ON_BOOT = booleanPreferencesKey("start_on_boot")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val GLOBAL_CUSTOM_DNS = stringPreferencesKey("global_custom_dns")
        val SHOW_SYSTEM_APPS = booleanPreferencesKey("show_system_apps")
    }

    val settingsFlow: Flow<AppSettings> = context.xenoxDataStore.data
        .catch { e ->
            if (e is IOException) emit(emptyPreferences()) else throw e
        }
        .map { prefs ->
            AppSettings(
                selectedProfileId = prefs[Keys.SELECTED_PROFILE_ID],
                perAppMode = prefs[Keys.PER_APP_MODE]
                    ?.let { raw -> PerAppMode.entries.firstOrNull { it.name == raw } }
                    ?: PerAppMode.ALL,
                selectedPackages = prefs[Keys.SELECTED_PACKAGES] ?: emptySet(),
                floatingBubbleEnabled = prefs[Keys.FLOATING_BUBBLE_ENABLED] ?: false,
                bubbleX = prefs[Keys.BUBBLE_X] ?: -1,
                bubbleY = prefs[Keys.BUBBLE_Y] ?: -1,
                startOnBoot = prefs[Keys.START_ON_BOOT] ?: false,
                autoReconnect = prefs[Keys.AUTO_RECONNECT] ?: true,
                themeMode = prefs[Keys.THEME_MODE]
                    ?.let { raw -> ThemeMode.entries.firstOrNull { it.name == raw } }
                    ?: ThemeMode.DARK,
                globalCustomDns = prefs[Keys.GLOBAL_CUSTOM_DNS] ?: "1.1.1.1",
                showSystemApps = prefs[Keys.SHOW_SYSTEM_APPS] ?: false
            )
        }

    suspend fun getSettings(): AppSettings = settingsFlow.first()

    suspend fun setSelectedProfileId(id: Long?) {
        context.xenoxDataStore.edit { prefs ->
            if (id == null) prefs.remove(Keys.SELECTED_PROFILE_ID) else prefs[Keys.SELECTED_PROFILE_ID] = id
        }
    }

    suspend fun setPerAppConfig(mode: PerAppMode, packages: Set<String>) {
        context.xenoxDataStore.edit { prefs ->
            prefs[Keys.PER_APP_MODE] = mode.name
            prefs[Keys.SELECTED_PACKAGES] = packages
        }
    }

    suspend fun setFloatingBubbleEnabled(enabled: Boolean) {
        context.xenoxDataStore.edit { it[Keys.FLOATING_BUBBLE_ENABLED] = enabled }
    }

    suspend fun setBubblePosition(x: Int, y: Int) {
        context.xenoxDataStore.edit {
            it[Keys.BUBBLE_X] = x
            it[Keys.BUBBLE_Y] = y
        }
    }

    suspend fun setStartOnBoot(enabled: Boolean) {
        context.xenoxDataStore.edit { it[Keys.START_ON_BOOT] = enabled }
    }

    suspend fun setAutoReconnect(enabled: Boolean) {
        context.xenoxDataStore.edit { it[Keys.AUTO_RECONNECT] = enabled }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.xenoxDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setGlobalCustomDns(dns: String) {
        context.xenoxDataStore.edit { it[Keys.GLOBAL_CUSTOM_DNS] = dns.trim().ifBlank { "1.1.1.1" } }
    }

    suspend fun setShowSystemApps(show: Boolean) {
        context.xenoxDataStore.edit { it[Keys.SHOW_SYSTEM_APPS] = show }
    }
}
