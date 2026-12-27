package com.dsh.launcher.core

import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * 只绑定一个指定局域网 IPv4:端口的原样 TCP 中继，转发到 127.0.0.1 的 DSH 回环服务。
 * 不解析/改写 HTTP、不记录内容；Host/Origin/认证全部由上游 DSH 依据 trustedHosts 判断。
 * 支持 HTTP keep-alive、SSE/WebSocket 长连接、流式上传下载与 half-close。
 */
class LanTcpRelay(
    private val upstreamHost: String = "127.0.0.1",
    private val upstreamPort: Int = LanAccessPolicy.WEB_PORT,
    private val maxConnections: Int = 64,
) {
    private val lock = Any()
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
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

    /** 在指定 IP/端口启动监听；失败抛出 IOException，由调用方保留本机 DSH 可用并展示错误。 */
    @Synchronized
    fun start(bindIp: String, port: Int = LanAccessPolicy.LAN_PORT): Int {
        stop()
        val ss = ServerSocket()
        try {
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(bindIp, port), 50)
        } catch (t: Throwable) {
            runCatching { ss.close() }
            lastError = t.message ?: t.javaClass.simpleName
            throw if (t is IOException) t else IOException(t.message, t)
        }
        serverSocket = ss
        listenIp = bindIp
        listenPort = ss.localPort
        lastError = null
        running = true
        val t = Thread({ acceptLoop(ss) }, "lan-relay-accept").apply { isDaemon = true }
        acceptThread = t
        t.start()
        return ss.localPort
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val client = try {
                ss.accept()
            } catch (_: IOException) {
                break
            }
            if (!running) { closeQuietly(client); break }
            if (active.get() >= maxConnections) { closeQuietly(client); continue }
            sockets.add(client)
            active.incrementAndGet()
            Thread({ bridge(client) }, "lan-relay-conn").apply { isDaemon = true }.start()
        }
    }

    private fun bridge(client: Socket) {
        var upstream: Socket? = null
        try {
            val up = Socket()
            upstream = up
            up.tcpNoDelay = true
            up.keepAlive = true
            up.connect(InetSocketAddress(upstreamHost, upstreamPort), 3000)
            sockets.add(up)
            val latch = CountDownLatch(2)
            fun finish(normal: Boolean) {
                if (!normal) { closeQuietly(client); closeQuietly(up) }
                latch.countDown()
            }
            Thread({ finish(pump(client, up)) }, "lan-relay-upload").apply { isDaemon = true; start() }
            finish(pump(up, client))
            latch.await()
        } catch (_: Throwable) {
            // 客户端断开、上游暂不可用都只影响该连接，不泄漏到其它连接。
        } finally {
            closeQuietly(client)
            upstream?.let { closeQuietly(it); sockets.remove(it) }
            sockets.remove(client)
            active.decrementAndGet()
        }
    }

    /** 返回 true 表示正常 EOF 并已 half-close 对端输出；异常返回 false，由调用方关闭两端。 */
    private fun pump(src: Socket, dst: Socket): Boolean {
        return try {
            val input = src.getInputStream()
            val output = dst.getOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) {
                    output.write(buf, 0, n)
                    output.flush()
                }
            }
            runCatching { dst.shutdownOutput() }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun closeQuietly(s: Socket?) { runCatching { s?.close() } }

    @Synchronized
    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        listenIp = null
        val snapshot = sockets.toList()
        for (s in snapshot) closeQuietly(s)
        sockets.clear()
        val t = acceptThread
        acceptThread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(500) }
        }
    }
}
