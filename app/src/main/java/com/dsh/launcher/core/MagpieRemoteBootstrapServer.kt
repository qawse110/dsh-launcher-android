package com.dsh.launcher.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 仅绑定 Tailscale IP 的公开根证书引导页。此监听不代理 Magpie、不读取请求体或凭据；
 * 只响应少量固定 GET/HEAD 路径，方便远程设备在信任 HTTPS 之前安全地取得公开根 CA。
 */
class MagpieRemoteBootstrapServer(
    private val ip: String,
    private val caDer: ByteArray,
    private val caPem: ByteArray,
    private val caFingerprint: String,
    private val maxConnections: Int = 16,
) {
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val active = AtomicInteger(0)
    @Volatile var lastError: String? = null
        private set
    val isRunning: Boolean get() = running && serverSocket != null

    @Synchronized
    fun start(port: Int = MagpieRemotePwaAssets.BOOTSTRAP_PORT): Int {
        stop()
        val ss = ServerSocket()
        try {
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(ip, port), 24)
        } catch (t: Throwable) {
            runCatching { ss.close() }
            lastError = t.message ?: t.javaClass.simpleName
            throw if (t is IOException) t else IOException(t.message, t)
        }
        serverSocket = ss; running = true
        val t = Thread({ acceptLoop(ss) }, "magpie-pwa-bootstrap").apply { isDaemon = true; start() }
        acceptThread = t
        return ss.localPort
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val client = try { ss.accept() } catch (_: IOException) { break }
            if (!running) { closeQuietly(client); break }
            if (active.get() >= maxConnections) { closeQuietly(client); continue }
            sockets.add(client); active.incrementAndGet()
            Thread({ handle(client) }, "magpie-pwa-bootstrap-conn").apply { isDaemon = true; start() }
        }
    }

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 4000
            val input = client.getInputStream(); val output = client.getOutputStream()
            val head = readHead(input) ?: return
            val lines = String(head, Charsets.ISO_8859_1).split("\r\n")
            val parts = lines.firstOrNull().orEmpty().split(" ")
            if (parts.size != 3 || parts[2] !in setOf("HTTP/1.1", "HTTP/1.0")) { respond(output, 400, "Bad Request", TEXT, "\n".toByteArray()); return }
            val method = parts[0]; val target = parts[1]
            if (method != "GET" && method != "HEAD") { respond(output, 405, "Method Not Allowed", TEXT, "\n".toByteArray(), "Allow: GET, HEAD\r\n"); return }
            val path = target.substringBefore('?')
            when (path) {
                "/", "/index.html" -> sendOrHead(output, method, 200, "text/html; charset=utf-8", MagpieRemotePwaAssets.bootstrapHtmlBytes(ip, caFingerprint))
                MagpieRemotePwaAssets.CA_CERT_PATH -> sendOrHead(output, method, 200, "application/x-x509-ca-cert", caDer, "Content-Disposition: attachment; filename=\"magpie-remote-ca.crt\"\r\n")
                MagpieRemotePwaAssets.CA_PEM_PATH -> sendOrHead(output, method, 200, "application/x-pem-file", caPem, "Content-Disposition: attachment; filename=\"magpie-remote-ca.pem\"\r\n")
                "/favicon.ico" -> respond(output, 204, "No Content", TEXT, ByteArray(0))
                else -> respond(output, 404, "Not Found", TEXT, "Not found\n".toByteArray())
            }
        } catch (_: Throwable) {
            // 单次引导请求失败不影响 Magpie、远程 HTTPS 或其它连接。
        } finally {
            closeQuietly(client); sockets.remove(client); active.decrementAndGet()
        }
    }

    private fun sendOrHead(out: java.io.OutputStream, method: String, status: Int, type: String, body: ByteArray, extra: String = "") {
        val head = "HTTP/1.1 $status OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n$extra" +
            "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        if (method != "HEAD") out.write(body)
        out.flush()
    }

    private fun respond(out: java.io.OutputStream, status: Int, reason: String, type: String, body: ByteArray, extra: String = "") {
        val head = "HTTP/1.1 $status $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n$extra" +
            "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.ISO_8859_1)); out.write(body); out.flush()
    }

    private fun readHead(input: java.io.InputStream): ByteArray? {
        val out = ByteArrayOutputStream(512); var state = 0; var total = 0
        while (total < 16 * 1024) {
            val b = input.read(); if (b < 0) return null
            out.write(b); total++
            state = when { state == 0 && b == '\r'.code -> 1; state == 1 && b == '\n'.code -> 2; state == 2 && b == '\r'.code -> 3; state == 3 && b == '\n'.code -> return out.toByteArray(); b == '\r'.code -> 1; else -> 0 }
        }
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

    private companion object { const val TEXT = "text/plain; charset=utf-8" }
}
