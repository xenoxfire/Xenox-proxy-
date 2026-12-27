package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.repository.LogRepositoryImpl
import com.example.data.vpn.HevTunnelEngine
import com.example.domain.model.AuthMethod
import com.example.domain.model.DnsMode
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertTrue("Expected non-blank app_name", appName.isNotBlank())
  }

  @Test
  fun `hev tunnel config uses mtu 1500 ipv6 capture valid mapdns and omits secrets`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val engine = HevTunnelEngine(context, LogRepositoryImpl())
    val profile = ProxyProfile(
      name = "Test",
      protocol = ProxyProtocol.SOCKS5,
      host = "proxy.example.com",
      port = 1080,
      authMethod = AuthMethod.USER_PASS,
      username = "alice",
      password = "SuperSecretPassword",
      dnsMode = DnsMode.PROXY
    )
    val file = engine.writeConfig(profile, bridgePort = 12345, effectiveDnsIp = HevTunnelEngine.MAPDNS_IPV4, allowUdp = false)
    val yaml = file.readText(Charsets.UTF_8)
    assertTrue(yaml.contains("mtu: 1500"))
    assertTrue(yaml.contains("ipv4: 198.18.0.1"))
    assertTrue(yaml.contains("ipv6: 'fd00:198:18::1'"))
    assertTrue(yaml.contains("address: '127.0.0.1'"))
    assertTrue(yaml.contains("port: 12345"))
    assertTrue(yaml.contains("udp: 'udp'"))
    assertTrue(yaml.contains("mapdns:"))
    assertTrue(yaml.contains("network: 198.19.0.0"))
    assertTrue(yaml.contains("netmask: 255.255.0.0"))
    assertFalse("Must not use reserved 240.0.0.0/4 range", yaml.contains("240.0.0.0"))
    assertTrue(yaml.contains("log-level: 'error'"))
    assertFalse("Must not leak upstream password into bridge YAML", yaml.contains("SuperSecretPassword"))
  }
}
