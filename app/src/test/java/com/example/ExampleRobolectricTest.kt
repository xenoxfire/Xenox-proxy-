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
  fun `hev tunnel config is ipv4 only and omits secrets when using bridge`() {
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
    val file = engine.writeConfig(profile, bridgePort = 12345, effectiveDnsIp = "198.18.0.2", allowUdp = false)
    val yaml = file.readText(Charsets.UTF_8)
    assertTrue(yaml.contains("ipv4: 198.18.0.1"))
    assertFalse("Should not declare ipv6 when TUN is IPv4-only", yaml.contains("ipv6:"))
    assertTrue(yaml.contains("address: '127.0.0.1'"))
    assertTrue(yaml.contains("port: 12345"))
    assertTrue(yaml.contains("mapdns:"))
    assertFalse("Must not leak upstream password into bridge YAML", yaml.contains("SuperSecretPassword"))
  }
}
