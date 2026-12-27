package com.example

import com.example.data.repository.LogRepositoryImpl
import com.example.domain.model.AuthMethod
import com.example.domain.model.ProxyProtocol
import com.example.domain.usecase.ParseProxyImportUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XenoxUnitTest {

    private val parser = ParseProxyImportUseCase()

    @Test
    fun parseHostPortUserPass() {
        val result = parser.parse("192.0.2.10:1080:alice:s3cr3tPass", ProxyProtocol.SOCKS5)
        assertTrue(result.isSuccess)
        val p = result.getOrThrow()
        assertEquals("192.0.2.10", p.host)
        assertEquals(1080, p.port)
        assertEquals(AuthMethod.USER_PASS, p.authMethod)
        assertEquals("alice", p.username)
        assertEquals("s3cr3tPass", p.password)
        assertEquals(ProxyProtocol.SOCKS5, p.protocol)
    }

    @Test
    fun parseProxyUrlWithFragmentAndAuth() {
        val result = parser.parse("https://bob:my%20pass@proxy.example.com:8443#WorkProxy")
        assertTrue(result.isSuccess)
        val p = result.getOrThrow()
        assertEquals(ProxyProtocol.HTTPS, p.protocol)
        assertEquals("proxy.example.com", p.host)
        assertEquals(8443, p.port)
        assertEquals("bob", p.username)
        assertEquals("my pass", p.password)
        assertEquals("WorkProxy", p.name)
    }

    @Test
    fun parseRejectsInvalidPort() {
        assertTrue(parser.parse("10.0.0.1:99999").isFailure)
        assertTrue(parser.parse("not-a-proxy").isFailure)
    }

    @Test
    fun logRepositoryRedactsSecrets() {
        val logs = LogRepositoryImpl()
        logs.registerSecret("UltraSecret99")
        logs.registerSecret("ApiKeyXyz123")
        logs.info("Test", "Connecting with UltraSecret99, socks5://alice:HiddenPw@1.2.3.4:1080, Bearer ApiKeyXyz123")
        val text = logs.exportAsText()
        assertFalse(text.contains("UltraSecret99"))
        assertFalse(text.contains("HiddenPw"))
        assertFalse(text.contains("ApiKeyXyz123"))
        assertTrue(text.contains("••••••"))
    }

    @Test
    fun dotPathResolvesNestedUsageJson() {
        val logs = LogRepositoryImpl()
        val useCase = com.example.domain.usecase.FetchQuotaUsageUseCase(logs)
        val root = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"data":{"quota":{"total":10240,"used":8400},"expires_at":"2027-01-31"}}"""
        )
        assertEquals("10240", useCase.resolveDotPath(root, "data.quota.total").toString())
        assertEquals("8400", useCase.resolveDotPath(root, "data.quota.used").toString())
        assertEquals("\"2027-01-31\"", useCase.resolveDotPath(root, "data.expires_at").toString())
    }

    @Test
    fun parseCustomHeadersIgnoresMalformedAndBlankLines() {
        val logs = LogRepositoryImpl()
        val useCase = com.example.domain.usecase.FetchQuotaUsageUseCase(logs)
        val headers = useCase.parseCustomHeaders(
            """
            X-API-Key: secret-value-123
            
            malformed-no-colon
            X-Tenant-Id: acme:eu
            : missing-name
            """.trimIndent()
        )
        assertEquals(2, headers.size)
        assertEquals("X-API-Key" to "secret-value-123", headers[0])
        assertEquals("X-Tenant-Id" to "acme:eu", headers[1])
    }

    @Test
    fun exactErrorMessagesMatchSpecification() {
        val socks5 = ProxyProtocol.SOCKS5
        val http = ProxyProtocol.HTTP
        val https = ProxyProtocol.HTTPS
        assertEquals("No internet package available", com.example.domain.model.ProxyErrorKind.NO_DATA.label)
        assertEquals("Invalid username or password", com.example.domain.model.ProxyErrorKind.AUTH_FAILED.label)
        assertEquals(
            "SOCKS5 authentication failed: wrong username/password, or your data is finished",
            com.example.domain.model.ProxyErrorKind.AUTH_OR_NO_DATA.messageFor(socks5)
        )
        assertEquals(
            "HTTP authentication failed: wrong username/password, or your data is finished",
            com.example.domain.model.ProxyErrorKind.AUTH_OR_NO_DATA.messageFor(http)
        )
        assertEquals(
            "HTTP authentication failed: wrong username/password, or your data is finished",
            com.example.domain.model.ProxyErrorKind.AUTH_OR_NO_DATA.messageFor(https)
        )
        assertEquals("Server or port not reachable", com.example.domain.model.ProxyErrorKind.UNREACHABLE.label)
        assertEquals("Connection timed out", com.example.domain.model.ProxyErrorKind.TIMEOUT.label)
        assertEquals("No internet connection", com.example.domain.model.ProxyErrorKind.NO_INTERNET.label)
        assertEquals("Proxy not responding", com.example.domain.model.ProxyErrorKind.NOT_RESPONDING.label)
    }

    @Test
    fun dotPathResolvesRemainingField() {
        val logs = LogRepositoryImpl()
        val useCase = com.example.domain.usecase.FetchQuotaUsageUseCase(logs)
        val root = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"account":{"traffic":{"remaining_mb":0}}}"""
        )
        assertEquals("0", useCase.resolveDotPath(root, "account.traffic.remaining_mb").toString())
    }

    @Test
    fun sanitizeHostStripsWhitespaceAndIpv6Brackets() {
        val useCase = com.example.domain.usecase.TestProxyConnectionUseCase()
        assertEquals("2001:db8::1", useCase.sanitizeHost("  [2001:db8::1]  "))
        assertEquals("proxy.example.com", useCase.sanitizeHost(" proxy.example.com "))
    }

    @Test
    fun readHttpResponseBodyHandlesContentLengthAndChunked() {
        val useCase = com.example.domain.usecase.TestProxyConnectionUseCase()
        val clResponse = "HTTP/1.1 200 OK\r\nContent-Length: 13\r\nConnection: keep-alive\r\n\r\n{\"ok\":\"true\"}"
        val clBody = useCase.readHttpResponseBody(clResponse.byteInputStream(Charsets.ISO_8859_1))
        assertEquals("{\"ok\":\"true\"}", clBody)

        val chunkedResponse = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nHello\r\n6\r\n World\r\n0\r\n\r\n"
        val chunkedBody = useCase.readHttpResponseBody(chunkedResponse.byteInputStream(Charsets.ISO_8859_1))
        assertEquals("Hello World", chunkedBody)

        val errorResponse = "HTTP/1.1 404 Not Found\r\nContent-Length: 4\r\n\r\nnope"
        assertEquals("", useCase.readHttpResponseBody(errorResponse.byteInputStream(Charsets.ISO_8859_1)))
    }

    @Test
    fun verifyProfileReportsNoInternetAndUnreachable() = kotlinx.coroutines.runBlocking {
        val useCase = com.example.domain.usecase.TestProxyConnectionUseCase()
        val unusedPort = java.net.ServerSocket(0).use { it.localPort }
        val profile = com.example.domain.model.ProxyProfile(
            name = "Dead",
            protocol = ProxyProtocol.SOCKS5,
            host = "127.0.0.1",
            port = unusedPort
        )

        val noNet = useCase.verifyProfile(profile = profile, hasInternet = false, timeoutMs = 1500)
        assertTrue(noNet.result is com.example.domain.model.ProxyTestResult.Failure)
        val noNetFail = noNet.result as com.example.domain.model.ProxyTestResult.Failure
        assertEquals(com.example.domain.model.ProxyErrorKind.NO_INTERNET, noNetFail.kind)
        assertEquals("No internet connection", noNetFail.reason)

        val unreachable = useCase.verifyProfile(profile = profile, hasInternet = true, timeoutMs = 1500)
        assertTrue(unreachable.result is com.example.domain.model.ProxyTestResult.Failure)
        val unreachFail = unreachable.result as com.example.domain.model.ProxyTestResult.Failure
        assertEquals(com.example.domain.model.ProxyErrorKind.UNREACHABLE, unreachFail.kind)
        assertEquals("Server or port not reachable", unreachFail.reason)
    }

    @Test
    fun verifyProfileSocks5AuthFailureUsesProtocolAwareMessage() = kotlinx.coroutines.runBlocking {
        java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val t = Thread {
                try {
                    server.accept().use { sock ->
                        val ins = sock.getInputStream()
                        val outs = sock.getOutputStream()
                        val ver = ins.read()
                        val n = ins.read()
                        if (ver == 5 && n > 0) ins.readNBytes(n)
                        outs.write(byteArrayOf(0x05, 0x02)) // Require user/pass
                        outs.flush()
                        val aver = ins.read()
                        val ulen = ins.read()
                        if (aver == 1 && ulen > 0) ins.readNBytes(ulen)
                        val plen = ins.read()
                        if (plen > 0) ins.readNBytes(plen)
                        outs.write(byteArrayOf(0x01, 0x01)) // Auth rejected
                        outs.flush()
                    }
                } catch (_: Exception) {
                }
            }
            t.start()

            val useCase = com.example.domain.usecase.TestProxyConnectionUseCase()
            val profile = com.example.domain.model.ProxyProfile(
                name = "BadAuth",
                protocol = ProxyProtocol.SOCKS5,
                host = "127.0.0.1",
                port = port,
                authMethod = AuthMethod.USER_PASS,
                username = "alice",
                password = "wrong"
            )
            val outcome = useCase.verifyProfile(profile = profile, hasInternet = true, timeoutMs = 2000)
            t.join(2000)
            assertTrue(outcome.result is com.example.domain.model.ProxyTestResult.Failure)
            val fail = outcome.result as com.example.domain.model.ProxyTestResult.Failure
            assertEquals(com.example.domain.model.ProxyErrorKind.AUTH_OR_NO_DATA, fail.kind)
            assertEquals(
                "SOCKS5 authentication failed: wrong username/password, or your data is finished",
                fail.reason
            )
        }
    }

    @Test
    fun verifyProfileHttp407UsesHttpAwareMessage() = kotlinx.coroutines.runBlocking {
        java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val t = Thread {
                try {
                    server.accept().use { sock ->
                        val ins = sock.getInputStream().bufferedReader()
                        while (true) {
                            val line = ins.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val resp = "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic\r\n\r\n"
                        sock.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                        sock.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                }
            }
            t.start()

            val useCase = com.example.domain.usecase.TestProxyConnectionUseCase()
            val profile = com.example.domain.model.ProxyProfile(
                name = "Http407",
                protocol = ProxyProtocol.HTTP,
                host = "127.0.0.1",
                port = port,
                authMethod = AuthMethod.USER_PASS,
                username = "bob",
                password = "bad"
            )
            val outcome = useCase.verifyProfile(profile = profile, hasInternet = true, timeoutMs = 2000)
            t.join(2000)
            assertTrue(outcome.result is com.example.domain.model.ProxyTestResult.Failure)
            val fail = outcome.result as com.example.domain.model.ProxyTestResult.Failure
            assertEquals(com.example.domain.model.ProxyErrorKind.AUTH_OR_NO_DATA, fail.kind)
            assertEquals(
                "HTTP authentication failed: wrong username/password, or your data is finished",
                fail.reason
            )
        }
    }

    @Test
    fun localSocks5BridgeBlocksUdpAndKillSwitchTraffic() {
        val logs = LogRepositoryImpl()
        val dialer = com.example.domain.usecase.TestProxyConnectionUseCase()
        val unusedPort = java.net.ServerSocket(0).use { it.localPort }
        val profile = com.example.domain.model.ProxyProfile(
            name = "BridgeTest",
            protocol = ProxyProtocol.SOCKS5,
            host = "127.0.0.1",
            port = unusedPort
        )
        var failureCallbacks = 0
        val bridge = com.example.data.vpn.LocalSocks5Bridge(
            profile = profile,
            dialer = dialer,
            logs = logs,
            protectSocket = { true },
            failureThreshold = 1,
            onConsecutiveFailures = { failureCallbacks++ }
        )
        try {
            bridge.setBlocked(true)
            val bridgePort = bridge.start()
            assertTrue(bridgePort > 0)

            // 1. Kill-switch blocks CONNECT with REP=0x02
            java.net.Socket("127.0.0.1", bridgePort).use { s ->
                s.soTimeout = 2000
                val out = s.getOutputStream()
                val ins = s.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                assertEquals(0x05, ins.read())
                assertEquals(0x00, ins.read())

                out.write(byteArrayOf(0x05, 0x01, 0x00, 0x01, 1, 1, 1, 1, 0x00, 0x50))
                out.flush()
                assertEquals(0x05, ins.read())
                assertEquals(0x02, ins.read())
            }

            // 2. UDP ASSOCIATE returns REP=0x07 (TCP fallback enforced)
            java.net.Socket("127.0.0.1", bridgePort).use { s ->
                s.soTimeout = 2000
                val out = s.getOutputStream()
                val ins = s.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                ins.readNBytes(2)
                out.write(byteArrayOf(0x05, 0x03, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                out.flush()
                assertEquals(0x05, ins.read())
                assertEquals(0x07, ins.read())
            }

            // 3. Unblocked CONNECT to unreachable upstream triggers consecutive failure callback & REP=0x05
            bridge.setBlocked(false)
            java.net.Socket("127.0.0.1", bridgePort).use { s ->
                s.soTimeout = 3000
                val out = s.getOutputStream()
                val ins = s.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                ins.readNBytes(2)
                out.write(byteArrayOf(0x05, 0x01, 0x00, 0x01, 1, 1, 1, 1, 0x00, 0x50))
                out.flush()
                assertEquals(0x05, ins.read())
                assertEquals(0x05, ins.read())
            }
            assertTrue(failureCallbacks >= 1)
        } finally {
            bridge.stop()
        }
    }
}
