package com.example.data.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.example.domain.repository.LogRepository
import com.example.domain.repository.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var logRepository: LogRepository

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = settingsRepository.getSettings()
                if (settings.startOnBoot && settings.selectedProfileId != null && VpnService.prepare(context) == null) {
                    logRepository.info("BootReceiver", "Auto-starting Xenox Proxy after $action.")
                    XenoxVpnService.start(context, settings.selectedProfileId)
                }
            } catch (e: Exception) {
                logRepository.warn("BootReceiver", "Boot auto-start skipped: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }
}
