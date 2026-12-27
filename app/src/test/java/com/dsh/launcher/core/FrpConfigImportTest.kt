package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrpConfigImportTest {
    @Test fun parsesCommonTcpTomlWithCommentsAndDottedAuth() {
        val text = """
            # frpc.toml generated for DSH
            serverAddr = "203.0.113.10"   # public frps
            serverPort = 7000
            auth.method = "token"
            auth.token = "dummy-token-for-tests"
            transport.tls.enable = true
            log.level = "info"

            [[proxies]]
            name = "my-dsh"
            type = "tcp"
            localIP = "127.0.0.1"
            localPort = 3080
            remotePort = 16080
        """.trimIndent()
        val r = FrpConfigImport.parse(text)
        assertTrue(r.errors.toString(), r.ok)
        val s = r.settings!!
        assertEquals("203.0.113.10", s.serverAddr)
        assertEquals(7000, s.serverPort)
        assertEquals("dummy-token-for-tests", s.token)
        assertTrue(s.tlsEnabled)
        assertTrue(s.tcpEnabled)
        assertEquals(16080, s.remotePort)
        assertFalse(s.httpsEnabled)
        assertFalse("import must not auto-enable", s.enabled)
        assertTrue(r.summary.any { it.contains("16080") })
        assertFalse(r.summary.joinToString().contains("dummy-token-for-tests"))
    }

    @Test fun parsesBothEntriesWithMultilineArrayAndEscapes() {
        val text = """
            serverAddr = 'frp.example.com'
            serverPort = 17000
            auth = { method = "token", token = "a\"b\\c" }
            loginFailExit = false
            transport.tls.enable = false

            [[proxies]]
            name = "dsh-tcp"
            type = "tcp"
            localPort = 3080
            remotePort = 16080

            [[proxies]]
            name = "dsh-https"
            type = "https"
            customDomains = [
              "Dsh.Example.COM",
            ]
            [proxies.plugin]
            type = "https2http"
            localAddr = "127.0.0.1:3080"
            crtPath = "C:\\old\\server.crt"
            keyPath = "C:/old/server.key"
            hostHeaderRewrite = "old.example"
        """.trimIndent()
        val r = FrpConfigImport.parse(text)
        assertTrue(r.errors.toString(), r.ok)
        val s = r.settings!!
        assertEquals("frp.example.com", s.serverAddr)
        assertEquals(17000, s.serverPort)
        assertEquals("a\"b\\c", s.token)
        assertFalse(s.tlsEnabled)
        assertTrue(s.tcpEnabled && s.httpsEnabled)
        assertEquals(16080, s.remotePort)
        assertEquals("dsh.example.com", s.domain)
        assertEquals("", s.publicHost)
        assertTrue(r.summary.any { it.contains("dsh.example.com") && it.contains("证书") })
        assertFalse(r.summary.joinToString().contains("a\"b"))
    }

    @Test fun parsesInlinePluginAndUnicodeEscapeInToken() {
        val text = """
            serverAddr = "198.51.100.1"
            serverPort = 7000
            auth.token = "t\u0031ken"
            [[proxies]]
            type = "https"
            customDomains = ["a.example.com"]
            plugin = { type = "https2http", localAddr = "localhost:3080", crtPath = "/x.crt", keyPath = "/x.key" }
        """.trimIndent()
        val r = FrpConfigImport.parse(text)
        assertTrue(r.errors.toString(), r.ok)
        assertEquals("t1ken", r.settings!!.token)
        assertTrue(r.settings!!.httpsEnabled)
        assertFalse(r.settings!!.tcpEnabled)
        assertEquals("a.example.com", r.settings!!.domain)
        assertTrue(r.settings!!.tlsEnabled)
    }

    @Test fun parsesLegacyIniTcpAndHttps() {
        val text = """
            [common]
            server_addr = 203.0.113.20
            server_port = 7000
            token = legacy-secret
            tls_enable = true

            [dsh-tcp]
            type = tcp
            local_ip = 127.0.0.1
            local_port = 3080
            remote_port = 18080

            [dsh-web]
            type = https
            custom_domains = dsh.legacy.example
            plugin = https2http
            plugin_local_addr = 127.0.0.1:3080
            plugin_crt_path = ./server.crt
            plugin_key_path = ./server.key
        """.trimIndent()
        val r = FrpConfigImport.parse(text)
        assertTrue(r.errors.toString(), r.ok)
        val s = r.settings!!
        assertEquals("203.0.113.20", s.serverAddr)
        assertEquals("legacy-secret", s.token)
        assertTrue(s.tlsEnabled)
        assertEquals(18080, s.remotePort)
        assertEquals("dsh.legacy.example", s.domain)
    }

    @Test fun rejectsNonDshTargetsUnsupportedProxiesAndUnknownKeys() {
        val base = """
            serverAddr = "203.0.113.10"
            auth.token = "x"
            [[proxies]]
            type = "tcp"
            localPort = 3080
            remotePort = 16080
        """.trimIndent()
        for ((label, bad) in listOf(
            "localPort" to base.replace("localPort = 3080", "localPort = 22"),
            "localIP" to base.replace("type = \"tcp\"", "type = \"tcp\"\nlocalIP = \"192.168.1.5\""),
            "type" to base.replace("type = \"tcp\"", "type = \"udp\""),
            "unknown proxy key" to base.replace("remotePort = 16080", "remotePort = 16080\nuseEncryption = true"),
            "unknown root" to base + "\nincludes = [\"other.toml\"]",
            "missing token" to base.replace("auth.token = \"x\"\n", ""),
            "bad token newline" to base.replace("auth.token = \"x\"", "auth.token = \"a\\nb\""),
            "bad server" to base.replace("203.0.113.10", "https://203.0.113.10"),
            "missing proxies" to "serverAddr = \"203.0.113.10\"\nauth.token = \"x\"",
        )) {
            val r = FrpConfigImport.parse(bad)
            assertFalse(label + " -> " + r.errors, r.ok)
            assertNull(label, r.settings)
        }
    }

    @Test fun rejectsUnsupportedHttpsPluginAndMalformedText() {
        val https = """
            serverAddr = "203.0.113.10"
            auth.token = "x"
            [[proxies]]
            type = "https"
            customDomains = ["a.example.com"]
            [proxies.plugin]
            type = "https2http"
            localAddr = "127.0.0.1:8080"
        """.trimIndent()
        for ((label, bad) in listOf(
            "wrong localAddr" to https,
            "wrong plugin" to https.replace("https2http", "http2https").replace(":8080", ":3080"),
            "wildcard domain" to https.replace(":8080", ":3080").replace("a.example.com", "*.example.com"),
            "plugin headers" to https.replace(":8080", ":3080") + "\nrequestHeaders.set.x-internal = \"yes\"",
            "unclosed string" to "serverAddr = \"203.0.113.10\nauth.token = \"x\"",
            "empty" to "  \n# only comment",
            "multiline string" to "serverAddr = \"\"\"x\"\"\"\nauth.token = \"a\"",
            "ini unsupported type" to "[common]\nserver_addr=x\nserver_port=7000\ntoken=t\n[ssh]\ntype=tcp\nlocal_port=22\nremote_port=20022",
        )) {
            val r = FrpConfigImport.parse(bad)
            assertFalse(label + " -> " + r.errors, r.ok)
            assertTrue(r.errors.isNotEmpty())
        }
    }
    @Test fun acceptsGeneratedConfigWithDnsServerButDoesNotPersistIt() {
        val text = """
            serverAddr = "frp.example.com"
            serverPort = 7000
            dnsServer = "192.168.31.1"
            loginFailExit = false
            auth.method = "token"
            auth.token = "dummy-token-for-tests"
            transport.tls.enable = true
            [[proxies]]
            name = "dsh-example-tcp"
            type = "tcp"
            localIP = "127.0.0.1"
            localPort = 3080
            remotePort = 26080
        """.trimIndent()
        val r = FrpConfigImport.parse(text)
        assertTrue(r.errors.toString(), r.ok)
        val s = r.settings!!
        assertEquals("frp.example.com", s.serverAddr)
        assertEquals("dummy-token-for-tests", s.token)
        assertEquals(26080, s.remotePort)
        // Settings has no device-specific DNS field; fresh imports must select DNS from the new network.
        assertTrue(FrpConfig.Settings::class.java.declaredFields.none { it.name == "dnsServer" })
    }

    @Test fun utf8DecoderAcceptsBomAndRejectsInvalidOrOversizedBytes() {
        val bom = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte(), 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte())
        assertEquals("abc", FrpConfigImport.decodeUtf8(bom).removePrefix("\uFEFF"))
        assertTrue(runCatching { FrpConfigImport.decodeUtf8(byteArrayOf(0xc3.toByte(), 0x28)) }.isFailure)
        assertTrue(runCatching { FrpConfigImport.decodeUtf8(ByteArray(256 * 1024 + 1)) }.isFailure)
    }
}

