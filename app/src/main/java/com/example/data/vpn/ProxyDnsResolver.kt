package com.example.data.vpn

import com.example.domain.model.ProxyProfile
import com.example.domain.usecase.TestProxyConnectionUseCase
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fast DNS-over-TCP (RFC 1035) resolver routed strictly through the upstream proxy
 * with VpnService.protect(), TTL-based in-memory caching, and reusable TCP socket.
 */
class ProxyDnsResolver(
    private val profile: ProxyProfile,
    private val dnsServerIp: String,
    private val dialer: TestProxyConnectionUseCase,
    private val protectSocket: (Socket) -> Boolean,
    private val dnsPort: Int = 53,
    private val timeoutMs: Int = 4_000,
    private val maxCacheEntries: Int = 1_000
) {
    private data class CacheEntry(
        val response: ByteArray,
        val expiresAtMillis: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val txIdGen = AtomicInteger(1)
    private val connLock = Any()
    private var tcpSocket: Socket? = null
    private var tcpIn: DataInputStream? = null

    /**
     * Resolves a raw DNS UDP query packet via DNS-over-TCP through the proxy.
     * Rewrites the 2-byte transaction ID to match the caller's packet.
     */
    fun resolveRawQuery(queryPacket: ByteArray): ByteArray? {
        if (queryPacket.size < 12) return null
        val origId0 = queryPacket[0]
        val origId1 = queryPacket[1]
        val cacheKey = extractQuestionKey(queryPacket)
        val now = System.currentTimeMillis()

        if (cacheKey != null) {
            val hit = cache[cacheKey]
            if (hit != null) {
                if (now < hit.expiresAtMillis) {
                    return hit.response.copyOf().also {
                        it[0] = origId0
                        it[1] = origId1
                    }
                } else {
                    cache.remove(cacheKey)
                }
            }
        }

        val response = synchronized(connLock) {
            // Re-check cache under lock to deduplicate concurrent bursts for the same domain
            if (cacheKey != null) {
                val hit = cache[cacheKey]
                if (hit != null && System.currentTimeMillis() < hit.expiresAtMillis) {
                    return hit.response.copyOf().also {
                        it[0] = origId0
                        it[1] = origId1
                    }
                }
            }
            sendOverTcpWithRetry(queryPacket)
        } ?: return null

        if (cacheKey != null && response.size >= 12) {
            val rcode = response[3].toInt() and 0x0F
            // Cache NOERROR (0) and NXDOMAIN (3) responses
            if (rcode == 0 || rcode == 3) {
                val ttlSec = extractMinTtlSeconds(response).coerceIn(15L, 3_600L)
                if (cache.size >= maxCacheEntries) {
                    evictExpiredOrOldest()
                }
                cache[cacheKey] = CacheEntry(
                    response = response.copyOf(),
                    expiresAtMillis = System.currentTimeMillis() + ttlSec * 1_000L
                )
            }
        }

        return response.copyOf().also {
            it[0] = origId0
            it[1] = origId1
        }
    }

    /**
     * Builds and resolves a DNS A query for [domain] through the proxy.
     * Returns Pair(resolved, elapsedMs).
     */
    fun verifyDomainResolution(domain: String): Pair<Boolean, Long> {
        val start = System.nanoTime()
        return try {
            val query = buildAQueryPacket(domain, txIdGen.getAndIncrement() and 0xFFFF)
            val resp = resolveRawQuery(query)
            val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            val ok = resp != null && resp.size >= 12 &&
                (resp[3].toInt() and 0x0F) == 0 &&
                (((resp[6].toInt() and 0xFF) shl 8) or (resp[7].toInt() and 0xFF)) > 0
            ok to elapsedMs
        } catch (_: Exception) {
            val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            false to elapsedMs
        }
    }

    fun close() {
        synchronized(connLock) {
            closeSocketLocked()
        }
        cache.clear()
    }

    private fun sendOverTcpWithRetry(queryPacket: ByteArray): ByteArray? {
        for (attempt in 0..1) {
            try {
                val sock = ensureSocketLocked()
                val out = sock.getOutputStream()
                val framed = ByteArray(queryPacket.size + 2)
                framed[0] = ((queryPacket.size shr 8) and 0xFF).toByte()
                framed[1] = (queryPacket.size and 0xFF).toByte()
                System.arraycopy(queryPacket, 0, framed, 2, queryPacket.size)
                out.write(framed)
                out.flush()

                val dis = tcpIn ?: throw EOFException("DNS input stream closed")
                val respLen = dis.readUnsignedShort()
                if (respLen < 12 || respLen > 65_535) {
                    closeSocketLocked()
                    return null
                }
                val resp = ByteArray(respLen)
                dis.readFully(resp)
                return resp
            } catch (_: Exception) {
                closeSocketLocked()
                if (attempt == 1) return null
            }
        }
        return null
    }

    private fun ensureSocketLocked(): Socket {
        val existing = tcpSocket
        if (existing != null && !existing.isClosed && existing.isConnected) {
            return existing
        }
        closeSocketLocked()
        val s = dialer.openProxiedSocket(
            profile = profile,
            targetHost = dnsServerIp,
            targetPort = dnsPort,
            timeoutMs = timeoutMs,
            protectSocket = protectSocket
        )
        s.tcpNoDelay = true
        s.soTimeout = timeoutMs
        tcpSocket = s
        tcpIn = DataInputStream(s.getInputStream())
        return s
    }

    private fun closeSocketLocked() {
        try {
            tcpSocket?.close()
        } catch (_: Exception) {
        }
        tcpSocket = null
        tcpIn = null
    }

    private fun evictExpiredOrOldest() {
        val now = System.currentTimeMillis()
        val iter = cache.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (now >= e.value.expiresAtMillis) {
                iter.remove()
            }
        }
        if (cache.size >= maxCacheEntries) {
            var removed = 0
            val it2 = cache.keys.iterator()
            while (it2.hasNext() && removed < maxCacheEntries / 4) {
                it2.next()
                it2.remove()
                removed++
            }
        }
    }

    internal companion object {
        fun buildAQueryPacket(domain: String, txId: Int): ByteArray {
            val out = ByteArrayOutputStream(64)
            // Header
            out.write((txId shr 8) and 0xFF)
            out.write(txId and 0xFF)
            out.write(0x01); out.write(0x00) // RD = 1
            out.write(0x00); out.write(0x01) // QDCOUNT = 1
            out.write(0x00); out.write(0x00) // ANCOUNT = 0
            out.write(0x00); out.write(0x00) // NSCOUNT = 0
            out.write(0x00); out.write(0x00) // ARCOUNT = 0
            // QNAME
            for (label in domain.trim('.').split('.')) {
                val b = label.toByteArray(StandardCharsets.US_ASCII)
                out.write(b.size.coerceAtMost(63))
                out.write(b, 0, b.size.coerceAtMost(63))
            }
            out.write(0x00)
            // QTYPE = A (1), QCLASS = IN (1)
            out.write(0x00); out.write(0x01)
            out.write(0x00); out.write(0x01)
            return out.toByteArray()
        }

        fun extractQuestionKey(packet: ByteArray): String? {
            if (packet.size < 17) return null
            val qdCount = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
            if (qdCount < 1) return null
            var idx = 12
            val sb = StringBuilder()
            while (idx < packet.size) {
                val len = packet[idx].toInt() and 0xFF
                if (len == 0) {
                    idx++
                    break
                }
                if ((len and 0xC0) != 0) return null
                idx++
                if (idx + len > packet.size) return null
                if (sb.isNotEmpty()) sb.append('.')
                sb.append(String(packet, idx, len, StandardCharsets.US_ASCII).lowercase())
                idx += len
            }
            if (idx + 4 > packet.size) return null
            val qtype = ((packet[idx].toInt() and 0xFF) shl 8) or (packet[idx + 1].toInt() and 0xFF)
            val qclass = ((packet[idx + 2].toInt() and 0xFF) shl 8) or (packet[idx + 3].toInt() and 0xFF)
            return "$sb|$qtype|$qclass"
        }

        fun extractMinTtlSeconds(packet: ByteArray): Long {
            if (packet.size < 12) return 60L
            val qdCount = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
            val anCount = ((packet[6].toInt() and 0xFF) shl 8) or (packet[7].toInt() and 0xFF)
            if (anCount <= 0) return 30L
            var idx = 12
            // Skip questions
            repeat(qdCount) {
                idx = skipDnsName(packet, idx) ?: return 60L
                idx += 4
                if (idx > packet.size) return 60L
            }
            var minTtl = Long.MAX_VALUE
            repeat(anCount) {
                idx = skipDnsName(packet, idx) ?: return if (minTtl == Long.MAX_VALUE) 60L else minTtl
                if (idx + 10 > packet.size) return if (minTtl == Long.MAX_VALUE) 60L else minTtl
                val ttl = ((packet[idx + 4].toLong() and 0xFF) shl 24) or
                    ((packet[idx + 5].toLong() and 0xFF) shl 16) or
                    ((packet[idx + 6].toLong() and 0xFF) shl 8) or
                    (packet[idx + 7].toLong() and 0xFF)
                val rdLen = ((packet[idx + 8].toInt() and 0xFF) shl 8) or (packet[idx + 9].toInt() and 0xFF)
                if (ttl in 1L until minTtl) minTtl = ttl
                idx += 10 + rdLen
                if (idx > packet.size) return if (minTtl == Long.MAX_VALUE) 60L else minTtl
            }
            return if (minTtl == Long.MAX_VALUE) 60L else minTtl
        }

        private fun skipDnsName(packet: ByteArray, start: Int): Int? {
            var idx = start
            while (idx < packet.size) {
                val len = packet[idx].toInt() and 0xFF
                if (len == 0) return idx + 1
                if ((len and 0xC0) == 0xC0) {
                    return if (idx + 2 <= packet.size) idx + 2 else null
                }
                idx += 1 + len
            }
            return null
        }

        fun buildSynthesizedEmptyResponse(query: ByteArray): ByteArray? {
            if (query.size < 12) return null
            var idx = 12
            while (idx < query.size) {
                val len = query[idx].toInt() and 0xFF
                if (len == 0) {
                    idx++
                    break
                }
                if ((len and 0xC0) != 0) return null
                idx += 1 + len
            }
            val endQuestion = idx + 4
            if (endQuestion > query.size) return null
            val resp = query.copyOfRange(0, endQuestion)
            // QR=1, RD=copy, RA=1, RCODE=0 (NOERROR, 0 answers -> fast IPv4 fallback for AAAA)
            resp[2] = (0x80 or (query[2].toInt() and 0x01)).toByte()
            resp[3] = 0x80.toByte()
            resp[6] = 0; resp[7] = 0 // ANCOUNT = 0
            resp[8] = 0; resp[9] = 0 // NSCOUNT = 0
            resp[10] = 0; resp[11] = 0 // ARCOUNT = 0
            return resp
        }
    }
}
