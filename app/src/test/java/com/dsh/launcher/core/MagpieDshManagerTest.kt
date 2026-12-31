package com.dsh.launcher.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 单例进程管理器的 JVM 回归：注入假子进程与健康结果，覆盖复用、外部实例、身份拒绝、停止和有限恢复。
 * Android 真机测试另行验证实际 Magpie/DSH 进程；这里不启动真实 LLM，也不接触配置或凭据。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MagpieDshManagerTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val gatewayPort = 45555
    private val webPort = 43210
    private val readyLine = "Magpie ready at http://127.0.0.1:$webPort/"
    private val authenticatedUrl = "http://127.0.0.1:$webPort/?k=unit-test-only-secret"
    private fun linkProcess() = FakeMagpieProcess(authenticatedUrl, aliveFromStart = false, exitCode = 0)

    @Before fun setUp() {
        MagpieRemoteAuth.testOverride = "A".repeat(43)
        MagpieWebLauncher.resetForTest()
        ctx.getSharedPreferences("magpie_dsh_integration", Context.MODE_PRIVATE).edit().clear().commit()
        MagpieInstaller.target(ctx).delete()
    }

    @After fun tearDown() {
        MagpieWebLauncher.resetForTest()
        MagpieRemoteAuth.testOverride = null
    }

    private fun hooksFor(fake: FakeMagpieProcess, healthy: () -> Boolean = { fake.isAlive }): MagpieWebLauncher.ServiceHooks {
        val fakeBin = File(ctx.cacheDir, "fake-magpie")
        var serving = false
        return MagpieWebLauncher.ServiceHooks(
            installedBinary = { fakeBin },
            gatewayPort = { gatewayPort },
            startProcess = { _, _, _ -> serving = true; fake },
            runLink = { _, _, _ -> linkProcess() },
            // 启动前端口没有该服务；只有钩子真正交付假进程后健康结果才为真。
            gatewayHealthy = { serving && healthy() },
            loopbackOpen = { it == webPort },
            freePort = { webPort },
        )
    }

    @Test fun `同一健康会话被保活与配置网页复用且只启动一次`() {
        val calls = CopyOnWriteArrayList<Triple<List<String>, File, Map<String, String>>>()
        val linkCalls = CopyOnWriteArrayList<Triple<List<String>, File, Map<String, String>>>()
        val started = CopyOnWriteArrayList<FakeMagpieProcess>()
        val fakeBin = File(ctx.cacheDir, "fake-magpie")
        MagpieWebLauncher.testHooks = MagpieWebLauncher.ServiceHooks(
            installedBinary = { fakeBin }, gatewayPort = { gatewayPort },
            startProcess = { command, home, env ->
                calls += Triple(command, home, env)
                FakeMagpieProcess(readyLine).also { started += it }
            },
            runLink = { command, home, env -> linkCalls += Triple(command, home, env); linkProcess() },
            gatewayHealthy = { started.lastOrNull()?.isAlive == true },
            loopbackOpen = { it == webPort }, freePort = { webPort },
        )
        val first = MagpieWebLauncher.ensureGateway(ctx, keepForDsh = true)
        val reopened = MagpieWebLauncher.open(ctx).getOrThrow()
        val second = MagpieWebLauncher.ensureGateway(ctx, keepForDsh = true)
        assertTrue(first.running); assertTrue(first.owned); assertEquals(gatewayPort, first.port)
        assertTrue(reopened.reused); assertEquals(webPort, reopened.port); assertEquals(authenticatedUrl, reopened.url); assertEquals(authenticatedUrl, MagpieWebLauncher.currentUrl())
        assertTrue(second.running); assertTrue(second.owned); assertEquals(gatewayPort, second.port)
        assertEquals(1, started.size); assertEquals(1, calls.size); assertEquals("复用健康会话不重复执行 web link", 1, linkCalls.size)
        val (command, home, env) = calls.single()
        val (linkCommand, linkHome, linkEnv) = linkCalls.single()
        assertEquals(listOf(fakeBin.absolutePath, "web", "link", "--addr", "127.0.0.1:$webPort"), linkCommand)
        assertEquals(home, linkHome); assertEquals(env["MAGPIE_WEB_KEY"], linkEnv["MAGPIE_WEB_KEY"]); assertEquals("1", linkEnv["NO_COLOR"])
        assertEquals(listOf(fakeBin.absolutePath, "web", "--no-open", "--addr", "127.0.0.1:$webPort"), command)
        assertEquals(TermuxRuntime.home(ctx), home)
        assertEquals("1", env["NO_COLOR"])
        assertTrue((env["MAGPIE_WEB_KEY"] ?: "").length >= 40)
        assertEquals(File(ctx.filesDir, ".dsh").absolutePath, env["DSH_HOME"])
        assertTrue(started.single().isAlive)
    }

    @Test fun webLinkFailureRejectsKeylessAndRedactsError() {
        val binary = File(ctx.cacheDir, "fake-magpie")
        val webFake = FakeMagpieProcess(readyLine)
        var serving = false
        val fakeSecret = "fake-link-secret-must-not-leak-0123456789"
        MagpieWebLauncher.testHooks = MagpieWebLauncher.ServiceHooks(
            installedBinary = { binary }, gatewayPort = { gatewayPort },
            startProcess = { _, _, _ -> serving = true; webFake },
            runLink = { _, _, _ -> FakeMagpieProcess("diagnostic http://127.0.0.1:$webPort/?k=$fakeSecret\n", aliveFromStart = false, exitCode = 2) },
            gatewayHealthy = { serving && webFake.isAlive }, loopbackOpen = { it == webPort }, freePort = { webPort },
        )
        // 先启动健康网关（DSH 接入可用）；网页 link 失败不能销毁进程或让网关状态失败。
        val gateway = MagpieWebLauncher.ensureGateway(ctx, keepForDsh = true)
        assertTrue(gateway.running); assertTrue(gateway.owned)
        val opened = MagpieWebLauncher.open(ctx)
        val detail = opened.exceptionOrNull()?.message.orEmpty()
        assertTrue("打开失败应脱敏", detail.contains("无法取得带认证的本机链接") && detail.contains("exit=2"))
        assertFalse(detail.contains(fakeSecret)); assertFalse(detail.contains("http://")); assertFalse(detail.contains("key="))
        assertTrue("link失败不得杀网关进程", webFake.isAlive); assertEquals(0, webFake.destroyCalls.get())
        assertNull("未认证的裸URL不得作为配置页地址", MagpieWebLauncher.currentUrl())
        assertTrue(MagpieWebLauncher.snapshot().running); assertTrue(MagpieWebLauncher.snapshot().owned)
    }

    @Test fun `显式停止只结束自有进程_外部Magpie在停止接口后保持健康`() {
        val owned = FakeMagpieProcess(readyLine)
        MagpieWebLauncher.testHooks = hooksFor(owned)
        assertTrue(MagpieWebLauncher.ensureGateway(ctx, keepForDsh = true).owned)
        MagpieWebLauncher.onDshStopped()
        assertFalse(owned.isAlive); assertEquals(1, owned.destroyCalls.get())
        assertFalse(MagpieWebLauncher.snapshot().running); assertFalse(MagpieWebLauncher.snapshot().owned)
        assertNull(MagpieWebLauncher.currentUrl())

        var externalHealthy = true
        var starts = 0
        MagpieWebLauncher.resetForTest()
        MagpieWebLauncher.testHooks = MagpieWebLauncher.ServiceHooks(
            installedBinary = { null }, gatewayPort = { gatewayPort },
            startProcess = { _, _, _ -> starts++; FakeMagpieProcess(readyLine) },
            gatewayHealthy = { externalHealthy }, loopbackOpen = { false }, freePort = { webPort },
        )
        val external = MagpieWebLauncher.ensureGateway(ctx, keepForDsh = true)
        assertTrue(external.running); assertFalse(external.owned)
        MagpieWebLauncher.onDshStopped()
        assertTrue(MagpieWebLauncher.snapshot().running); assertFalse(MagpieWebLauncher.snapshot().owned)
        MagpieWebLauncher.stopOwnedGateway()
        assertTrue(MagpieWebLauncher.snapshot().running); assertFalse(MagpieWebLauncher.snapshot().owned)
        assertEquals(0, starts)
    }

    @Test fun `回环端口上的非Magpie服务器不被当作网关`() {
        val body = "{\"name\":\"some-other-service\"}".toByteArray()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/hello") { exchange ->
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val port = server.address.port
            assertFalse(MagpieWebLauncher.probeGateway(port))
            var starts = 0
            MagpieWebLauncher.testHooks = MagpieWebLauncher.ServiceHooks(
                installedBinary = { null }, gatewayPort = { port },
                startProcess = { _, _, _ -> starts++; FakeMagpieProcess(readyLine) },
                freePort = { webPort },
            )
            val status = MagpieWebLauncher.ensureGateway(ctx)
            assertFalse(status.running); assertFalse(status.owned); assertEquals(0, starts)
            assertTrue(status.detail.contains("未安装"))
        } finally { server.stop(0) }
    }

    @Test fun `自有Magpie意外退出后按三个退避档有限重试并可见失败`() {
        val attempts = CopyOnWriteArrayList<FakeMagpieProcess>()
        val fakeBin = File(ctx.cacheDir, "fake-magpie")
        MagpieWebLauncher.testHooks = MagpieWebLauncher.ServiceHooks(
            installedBinary = { fakeBin }, gatewayPort = { gatewayPort },
            startProcess = { _, _, _ ->
                // 首次成功；随后每个重试只得到立即退出的进程。
                FakeMagpieProcess(readyLine, aliveFromStart = attempts.isEmpty()).also { attempts += it }
            },
            runLink = { _, _, _ -> linkProcess() },
            gatewayHealthy = { attempts.any { it.isAlive } }, loopbackOpen = { it == webPort },
            freePort = { webPort }, retryDelaysMs = longArrayOf(15L, 15L, 15L),
        )
        assertTrue(MagpieWebLauncher.ensureGateway(ctx, keepForDsh = true).running)
        assertEquals(1, attempts.size)
        attempts[0].crash(137)
        awaitUntil(3_000L) { MagpieWebLauncher.snapshot().detail.startsWith("Magpie 多次恢复失败") }
        val final = MagpieWebLauncher.snapshot()
        assertFalse(final.running); assertFalse(final.owned)
        assertEquals("首次启动加恰好三次重试", 4, attempts.size)
        assertEquals("Magpie 多次恢复失败：Magpie 进程已退出（exit=1）", final.detail)
        assertTrue(attempts.all { !it.isAlive })
        Thread.sleep(100L)
        assertEquals("失败后不再额外重启", 4, attempts.size)
    }

    @Test fun `接入默认关闭且不依赖已有Magpie或DSH安装`() {
        assertFalse(MagpieDshIntegration.isEnabled(ctx))
        assertEquals("Magpie 接入未开启", MagpieDshIntegration.startForDsh(ctx).getOrThrow())
    }

    @Test fun `关闭时网关健康检查失败保持开启意图且不停止进程`() {
        enableIntent()
        val fake = FakeMagpieProcess(readyLine)
        var healthy = true
        MagpieWebLauncher.testHooks = hooksFor(fake) { healthy }
        assertTrue(MagpieWebLauncher.ensureGateway(ctx, keepForDsh = false).running)
        healthy = false
        val result = MagpieDshIntegration.disable(ctx)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("接入保持开启"))
        assertTrue(MagpieDshIntegration.isEnabled(ctx))
        assertTrue(fake.isAlive); assertEquals(0, fake.destroyCalls.get())
        assertTrue(MagpieWebLauncher.snapshot().owned)
    }

    @Test fun `官方断开未确认时保持开启且不停止健康网关`() {
        enableIntent()
        val fake = FakeMagpieProcess(readyLine)
        MagpieWebLauncher.testHooks = hooksFor(fake)
        assertTrue(MagpieWebLauncher.ensureGateway(ctx, keepForDsh = false).running)
        assertNull("本测试不提供真实 CLI，强制走未安装失败分支", MagpieInstaller.installedBinary(ctx))
        val result = MagpieDshIntegration.disable(ctx)
        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(message, message.contains("未确认断开") && message.contains("接入保持开启"))
        assertTrue(MagpieDshIntegration.isEnabled(ctx))
        assertTrue(fake.isAlive); assertEquals(0, fake.destroyCalls.get())
        assertTrue(MagpieWebLauncher.snapshot().running); assertTrue(MagpieWebLauncher.snapshot().owned)
    }

    private fun enableIntent() {
        assertTrue(ctx.getSharedPreferences("magpie_dsh_integration", Context.MODE_PRIVATE)
            .edit().putBoolean("enabled", true).commit())
        assertTrue(MagpieDshIntegration.isEnabled(ctx))
    }

    private fun awaitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10L)
        }
        assertTrue("等待条件超时，最终状态=${MagpieWebLauncher.snapshot()}", condition())
    }
}

/** 假子进程只模拟存活、输出就绪行、退出和销毁；不会执行命令或触碰真实服务。 */
private class FakeMagpieProcess(readyUrl: String, aliveFromStart: Boolean = true, exitCode: Int = if (aliveFromStart) 0 else 1) : Process() {
    @Volatile private var alive = aliveFromStart
    @Volatile private var code = exitCode
    private val died = CountDownLatch(if (aliveFromStart) 1 else 0)
    private val ready = (readyUrl + "\n").toByteArray()
    val destroyCalls = AtomicInteger(0)

    override fun isAlive(): Boolean = alive
    fun crash(exitCode: Int) { code = exitCode; alive = false; died.countDown() }
    override fun destroy() { destroyCalls.incrementAndGet(); alive = false; died.countDown() }
    override fun destroyForcibly(): Process { destroy(); return this }
    override fun exitValue(): Int { if (alive) throw IllegalThreadStateException(); return code }
    override fun waitFor(): Int { died.await(); return code }
    override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = died.await(timeout, unit)
    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    override fun getInputStream(): InputStream = ByteArrayInputStream(ready)
    override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
}
