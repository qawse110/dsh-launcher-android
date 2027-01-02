package com.dsh.launcher.core

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * 仅绑定指定 IPv4 的 HTTPS 终止代理，供 Magpie 与 DSH 的 Tailscale PWA 入口共用：
 * TLS 在本机终止，回源仅连 127.0.0.1；按调用方提供的资源表响应本地 PWA 脚本/图标，并向 HTML 注入注册标签。
 * 不缓存正文、不记录 URL/query/key/cookie；认证、API、WebSocket 等仍由回环上游处理。
 */
data class RemotePwaResource(
    val contentType: String,
    val body: ByteArray,
    val cacheControl: String = "no-cache",
    val extraHeaders: String = "",
)

class MagpieRemoteHttpsProxy(
    private val upstreamPort: Int,
    private val sslContext: SSLContext,
    private val resources: Map<String, RemotePwaResource>,
    private val injectedHtmlTag: String? = null,
    /** DSH 等上游需要固定可信 authority 时，仅在回环转发层规范化 Host；null 保持原始 Host。 */
    private val canonicalAuthority: String? = null,
    /** 仅 DSH Tailscale 入口启用冷启动同源桥接；默认 null，Magpie 等入口完全保持原行为。 */
    private val coldLaunchBridge: DshPwaLaunchBridge? = null,
    private val maxConnections: Int = 64,
) {
    init {
        require(canonicalAuthority == null || Regex("^[A-Za-z0-9.\\[\\]:-]+$").matches(canonicalAuthority)) { "invalid canonical authority" }
    }
    @Volatile private var running = false
    private var serverSocket: SSLServerSocket? = null
    private var acceptThread: Thread? = null
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val active = AtomicInteger(0)
    @Volatile var listenIp: String? = null
        private set
    @Volatile var listenPort: Int = 0
        private set
    @Volatile var lastError: String? = null
        private set
    val isRunning: Boolean get() = running && serverSocket != null
    val connectionCount: Int get() = active.get()

    @Synchronized
    fun start(bindIp: String, port: Int): Int {
        stop()
        val s = sslContext.serverSocketFactory.createServerSocket() as SSLServerSocket
        try {
            s.reuseAddress = true
            s.needClientAuth = false
            s.wantClientAuth = false
            val allowed = s.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
            if (allowed.isNotEmpty()) s.enabledProtocols = allowed.toTypedArray()
            s.bind(InetSocketAddress(bindIp, port), 50)
        } catch (t: Throwable) {
            runCatching { s.close() }
            lastError = t.message ?: t.javaClass.simpleName
            throw if (t is IOException) t else IOException(t.message, t)
        }
        serverSocket = s; listenIp = bindIp; listenPort = s.localPort; running = true; lastError = null
        val t = Thread({ acceptLoop(s) }, "magpie-pwa-https").apply { isDaemon = true; start() }
        acceptThread = t
        return s.localPort
    }

    private fun acceptLoop(ss: SSLServerSocket) {
        while (running) {
            val client = try { ss.accept() } catch (_: IOException) { break }
            if (!running) { closeQuietly(client); break }
            if (active.get() >= maxConnections) { closeQuietly(client); continue }
            sockets.add(client); active.incrementAndGet()
            Thread({ handle(client) }, "magpie-pwa-https-conn").apply { isDaemon = true; start() }
        }
    }

    private fun handle(client: Socket) {
        var upstream: Socket? = null
        try {
            val tls = client as SSLSocket
            tls.soTimeout = 12_000
            tls.startHandshake()
            tls.soTimeout = 20_000
            val cin = BufferedInputStream(tls.inputStream, 16 * 1024)
            val cout = tls.outputStream
            val head = readHead(cin, 64 * 1024) ?: return
            val req = Request.parse(head) ?: run { sendSimple(cout, 400, "Bad Request", "Bad request\n"); return }
            if (serveLocal(req, cout)) return
            if (serveColdLaunch(req, cout)) return
            val up = Socket()
            upstream = up
            up.tcpNoDelay = true
            up.connect(InetSocketAddress("127.0.0.1", upstreamPort), 3000)
            up.soTimeout = 30_000
            val upIn = BufferedInputStream(up.getInputStream(), 16 * 1024)
            val upOut = up.getOutputStream()
            val upgrade = req.isWebSocket
            writeRequestHead(req, upOut)
            if (!upgrade) copyRequestBody(req, cin, upOut)
            val rawResponse = readHead(upIn, 128 * 1024) ?: return
            val resp = Response.parse(rawResponse) ?: return
            if (upgrade && resp.status == 101) {
                cout.write(rawResponse); cout.flush()
                up.soTimeout = 0; tls.soTimeout = 0
                val back = Thread({ runCatching { pump(cin, upOut) }; closeQuietly(up) }, "magpie-pwa-ws-up").apply { isDaemon = true; start() }
                pump(upIn, cout)
                closeQuietly(up)
                runCatching { back.join(300) }
                return
            }
            val tag = injectedHtmlTag
            val html = tag != null && req.method == "GET" && resp.status == 200 && (resp.header("content-type")?.lowercase(Locale.ROOT)?.startsWith("text/html") == true)
            if (html) {
                val body = decodeBody(readResponseBody(upIn, resp), resp.header("content-encoding"))
                val modified = injectRegistration(body, tag!!)
                val out = responseHead(resp, modified.size)
                cout.write(out); cout.write(modified); cout.flush()
                return
            }
            val rawHead = rawResponseHead(resp)
            cout.write(rawHead); cout.flush()
            up.soTimeout = 0
            val watch = Thread({
                val buf = ByteArray(2048)
                try { while (cin.read(buf) >= 0) { /* 客户端关闭/取消时及时释放上游流 */ } } catch (_: Throwable) {}
                closeQuietly(up)
            }, "magpie-pwa-client-watch").apply { isDaemon = true; start() }
            pump(upIn, cout)
            runCatching { watch.interrupt() }
        } catch (_: Throwable) {
            // TLS 不信任、客户端取消、上游重启都只影响单一连接；错误文本不回显请求或凭据。
            runCatching { client.getOutputStream().let { out -> if (out != null) sendSimple(out, 502, "Bad Gateway", "Upstream unavailable\n") } }
        } finally {
            closeQuietly(client); closeQuietly(upstream)
            sockets.remove(client); upstream?.let { sockets.remove(it) }; active.decrementAndGet()
        }
    }

    private fun serveLocal(req: Request, out: OutputStream): Boolean {
        if (req.method != "GET" && req.method != "HEAD") return false
        val res = resources[req.path] ?: return false
        val body = res.body
        val head = "HTTP/1.1 200 OK\r\nContent-Type: ${res.contentType}\r\nContent-Length: ${body.size}\r\nCache-Control: ${res.cacheControl}\r\n${res.extraHeaders}" +
            "X-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        if (req.method != "HEAD") out.write(body)
        out.flush()
        return true
    }

    /** 冷启动只返回静态跳板或清理本机保留参数；不调用上游、不设置 Cookie、不接触任何认证信息。 */
    private fun serveColdLaunch(req: Request, out: OutputStream): Boolean {
        val action = coldLaunchBridge?.classify(req) ?: return false
        when (action) {
            DshPwaLaunchBridge.Action.BOUNCE -> {
                val body = DshPwaLaunchBridge.bootstrapHtml
                val head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.size + "\r\n" +
                    "Cache-Control: no-store\r\nPragma: no-cache\r\n" +
                    "Content-Security-Policy: default-src 'none'; script-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'\r\n" +
                    "Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.ISO_8859_1)); out.write(body); out.flush()
            }
            DshPwaLaunchBridge.Action.RESUME -> {
                val head = "HTTP/1.1 303 See Other\r\nLocation: /\r\nContent-Length: 0\r\nCache-Control: no-store\r\n" +
                    "Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
                out.write(head.toByteArray(Charsets.ISO_8859_1)); out.flush()
            }
        }
        return true
    }

    private fun writeRequestHead(req: Request, out: OutputStream) {
        val sb = StringBuilder()
        sb.append(req.method).append(' ').append(req.target).append(" HTTP/1.1\r\n")
        val tokens = req.header("connection").orEmpty().split(',').map { it.trim().lowercase(Locale.ROOT) }.toSet()
        val upgrade = req.isWebSocket
        val skip = setOf("connection", "keep-alive", "proxy-connection", "proxy-authenticate", "proxy-authorization", "upgrade", "te", "trailer", "expect")
        val forceIdentity = req.method == "GET" && (req.path == "/" || req.header("accept").orEmpty().contains("text/html", ignoreCase = true))
        val canonical = canonicalAuthority
        for (h in req.headers) {
            val n = h.name.lowercase(Locale.ROOT)
            if (n in skip || n in tokens || n == "x-forwarded-proto") continue
            if (canonical != null && (n == "host" || n == "x-forwarded-host")) continue
            if (!upgrade && n == "transfer-encoding" && !h.value.contains("chunked", ignoreCase = true)) continue
            if (forceIdentity && n == "accept-encoding") continue
            if (req.header("transfer-encoding")?.contains("chunked", ignoreCase = true) == true && n == "content-length") continue
            sb.append(h.name).append(": ").append(h.value).append("\r\n")
        }
        if (forceIdentity) sb.append("Accept-Encoding: identity\r\n")
        if (canonical != null) {
            sb.append("X-Forwarded-Host: ").append(req.header("host") ?: "").append("\r\n")
            sb.append("Host: ").append(canonical).append("\r\n")
        }
        sb.append("X-Forwarded-Proto: https\r\n")
        if (upgrade) {
            sb.append("Connection: Upgrade\r\nUpgrade: ").append(req.header("upgrade") ?: "websocket").append("\r\n")
        } else sb.append("Connection: close\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun copyRequestBody(req: Request, input: InputStream, out: OutputStream) {
        val te = req.header("transfer-encoding")
        if (te?.contains("chunked", ignoreCase = true) == true) { copyChunkedRaw(input, out); out.flush(); return }
        val raw = req.header("content-length") ?: return
        val length = raw.trim().toLongOrNull() ?: throw IOException("invalid content-length")
        if (length < 0 || length > 1L shl 30) throw IOException("request body too large")
        copyExact(input, out, length)
        out.flush()
    }

    private fun readResponseBody(input: InputStream, resp: Response): ByteArray {
        val te = resp.header("transfer-encoding").orEmpty()
        if (te.contains("chunked", ignoreCase = true)) {
            val output = ByteArrayOutputStream(128 * 1024)
            while (true) {
                val line = readCrlfLine(input, 1024)
                val size = line.substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("bad chunk")
                if (size < 0 || output.size() + size > MAX_HTML) throw IOException("HTML response too large")
                if (size == 0L) { while (readCrlfLine(input, 4096).isNotEmpty()) { /* trailers */ }; break }
                copyExactToBuffer(input, output, size)
                expectCrlf(input)
            }
            return output.toByteArray()
        }
        val out = ByteArrayOutputStream(128 * 1024)
        val buf = ByteArray(16 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; if (out.size() + n > MAX_HTML) throw IOException("HTML response too large"); if (n > 0) out.write(buf, 0, n) }
        return out.toByteArray()
    }

    private fun decodeBody(body: ByteArray, encoding: String?): ByteArray {
        val e = encoding?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            e.isEmpty() || e == "identity" -> body
            e == "gzip" || e == "x-gzip" -> GZIPInputStream(ByteArrayInputStream(body)).use { it.readBytes() }
            else -> throw IOException("unsupported HTML encoding")
        }
    }

    private fun injectRegistration(body: ByteArray, tag: String): ByteArray {
        val text = String(body, Charsets.ISO_8859_1)
        val lower = text.lowercase(Locale.ROOT)
        val idx = lower.lastIndexOf("</body>")
        val result = when {
            idx >= 0 && lower.length == text.length -> text.substring(0, idx) + tag + text.substring(idx)
            else -> text + tag
        }
        return result.toByteArray(Charsets.ISO_8859_1)
    }

    private fun rawResponseHead(resp: Response): ByteArray {
        val sb = StringBuilder()
        sb.append(resp.version).append(' ').append(resp.status).append(' ').append(resp.reason).append("\r\n")
        for (h in resp.headers) {
            val n = h.name.lowercase(Locale.ROOT)
            if (n == "connection" || n == "keep-alive") continue
            val value = if (n == "set-cookie") secureCookie(h.value) else h.value
            sb.append(h.name).append(": ").append(value).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun responseHead(resp: Response, length: Int): ByteArray {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(resp.status).append(' ').append(resp.reason).append("\r\n")
        for (h in resp.headers) {
            val n = h.name.lowercase(Locale.ROOT)
            if (n in setOf("content-length", "transfer-encoding", "content-encoding", "connection", "keep-alive")) continue
            val value = if (n == "set-cookie") secureCookie(h.value) else h.value
            sb.append(h.name).append(": ").append(value).append("\r\n")
        }
        sb.append("Content-Length: ").append(length).append("\r\n")
        sb.append("Connection: close\r\nX-Remote-PWA: installable\r\n\r\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun secureCookie(value: String): String =
        if (Regex("(^|;)\\s*secure($|;)", RegexOption.IGNORE_CASE).containsMatchIn(value)) value else "$value; Secure"

    private fun sendSimple(out: OutputStream, code: Int, reason: String, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code $reason\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1)); out.write(b); out.flush()
    }

    private fun expectCrlf(input: InputStream) {
        if (input.read() != '\r'.code || input.read() != '\n'.code) throw IOException("bad chunk terminator")
    }
    private fun readCrlfLine(input: InputStream, limit: Int): String {
        val b = ByteArrayOutputStream()
        while (b.size() <= limit) { val v = input.read(); if (v < 0) throw IOException("unexpected eof"); if (v == '\n'.code) { val a = b.toByteArray(); if (a.isEmpty() || a.last() != '\r'.code.toByte()) throw IOException("bad line ending"); return String(a, 0, a.size - 1, Charsets.ISO_8859_1) }; b.write(v) }
        throw IOException("line too long")
    }
    private fun copyExact(input: InputStream, out: OutputStream, count: Long) {
        var left = count; val buf = ByteArray(16 * 1024)
        while (left > 0) { val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) throw IOException("unexpected eof"); if (n > 0) { out.write(buf, 0, n); left -= n } }
    }
    private fun copyExactToBuffer(input: InputStream, out: ByteArrayOutputStream, count: Long) {
        var left = count; val buf = ByteArray(16 * 1024)
        while (left > 0) { val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (n < 0) throw IOException("unexpected eof"); if (n > 0) { out.write(buf, 0, n); left -= n } }
    }
    private fun copyChunkedRaw(input: InputStream, out: OutputStream) {
        while (true) {
            val line = readCrlfLine(input, 1024)
            val size = line.substringBefore(';').trim().toLongOrNull(16) ?: throw IOException("bad chunk")
            out.write(line.toByteArray(Charsets.ISO_8859_1)); out.write("\r\n".toByteArray(Charsets.ISO_8859_1))
            if (size == 0L) { while (true) { val t = readCrlfLine(input, 4096); out.write(t.toByteArray(Charsets.ISO_8859_1)); out.write("\r\n".toByteArray(Charsets.ISO_8859_1)); if (t.isEmpty()) return } }
            if (size < 0 || size > (1L shl 30)) throw IOException("chunk too large")
            copyExact(input, out, size)
            val cr = input.read(); val lf = input.read(); if (cr != '\r'.code || lf != '\n'.code) throw IOException("bad chunk end")
            out.write(cr); out.write(lf)
        }
    }

    private fun pump(input: InputStream, out: OutputStream) {
        val buf = ByteArray(16 * 1024)
        try { while (true) { val n = input.read(buf); if (n < 0) break; if (n > 0) { out.write(buf, 0, n); out.flush() } } } catch (_: Throwable) {}
    }

    private fun readHead(input: InputStream, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream(1024); var state = 0; var total = 0
        while (total < limit) { val b = input.read(); if (b < 0) return null; out.write(b); total++; state = when { state == 0 && b == '\r'.code -> 1; state == 1 && b == '\n'.code -> 2; state == 2 && b == '\r'.code -> 3; state == 3 && b == '\n'.code -> return out.toByteArray(); b == '\r'.code -> 1; else -> 0 } }
        return null
    }

    private fun closeQuietly(s: Socket?) { runCatching { s?.close() } }

    @Synchronized
    fun stop() {
        running = false
        runCatching { serverSocket?.close() }; serverSocket = null
        sockets.toList().forEach { closeQuietly(it) }; sockets.clear()
        acceptThread?.let { t -> if (t !== Thread.currentThread()) runCatching { t.join(500) } }; acceptThread = null
    }

    data class Header(val name: String, val value: String)
    class Request(val method: String, val target: String, val version: String, val headers: List<Header>) {
        val path: String get() = target.substringBefore('?').substringBefore('#')
        fun header(name: String): String? = headers.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value
        val isWebSocket: Boolean get() = method == "GET" && header("upgrade").equals("websocket", ignoreCase = true)
        companion object {
            fun parse(raw: ByteArray): Request? {
                val text = String(raw, Charsets.ISO_8859_1)
                val lines = text.split("\r\n")
                val first = lines.firstOrNull()?.split(" ") ?: return null
                if (first.size != 3 || first[2] !in setOf("HTTP/1.1", "HTTP/1.0") || first[0].isEmpty() || !first[1].startsWith("/")) return null
                val hs = ArrayList<Header>()
                for (i in 1 until lines.size) { val l = lines[i]; if (l.isEmpty()) break; val c = l.indexOf(':'); if (c <= 0) return null; val n = l.substring(0, c).trim(); if (n.isEmpty()) return null; hs.add(Header(n, l.substring(c + 1).trim())) }
                return Request(first[0].uppercase(Locale.ROOT), first[1], first[2], hs)
            }
        }
    }
    class Response(val version: String, val status: Int, val reason: String, val headers: List<Header>) {
        fun header(name: String): String? = headers.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value
        companion object {
            fun parse(raw: ByteArray): Response? {
                val lines = String(raw, Charsets.ISO_8859_1).split("\r\n")
                val first = lines.firstOrNull()?.split(" ", limit = 3) ?: return null
                if (first.size < 2 || !first[0].startsWith("HTTP/")) return null
                val code = first[1].toIntOrNull() ?: return null
                val hs = ArrayList<Header>()
                for (i in 1 until lines.size) { val l = lines[i]; if (l.isEmpty()) break; val c = l.indexOf(':'); if (c <= 0) return null; hs.add(Header(l.substring(0, c).trim(), l.substring(c + 1).trim())) }
                return Response(first[0], code, first.getOrElse(2) { "" }, hs)
            }
        }
    }
    private companion object { const val MAX_HTML = 8 * 1024 * 1024 }
}
