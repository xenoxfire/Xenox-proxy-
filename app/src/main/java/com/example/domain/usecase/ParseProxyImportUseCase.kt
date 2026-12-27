package com.example.domain.usecase

import com.example.domain.model.AuthMethod
import com.example.domain.model.DnsMode
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import javax.inject.Inject

/**
 * Parses proxy strings in formats:
 * - host:port
 * - host:port:user:pass
 * - user:pass@host:port
 * - socks5://[user:pass@]host:port[#name]
 * - socks4://[user:pass@]host:port[#name]
 * - http://[user:pass@]host:port[#name]
 * - https://[user:pass@]host:port[#name]
 */
class ParseProxyImportUseCase @Inject constructor() {

    fun parse(rawInput: String, defaultProtocol: ProxyProtocol = ProxyProtocol.SOCKS5): Result<ProxyProfile> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter a proxy URL or host:port[:user:pass] string."))
        }

        return try {
            if (trimmed.contains("://")) {
                parseUri(trimmed)
            } else if (trimmed.contains("@")) {
                parseUserAtHost(trimmed, defaultProtocol)
            } else {
                parseColonSeparated(trimmed, defaultProtocol)
            }
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Could not parse proxy format: ${e.message ?: "invalid syntax"}"))
        }
    }

    private fun parseUri(input: String): Result<ProxyProfile> {
        val uri = URI(input)
        val protocol = when (uri.scheme?.lowercase()) {
            "socks5", "socks5h", "socks" -> ProxyProtocol.SOCKS5
            "socks4", "socks4a" -> ProxyProtocol.SOCKS4
            "http" -> ProxyProtocol.HTTP
            "https" -> ProxyProtocol.HTTPS
            else -> throw IllegalArgumentException("Unsupported scheme '${uri.scheme}'. Use socks5, socks4, http, or https.")
        }

        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing server host in URL.")
        val port = if (uri.port > 0) uri.port else protocol.defaultPort
        validatePort(port)

        var username = ""
        var password = ""
        var authMethod = AuthMethod.NONE
        uri.rawUserInfo?.takeIf { it.isNotBlank() }?.let { rawInfo ->
            val sep = rawInfo.indexOf(':')
            if (sep >= 0) {
                username = decode(rawInfo.substring(0, sep))
                password = decode(rawInfo.substring(sep + 1))
            } else {
                username = decode(rawInfo)
            }
            if (username.isNotBlank()) {
                authMethod = AuthMethod.USER_PASS
            }
        }

        val fragmentName = uri.fragment?.let { decode(it).trim() }.orEmpty()
        val name = fragmentName.ifBlank { "${protocol.displayName} $host:$port" }

        return Result.success(
            ProxyProfile(
                name = name,
                protocol = protocol,
                host = host,
                port = port,
                authMethod = authMethod,
                username = username,
                password = password,
                dnsMode = DnsMode.PROXY
            )
        )
    }

    private fun parseUserAtHost(input: String, defaultProtocol: ProxyProtocol): Result<ProxyProfile> {
        val atIdx = input.lastIndexOf('@')
        val authPart = input.substring(0, atIdx)
        val hostPart = input.substring(atIdx + 1)
        val sep = authPart.indexOf(':')
        val username = if (sep >= 0) authPart.substring(0, sep).trim() else authPart.trim()
        val password = if (sep >= 0) authPart.substring(sep + 1) else ""

        val (host, port) = parseHostPort(hostPart, defaultProtocol.defaultPort)
        validateHost(host)
        validatePort(port)

        return Result.success(
            ProxyProfile(
                name = "${defaultProtocol.displayName} $host:$port",
                protocol = defaultProtocol,
                host = host,
                port = port,
                authMethod = if (username.isNotBlank()) AuthMethod.USER_PASS else AuthMethod.NONE,
                username = username,
                password = password,
                dnsMode = DnsMode.PROXY
            )
        )
    }

    private fun parseColonSeparated(input: String, defaultProtocol: ProxyProtocol): Result<ProxyProfile> {
        // Handle IPv6 wrapped in brackets: [::1]:1080 or [::1]:1080:user:pass
        if (input.startsWith("[")) {
            val closeIdx = input.indexOf(']')
            if (closeIdx <= 1) throw IllegalArgumentException("Malformed IPv6 host.")
            val host = input.substring(1, closeIdx)
            val rest = input.substring(closeIdx + 1).removePrefix(":")
            val parts = rest.split(":", limit = 3)
            val port = parts.getOrNull(0)?.toIntOrNull()
                ?: throw IllegalArgumentException("Missing or invalid port number.")
            validatePort(port)
            val username = parts.getOrNull(1)?.trim().orEmpty()
            val password = parts.getOrNull(2).orEmpty()
            return Result.success(
                ProxyProfile(
                    name = "${defaultProtocol.displayName} $host:$port",
                    protocol = defaultProtocol,
                    host = host,
                    port = port,
                    authMethod = if (username.isNotBlank()) AuthMethod.USER_PASS else AuthMethod.NONE,
                    username = username,
                    password = password,
                    dnsMode = DnsMode.PROXY
                )
            )
        }

        val parts = input.split(":", limit = 4)
        if (parts.size < 2) {
            throw IllegalArgumentException("Expected host:port or host:port:user:pass.")
        }
        val host = parts[0].trim()
        validateHost(host)
        val port = parts[1].trim().toIntOrNull()
            ?: throw IllegalArgumentException("Port must be a number between 1 and 65535.")
        validatePort(port)

        val username = parts.getOrNull(2)?.trim().orEmpty()
        val password = parts.getOrNull(3).orEmpty()
        val authMethod = if (username.isNotBlank() || password.isNotBlank()) AuthMethod.USER_PASS else AuthMethod.NONE

        return Result.success(
            ProxyProfile(
                name = "${defaultProtocol.displayName} $host:$port",
                protocol = defaultProtocol,
                host = host,
                port = port,
                authMethod = authMethod,
                username = username,
                password = password,
                dnsMode = DnsMode.PROXY
            )
        )
    }

    private fun parseHostPort(hostPort: String, defaultPort: Int): Pair<String, Int> {
        val trimmed = hostPort.trim()
        return if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1) throw IllegalArgumentException("Malformed IPv6 host.")
            val host = trimmed.substring(1, closeIdx)
            val portStr = trimmed.substring(closeIdx + 1).removePrefix(":")
            host to (portStr.toIntOrNull() ?: defaultPort)
        } else {
            val idx = trimmed.lastIndexOf(':')
            if (idx < 0) {
                trimmed to defaultPort
            } else {
                val port = trimmed.substring(idx + 1).toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid port number.")
                trimmed.substring(0, idx) to port
            }
        }
    }

    private fun validateHost(host: String) {
        if (host.isBlank() || host.contains(" ") || host.contains("/") || host.contains("\n")) {
            throw IllegalArgumentException("Enter a valid hostname or IP address.")
        }
    }

    private fun validatePort(port: Int) {
        if (port !in 1..65535) {
            throw IllegalArgumentException("Port must be between 1 and 65535.")
        }
    }

    private fun decode(value: String): String =
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
}
