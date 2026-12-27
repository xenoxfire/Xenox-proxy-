package com.example.data.vpn

import android.content.Context
import com.example.domain.model.DnsMode
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.domain.repository.LogRepository
import com.wgtunnel.hevtunnel.TProxyService
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Direct type-safe wrapper around the bundled `com.wgtunnel:hevtunnel` native
 * `hev-socks5-tunnel` engine (precompiled `.so` for arm64-v8a, armeabi-v7a, x86, x86_64).
 */
@Singleton
class HevTunnelEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val logs: LogRepository
) {
    @Volatile
    private var lastConfigFile: File? = null

    @Volatile
    private var probed = false

    @Volatile
    private var available = false

    val unavailableReason: String
        get() = "Native libhev-socks5-tunnel.so failed to load on this device architecture."

    fun isAvailable(): Boolean {
        if (!probed) {
            synchronized(this) {
                if (!probed) {
                    available = try {
                        // Touching TProxyService triggers its static System.loadLibrary("hev-socks5-tunnel")
                        TProxyService.TProxyIsRunning()
                        true
                    } catch (t: Throwable) {
                        logs.error(TAG, "Failed to load native hev-socks5-tunnel: ${t.message ?: t.javaClass.simpleName}")
                        false
                    }
                    probed = true
                }
            }
        }
        return available
    }

    fun isRunning(): Boolean = try {
        isAvailable() && TProxyService.TProxyIsRunning()
    } catch (_: Throwable) {
        false
    }

    /**
     * Generates the YAML configuration for hev-socks5-tunnel.
     * Routes all TUN packets to our loopback LocalSocks5Bridge so SOCKS5, SOCKS4/4a,
     * HTTP CONNECT, and HTTPS CONNECT all work uniformly with per-socket protect()
     * and live connection logging.
     */
    fun writeConfig(
        profile: ProxyProfile,
        bridgePort: Int,
        effectiveDnsIp: String,
        allowUdp: Boolean
    ): File {
        val useDirectSocks5 = profile.protocol == ProxyProtocol.SOCKS5 && bridgePort <= 0
        val socksAddr = if (useDirectSocks5) profile.host else "127.0.0.1"
        val socksPort = if (useDirectSocks5) profile.port else bridgePort
        val udpMode = if (allowUdp && profile.protocol.supportsUdpNatively) "udp" else "tcp"

        val yaml = buildString {
            appendLine("tunnel:")
            appendLine("  name: tun0")
            appendLine("  mtu: 8500")
            appendLine("  multi-queue: false")
            appendLine("  ipv4: 198.18.0.1")
            appendLine("  icmp: 'off'")
            appendLine()
            appendLine("socks5:")
            appendLine("  port: $socksPort")
            appendLine("  address: '${escapeYaml(socksAddr)}'")
            if (useDirectSocks5 && profile.username.isNotBlank()) {
                appendLine("  username: '${escapeYaml(profile.username)}'")
                appendLine("  password: '${escapeYaml(profile.password)}'")
            }
            appendLine("  udp: '$udpMode'")
            appendLine()
            if (profile.dnsMode == DnsMode.PROXY) {
                // Mapped DNS forces domain resolution through the proxy tunnel — zero DNS leaks.
                appendLine("mapdns:")
                appendLine("  address: 198.18.0.2")
                appendLine("  port: 53")
                appendLine("  network: 240.0.0.0")
                appendLine("  netmask: 240.0.0.0")
                appendLine("  cache-size: 10000")
                appendLine()
            } else {
                appendLine("# DNS handled via $effectiveDnsIp (${profile.dnsMode.name})")
            }
            appendLine("misc:")
            appendLine("  task-stack-size: 81920")
            appendLine("  connect-timeout: 15000")
            appendLine("  read-write-timeout: 120000")
            appendLine("  log-file: 'stderr'")
            appendLine("  log-level: 'warn'")
        }

        val configDir = File(context.noBackupFilesDir, "tunnel").apply { mkdirs() }
        val file = File(configDir, "hev-socks5.yml")
        file.writeText(yaml, Charsets.UTF_8)
        lastConfigFile = file
        return file
    }

    /**
     * Starts hev-socks5-tunnel on [tunFd] with [configFile].
     * Returns true if the native tunnel started successfully.
     */
    fun start(configFile: File, tunFd: Int): Boolean {
        check(isAvailable()) { unavailableReason }
        if (tunFd < 0) {
            logs.error(TAG, "Invalid TUN file descriptor: $tunFd")
            return false
        }
        try {
            if (TProxyService.TProxyIsRunning()) {
                logs.warn(TAG, "Native tunnel was still running; stopping before restart.")
                TProxyService.TProxyStopService()
            }
        } catch (_: Throwable) {
        }
        val started = try {
            TProxyService.TProxyStartService(configFile.absolutePath, tunFd)
        } catch (t: Throwable) {
            logs.error(TAG, "TProxyStartService threw: ${t.message ?: t.javaClass.simpleName}")
            false
        }
        logs.info(TAG, "Native hev-socks5-tunnel start result=$started (fd=$tunFd).")
        return started
    }

    fun stop() {
        try {
            if (isAvailable()) {
                TProxyService.TProxyStopService()
            }
        } catch (t: Throwable) {
            logs.warn(TAG, "Error stopping native tunnel: ${t.message ?: t.javaClass.simpleName}")
        } finally {
            try {
                lastConfigFile?.delete()
                lastConfigFile = null
            } catch (_: Exception) {
            }
        }
    }

    /** Returns Pair(txBytes, rxBytes) or null if unavailable. */
    fun getStats(): Pair<Long, Long>? {
        return try {
            if (!isAvailable()) return null
            val raw = TProxyService.TProxyGetStats()
            if (raw != null && raw.size >= 4) raw[1] to raw[3] else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun escapeYaml(value: String): String = value.replace("'", "''")

    private companion object {
        const val TAG = "HevEngine"
    }
}
