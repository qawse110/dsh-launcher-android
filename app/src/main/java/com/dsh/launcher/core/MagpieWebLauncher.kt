package com.dsh.launcher.core

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** 用户点击「打开配置网页」后按需启动的 Magpie Web 会话；启动 key 由启动器只保留在内存和本进程环境，不写入 Intent/日志/偏好。WebView 会话 Cookie/站点数据可能落盘，由配置页离开时清理。 */
object MagpieWebLauncher {
    private const val START_TIMEOUT_SEC = 20L
    private val keyRandom = SecureRandom()

    data class Ready(val url: String, val port: Int, val reused: Boolean)
    private class Session(val process: Process, val url: String, val port: Int)

    @Volatile
    private var session: Session? = null

    /** 设置页后台线程调用：复用仍存活的会话，否则仅启动回环监听的 `magpie web --no-open`。 */
    @Synchronized
    fun open(ctx: Context): Result<Ready> {
        val current = session
        if (current != null && current.process.isAlive) {
            return Result.success(Ready(current.url, current.port, true))
        }
        session = null
        val app = ctx.applicationContext
        val bin = MagpieInstaller.installedBinary(app)
            ?: return Result.failure(IOException("Magpie 尚未安装，请先点「安装 Magpie」"))
        var lastError: Throwable = IOException("Magpie 配置服务未返回可用本地地址")
        repeat(3) { attempt ->
            val port = freeLoopbackPort()
            val result = startAttempt(app, bin, port)
            if (result.isSuccess) return result
            lastError = result.exceptionOrNull() ?: lastError
        }
        return Result.failure(IOException("无法启动 Magpie 配置服务：${lastError.message ?: lastError.javaClass.simpleName}"))
    }

    /** 内置配置 WebView 从内存取得地址；进程已退出时返回 null，不返回过期 URL。 */
    fun currentUrl(): String? = synchronized(this) { session?.takeIf { it.process.isAlive }?.url }

    private fun startAttempt(ctx: Context, bin: File, port: Int): Result<Ready> {
        val home = TermuxRuntime.home(ctx).apply { mkdirs() }
        val key = ByteArray(32).also(keyRandom::nextBytes)
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val command = listOf(bin.absolutePath, "web", "--no-open", "--addr", "127.0.0.1:$port")
        val process = try {
            val pb = ProcessBuilder(command).directory(home).redirectErrorStream(true)
            val env = pb.environment()
            env.clear()
            env.putAll(TermuxEnv.childShellEnv(ctx))
            env["MAGPIE_WEB_KEY"] = key
            env["NO_COLOR"] = "1"
            pb.start()
        } catch (t: Throwable) {
            return Result.failure(IOException("内置 Magpie 无法启动（${t.javaClass.simpleName}）"))
        }
        val readyLine = AtomicReference<String?>(null)
        val wake = CountDownLatch(1)
        val outputTail = ArrayDeque<String>()
        val reader = Thread({
            try {
                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { input ->
                    while (true) {
                        val raw = input.readLine() ?: break
                        val found = extractReadyUrl(raw, port)
                        if (found != null && readyLine.compareAndSet(null, found)) {
                            wake.countDown()
                        } else if (readyLine.get() == null) {
                            synchronized(outputTail) {
                                if (outputTail.size >= 5) outputTail.removeFirst()
                                outputTail.addLast(sanitizeOutputLine(raw))
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                // 进程结束后管道关闭属正常路径；失败详情由已采集的脱敏输出和退出状态给出。
            } finally {
                wake.countDown()
            }
        }, "magpie-web-output").apply { isDaemon = true; start() }

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(START_TIMEOUT_SEC)
        var url: String? = null
        while (System.nanoTime() < deadline) {
            url = readyLine.get()
            if (url != null && process.isAlive && probeLoopback(port)) break
            if (!process.isAlive) break
            Thread.sleep(120)
        }
        if (url == null || !process.isAlive || !probeLoopback(port)) {
            process.destroy()
            if (process.isAlive) process.destroyForcibly()
            runCatching { reader.join(300) }
            val detail = synchronized(outputTail) { outputTail.lastOrNull { it.isNotBlank() } }
                ?: if (process.isAlive) "等待本地配置服务超时" else "Magpie 进程已退出（exit=${runCatching { process.exitValue() }.getOrNull() ?: "?"}）"
            return Result.failure(IOException(detail.take(300)))
        }
        val ready = Session(process, url, port)
        session = ready
        return Result.success(Ready(url, port, false))
    }

    private fun freeLoopbackPort(): Int = ServerSocket().use { socket ->
        socket.bind(InetSocketAddress("127.0.0.1", 0))
        socket.localPort
    }

    private fun probeLoopback(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.soTimeout = 350
            socket.connect(InetSocketAddress("127.0.0.1", port), 350)
        }
        true
    } catch (_: Throwable) { false }

    /** 从一行输出中只提取本例已知回环端口的 URL；返回值可能含登录凭据，只能留内存。 */
    internal fun extractReadyUrl(rawLine: String, port: Int): String? {
        val clean = stripAnsi(rawLine)
        val pattern = Regex("http://(?:127\\.0\\.0\\.1|localhost):" + port + "(?:/[^\\s\"'<>]*)?")
        return pattern.find(clean)?.value?.trimEnd('.', ',', ';', ')', ']', '}')
    }

    /** 失败提示仅保留脱敏后的尾部；URL、查询参数和任何 key/token 形态均不可进入界面日志。 */
    internal fun sanitizeOutputLine(rawLine: String): String {
        var text = stripAnsi(rawLine).trim()
        text = Regex("https?://[^\\s\"'<>]+").replace(text, "<local-url-redacted>")
        text = Regex("(?i)(key|token|secret|password)(\\s*[=:]\\s*)[A-Za-z0-9._~+/=-]{8,}").replace(text, "$1$2<redacted>")
        text = Regex("(?i)(MAGPIE_WEB_KEY)(\\s*[=:]\\s*)\\S+").replace(text, "$1$2<redacted>")
        return text.take(240)
    }

    private fun stripAnsi(raw: String): String = raw.replace(Regex("\\u001B\\[[0-?]*[ -/]*[@-~]"), "")
}
