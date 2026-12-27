package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrpConfigTest {
    private val good = FrpConfig.Settings(enabled = true, serverAddr = "203.0.113.10", serverPort = 7000, token = "secret", tcpEnabled = true, remotePort = 16080, httpsEnabled = true, domain = "Dsh.Example.COM")

    @Test fun fullConfigValidAndEndpointsPreferHttps() {
        val v = FrpConfig.validate(good)
        assertTrue(v.errors.toString(), v.ok)
        val ep = FrpConfig.endpoints(good)
        assertEquals("203.0.113.10:16080", ep.tcpAuthority)
        assertEquals("http://203.0.113.10:16080/", ep.tcpUrl)
        assertEquals("dsh.example.com", ep.httpsAuthority)
        assertEquals("https://dsh.example.com/", ep.httpsUrl)
        assertEquals("https://dsh.example.com/", ep.publicUrl)
        assertEquals(listOf("203.0.113.10:16080", "dsh.example.com"), ep.trustedHosts)
    }

    @Test fun tcpOnlyUsesPublicHostOverrideAndHttpPublicUrl() {
        val s = good.copy(httpsEnabled = false, publicHost = "frp.example.com", serverAddr = "198.51.100.2")
        val ep = FrpConfig.endpoints(s)
        assertEquals("frp.example.com:16080", ep.tcpAuthority)
        assertEquals("http://frp.example.com:16080/", ep.publicUrl)
        assertNull(ep.httpsUrl)
        assertTrue(FrpConfig.validate(s).ok)
    }

    @Test fun validatesHostsPortsTokenAndModes() {
        for (bad in listOf("https://1.2.3.4", "1.2.3.4:7000", "a/b", "bad host", "-bad.com", "999.1.1.1", "")) {
            assertNull(bad, FrpConfig.normalizeHost(bad))
        }
        assertEquals("192.168.1.5", FrpConfig.normalizeHost(" 192.168.1.5 "))
        assertEquals("dsh.example.com", FrpConfig.normalizeDomain("DSH.Example.com."))
        assertNull(FrpConfig.normalizeDomain("wild*.example.com"))
        assertNull(FrpConfig.normalizeDomain("192.168.1.5"))
        assertNull(FrpConfig.normalizeDomain("localhost"))
        val errors = FrpConfig.validate(FrpConfig.Settings(enabled = true, serverAddr = "http://x", serverPort = 0, token = "a\nb", remotePort = 70000)).errors
        assertTrue(errors.any { it.contains("服务器地址") })
        assertTrue(errors.any { it.contains("服务器端口") })
        assertTrue(errors.any { it.contains("Token") })
        assertTrue(errors.any { it.contains("至少启用") })
        val e2 = FrpConfig.validate(good.copy(tcpEnabled = true, remotePort = 0, httpsEnabled = true, domain = "bad_domain")).errors
        assertTrue(e2.any { it.contains("TCP 远程端口") })
        assertTrue(e2.any { it.contains("HTTPS 域名") })
        assertTrue(FrpConfig.validate(good.copy(publicHost = "bad/host")).errors.any { it.contains("公网主机") })
        assertTrue(FrpConfig.validate(good.copy(httpsEnabled = true), certPairPresent = false).errors.any { it.contains("证书链") })
    }

    @Test fun tomlEscapesCredentialsAndConfiguresOnlyDshTarget() {
        val token = "abc\"def\\ghi"
        val s = good.copy(token = token)
        val toml = FrpConfig.buildToml(s, "dsh-68d8deba", "/data/certs/s.crt", "/data/certs/s.key")
        assertTrue(toml, toml.contains("serverAddr = \"203.0.113.10\""))
        assertTrue(toml.contains("serverPort = 7000"))
        assertTrue(toml.contains("auth.method = \"token\""))
        assertTrue(toml.contains("auth.token = \"abc\\\"def\\\\ghi\""))
        assertTrue(toml.contains("transport.tls.enable = true"))
        assertTrue(toml.contains("loginFailExit = false"))
        assertTrue(toml.contains("[[proxies]]"))
        assertTrue(toml.contains("name = \"dsh-68d8deba-tcp\""))
        assertTrue(toml.contains("type = \"tcp\""))
        assertTrue(toml.contains("localIP = \"127.0.0.1\""))
        assertTrue(toml.contains("localPort = 3080"))
        assertTrue(toml.contains("remotePort = 16080"))
        assertTrue(toml.contains("name = \"dsh-68d8deba-https\""))
        assertTrue(toml.contains("type = \"https\""))
        assertTrue(toml.contains("customDomains = [\"dsh.example.com\"]"))
        assertTrue(toml.contains("[proxies.plugin]"))
        assertTrue(toml.contains("type = \"https2http\""))
        assertTrue(toml.contains("localAddr = \"127.0.0.1:3080\""))
        assertTrue(toml.contains("crtPath = \"/data/certs/s.crt\""))
        assertTrue(toml.contains("keyPath = \"/data/certs/s.key\""))
        assertTrue(toml.contains("hostHeaderRewrite = \"dsh.example.com\""))
        assertFalse(toml.contains("socks5") || toml.contains("localPort = 22"))
    }

    @Test fun dnsServerIsEmittedOnlyWhenSelectedAndIsProperlyEscaped() {
        val withDns = FrpConfig.buildToml(good.copy(tcpEnabled = true, httpsEnabled = false), "dsh-id", "/unused.crt", "/unused.key", "192.168.31.1")
        assertTrue(withDns.contains("serverPort = 7000\ndnsServer = \"192.168.31.1\"\nloginFailExit = false\n"))
        assertTrue(FrpConfig.buildToml(good.copy(tcpEnabled = true, httpsEnabled = false), "dsh-id", "/unused.crt", "/unused.key").contains("serverPort = 7000\nloginFailExit = false"))
        val escaped = FrpConfig.buildToml(good.copy(tcpEnabled = true, httpsEnabled = false), "dsh-id", "/unused.crt", "/unused.key", "fd00::1\"x")
        assertTrue(escaped.contains("dnsServer = \"fd00::1\\\"x\""))
    }

    @Test fun tcpOnlyOmitsHttpsPluginAndTlsCanBeDisabled() {
        val s = good.copy(httpsEnabled = false, tlsEnabled = false)
        val toml = FrpConfig.buildToml(s, "dsh-id", "/unused.crt", "/unused.key")
        assertFalse(toml.contains("https2http") || toml.contains("customDomains") || toml.contains("crtPath"))
        assertTrue(toml.contains("transport.tls.enable = false"))
        assertTrue(toml.contains("remotePort = 16080"))
    }
}
