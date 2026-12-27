package com.example.data.vpn

import com.example.domain.model.ProxyProfile
import com.example.domain.repository.LogRepository
import com.example.domain.usecase.TestProxyConnectionUseCase
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight local SOCKS5 server bound strictly to 127.0.0.1:<ephemeral>.
 *
 * Bridges native hev-socks5-tunnel (which speaks SOCKS5) to any upstream proxy protocol:
 * - SOCKS5 (with or without username/password)
 * - SOCKS4 / SOCKS4a
 * - HTTP CONNECT
 * - HTTPS CONNECT (TLS)
 *
 * Performance & correctness design:
 * - Bounded parallel thread pool (8..256 daemon threads) with TCP_NODELAY and 64 KB socket buffers.
 * - Direct 32 KB unbuffered socket relay (no double buffering or per-read flush stalls).
 * - Immediate rejection of IPv6 literals (ATYP 0x04) and UDP/QUIC port 443 so browsers fall back
 *   to IPv4 TCP/HTTP2 instantly instead of hanging.
 * - Optional DNS-over-TCP relay for SOCKS5 UDP ASSOCIATE port 53 (used in CUSTOM/SYSTEM DNS modes;
 *   in PROXY mode hev-socks5-tunnel's native mapdns handles DNS directly).
 * - Zero per-packet or per-connection logging (error logs are rate-limited).
 * - Calls [protectSocket] on every upstream socket to guarantee zero routing loops.
 */
class LocalSocks5Bridge(
    private val profile: ProxyProfile,
    private val dialer: TestProxyConnectionUseCase,
    private val logs: LogRepository,
    private val protectSocket: (Socket) -> Boolean,
    private val failureThreshold: Int = 5,
    private val onConsecutiveFailures: ((Int) -> Unit)? = null,
    private val dnsResolver: ProxyDnsResolver? = null
) {
    private val running = AtomicBoolean(false)
    private val blockTraffic = AtomicBoolean(false)
    private val consecutiveFailures = AtomicInteger(0)
    private val lastErrorLogMs = AtomicLong(0L)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val activeUdpSockets = ConcurrentHashMap.newKeySet<DatagramSocket>()
    private val threadCounter = AtomicInteger(1)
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
        val server = ServerSocket(0, 256, InetAddress.getByName("127.0.0.1"))
        serverSocket = server
        port = server.localPort
        running.set(true)

        val tf = ThreadFactory { r ->
            Thread(r, "xenox-bridge-${threadCounter.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
        val pool = ThreadPoolExecutor(
            8,
            256,
            30L,
            TimeUnit.SECONDS,
            SynchronousQueue(),
            tf,
            ThreadPoolExecutor.AbortPolicy()
        )
        executor = pool
        pool.execute {
            logs.info(TAG, "Local bridge listening on 127.0.0.1:$port -> ${profile.safeLogLabel()}")
            while (running.get() && !server.isClosed) {
                try {
                    val client = server.accept()
                    tuneSocket(client)
                    try {
                        pool.execute { handleClient(client) }
                    } catch (_: RejectedExecutionException) {
                        closeQuietly(client)
                        logWarnRateLimited("Bridge busy; dropped excess connection cleanly.")
                    }
                } catch (_: IOException) {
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
        try {
            dnsResolver?.close()
        } catch (_: Exception) {
        }
        executor?.shutdownNow()
        executor = null
        logs.info(TAG, "Local bridge stopped.")
    }

    private fun closeAllActiveSockets() {
        val tcpSnapshot = activeSockets.toList()
        activeSockets.clear()
        for (s in tcpSnapshot) {
            closeQuietly(s)
        }
        val udpSnapshot = activeUdpSockets.toList()
        activeUdpSockets.clear()
        for (u in udpSnapshot) {
            closeQuietly(u)
        }
    }

    private fun handleClient(client: Socket) {
        var upstream: Socket? = null
        activeSockets.add(client)
        try {
            client.soTimeout = HANDSHAKE_TIMEOUT_MS
            val cIn = client.getInputStream()
            val cOut = client.getOutputStream()

            // 1. SOCKS5 Greeting (no auth required on loopback-only bridge)
            val ver = cIn.read()
            val nMethods = cIn.read()
            if (ver != 0x05 || nMethods < 0) return
            skipExact(cIn, nMethods)
            cOut.write(byteArrayOf(0x05, 0x00))

            // 2. SOCKS5 Request
            val reqVer = cIn.read()
            val cmd = cIn.read()
            cIn.read() // RSV
            val atyp = cIn.read()
            if (reqVer != 0x05) return

            val targetHost: String
            var isIpv6Literal = false
            when (atyp) {
                0x01 -> {
                    val ip = ByteArray(4)
                    readExact(cIn, ip)
                    targetHost = InetAddress.getByAddress(ip).hostAddress ?: return
                }
                0x03 -> {
                    val len = cIn.read()
                    if (len <= 0) return
                    val domain = ByteArray(len)
                    readExact(cIn, domain)
                    targetHost = String(domain, StandardCharsets.UTF_8)
                }
                0x04 -> {
                    val ip = ByteArray(16)
                    readExact(cIn, ip)
                    isIpv6Literal = true
                    targetHost = ""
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

            // 3. Handle UDP ASSOCIATE (0x03)
            if (cmd == 0x03) {
                val resolver = dnsResolver
                // Reject QUIC/UDP 443 immediately, and reject UDP when native mapdns handles DNS
                if (targetPort == 443 || resolver == null || (targetPort != 0 && targetPort != 53)) {
                    sendSocksReply(cOut, 0x07) // Command not supported -> instant TCP fallback
                    return
                }
                if (blockTraffic.get()) {
                    sendSocksReply(cOut, 0x02) // Kill-switch blocks DNS relay too
                    return
                }
                handleUdpDnsAssociate(client, cIn, cOut, resolver)
                return
            }

            if (cmd != 0x01) {
                sendSocksReply(cOut, 0x07)
                return
            }

            // 3.2 Fail fast on IPv6 address literals so browsers fall back to IPv4 immediately
            // without hanging or sending raw IPv6 strings to upstream proxies.
            if (isIpv6Literal) {
                sendSocksReply(cOut, 0x05) // Connection refused -> instant TCP RST / IPv4 fallback
                return
            }

            // 3.5 Kill-switch: block all selected apps while in ERROR/connecting state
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
                    timeoutMs = UPSTREAM_CONNECT_TIMEOUT_MS,
                    protectSocket = protectSocket
                )
                tuneSocket(s)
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
                logWarnRateLimited("Upstream failed ($count) for $targetHost:$targetPort — ${safeError(e)}")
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

            // 5. Bidirectional parallel TCP pump
            val uIn = upstream.getInputStream()
            val uOut = upstream.getOutputStream()
            val pool = executor
            if (pool == null || pool.isShutdown) return

            val upstreamToClient = try {
                pool.submit {
                    pump(uIn, cOut, rxBytes)
                    shutdownQuietly(client)
                }
            } catch (_: RejectedExecutionException) {
                return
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

    /**
     * Loopback-only SOCKS5 UDP ASSOCIATE relay strictly for DNS port 53 over DNS-over-TCP.
     * Drops QUIC (UDP 443) and any non-53 UDP traffic immediately so apps fall back to TCP.
     */
    private fun handleUdpDnsAssociate(
        controlSocket: Socket,
        cIn: InputStream,
        cOut: OutputStream,
        resolver: ProxyDnsResolver
    ) {
        val udpSocket = try {
            DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        } catch (_: SocketException) {
            sendSocksReply(cOut, 0x01)
            return
        }
        activeUdpSockets.add(udpSocket)
        try {
            val boundPort = udpSocket.localPort
            val reply = byteArrayOf(
                0x05, 0x00, 0x00, 0x01,
                127, 0, 0, 1,
                ((boundPort shr 8) and 0xFF).toByte(),
                (boundPort and 0xFF).toByte()
            )
            cOut.write(reply)

            val pool = executor ?: return
            val relayActive = AtomicBoolean(true)
            val relayTask = try {
                pool.submit {
                    val buf = ByteArray(2048)
                    while (relayActive.get() && running.get() && !blockTraffic.get() && !udpSocket.isClosed) {
                        val packet = DatagramPacket(buf, buf.size)
                        try {
                            udpSocket.receive(packet)
                        } catch (_: IOException) {
                            break
                        }
                        val headerInfo = parseSocks5UdpHeader(packet.data, packet.length) ?: continue
                        // Strictly relay DNS (port 53) only; drop QUIC (443) and all other UDP
                        if (headerInfo.dstPort != 53) continue
                        val headerCopy = packet.data.copyOfRange(0, headerInfo.payloadOffset)
                        val dnsQuery = packet.data.copyOfRange(headerInfo.payloadOffset, packet.length)
                        val returnAddr = packet.address
                        val returnPort = packet.port

                        try {
                            pool.execute {
                                if (!running.get() || blockTraffic.get() || udpSocket.isClosed) return@execute
                                val dnsResp = if (isAaaaQuery(dnsQuery)) {
                                    // Instant empty NOERROR answer for AAAA so browsers pick IPv4 immediately
                                    ProxyDnsResolver.buildSynthesizedEmptyResponse(dnsQuery)
                                } else {
                                    resolver.resolveRawQuery(dnsQuery)
                                } ?: return@execute
                                if (udpSocket.isClosed) return@execute
                                val outBytes = ByteArray(headerCopy.size + dnsResp.size)
                                System.arraycopy(headerCopy, 0, outBytes, 0, headerCopy.size)
                                System.arraycopy(dnsResp, 0, outBytes, headerCopy.size, dnsResp.size)
                                try {
                                    udpSocket.send(DatagramPacket(outBytes, outBytes.size, returnAddr, returnPort))
                                    rxBytes.addAndGet(dnsResp.size.toLong())
                                    txBytes.addAndGet(dnsQuery.size.toLong())
                                } catch (_: IOException) {
                                }
                            }
                        } catch (_: RejectedExecutionException) {
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                return
            }

            // Per RFC 1928, UDP association lives until TCP control connection closes
            controlSocket.soTimeout = 0
            val drain = ByteArray(64)
            try {
                while (running.get() && !blockTraffic.get() && cIn.read(drain) >= 0) {
                    // Wait for EOF
                }
            } catch (_: IOException) {
            } finally {
                relayActive.set(false)
                closeQuietly(udpSocket)
                relayTask.cancel(true)
            }
        } finally {
            activeUdpSockets.remove(udpSocket)
            closeQuietly(udpSocket)
        }
    }

    private data class UdpHeaderInfo(val dstPort: Int, val payloadOffset: Int)

    private fun parseSocks5UdpHeader(data: ByteArray, length: Int): UdpHeaderInfo? {
        if (length < 10) return null
        val frag = data[2].toInt() and 0xFF
        if (frag != 0) return null
        val atyp = data[3].toInt() and 0xFF
        val addrEnd = when (atyp) {
            0x01 -> 4 + 4
            0x04 -> 4 + 16
            0x03 -> {
                if (length < 5) return null
                val dlen = data[4].toInt() and 0xFF
                5 + dlen
            }
            else -> return null
        }
        val payloadOffset = addrEnd + 2
        if (payloadOffset >= length) return null
        val dstPort = ((data[addrEnd].toInt() and 0xFF) shl 8) or (data[addrEnd + 1].toInt() and 0xFF)
        return UdpHeaderInfo(dstPort, payloadOffset)
    }

    private fun isAaaaQuery(query: ByteArray): Boolean {
        if (query.size < 17) return false
        var idx = 12
        while (idx < query.size) {
            val len = query[idx].toInt() and 0xFF
            if (len == 0) {
                idx++
                break
            }
            if ((len and 0xC0) != 0) return false
            idx += 1 + len
        }
        if (idx + 2 > query.size) return false
        val qtype = ((query[idx].toInt() and 0xFF) shl 8) or (query[idx + 1].toInt() and 0xFF)
        return qtype == 28
    }

    private fun pump(input: InputStream, output: OutputStream, counter: AtomicLong) {
        val buf = ByteArray(RELAY_BUFFER_BYTES)
        try {
            while (running.get() && !blockTraffic.get()) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                counter.addAndGet(n.toLong())
            }
        } catch (_: Exception) {
        }
    }

    private fun tuneSocket(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.receiveBufferSize = SOCKET_BUFFER_BYTES
            socket.sendBufferSize = SOCKET_BUFFER_BYTES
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

    private fun logWarnRateLimited(message: String) {
        val now = System.currentTimeMillis()
        val prev = lastErrorLogMs.get()
        if (now - prev >= ERROR_LOG_THROTTLE_MS && lastErrorLogMs.compareAndSet(prev, now)) {
            logs.warn(TAG, message)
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

    private fun closeQuietly(socket: DatagramSocket?) {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val TAG = "Bridge"
        const val HANDSHAKE_TIMEOUT_MS = 10_000
        const val UPSTREAM_CONNECT_TIMEOUT_MS = 8_000
        const val RELAY_BUFFER_BYTES = 32 * 1024
        const val SOCKET_BUFFER_BYTES = 64 * 1024
        const val ERROR_LOG_THROTTLE_MS = 3_000L
    }
}
