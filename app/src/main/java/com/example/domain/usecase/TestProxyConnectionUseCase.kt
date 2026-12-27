package com.example.domain.usecase

import com.example.domain.model.AuthMethod
import com.example.domain.model.ProxyErrorKind
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.ProxyTestResult
import com.example.domain.model.QuotaUsageInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.inject.Inject
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Super Proxy-grade connection verifier:
 * 1. Sends a REAL HTTPS request through the proxy tunnel to
 *    https://www.gstatic.com/generate_204 (fallback: https://cp.cloudflare.com/generate_204).
 * 2. Performs proper TLS handshake with HTTPS hostname verification inside the tunnel.
 * 3. Returns exact sanitized raw server replies on failure for logging.
 * 4. Classifies failures into exact user-facing messages and disambiguates auth errors
 *    against the provider's quota API when available.
 */
data class VerifyProxyOutcome(
    val result: ProxyTestResult,
    val quota: QuotaUsageInfo? = null
)

private data class GeoLookupResult(
    val ip: String,
    val country: String = "",
    val city: String = "",
    val isp: String = ""
)

class TestProxyConnectionUseCase @Inject constructor() {

    private val json = Json { ignoreUnknownKeys = true }

    private class AuthException(message: String, val rawReply: String) : Exception(message)
    private class ProxyReplyException(message: String, val rawReply: String) : Exception(message)

    companion object {
        private val HTTPS_PROBES = listOf(
            Triple("www.gstatic.com", 443, "/generate_204"),
            Triple("cp.cloudflare.com", 443, "/generate_204")
        )
    }

    /**
     * Unified verification entry point shared by:
     * - Profile Editor "Verify Proxy" button
     * - Main Start button (XenoxVpnService)
     * - Floating Bubble toggle (XenoxVpnService)
     * - Profile card Test button & Proxy Checker
     */
    suspend fun verifyProfile(
        profile: ProxyProfile,
        hasInternet: Boolean = true,
        timeoutMs: Int = 10_000,
        protectSocket: ((Socket) -> Boolean)? = null,
        fetchGeoInfo: Boolean = true,
        fetchQuotaUseCase: FetchQuotaUsageUseCase? = null,
        alwaysFetchQuota: Boolean = false
    ): VerifyProxyOutcome {
        if (!hasInternet) {
            return VerifyProxyOutcome(
                result = ProxyTestResult.Failure(
                    reason = ProxyErrorKind.NO_INTERNET.label,
                    kind = ProxyErrorKind.NO_INTERNET,
                    rawServerReply = "Device has no active internet connection."
                ),
                quota = null
            )
        }

        val testResult = test(
            profile = profile,
            timeoutMs = timeoutMs,
            protectSocket = protectSocket,
            fetchGeoInfo = fetchGeoInfo
        )

        return when (testResult) {
            is ProxyTestResult.Success -> {
                val quota = if (alwaysFetchQuota && profile.hasUsageApi && fetchQuotaUseCase != null) {
                    fetchQuotaUseCase.fetch(profile)
                } else {
                    null
                }
                val remaining = when {
                    quota != null && quota.sourceIsApi -> quota.remainingBytes
                    else -> profile.effectiveRemainingBytes
                }
                val enriched = testResult.copy(
                    remainingBytes = remaining,
                    quotaSourceIsApi = quota?.sourceIsApi ?: (profile.hasUsageApi && profile.lastRemainingBytes != null)
                )
                VerifyProxyOutcome(result = enriched, quota = quota)
            }
            is ProxyTestResult.Failure -> {
                if (fetchQuotaUseCase != null) {
                    val (resolved, quota) = resolveFailureWithQuota(profile, testResult, fetchQuotaUseCase)
                    VerifyProxyOutcome(result = resolved, quota = quota)
                } else {
                    VerifyProxyOutcome(
                        result = testResult.copy(reason = testResult.kind.messageFor(profile.protocol)),
                        quota = null
                    )
                }
            }
        }
    }

    /**
     * Verifies the proxy with a real HTTPS GET (primary + fallback URL), then optionally
     * fetches exit IP & country without failing the check if geo lookup is rate-limited.
     */
    suspend fun test(
        profile: ProxyProfile,
        timeoutMs: Int = 10_000,
        protectSocket: ((Socket) -> Boolean)? = null,
        fetchGeoInfo: Boolean = true
    ): ProxyTestResult = withContext(Dispatchers.IO) {
        var lastFailure: ProxyTestResult.Failure? = null

        for ((probeHost, probePort, probePath) in HTTPS_PROBES) {
            val startNanos = System.nanoTime()
            try {
                val probe = sendHttpsProbeThroughProxy(
                    profile = profile,
                    host = probeHost,
                    port = probePort,
                    path = probePath,
                    timeoutMs = timeoutMs,
                    protectSocket = protectSocket
                )
                val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)

                if (probe.statusCode in listOf(200, 204)) {
                    var geo: GeoLookupResult? = null
                    if (fetchGeoInfo) {
                        geo = tryFetchGeoThroughProxy(profile, 6_000, protectSocket)
                    }
                    return@withContext ProxyTestResult.Success(
                        latencyMs = latencyMs,
                        publicIp = geo?.ip.orEmpty(),
                        country = geo?.country.orEmpty(),
                        city = geo?.city.orEmpty(),
                        isp = geo?.isp.orEmpty(),
                        probeUrl = "https://$probeHost$probePath",
                        connectMs = probe.connectMs,
                        firstResponseMs = probe.firstResponseMs
                    )
                }

                // Unexpected HTTP status through the proxy
                lastFailure = ProxyTestResult.Failure(
                    reason = ProxyErrorKind.NOT_RESPONDING.label,
                    kind = ProxyErrorKind.NOT_RESPONDING,
                    rawServerReply = "HTTPS $probeHost$probePath -> ${probe.statusLine}"
                )
            } catch (e: AuthException) {
                // Auth rejection is final — don't waste time retrying the fallback URL
                return@withContext ProxyTestResult.Failure(
                    reason = ProxyErrorKind.AUTH_OR_NO_DATA.messageFor(profile.protocol),
                    kind = ProxyErrorKind.AUTH_OR_NO_DATA,
                    rawServerReply = redactSecrets(e.rawReply, profile)
                )
            } catch (e: ProxyReplyException) {
                lastFailure = ProxyTestResult.Failure(
                    reason = ProxyErrorKind.NOT_RESPONDING.label,
                    kind = ProxyErrorKind.NOT_RESPONDING,
                    rawServerReply = redactSecrets(e.rawReply, profile)
                )
            } catch (e: SocketTimeoutException) {
                lastFailure = ProxyTestResult.Failure(
                    reason = ProxyErrorKind.TIMEOUT.label,
                    kind = ProxyErrorKind.TIMEOUT,
                    rawServerReply = redactSecrets("SocketTimeoutException on $probeHost: ${e.message ?: "timed out"}", profile)
                )
            } catch (e: UnknownHostException) {
                return@withContext ProxyTestResult.Failure(
                    reason = ProxyErrorKind.UNREACHABLE.label,
                    kind = ProxyErrorKind.UNREACHABLE,
                    rawServerReply = "UnknownHostException: ${e.message ?: profile.host}"
                )
            } catch (e: ConnectException) {
                return@withContext ProxyTestResult.Failure(
                    reason = ProxyErrorKind.UNREACHABLE.label,
                    kind = ProxyErrorKind.UNREACHABLE,
                    rawServerReply = "ConnectException: ${e.message ?: profile.endpointLabel}"
                )
            } catch (e: NoRouteToHostException) {
                return@withContext ProxyTestResult.Failure(
                    reason = ProxyErrorKind.NO_INTERNET.label,
                    kind = ProxyErrorKind.NO_INTERNET,
                    rawServerReply = "NoRouteToHostException: ${e.message ?: profile.endpointLabel}"
                )
            } catch (e: EOFException) {
                lastFailure = ProxyTestResult.Failure(
                    reason = ProxyErrorKind.NOT_RESPONDING.label,
                    kind = ProxyErrorKind.NOT_RESPONDING,
                    rawServerReply = "EOFException: ${e.message ?: "empty reply"}"
                )
            } catch (e: SocketException) {
                val msg = e.message.orEmpty()
                val kind = when {
                    msg.contains("ENETUNREACH", true) || msg.contains("network is unreachable", true) ->
                        ProxyErrorKind.NO_INTERNET
                    msg.contains("ECONNREFUSED", true) || msg.contains("refused", true) ->
                        ProxyErrorKind.UNREACHABLE
                    else -> ProxyErrorKind.NOT_RESPONDING
                }
                lastFailure = ProxyTestResult.Failure(
                    reason = kind.label,
                    kind = kind,
                    rawServerReply = redactSecrets("SocketException: $msg", profile)
                )
            } catch (e: Exception) {
                val raw = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                val safe = redactSecrets(raw, profile)
                val kind = when {
                    safe.contains("407") || safe.contains("auth", true) -> ProxyErrorKind.AUTH_OR_NO_DATA
                    safe.contains("timeout", true) || safe.contains("timed out", true) -> ProxyErrorKind.TIMEOUT
                    safe.contains("refused", true) || safe.contains("unreachable", true) -> ProxyErrorKind.UNREACHABLE
                    else -> ProxyErrorKind.NOT_RESPONDING
                }
                lastFailure = ProxyTestResult.Failure(
                    reason = kind.messageFor(profile.protocol),
                    kind = kind,
                    rawServerReply = safe
                )
            }
        }

        lastFailure ?: ProxyTestResult.Failure(
            reason = ProxyErrorKind.NOT_RESPONDING.label,
            kind = ProxyErrorKind.NOT_RESPONDING,
            rawServerReply = "No probe succeeded."
        )
    }

    /**
     * Disambiguates auth rejection (SOCKS5 auth fail or HTTP 407) using the provider's quota API:
     * - Remaining == 0  -> "No internet package available"
     * - Remaining > 0   -> "Wrong username or password"
     * - Unknown / no API -> "Wrong username/password, or data finished"
     */
    suspend fun resolveFailureWithQuota(
        profile: ProxyProfile,
        failure: ProxyTestResult.Failure,
        fetchQuotaUseCase: FetchQuotaUsageUseCase
    ): Pair<ProxyTestResult.Failure, QuotaUsageInfo?> {
        val isAuthFailure = failure.kind == ProxyErrorKind.AUTH_OR_NO_DATA ||
            failure.kind == ProxyErrorKind.AUTH_FAILED
        if (!isAuthFailure) return failure.copy(reason = failure.kind.messageFor(profile.protocol)) to null

        if (!profile.hasUsageApi) {
            return failure.copy(
                reason = ProxyErrorKind.AUTH_OR_NO_DATA.messageFor(profile.protocol),
                kind = ProxyErrorKind.AUTH_OR_NO_DATA
            ) to null
        }

        val quota = fetchQuotaUseCase.fetch(profile)
        val remaining = quota.remainingBytes
        val resolvedKind = when {
            !quota.sourceIsApi || remaining == null -> ProxyErrorKind.AUTH_OR_NO_DATA
            remaining <= 0L -> ProxyErrorKind.NO_DATA
            else -> ProxyErrorKind.AUTH_FAILED
        }
        return failure.copy(
            reason = resolvedKind.messageFor(profile.protocol),
            kind = resolvedKind
        ) to quota
    }

    private data class ProbeResult(
        val statusCode: Int,
        val statusLine: String,
        val connectMs: Long,
        val firstResponseMs: Long
    )

    private fun sendHttpsProbeThroughProxy(
        profile: ProxyProfile,
        host: String,
        port: Int,
        path: String,
        timeoutMs: Int,
        protectSocket: ((Socket) -> Boolean)?
    ): ProbeResult {
        var tunnel: Socket? = null
        var tlsSocket: SSLSocket? = null
        return try {
            val connectStart = System.nanoTime()
            tunnel = openProxiedSocket(profile, host, port, timeoutMs, protectSocket)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(tunnel, host, port, true) as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.soTimeout = timeoutMs
            ssl.startHandshake()
            val connectMs = ((System.nanoTime() - connectStart) / 1_000_000L).coerceAtLeast(1L)
            tlsSocket = ssl

            val reqStart = System.nanoTime()
            val out = ssl.getOutputStream()
            val req = "GET $path HTTP/1.1\r\n" +
                "Host: $host\r\n" +
                "User-Agent: XenoxProxy/1.0\r\n" +
                "Connection: close\r\n\r\n"
            out.write(req.toByteArray(StandardCharsets.US_ASCII))
            out.flush()

            val headers = readHttpHeaders(BufferedInputStream(ssl.getInputStream()))
            val firstResponseMs = ((System.nanoTime() - reqStart) / 1_000_000L).coerceAtLeast(1L)
            val statusLine = headers.lineSequence().firstOrNull().orEmpty().trim()
            val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
            ProbeResult(code, statusLine, connectMs, firstResponseMs)
        } finally {
            try {
                tlsSocket?.close()
            } catch (_: Exception) {
            }
            try {
                tunnel?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun tryFetchGeoThroughProxy(
        profile: ProxyProfile,
        timeoutMs: Int,
        protectSocket: ((Socket) -> Boolean)?
    ): GeoLookupResult? {
        return tryFetchIpApiHttp(profile, timeoutMs, protectSocket)
            ?: tryFetchIpWhoIsHttps(profile, timeoutMs, protectSocket)
            ?: tryFetchIpifyHttps(profile, timeoutMs, protectSocket)
            ?: tryFetchIpifyHttp(profile, timeoutMs, protectSocket)
    }

    private fun tryFetchIpApiHttp(
        profile: ProxyProfile,
        timeoutMs: Int,
        protectSocket: ((Socket) -> Boolean)?
    ): GeoLookupResult? {
        var socket: Socket? = null
        return try {
            socket = openProxiedSocket(profile, "ip-api.com", 80, timeoutMs, protectSocket)
            socket.soTimeout = timeoutMs
            val out = BufferedOutputStream(socket.getOutputStream())
            val req = "GET /json/?fields=status,country,countryCode,city,isp,query HTTP/1.1\r\n" +
                "Host: ip-api.com\r\n" +
                "User-Agent: XenoxProxy/1.0\r\n" +
                "Connection: close\r\n\r\n"
            out.write(req.toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            val body = readHttpResponseBody(BufferedInputStream(socket.getInputStream()))
            parseIpApiJson(body)
        } catch (_: Exception) {
            null
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    private fun tryFetchIpWhoIsHttps(
        profile: ProxyProfile,
        timeoutMs: Int,
        protectSocket: ((Socket) -> Boolean)?
    ): GeoLookupResult? {
        var tunnel: Socket? = null
        var tlsSocket: SSLSocket? = null
        return try {
            tunnel = openProxiedSocket(profile, "ipwho.is", 443, timeoutMs, protectSocket)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(tunnel, "ipwho.is", 443, true) as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.soTimeout = timeoutMs
            ssl.startHandshake()
            tlsSocket = ssl

            val out = BufferedOutputStream(ssl.getOutputStream())
            val req = "GET / HTTP/1.1\r\n" +
                "Host: ipwho.is\r\n" +
                "User-Agent: XenoxProxy/1.0\r\n" +
                "Accept: application/json\r\n" +
                "Connection: close\r\n\r\n"
            out.write(req.toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            val body = readHttpResponseBody(BufferedInputStream(ssl.getInputStream()))
            parseIpWhoIsJson(body)
        } catch (_: Exception) {
            null
        } finally {
            try { tlsSocket?.close() } catch (_: Exception) {}
            try { tunnel?.close() } catch (_: Exception) {}
        }
    }

    private fun tryFetchIpifyHttps(
        profile: ProxyProfile,
        timeoutMs: Int,
        protectSocket: ((Socket) -> Boolean)?
    ): GeoLookupResult? {
        var tunnel: Socket? = null
        var tlsSocket: SSLSocket? = null
        return try {
            tunnel = openProxiedSocket(profile, "api.ipify.org", 443, timeoutMs, protectSocket)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(tunnel, "api.ipify.org", 443, true) as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.soTimeout = timeoutMs
            ssl.startHandshake()
            tlsSocket = ssl

            val out = BufferedOutputStream(ssl.getOutputStream())
            out.write(
                "GET /?format=text HTTP/1.1\r\nHost: api.ipify.org\r\nConnection: close\r\n\r\n"
                    .toByteArray(StandardCharsets.US_ASCII)
            )
            out.flush()
            val ip = readHttpResponseBody(BufferedInputStream(ssl.getInputStream())).trim()
            ip.takeIf { it.isNotBlank() && it.length <= 48 && !it.contains("<") }?.let { GeoLookupResult(ip = it) }
        } catch (_: Exception) {
            null
        } finally {
            try { tlsSocket?.close() } catch (_: Exception) {}
            try { tunnel?.close() } catch (_: Exception) {}
        }
    }

    private fun tryFetchIpifyHttp(
        profile: ProxyProfile,
        timeoutMs: Int,
        protectSocket: ((Socket) -> Boolean)?
    ): GeoLookupResult? {
        var socket: Socket? = null
        return try {
            socket = openProxiedSocket(profile, "api.ipify.org", 80, timeoutMs, protectSocket)
            socket.soTimeout = timeoutMs
            val out = BufferedOutputStream(socket.getOutputStream())
            out.write(
                "GET /?format=text HTTP/1.1\r\nHost: api.ipify.org\r\nConnection: close\r\n\r\n"
                    .toByteArray(StandardCharsets.US_ASCII)
            )
            out.flush()
            val ip = readHttpResponseBody(BufferedInputStream(socket.getInputStream())).trim()
            ip.takeIf { it.isNotBlank() && it.length <= 48 && !it.contains("<") }?.let { GeoLookupResult(ip = it) }
        } catch (_: Exception) {
            null
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    private fun parseIpApiJson(raw: String): GeoLookupResult? {
        return try {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val obj = json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject
            val ip = obj["query"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return null
            val country = obj["country"]?.jsonPrimitive?.content.orEmpty()
            val code = obj["countryCode"]?.jsonPrimitive?.content.orEmpty()
            val city = obj["city"]?.jsonPrimitive?.content.orEmpty()
            val isp = obj["isp"]?.jsonPrimitive?.content.orEmpty()
            val countryDisplay = if (country.isNotBlank() && code.isNotBlank()) "$country ($code)" else country
            GeoLookupResult(
                ip = ip,
                country = countryDisplay,
                city = city,
                isp = isp
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseIpWhoIsJson(raw: String): GeoLookupResult? {
        return try {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val obj = json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject
            val ip = obj["ip"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: return null
            val country = obj["country"]?.jsonPrimitive?.content.orEmpty()
            val code = obj["country_code"]?.jsonPrimitive?.content.orEmpty()
            val city = obj["city"]?.jsonPrimitive?.content.orEmpty()
            val isp = (obj["connection"] as? kotlinx.serialization.json.JsonObject)
                ?.get("isp")?.jsonPrimitive?.content.orEmpty()
            val countryDisplay = if (country.isNotBlank() && code.isNotBlank()) "$country ($code)" else country
            GeoLookupResult(
                ip = ip,
                country = countryDisplay,
                city = city,
                isp = isp
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Opens a TCP socket connected to [targetHost]:[targetPort] through [profile].
     * Also reused by LocalSocks5Bridge for upstream connections.
     */
    fun openProxiedSocket(
        profile: ProxyProfile,
        targetHost: String,
        targetPort: Int,
        timeoutMs: Int = 10_000,
        protectSocket: ((Socket) -> Boolean)? = null
    ): Socket {
        val host = sanitizeHost(profile.host)
        val rawSocket = Socket()
        protectSocket?.invoke(rawSocket)
        rawSocket.tcpNoDelay = true
        try {
            rawSocket.receiveBufferSize = 64 * 1024
            rawSocket.sendBufferSize = 64 * 1024
        } catch (_: Exception) {
        }
        rawSocket.connect(InetSocketAddress(host, profile.port), timeoutMs)
        rawSocket.soTimeout = timeoutMs

        val socket: Socket = if (profile.protocol == ProxyProtocol.HTTPS) {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(rawSocket, host, profile.port, true) as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            ssl.startHandshake()
            ssl
        } else {
            rawSocket
        }

        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())

        try {
            when (profile.protocol) {
                ProxyProtocol.SOCKS5 -> performSocks5Handshake(profile, targetHost, targetPort, input, output)
                ProxyProtocol.SOCKS4 -> performSocks4Handshake(profile, targetHost, targetPort, input, output)
                ProxyProtocol.HTTP, ProxyProtocol.HTTPS -> performHttpConnect(profile, targetHost, targetPort, input, output)
            }
        } catch (e: Exception) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
            throw e
        }
        return socket
    }

    private fun performSocks5Handshake(
        profile: ProxyProfile,
        targetHost: String,
        targetPort: Int,
        input: InputStream,
        output: OutputStream
    ) {
        val useAuth = profile.authMethod == AuthMethod.USER_PASS && profile.username.isNotEmpty()
        if (useAuth) {
            output.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
        } else {
            output.write(byteArrayOf(0x05, 0x01, 0x00))
        }
        output.flush()

        val ver = input.read()
        val chosen = input.read()
        if (ver < 0 || chosen < 0) throw EOFException("SOCKS5 greeting reply closed")
        val greetReply = "SOCKS5 greeting reply: ver=0x${ver.toString(16)}, method=0x${chosen.toString(16)}"
        if (ver != 0x05) throw ProxyReplyException("Invalid SOCKS5 server", greetReply)
        if (chosen == 0xFF) throw AuthException("SOCKS5 auth method rejected", greetReply)

        if (chosen == 0x02) {
            val userBytes = profile.username.toByteArray(StandardCharsets.UTF_8)
            val passBytes = profile.password.toByteArray(StandardCharsets.UTF_8)
            require(userBytes.size <= 255 && passBytes.size <= 255) { "Credentials exceed 255 bytes." }
            output.write(0x01)
            output.write(userBytes.size)
            output.write(userBytes)
            output.write(passBytes.size)
            output.write(passBytes)
            output.flush()

            val authVer = input.read()
            val authStatus = input.read()
            if (authVer < 0 || authStatus < 0) throw EOFException("SOCKS5 auth reply closed")
            val authReply = "SOCKS5 auth reply: ver=0x${authVer.toString(16)}, status=0x${authStatus.toString(16)}"
            if (authVer != 0x01 || authStatus != 0x00) {
                throw AuthException("SOCKS5 authentication failed", authReply)
            }
        } else if (chosen != 0x00) {
            throw AuthException("Unsupported SOCKS5 auth method", greetReply)
        }

        val hostBytes = targetHost.toByteArray(StandardCharsets.UTF_8)
        output.write(0x05)
        output.write(0x01)
        output.write(0x00)
        val ipv4 = parseIpv4(targetHost)
        if (ipv4 != null) {
            output.write(0x01)
            output.write(ipv4)
        } else {
            require(hostBytes.size <= 255) { "Target hostname too long." }
            output.write(0x03)
            output.write(hostBytes.size)
            output.write(hostBytes)
        }
        output.write((targetPort shr 8) and 0xFF)
        output.write(targetPort and 0xFF)
        output.flush()

        val replyVer = input.read()
        val rep = input.read()
        val rsv = input.read()
        val atyp = input.read()
        if (replyVer < 0 || rep < 0 || rsv < 0 || atyp < 0) throw EOFException("SOCKS5 CONNECT reply closed")
        val connectReply = "SOCKS5 CONNECT reply: ver=0x${replyVer.toString(16)}, rep=0x${rep.toString(16)}, atyp=0x${atyp.toString(16)}"
        if (replyVer != 0x05 || rep != 0x00) {
            throw ProxyReplyException("SOCKS5 CONNECT rejected", connectReply)
        }

        when (atyp) {
            0x01 -> skipExact(input, 4 + 2)
            0x03 -> {
                val len = input.read()
                if (len < 0) throw EOFException("Truncated SOCKS5 domain reply")
                skipExact(input, len + 2)
            }
            0x04 -> skipExact(input, 16 + 2)
            else -> throw ProxyReplyException("Unknown SOCKS5 address type", connectReply)
        }
    }

    private fun performSocks4Handshake(
        profile: ProxyProfile,
        targetHost: String,
        targetPort: Int,
        input: InputStream,
        output: OutputStream
    ) {
        val ipv4 = parseIpv4(targetHost)
        val userBytes = if (profile.authMethod == AuthMethod.USER_PASS) {
            profile.username.toByteArray(StandardCharsets.UTF_8)
        } else {
            ByteArray(0)
        }
        output.write(0x04)
        output.write(0x01)
        output.write((targetPort shr 8) and 0xFF)
        output.write(targetPort and 0xFF)
        if (ipv4 != null) {
            output.write(ipv4)
            output.write(userBytes)
            output.write(0x00)
        } else {
            output.write(byteArrayOf(0, 0, 0, 1))
            output.write(userBytes)
            output.write(0x00)
            output.write(targetHost.toByteArray(StandardCharsets.UTF_8))
            output.write(0x00)
        }
        output.flush()

        val vn = input.read()
        val status = input.read()
        if (vn < 0 || status < 0) throw EOFException("SOCKS4 reply closed")
        skipExact(input, 6)
        val rawReply = "SOCKS4 reply: vn=0x${vn.toString(16)}, cd=0x${status.toString(16)}"
        if (vn != 0x00 || status != 0x5A) {
            // 0x5D indicates userid mismatch/rejection
            if (status == 0x5D) {
                throw AuthException("SOCKS4 auth rejected", rawReply)
            }
            throw ProxyReplyException("SOCKS4 CONNECT rejected", rawReply)
        }
    }

    private fun performHttpConnect(
        profile: ProxyProfile,
        targetHost: String,
        targetPort: Int,
        input: InputStream,
        output: OutputStream
    ) {
        val hostHeader = if (targetHost.contains(":") && !targetHost.startsWith("[")) {
            "[$targetHost]:$targetPort"
        } else {
            "$targetHost:$targetPort"
        }
        val sb = StringBuilder()
        sb.append("CONNECT ").append(hostHeader).append(" HTTP/1.1\r\n")
        sb.append("Host: ").append(hostHeader).append("\r\n")
        if (profile.authMethod == AuthMethod.USER_PASS && profile.username.isNotEmpty()) {
            val token = Base64.getEncoder().encodeToString(
                "${profile.username}:${profile.password}".toByteArray(StandardCharsets.UTF_8)
            )
            sb.append("Proxy-Authorization: Basic ").append(token).append("\r\n")
        }
        sb.append("Proxy-Connection: keep-alive\r\n\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        output.flush()

        val headers = readHttpHeaders(input)
        val statusLine = headers.lineSequence().firstOrNull().orEmpty().trim()
        val code = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
        val compactReply = headers.lines().take(4).joinToString(" | ").trim()
        if (code == 407) {
            throw AuthException("HTTP 407 Proxy Authentication Required", compactReply)
        }
        if (code !in 200..299) {
            throw ProxyReplyException("HTTP CONNECT failed", compactReply)
        }
    }

    private fun readHttpHeaders(input: InputStream): String {
        val buf = StringBuilder()
        var matched = 0
        while (buf.length < 8192) {
            val b = input.read()
            if (b < 0) throw EOFException("Connection closed before HTTP headers completed")
            buf.append(b.toChar())
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        return buf.toString()
    }

    internal fun readHttpResponseBody(input: InputStream, maxBytes: Int = 65_536): String {
        val headerText = readHttpHeaders(input)
        val lines = headerText.split("\r\n")
        val statusCode = lines.firstOrNull()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
        if (statusCode !in 200..299) return ""

        var contentLength: Int? = null
        var isChunked = false
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val key = line.substring(0, idx).trim().lowercase()
            val value = line.substring(idx + 1).trim()
            if (key == "content-length") {
                contentLength = value.toIntOrNull()?.coerceIn(0, maxBytes)
            } else if (key == "transfer-encoding" && value.contains("chunked", ignoreCase = true)) {
                isChunked = true
            }
        }

        val out = ByteArrayOutputStream()
        if (isChunked) {
            while (out.size() < maxBytes) {
                val sizeLine = readLineAscii(input)?.trim() ?: break
                val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                if (chunkSize <= 0) break
                val toRead = minOf(chunkSize, maxBytes - out.size())
                copyExact(input, out, toRead)
                if (chunkSize > toRead) skipExact(input, chunkSize - toRead)
                readLineAscii(input) // trailing CRLF
            }
        } else if (contentLength != null) {
            copyExact(input, out, contentLength)
        } else {
            val buf = ByteArray(4096)
            while (out.size() < maxBytes) {
                val remaining = maxBytes - out.size()
                val n = input.read(buf, 0, minOf(buf.size, remaining))
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun readLineAscii(input: InputStream): String? {
        val sb = StringBuilder()
        var gotAny = false
        while (sb.length < 4096) {
            val b = input.read()
            if (b < 0) return if (gotAny) sb.toString() else null
            gotAny = true
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun copyExact(input: InputStream, output: ByteArrayOutputStream, count: Int) {
        var remaining = count
        val buf = ByteArray(minOf(count.coerceAtLeast(1), 4096))
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(remaining, buf.size))
            if (read < 0) break
            output.write(buf, 0, read)
            remaining -= read
        }
    }

    internal fun sanitizeHost(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith('[') && trimmed.endsWith(']') && trimmed.length > 2) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
    }

    private fun skipExact(input: InputStream, count: Int) {
        var remaining = count
        val scratch = ByteArray(minOf(count, 64))
        while (remaining > 0) {
            val read = input.read(scratch, 0, minOf(remaining, scratch.size))
            if (read < 0) throw EOFException("Unexpected EOF from proxy")
            remaining -= read
        }
    }

    private fun parseIpv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0..3) {
            val n = parts[i].toIntOrNull() ?: return null
            if (n !in 0..255) return null
            bytes[i] = n.toByte()
        }
        return bytes
    }

    private fun redactSecrets(raw: String, profile: ProxyProfile): String {
        var out = raw
        if (profile.password.isNotEmpty()) out = out.replace(profile.password, "••••••")
        if (profile.usageApiKey.isNotEmpty()) out = out.replace(profile.usageApiKey, "••••••")
        return out
    }
}
