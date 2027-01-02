package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

class MagpieRemotePwaTest {
    @Test fun certificateChainHasTailscaleIpSanAndRenewsLeafWithSameRoot() {
        val first = MagpieRemoteTls.issue("100.75.56.41")
        assertTrue(first.caCert.basicConstraints >= 0)
        assertEquals("100.75.56.41", MagpieRemoteTls.ipSans(first.leafCert).single())
        first.leafCert.verify(first.caCert.publicKey)
        assertEquals(true, first.leafCert.extendedKeyUsage?.contains("1.3.6.1.5.5.7.3.1"))
        assertFalse(MagpieRemoteTls.ipSans(first.leafCert).contains("100.64.0.2"))
        val moved = MagpieRemoteTls.usable(first, "100.64.0.2")
        assertNotNull(moved)
        assertEquals(MagpieRemoteTls.fingerprint(first.caCert), MagpieRemoteTls.fingerprint(moved!!.caCert))
        assertEquals("100.64.0.2", MagpieRemoteTls.ipSans(moved.leafCert).single())
        assertFalse(MagpieRemoteTls.fingerprint(first.leafCert) == MagpieRemoteTls.fingerprint(moved.leafCert))
        val encoded = MagpieRemoteTls.encodeEncryptedPayload(moved)
        val decoded = MagpieRemoteTls.decodePayload(encoded)!!
        assertEquals("100.64.0.2", decoded.ip)
        assertEquals(MagpieRemoteTls.fingerprint(moved.leafCert), MagpieRemoteTls.fingerprint(decoded.leafCert))
        decoded.leafCert.verify(decoded.caCert.publicKey)
        assertNull(MagpieRemoteTls.decodePayload(encoded.copyOf(encoded.size - 1)))
    }

    @Test fun httpsProxyProvidesInstallablePwaAndPreservesMagpieTraffic() {
        val id = MagpieRemoteTls.issue("100.75.56.41")
        val fake = FakeMagpie()
        val proxy = newProxy(id, fake.port)
        try {
            // 未认证回源响应不注入安装脚本，也不伪造 Magpie 状态。
            val unauth = tlsCall(id, proxy, "GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/html\r\nAccept-Encoding: gzip\r\n\r\n")
            assertEquals(401, unauth.code)
            assertFalse(unauth.text.contains("magpie-pwa-register.js"))
            assertEquals("identity", fake.requests.last().header("accept-encoding"))

            // manifest、SW 与注册脚本由代理直接提供且无需上游。
            val before = fake.requests.size
            val manifest = tlsCall(id, proxy, "GET /manifest.json HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals(200, manifest.code)
            assertTrue(manifest.header("content-type").orEmpty().startsWith("application/manifest+json"))
            assertTrue(manifest.text.contains("\"display\": \"standalone\""))
            assertTrue(manifest.text.contains("\"512x512\""))
            assertTrue(manifest.text.contains("\"192x192\""))
            assertTrue(manifest.text.contains("\"/magpie-pwa-icon-192.png\"") && manifest.text.contains("\"/magpie-pwa-icon-512.png\""))
            assertTrue(manifest.text.contains("\"start_url\": \"/\""))
            val icon192 = tlsRawCall(id, proxy, "GET /magpie-pwa-icon-192.png HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            val icon512 = tlsRawCall(id, proxy, "GET /magpie-pwa-icon-512.png HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals(200, icon192.first.code); assertEquals("image/png", icon192.first.header("content-type")); assertEquals(listOf<Byte>(1, 2, 3), icon192.second.toList())
            assertEquals(200, icon512.first.code); assertEquals("image/png", icon512.first.header("content-type")); assertEquals(listOf<Byte>(4, 5, 6), icon512.second.toList())
            val sw = tlsCall(id, proxy, "GET /magpie-pwa-sw.js HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals(200, sw.code)
            assertEquals("/", sw.header("service-worker-allowed"))
            assertTrue(sw.text.contains("addEventListener('fetch'"))
            assertTrue(sw.text.contains("respondWith(fetch(req))"))
            assertTrue(sw.text.contains("req.mode === 'navigate'"))
            val reg = tlsCall(id, proxy, "GET /magpie-pwa-register.js HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals(200, reg.code)
            assertTrue(reg.text.contains("navigator.serviceWorker.register('/magpie-pwa-sw.js'"))
            assertEquals(before, fake.requests.size)
            assertEquals(404, tlsCall(id, proxy, "GET /missing HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").code)

            // 登录跳转 Cookie 补 Secure，随后首页 HTML 注入注册脚本且 Content-Length 一致。
            val login = tlsCall(id, proxy, "GET /?k=test-only-key HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/html\r\n\r\n")
            assertEquals(303, login.code)
            assertEquals("/", login.header("location"))
            val cookie = login.header("set-cookie").orEmpty()
            assertTrue(cookie.contains("HttpOnly") && cookie.contains("Secure") && cookie.contains("Max-Age=34560000"))
            assertFalse(cookie.contains("test-only-key"))
            val home = tlsCall(id, proxy, "GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: magpie_session=abc\r\nAccept: text/html\r\nAccept-Encoding: gzip\r\n\r\n")
            assertEquals(200, home.code)
            assertEquals("installable", home.header("x-remote-pwa"))
            assertEquals(home.body.size, home.header("content-length")?.toInt())
            assertTrue(home.text.contains("<script src=\"/magpie-pwa-register.js\" defer></script></body>"))
            assertEquals("https", fake.requests.last().header("x-forwarded-proto"))
            assertEquals("127.0.0.1", fake.requests.last().header("host"))

            // gzip HTML 由代理解码后注入，响应不再声明 gzip。
            val gzHome = tlsCall(id, proxy, "GET /gziphtml HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/html\r\n\r\n")
            assertEquals(200, gzHome.code)
            assertNull(gzHome.header("content-encoding"))
            assertTrue(gzHome.text.contains("gzip-home") && gzHome.text.contains("magpie-pwa-register.js\" defer></script></body>"))
            assertEquals(gzHome.body.size, gzHome.header("content-length")?.toInt())

            // POST 正文和二进制 gzip 后端响应透明直通。
            val payload = "{\"model\":\"remote#1\",\"text\":\"x\"}"
            val post = tlsRawCall(id, proxy, "POST /api/echo HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: ${payload.toByteArray().size}\r\n\r\n" + payload)
            assertEquals(200, post.first.code)
            assertEquals(payload.toByteArray().toList(), post.second.toList())
            assertEquals("POST", fake.requests.last().method)
            val gz = tlsRawCall(id, proxy, "GET /api/gzip HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept-Encoding: gzip\r\n\r\n")
            assertEquals(200, gz.first.code)
            assertEquals("gzip", gz.first.header("content-encoding"))
            assertEquals("gzip-json", String(GZIPInputStream(ByteArrayInputStream(gz.second)).readBytes()))

            // chunked 请求原样流式转发。
            val chunked = "5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n"
            val cp = tlsRawCall(id, proxy, "POST /api/echo HTTP/1.1\r\nHost: 127.0.0.1\r\nTransfer-Encoding: chunked\r\n\r\n" + chunked)
            assertEquals(200, cp.first.code)
            assertEquals(chunked, String(cp.second))

            // SSE 和 WebSocket 升级均保持双向流。
            val sse = tlsCall(id, proxy, "GET /events HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/event-stream\r\n\r\n")
            assertEquals(200, sse.code)
            assertEquals("data: one\n\ndata: two\n\n", sse.text)
            wsEcho(id, proxy)
        } finally { proxy.stop(); fake.stop() }
    }

    @Test fun bootstrapServesOnlyPublicCertificateMaterialAndGuide() {
        val id = MagpieRemoteTls.issue("100.75.56.41")
        val fp = MagpieRemoteTls.fingerprint(id.caCert)
        val server = MagpieRemoteBootstrapServer("127.0.0.1", id.caCert.encoded, "PUBLIC-PEM-TEST".toByteArray(), fp)
        val port = server.start(0)
        try {
            val home = plainCall(port, "GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals(200, home.first.code)
            assertTrue(home.first.header("content-type").orEmpty().startsWith("text/html"))
            assertTrue(String(home.second).contains("/magpie-ca.crt"))
            assertTrue(String(home.second).contains(fp))
            val crt = plainCall(port, "GET /magpie-ca.crt HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals(200, crt.first.code)
            assertEquals("application/x-x509-ca-cert", crt.first.header("content-type"))
            assertEquals(id.caCert.encoded.toList(), crt.second.toList())
            val pem = plainCall(port, "GET /magpie-ca.pem HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals("PUBLIC-PEM-TEST", String(pem.second))
            assertEquals(404, plainCall(port, "GET /api/hello HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").first.code)
            assertEquals(405, plainCall(port, "POST /magpie-ca.crt HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").first.code)
            assertTrue(String(home.second).contains("SHA-256"))
        } finally { server.stop() }
    }

    @Test fun dshProxyAddsOnlyDshServiceWorkerAndSecuresOfficialAuthCookie() {
        val id = MagpieRemoteTls.issue("100.75.56.41")
        val fake = FakeMagpie()
        val canonical = "100.75.56.41:3090"
        val proxy = MagpieRemoteHttpsProxy(fake.port, MagpieRemoteTls.sslContext(id), DshRemotePwaAssets.httpsResources(), DshRemotePwaAssets.INJECT_TAG, canonicalAuthority = canonical)
        proxy.start("127.0.0.1", 0)
        try {
            val before = fake.requests.size
            val reg = tlsCall(id, proxy, "GET /dsh-pwa-register.js HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals(200, reg.code); assertTrue(reg.text.contains("navigator.serviceWorker.register('/dsh-pwa-sw.js'"))
            val sw = tlsCall(id, proxy, "GET /dsh-pwa-sw.js HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertEquals(200, sw.code); assertEquals("/", sw.header("service-worker-allowed")); assertTrue(sw.text.contains("addEventListener('fetch'")); assertTrue(sw.text.contains("url.pathname.indexOf('/api/') === 0"))
            assertEquals(before, fake.requests.size)
            // DSH 资源命名空间不覆盖官方 manifest；Magpie 的旧脚本不在 DSH 入口出现。
            assertEquals(404, tlsCall(id, proxy, "GET /manifest.json HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").code)
            assertEquals(404, tlsCall(id, proxy, "GET /magpie-pwa-sw.js HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").code)
            val unauth = tlsCall(id, proxy, "GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/html\r\n\r\n")
            assertEquals(401, unauth.code); assertFalse(unauth.text.contains("dsh-pwa-register.js"))
            assertEquals(canonical, fake.requests.last().header("host"))
            assertEquals("127.0.0.1", fake.requests.last().header("x-forwarded-host"))
            val login = tlsCall(id, proxy, "GET /?token=test-dsh-token HTTP/1.1\r\nHost: 127.0.0.1\r\nAccept: text/html\r\n\r\n")
            assertEquals(303, login.code); assertEquals("./", login.header("location"))
            val cookie = login.header("set-cookie").orEmpty(); assertTrue(cookie.contains("Secure") && cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict") && cookie.contains("Max-Age=2592000")); assertFalse(cookie.contains("test-dsh-token"))
            val home = tlsCall(id, proxy, "GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: dsh_session=ok\r\nAccept: text/html\r\nAccept-Encoding: gzip\r\n\r\n")
            assertEquals(200, home.code); assertEquals("installable", home.header("x-remote-pwa")); assertEquals(home.body.size, home.header("content-length")?.toInt()); assertTrue(home.text.contains("dsh-home")); assertTrue(home.text.contains("<script src=\"/dsh-pwa-register.js\" defer></script></body>")); assertFalse(home.text.contains("magpie-pwa-register.js"))
            val manifest = tlsCall(id, proxy, "GET /manifest.webmanifest HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: dsh_session=ok\r\n\r\n")
            assertEquals(200, manifest.code); assertEquals("application/manifest+json", manifest.header("content-type")); assertTrue(manifest.text.contains("DSH Test Manifest")); assertFalse(manifest.text.contains("Magpie 远程"))
            assertEquals("https", fake.requests.last().header("x-forwarded-proto"))
            wsEcho(id, proxy)
            assertEquals(canonical, fake.requests.last().header("host"))
            assertEquals("127.0.0.1", fake.requests.last().header("x-forwarded-host"))
        } finally { proxy.stop(); fake.stop() }
    }

    @Test fun sharedBootstrapHostStaysUpWhileEitherPwaEntryNeedsIt() {
        val id = MagpieRemoteTls.issue("100.75.56.41")
        val want = RemotePwaBootstrapRuntime.Want("127.0.0.1", id.caCert.encoded, "PEM".toByteArray(), MagpieRemoteTls.fingerprint(id.caCert))
        try {
            assertTrue(RemotePwaBootstrapRuntime.update("magpie", want).running)
            val both = RemotePwaBootstrapRuntime.update("dsh", want); assertTrue(both.running); assertEquals("http://127.0.0.1:3092/", both.url)
            assertTrue(RemotePwaBootstrapRuntime.update("magpie", null).running)
            assertEquals("http://127.0.0.1:3092/", RemotePwaBootstrapRuntime.url())
            assertFalse(RemotePwaBootstrapRuntime.update("dsh", null).running); assertEquals(null, RemotePwaBootstrapRuntime.url())
        } finally { RemotePwaBootstrapRuntime.resetForTest() }
    }

    @Test fun dshColdLaunchBounceUsesOnlyZeroSecretSameOriginBootstrapAndPreservesUpstreamGate() {
        val id = MagpieRemoteTls.issue("100.75.56.41")
        val fake = FakeMagpie()
        val canonical = "100.75.56.41:3090"
        val proxy = MagpieRemoteHttpsProxy(
            fake.port, MagpieRemoteTls.sslContext(id), DshRemotePwaAssets.httpsResources(), DshRemotePwaAssets.INJECT_TAG,
            canonicalAuthority = canonical, coldLaunchBridge = DshPwaLaunchBridge(canonical),
        )
        proxy.start("127.0.0.1", 0)
        try {
            // 模拟 Android 已安装应用从桌面图标冷启动：首个根文档是 cross-site，Strict Cookie 被浏览器扣住。
            val before = fake.requests.size
            val cold = tlsCall(id, proxy, "GET / HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Site: cross-site\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nAccept: text/html\r\n\r\n")
            assertEquals(200, cold.code)
            assertEquals("no-store", cold.header("cache-control"))
            assertTrue(cold.header("content-security-policy").orEmpty().contains("script-src 'self'"))
            assertFalse(cold.header("content-security-policy").orEmpty().contains("unsafe-inline"))
            assertTrue(cold.text.contains(DshPwaLaunchBridge.RESUME_TARGET))
            assertTrue(cold.text.contains("<script src=\"/dsh-pwa-resume.js\"></script>"))
            assertFalse(cold.text.contains("dsh-home") || cold.text.contains("{{SECRET"))
            assertNull(cold.header("set-cookie"))
            assertEquals(before, fake.requests.size)

            // 跳板自身的同源外部脚本只做一次地址替换，不需要令牌、Cookie 或上游。
            val js = tlsCall(id, proxy, "GET /dsh-pwa-resume.js HTTP/1.1\r\nHost: $canonical\r\n\r\n")
            assertEquals(200, js.code)
            assertTrue(js.text.contains("location.replace('/?__dsh_launcher_resume=1')"))
            assertEquals(before, fake.requests.size)

            // 同一保留参数若仍跨站返回，不循环跳转、不重定向，交回 DSH（此处无会话所以是 401）。
            val markerCross = tlsCall(id, proxy, "GET /?__dsh_launcher_resume=1 HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Site: cross-site\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\n\r\n")
            assertEquals(401, markerCross.code); assertFalse(markerCross.text.contains("dsh-pwa-resume.js"))
            assertEquals(before + 1, fake.requests.size)
            assertEquals("/?__dsh_launcher_resume=1", fake.requests.last().target)

            // 浏览器从跳板发起同源导航后，本机只清理保留参数，回到干净根地址。
            val marker = tlsCall(id, proxy, "GET /?__dsh_launcher_resume=1 HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Site: same-origin\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nCookie: cold-launch-test-session\r\n\r\n")
            assertEquals(303, marker.code); assertEquals("/", marker.header("location")); assertEquals("no-store", marker.header("cache-control")); assertNull(marker.header("set-cookie"))
            assertEquals(before + 1, fake.requests.size)

            // 最终根请求由浏览器自然产生 same-origin 元数据并带 Cookie；代理不改写 DSH 看到的这些头。
            val home = tlsCall(id, proxy, "GET / HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Site: same-origin\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nCookie: cold-launch-test-session\r\nAccept: text/html\r\nAccept-Encoding: gzip\r\n\r\n")
            assertEquals(200, home.code); assertEquals("installable", home.header("x-remote-pwa"))
            assertTrue(home.text.contains("dsh-cold-launch-home")); assertTrue(home.text.contains("dsh-pwa-register.js"))
            assertEquals(before + 2, fake.requests.size)
            val final = fake.requests.last()
            assertEquals("/", final.target); assertEquals(canonical, final.header("host")); assertEquals("https", final.header("x-forwarded-proto"))
            assertEquals("same-origin", final.header("sec-fetch-site")); assertEquals("navigate", final.header("sec-fetch-mode")); assertEquals("document", final.header("sec-fetch-dest"))
            assertEquals("cold-launch-test-session", final.header("cookie")); assertNull(final.header("origin"))
            assertEquals("identity", final.header("accept-encoding"))

            // 连桥接后的正常请求也不会被放行：没有 DSH 会话仍是 DSH 自己的 401，不是本地成功页。
            val unauth = tlsCall(id, proxy, "GET / HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Site: same-origin\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\n\r\n")
            assertEquals(401, unauth.code); assertFalse(unauth.text.contains("dsh-pwa-resume.js"))
            assertEquals("/", fake.requests.last().target); assertEquals(before + 3, fake.requests.size)
        } finally { proxy.stop(); fake.stop() }
    }

    @Test fun dshColdLaunchBounceFailsClosedForOtherMethodsPathsOriginsQueriesAndNonNavigations() {
        val id = MagpieRemoteTls.issue("100.75.56.41")
        val fake = FakeMagpie()
        val canonical = "100.75.56.41:3090"
        val proxy = MagpieRemoteHttpsProxy(
            fake.port, MagpieRemoteTls.sslContext(id), DshRemotePwaAssets.httpsResources(), DshRemotePwaAssets.INJECT_TAG,
            canonicalAuthority = canonical, coldLaunchBridge = DshPwaLaunchBridge(canonical),
        )
        proxy.start("127.0.0.1", 0)
        try {
            fun get(target: String, extra: String = "", host: String = canonical) =
                "GET $target HTTP/1.1\r\nHost: $host\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nSec-Fetch-Site: cross-site\r\n$extra\r\n"
            val negative = linkedMapOf(
                "other path" to get("/api/echo"),
                "POST root" to "POST / HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nSec-Fetch-Site: cross-site\r\nContent-Length: 0\r\n\r\n",
                "HEAD root" to "HEAD / HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nSec-Fetch-Site: cross-site\r\n\r\n",
                "GET with declared body" to get("/", "Content-Length: 0\r\n"),
                "GET with transfer encoding" to "GET / HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nSec-Fetch-Site: cross-site\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n",
                "wrong host" to get("/", host = "attacker.example"),
                "foreign origin" to get("/", "Origin: https://attacker.example\r\n"),
                "opaque origin" to get("/", "Origin: null\r\n"),
                "owner token exchange" to get("/?token=test-dsh-token"),
                "unknown query" to get("/?foo=1"),
                "same-origin root" to get("/").replace("Sec-Fetch-Site: cross-site", "Sec-Fetch-Site: same-origin"),
                "same-site root" to get("/").replace("Sec-Fetch-Site: cross-site", "Sec-Fetch-Site: same-site"),
                "direct navigation" to get("/").replace("Sec-Fetch-Site: cross-site", "Sec-Fetch-Site: none"),
                "missing fetch mode" to "GET / HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Dest: document\r\nSec-Fetch-Site: cross-site\r\n\r\n",
                "fetch mode mislabels navigation" to get("/").replace("Sec-Fetch-Mode: navigate", "Sec-Fetch-Mode: no-cors"),
                "missing fetch dest" to "GET / HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Site: cross-site\r\n\r\n",
                "fetch dest mislabels document" to get("/").replace("Sec-Fetch-Dest: document", "Sec-Fetch-Dest: empty"),
                "cross-site marker" to get("/?__dsh_launcher_resume=1"),
                "same-origin marker as image" to get("/?__dsh_launcher_resume=1").replace("Sec-Fetch-Site: cross-site", "Sec-Fetch-Site: same-origin").replace("Sec-Fetch-Dest: document", "Sec-Fetch-Dest: image"),
                "same-origin marker without mode" to "GET /?__dsh_launcher_resume=1 HTTP/1.1\r\nHost: $canonical\r\nSec-Fetch-Site: same-origin\r\nSec-Fetch-Dest: document\r\n\r\n",
                "duplicate host" to get("/", "Host: $canonical\r\n"),
                "duplicate fetch metadata" to get("/", "Sec-Fetch-Site: same-origin\r\n"),
                "upgrade root" to get("/", "Connection: Upgrade\r\nUpgrade: h2c\r\n"),
            )
            var expected = fake.requests.size
            for ((name, request) in negative) {
                val result = tlsCall(id, proxy, request)
                assertEquals(name + " must reach upstream", expected + 1, fake.requests.size.also { expected = it })
                assertFalse(name + " must not get the bootstrap", result.text.contains("dsh-pwa-resume.js"))
                assertFalse(name + " must not redirect to root", result.code == 303 && result.header("location") == "/")
                if (name == "other path" || name == "owner token exchange") assertTrue(name, result.code == 200 || result.code == 303)
                else assertTrue(name + " unexpected status " + result.code, result.code == 401 || result.code == 404)
            }
            // 请求头不被桥接器删改，错误 Host/Origin 仍原样抵达已规范化的 DSH 入口，由 DSH 自己拒绝。
            assertTrue(fake.requests.any { it.header("x-forwarded-host") == "attacker.example" })
            assertTrue(fake.requests.any { it.header("origin") == "https://attacker.example" })
            assertTrue(fake.requests.any { it.target == "/?token=test-dsh-token" })
            assertTrue(fake.requests.any { it.header("sec-fetch-site") == "same-origin" })
        } finally { proxy.stop(); fake.stop() }
    }

    private fun newProxy(id: MagpieRemoteTls.Identity, upstream: Int): MagpieRemoteHttpsProxy {
        val icons = mapOf(MagpieRemotePwaAssets.ICON_192_PATH to byteArrayOf(1, 2, 3), MagpieRemotePwaAssets.ICON_512_PATH to byteArrayOf(4, 5, 6))
        val resources = MagpieRemotePwaAssets.httpsResources(id.caCert.encoded, "PUBLIC-PEM".toByteArray(), icons)
        val proxy = MagpieRemoteHttpsProxy(upstream, MagpieRemoteTls.sslContext(id), resources, MagpieRemotePwaAssets.INJECT_TAG)
        proxy.start("127.0.0.1", 0)
        return proxy
    }

    private fun trustContext(id: MagpieRemoteTls.Identity): SSLContext {
        val ts = KeyStore.getInstance("PKCS12"); ts.load(null, null); ts.setCertificateEntry("magpie-test-ca", id.caCert)
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); tmf.init(ts)
        return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, SecureRandom()) }
    }

    private fun tlsSocket(id: MagpieRemoteTls.Identity, port: Int): SSLSocket {
        val s = trustContext(id).socketFactory.createSocket("127.0.0.1", port) as SSLSocket
        s.soTimeout = 5000; s.startHandshake(); return s
    }

    private fun tlsCall(id: MagpieRemoteTls.Identity, proxy: MagpieRemoteHttpsProxy, request: String): HttpResult =
        tlsRawCall(id, proxy, request).let { HttpResult(it.first, it.second) }

    private fun tlsRawCall(id: MagpieRemoteTls.Identity, proxy: MagpieRemoteHttpsProxy, request: String): Pair<HeadResult, ByteArray> {
        tlsSocket(id, proxy.listenPort).use { s ->
            s.getOutputStream().write(request.toByteArray(Charsets.ISO_8859_1)); s.getOutputStream().flush()
            val all = s.getInputStream().readBytes()
            val sep = indexOf(all, "\r\n\r\n".toByteArray())
            assertTrue("missing response header separator", sep > 0)
            return parseHead(all.copyOfRange(0, sep)) to all.copyOfRange(sep + 4, all.size)
        }
    }

    private fun wsEcho(id: MagpieRemoteTls.Identity, proxy: MagpieRemoteHttpsProxy) {
        tlsSocket(id, proxy.listenPort).use { s ->
            val out = s.getOutputStream(); val input = BufferedInputStream(s.getInputStream())
            out.write("GET /ws HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGVzdA==\r\n\r\n".toByteArray()); out.flush()
            val head = readRawHead(input)
            val parsed = parseHead(head)
            assertEquals(101, parsed.code)
            assertEquals("websocket", parsed.header("upgrade"))
            val payload = "tls-ping-websocket".toByteArray()
            out.write(payload); out.flush()
            val got = ByteArray(payload.size); var off = 0
            while (off < got.size) { val n = input.read(got, off, got.size - off); assertTrue("ws ended", n > 0); off += n }
            assertEquals(payload.toList(), got.toList())
        }
    }

    private fun plainCall(port: Int, request: String): Pair<HeadResult, ByteArray> {
        Socket("127.0.0.1", port).use { s ->
            s.soTimeout = 4000; s.getOutputStream().write(request.toByteArray()); s.getOutputStream().flush()
            val all = s.getInputStream().readBytes(); val sep = indexOf(all, "\r\n\r\n".toByteArray())
            assertTrue(sep > 0); return parseHead(all.copyOfRange(0, sep)) to all.copyOfRange(sep + 4, all.size)
        }
    }

    private class HeadResult(val version: String, val code: Int, val reason: String, val headers: List<Pair<String, String>>) {
        fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    }
    private class HttpResult(val first: HeadResult, val body: ByteArray) {
        val code get() = first.code
        val text get() = String(body, Charsets.UTF_8)
        fun header(name: String) = first.header(name)
    }
    private fun parseHead(raw: ByteArray): HeadResult {
        val lines = String(raw, Charsets.ISO_8859_1).split("\r\n")
        val first = lines[0].split(" ", limit = 3)
        val hs = lines.drop(1).filter { it.isNotEmpty() }.map { it.substringBefore(':') to it.substringAfter(':').trim() }
        return HeadResult(first[0], first[1].toInt(), first.getOrElse(2) { "" }, hs)
    }
    private fun readRawHead(input: InputStream): ByteArray {
        val o = ByteArrayOutputStream(); var state = 0
        while (true) { val b = input.read(); if (b < 0) break; o.write(b); state = when { state == 0 && b == '\r'.code -> 1; state == 1 && b == '\n'.code -> 2; state == 2 && b == '\r'.code -> 3; state == 3 && b == '\n'.code -> break; b == '\r'.code -> 1; else -> 0 } }
        return o.toByteArray()
    }
    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) { for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer; return i }; return -1
    }

    private class Recorded(val method: String, val target: String, val headers: List<Pair<String, String>>, val body: ByteArray) {
        fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, true) }?.second
    }
    private inner class FakeMagpie {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        val requests = CopyOnWriteArrayList<Recorded>()
        @Volatile private var running = true
        init { Thread({ while (running) { val c = try { server.accept() } catch (_: Throwable) { break }; Thread({ serve(c) }, "fake-magpie-conn").apply { isDaemon = true; start() } } }, "fake-magpie").apply { isDaemon = true; start() } }
        fun stop() { running = false; runCatching { server.close() } }
        private fun serve(c: Socket) { c.use { s ->
            try {
                s.soTimeout = 5000
                val input = BufferedInputStream(s.getInputStream()); val out = s.getOutputStream()
                val rawHead = readRawHead(input); val lines = String(rawHead).split("\r\n")
                val first = lines[0].split(" "); val method = first[0]; val target = first[1]
                val hs = lines.drop(1).filter { it.isNotEmpty() }.map { it.substringBefore(':') to it.substringAfter(':').trim() }
                fun h(name: String) = hs.firstOrNull { it.first.equals(name, true) }?.second
                val body: ByteArray = when {
                    h("transfer-encoding")?.contains("chunked", true) == true -> readChunkedRaw(input)
                    (h("content-length")?.toIntOrNull() ?: 0) > 0 -> { val b = ByteArray(h("content-length")!!.toInt()); var off = 0; while (off < b.size) { val n = input.read(b, off, b.size - off); if (n < 0) break; off += n }; b }
                    else -> ByteArray(0)
                }
                requests.add(Recorded(method, target, hs, body))
                val path = target.substringBefore('?')
                fun send(code: Int, reason: String, type: String, data: ByteArray, extra: String = "") {
                    out.write("HTTP/1.1 ${code} ${reason}\r\nContent-Type: ${type}\r\nContent-Length: ${data.size}\r\n${extra}Connection: close\r\n\r\n".toByteArray()); out.write(data); out.flush()
                }
                if (path == "/ws" && h("upgrade")?.equals("websocket", true) == true) {
                    out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n".toByteArray()); out.flush()
                    val buf = ByteArray(8192); while (true) { val n = input.read(buf); if (n < 0) break; if (n > 0) { out.write(buf, 0, n); out.flush() } }
                    return
                }
                if (path == "/events") {
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray()); out.flush()
                    out.write("data: one\n\n".toByteArray()); out.flush(); Thread.sleep(150); out.write("data: two\n\n".toByteArray()); out.flush(); return
                }
                when {
                    target.startsWith("/?token=test-dsh-token") -> send(303, "See Other", "text/plain; charset=utf-8", "See Other".toByteArray(), "Location: ./\r\nSet-Cookie: dsh_session=ok; Path=/; Max-Age=2592000; HttpOnly; SameSite=Strict\r\n")
                    target == "/?k=good" || target.startsWith("/?k=test-only-key") -> send(303, "See Other", "text/plain; charset=utf-8", "See Other".toByteArray(), "Location: /\r\nSet-Cookie: magpie_session=abc; Path=/; Max-Age=34560000; HttpOnly; SameSite=Lax\r\n")
                    path == "/manifest.webmanifest" && h("cookie").orEmpty().contains("dsh_session=ok") -> send(200, "OK", "application/manifest+json", "{\"name\":\"DSH Test Manifest\"}".toByteArray())
                    path == "/" && h("cookie") == "cold-launch-test-session" -> send(200, "OK", "text/html; charset=utf-8", "<!doctype html><html><head><link rel=\"manifest\" href=\"./manifest.webmanifest\"></head><body>dsh-cold-launch-home</body></html>".toByteArray())
                    path == "/" && h("cookie").orEmpty().contains("dsh_session=ok") -> send(200, "OK", "text/html; charset=utf-8", "<!doctype html><html><head><link rel=\"manifest\" href=\"./manifest.webmanifest\"></head><body>dsh-home</body></html>".toByteArray())
                    path == "/gziphtml" -> { val raw = "<html><body>gzip-home</body></html>".toByteArray(); val bo = ByteArrayOutputStream(); GZIPOutputStream(bo).use { it.write(raw) }; send(200, "OK", "text/html; charset=utf-8", bo.toByteArray(), "Content-Encoding: gzip\r\n") }
                    (path == "/" || path == "/gziphtml") && h("cookie").orEmpty().contains("magpie_session=abc") -> send(200, "OK", "text/html; charset=utf-8", "<!doctype html><html><body><h1>Magpie</h1></body></html>".toByteArray())
                    path == "/" -> send(401, "Unauthorized", "text/plain; charset=utf-8", "Unauthorized\n".toByteArray())
                    path == "/api/echo" -> send(200, "OK", "application/octet-stream", body)
                    path == "/api/gzip" -> { val bo = ByteArrayOutputStream(); GZIPOutputStream(bo).use { it.write("gzip-json".toByteArray()) }; send(200, "OK", "application/json", bo.toByteArray(), "Content-Encoding: gzip\r\n") }
                    path == "/icons/icon-512.png" -> send(200, "OK", "image/png", byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47))
                    else -> send(404, "Not Found", "text/plain", "missing".toByteArray())
                }
            } catch (_: Throwable) {}
        } }
        private fun readChunkedRaw(input: InputStream): ByteArray {
            val bo = ByteArrayOutputStream()
            while (true) {
                val line = readLine(input); bo.write((line + "\r\n").toByteArray())
                val size = line.substringBefore(';').trim().toInt(16)
                if (size == 0) { while (true) { val t = readLine(input); bo.write((t + "\r\n").toByteArray()); if (t.isEmpty()) return bo.toByteArray() } }
                val b = ByteArray(size + 2); var off = 0; while (off < b.size) { val n = input.read(b, off, b.size - off); if (n < 0) error("eof"); off += n }; bo.write(b)
            }
        }
        private fun readLine(input: InputStream): String { val bo = ByteArrayOutputStream(); while (true) { val v = input.read(); if (v < 0) error("eof"); if (v == '\n'.code) { val a = bo.toByteArray(); return String(a, 0, maxOf(0, a.size - 1)) }; bo.write(v) } }
    }
}
