package com.example.data.vpn

import com.example.domain.model.ProxyProfile
import com.example.domain.repository.LogRepository
import com.example.domain.usecase.TestProxyConnectionUseCase
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight local SOCKS5 server bound strictly to 127.0.0.1:<ephemeral>.
 *
 * Bridges hev-socks5-tunnel (which speaks SOCKS5) to any upstream proxy protocol:
 * - SOCKS5 (with or without username/password)
 * - SOCKS4 / SOCKS4a
 * - HTTP CONNECT
 * - HTTPS CONNECT (TLS)
 *
 * Also:
 * - Calls [protectSocket] on every upstream socket to guarantee zero routing loops.
 * - Rejects UDP ASSOCIATE when the upstream proxy does not support UDP, so apps fall back to TCP.
 * - Tracks live TX/RX bytes and logs destination host:port without ever logging credentials.
 */
class LocalSocks5Bridge(
    private val profile: ProxyProfile,
    private val dialer: TestProxyConnectionUseCase,
    private val logs: LogRepository,
    private val protectSocket: (Socket) -> Boolean,
    private val failureThreshold: Int = 3,
    private val onConsecutiveFailures: ((Int) -> Unit)? = null
) {
    private val running = AtomicBoolean(false)
    private val blockTraffic = AtomicBoolean(false)
    private val consecutiveFailures = AtomicInteger(0)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null

    val txBytes = AtomicLong(0L)
    val rxBytes = AtomicLong(0L)

    var port: Int = -1
        private set

    fun setBlocked(blocked: Boolean) {
        val prev = blockTraffic.getAndSet(blocked)
        if (blocked && !prev) {
            closeAllActiveSockets()
        }
    }

    fun isBlocked(): Boolean = blockTraffic.get()

    fun start(): Int {
        if (running.get()) return port
        val server = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"))
        serverSocket = server
        port = server.localPort
        running.set(true)

        val pool = Executors.newCachedThreadPool()
        executor = pool
        pool.execute {
            logs.info(TAG, "Local bridge listening on 127.0.0.1:$port -> ${profile.safeLogLabel()}")
            while (running.get() && !server.isClosed) {
                try {
                    val client = server.accept()
                    client.tcpNoDelay = true
                    pool.execute { handleClient(client) }
                } catch (_: IOException) {
                    if (running.get()) {
                        logs.debug(TAG, "Bridge accept loop interrupted.")
                    }
                    break
                }
            }
        }
        return port
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        closeAllActiveSockets()
        executor?.shutdownNow()
        executor = null
        logs.info(TAG, "Local bridge stopped.")
    }

    private fun closeAllActiveSockets() {
        val snapshot = activeSockets.toList()
        activeSockets.clear()
        for (s in snapshot) {
            closeQuietly(s)
        }
    }

    private fun handleClient(client: Socket) {
        var upstream: Socket? = null
        activeSockets.add(client)
        try {
            client.soTimeout = 15_000
            val cIn = BufferedInputStream(client.getInputStream())
            val cOut = BufferedOutputStream(client.getOutputStream())

            // 1. SOCKS5 Greeting (no auth required on loopback-only bridge)
            val ver = cIn.read()
            val nMethods = cIn.read()
            if (ver != 0x05 || nMethods < 0) return
            skipExact(cIn, nMethods)
            cOut.write(byteArrayOf(0x05, 0x00))
            cOut.flush()

            // 2. SOCKS5 Request
            val reqVer = cIn.read()
            val cmd = cIn.read()
            cIn.read() // RSV
            val atyp = cIn.read()
            if (reqVer != 0x05) return

            val targetHost = when (atyp) {
                0x01 -> {
                    val ip = ByteArray(4)
                    readExact(cIn, ip)
                    InetAddress.getByAddress(ip).hostAddress ?: return
                }
                0x03 -> {
                    val len = cIn.read()
                    if (len <= 0) return
                    val domain = ByteArray(len)
                    readExact(cIn, domain)
                    String(domain, StandardCharsets.UTF_8)
                }
                0x04 -> {
                    val ip = ByteArray(16)
                    readExact(cIn, ip)
                    InetAddress.getByAddress(ip).hostAddress ?: return
                }
                else -> {
                    sendSocksReply(cOut, 0x08) // Address type not supported
                    return
                }
            }
            val portHi = cIn.read()
            val portLo = cIn.read()
            if (portHi < 0 || portLo < 0) return
            val targetPort = (portHi shl 8) or portLo

            // 3. Handle command
            if (cmd == 0x03) {
                // Local loopback bridge relays TCP only; reject UDP ASSOCIATE so apps fall back to TCP cleanly
                logs.debug(TAG, "Blocked UDP relay request for $targetHost:$targetPort (TCP fallback enforced)")
                sendSocksReply(cOut, 0x07) // Command not supported
                return
            }

            if (cmd != 0x01) {
                sendSocksReply(cOut, 0x07)
                return
            }

            // 3.5 Kill-switch: block all selected apps while in ERROR state so real IP is never leaked
            if (blockTraffic.get()) {
                sendSocksReply(cOut, 0x02) // Connection not allowed by ruleset
                return
            }

            // 4. Dial upstream proxy with VpnService.protect()
            upstream = try {
                val s = dialer.openProxiedSocket(
                    profile = profile,
                    targetHost = targetHost,
                    targetPort = targetPort,
                    timeoutMs = 10_000,
                    protectSocket = protectSocket
                )
                activeSockets.add(s)
                if (!running.get() || blockTraffic.get()) {
                    activeSockets.remove(s)
                    closeQuietly(s)
                    sendSocksReply(cOut, 0x02)
                    return
                }
                consecutiveFailures.set(0)
                s
            } catch (e: Exception) {
                val count = consecutiveFailures.incrementAndGet()
                logs.warn(TAG, "Upstream failed ($count) for $targetHost:$targetPort — ${safeError(e)}")
                if (count >= failureThreshold && !blockTraffic.get()) {
                    consecutiveFailures.set(0)
                    onConsecutiveFailures?.invoke(count)
                }
                sendSocksReply(cOut, 0x05) // Connection refused
                return
            }

            client.soTimeout = 0
            upstream.soTimeout = 0
            sendSocksReply(cOut, 0x00) // Succeeded
            logs.debug(TAG, "TUNNEL $targetHost:$targetPort")

            // 5. Bidirectional TCP pump
            val uIn = upstream.getInputStream()
            val uOut = upstream.getOutputStream()
            val pool = executor
            if (pool == null || pool.isShutdown) return

            val upstreamToClient = pool.submit {
                pump(uIn, cOut, rxBytes)
                shutdownQuietly(client)
            }
            pump(cIn, uOut, txBytes)
            shutdownQuietly(upstream)
            try {
                upstreamToClient.get()
            } catch (_: Exception) {
            }
        } catch (_: Exception) {
            // Normal socket close / reset
        } finally {
            upstream?.let { activeSockets.remove(it) }
            activeSockets.remove(client)
            closeQuietly(upstream)
            closeQuietly(client)
        }
    }

    private fun pump(input: InputStream, output: OutputStream, counter: AtomicLong) {
        val buf = ByteArray(16 * 1024)
        try {
            while (running.get() && !blockTraffic.get()) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                output.flush()
                counter.addAndGet(n.toLong())
            }
        } catch (_: Exception) {
        }
    }

    private fun sendSocksReply(out: OutputStream, rep: Int) {
        try {
            out.write(byteArrayOf(0x05, rep.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0))
            out.flush()
        } catch (_: Exception) {
        }
    }

    private fun skipExact(input: InputStream, count: Int) {
        var remaining = count
        val scratch = ByteArray(minOf(count, 64))
        while (remaining > 0) {
            val read = input.read(scratch, 0, minOf(remaining, scratch.size))
            if (read < 0) throw IOException("EOF")
            remaining -= read
        }
    }

    private fun readExact(input: InputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read < 0) throw IOException("EOF")
            offset += read
        }
    }

    private fun safeError(e: Exception): String {
        val raw = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
        return if (profile.password.isNotEmpty()) raw.replace(profile.password, "••••••") else raw
    }

    private fun shutdownQuietly(socket: Socket?) {
        try {
            socket?.shutdownOutput()
        } catch (_: Exception) {
        }
    }

    private fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val TAG = "Bridge"
    }
}
