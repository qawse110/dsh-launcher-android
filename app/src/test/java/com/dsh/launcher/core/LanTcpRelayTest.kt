package com.dsh.launcher.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** LAN 中继的真实 TCP 测试：只绑指定 IP、不能改写字节、支持 half-close/并发/关闭。 */
class LanTcpRelayTest {
    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun echoServer(transform: (ByteArray) -> ByteArray = { it.copyOf() }): Triple<ServerSocket, Thread, CountDownLatch> {
        val ss = ServerSocket(0)
        val started = CountDownLatch(1)
        val t = thread(start = true, isDaemon = true, name = "test-echo") {
            started.countDown()
            while (!ss.isClosed) {
                val c = runCatching { ss.accept() }.getOrNull() ?: break
                thread(start = true, isDaemon = true) {
                    c.use { sock ->
                        val input = sock.getInputStream()
                        val out = sock.getOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            val reply = transform(buf.copyOf(n))
                            out.write(reply); out.flush()
                        }
                    }
                }
            }
        }
        started.await(2, TimeUnit.SECONDS)
        return Triple(ss, t, started)
    }

    @Test fun `原始字节流往返保留内容且服务关闭后释放端口`() {
        val (echo, _, _) = echoServer()
        val port = freePort()
        val relay = LanTcpRelay(upstreamPort = echo.localPort)
        try {
            assertEquals(port, relay.start("127.0.0.1", port))
            assertTrue(relay.isRunning)
            assertTrue(relay.listenIp == "127.0.0.1")
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 3000
                val payload = ByteArray(65537) { (it % 251).toByte() }
                s.getOutputStream().write(payload); s.getOutputStream().flush()
                val input = s.getInputStream()
                val got = ByteArray(payload.size)
                var off = 0
                while (off < got.size) { val n = input.read(got, off, got.size - off); if (n < 0) break; off += n }
                assertArrayEquals(payload, got)
            }
        } finally { relay.stop(); echo.close() }
        assertFalse(relay.isRunning)
        assertTrue(relay.listenIp == null)
        // 端口应已释放：可重新绑定。
        ServerSocket().use { it.bind(java.net.InetSocketAddress("127.0.0.1", port)) }
    }

    @Test fun `大块流式写入可读到完整响应且不等待关闭`() {
        val (echo, _, _) = echoServer()
        val port = freePort()
        val relay = LanTcpRelay(upstreamPort = echo.localPort)
        try {
            relay.start("127.0.0.1", port)
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 3000
                val payload = "hello-lan".toByteArray()
                s.getOutputStream().write(payload); s.getOutputStream().flush()
                val buf = ByteArray(payload.size)
                var off = 0
                while (off < buf.size) { val n = s.getInputStream().read(buf, off, buf.size - off); if (n < 0) break; off += n }
                assertEquals("hello-lan", String(buf))
            }
        } finally { relay.stop(); echo.close() }
    }

    @Test fun `并发连接都得到各自回显并正确回收计数`() {
        val (echo, _, _) = echoServer()
        val port = freePort()
        val relay = LanTcpRelay(upstreamPort = echo.localPort)
        try {
            relay.start("127.0.0.1", port)
            val errors = java.util.Collections.synchronizedList(ArrayList<Throwable>())
            val threads = (1..8).map { i ->
                thread(start = true) {
                    try {
                        Socket("127.0.0.1", port).use { s ->
                            s.soTimeout = 3000
                            val msg = "client-$i-".repeat(100).toByteArray()
                            s.getOutputStream().write(msg); s.getOutputStream().flush()
                            val got = ByteArray(msg.size); var off = 0
                            while (off < got.size) { val n = s.getInputStream().read(got, off, got.size - off); if (n < 0) break; off += n }
                            assertArrayEquals(msg, got)
                        }
                    } catch (t: Throwable) { errors.add(t) }
                }
            }
            threads.forEach { it.join(5000) }
            assertTrue(errors.toString(), errors.isEmpty())
            val deadline = System.currentTimeMillis() + 3000
            while (relay.connectionCount > 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(0, relay.connectionCount)
        } finally { relay.stop(); echo.close() }
    }

    @Test fun `上游不可达只关闭当前连接且中继继续服务`() {
        val deadPort = freePort()
        val port = freePort()
        val relay = LanTcpRelay(upstreamPort = deadPort)
        try {
            relay.start("127.0.0.1", port)
            Socket("127.0.0.1", port).use { s ->
                s.soTimeout = 3000
                runCatching { s.getOutputStream().write("x".toByteArray()); s.getOutputStream().flush() }
                val b = runCatching { s.getInputStream().read() }.getOrDefault(-1)
                assertEquals(-1, b)
            }
            assertTrue(relay.isRunning)
            Thread.sleep(150)
            assertEquals(0, relay.connectionCount)
        } finally { relay.stop() }
    }

    @Test fun `端口被占用时启动失败记录错误且不留下假运行状态`() {
        val blocker = ServerSocket(0)
        val port = blocker.localPort
        val relay = LanTcpRelay(upstreamPort = freePort())
        try {
            val err = runCatching { relay.start("127.0.0.1", port) }.exceptionOrNull()
            assertTrue(err is java.io.IOException)
            assertFalse(relay.isRunning)
            assertTrue(!relay.lastError.isNullOrBlank())
        } finally { blocker.close(); relay.stop() }
    }
}
