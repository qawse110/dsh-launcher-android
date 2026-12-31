package com.dsh.launcher.core

import android.content.Context
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Magpie 服务的唯一拥有者：配置网页与 DSH 接入共用同一份进程。
 *
 * - 只启动回环 web；随机网页 key 只在内存和子进程环境，不落盘、不进日志。
 * - 网关地址由 Magpie 自己的只读 settings.json 决定，健康检查必须确认 /api/hello
 *   的身份是 magpie；端口冲突或别的 HTTP 服务都不可被当作成功。
 * - 只终止自己启动的进程。启动器进程被回收后遗留的健康 Magpie 只复用、不杀。
 * - 配置网页与 DSH 的路径差异只在 Magpie 子进程环境补齐，DSH 的配置和凭据由
 *   Magpie 官方 DSH 适配器维护，本类绝不读写那些内容。
 */
object MagpieWebLauncher {
    private const val START_TIMEOUT_SEC = 20L
    private const val LINK_TIMEOUT_MS = 5_000L
    private const val LINK_OUTPUT_LIMIT = 16 * 1024
    private val WATCH_RETRY_DELAYS_MS = longArrayOf(500L, 1_500L, 4_000L)
    private val keyRandom = SecureRandom()

    data class Ready(val url: String, val port: Int, val reused: Boolean)
    data class GatewayStatus(
        val running: Boolean,
        val owned: Boolean,
        val port: Int?,
        val detail: String,
    )

    /** JVM 测试注入点；生产环境恒为 null，实际路径完全不变。 */
    internal data class ServiceHooks(
        val installedBinary: ((Context) -> File?)? = null,
        val gatewayPort: ((Context) -> Int?)? = null,
        val startProcess: ((List<String>, File, Map<String, String>) -> Process)? = null,
        val runLink: ((List<String>, File, Map<String, String>) -> Process)? = null,
        val gatewayHealthy: ((Int) -> Boolean)? = null,
        val loopbackOpen: ((Int) -> Boolean)? = null,
        val freePort: (() -> Int)? = null,
        val retryDelaysMs: LongArray? = null,
    )

    @Volatile internal var testHooks: ServiceHooks? = null
    @Volatile private var watchToken = 0L
    private class Session(
        val process: Process, @Volatile var url: String?, val port: Int, val gatewayPort: Int,
        val linkBin: File, val linkHome: File, val linkEnv: Map<String, String>,
        val externalUrl: String? = null,
    )

    @Volatile private var session: Session? = null
    /** 由 MagpieRemoteRuntime 设置的已认证外部 origin；null=仅本机回环模式。 */
    @Volatile private var desiredExternalUrl: String? = null
    @Volatile private var lastStatus = GatewayStatus(false, false, null, "尚未启动")
    /** 仅表示本次应用进程中是否有 DSH 期望使用网关；不持久化，避免开机自启。 */
    @Volatile private var wantedForDsh = false

    /** 设置页只读快照，不触发网络或进程操作。 */
    fun snapshot(): GatewayStatus = lastStatus

    /** 后台线程调用：配置网页复用一个健康会话，否则只启动回环监听的 magpie web。 */
    @Synchronized
    fun open(ctx: Context): Result<Ready> {
        val app = ctx.applicationContext
        val current = session
        if (current != null && current.process.isAlive && loopbackOpen(current.port) && current.externalUrl == desiredExternalUrl) {
            val auth = authenticatedUrl(current)
            return auth.fold({ Result.success(Ready(it, current.port, true)) }, { Result.failure(it) })
        }
        if (current != null && current.process.isAlive) stopLocked("原 Magpie 配置服务无响应，已停止")
        session = null
        val bin = installedBinary(app)
            ?: return Result.failure(IOException("Magpie 尚未安装，请先点「在线安装 Magpie」"))
        var lastError: Throwable = IOException("Magpie 配置服务未返回可用本地地址")
        repeat(3) {
            val port = nextFreePort()
            val result = startAttempt(app, bin, port, desiredExternalUrl)
            if (result.isSuccess) {
                // 服务已健康就绪后只为配置页取得认证链接；取得失败保留网关（DSH 接入不因网页链接失败而中断），但不开 Sign in 页面。
                val active = session ?: return Result.failure(IOException("Magpie 本地服务状态丢失，请重试"))
                val auth = authenticatedUrl(active)
                return auth.fold({ Result.success(Ready(it, active.port, false)) }, { Result.failure(it) })
            }
            lastError = result.exceptionOrNull() ?: lastError
        }
        val msg = "无法启动 Magpie 配置服务：${lastError.message ?: lastError.javaClass.simpleName}"
        lastStatus = GatewayStatus(false, false, null, msg)
        return Result.failure(IOException(msg))
    }

    /** 内置配置 WebView 从内存取得地址；进程已退出时返回 null，不返回过期 URL。 */
    fun currentUrl(): String? = synchronized(this) { session?.takeIf { it.process.isAlive }?.url }

    fun activeWebPort(): Int? = synchronized(this) { session?.takeIf { it.process.isAlive && loopbackOpen(it.port) }?.port }

    /** 切换 Magpie web 的外部反向代理 origin；会重启自有进程以注入官方 MAGPIE_WEB_URL。 */
    @Synchronized
    fun configureExternal(ctx: Context, externalUrl: String?): GatewayStatus {
        val app = ctx.applicationContext
        val previous = desiredExternalUrl
        desiredExternalUrl = externalUrl
        val current = session
        if (current != null && current.process.isAlive && current.externalUrl != externalUrl) stopLocked("切换 Magpie 配置服务连接模式")
        if (externalUrl == null && previous != null && !wantedForDsh) return lastStatus
        if (externalUrl != null || wantedForDsh) return ensureGateway(app, keepForDsh = wantedForDsh)
        return lastStatus
    }

    /** 密钥轮换后强制自有 Magpie 用新 key 重启；外部未知实例不杀。 */
    @Synchronized
    fun restartForNewKey(ctx: Context): GatewayStatus {
        val current = session
        if (current != null) stopLocked("Magpie 远程密钥已重置，重启配置服务")
        val external = desiredExternalUrl
        if (external != null || wantedForDsh) return ensureGateway(ctx.applicationContext, keepForDsh = wantedForDsh)
        return lastStatus
    }

    /**
     * DSH 启动前或设置页开启后调用。keepForDsh=true 时本次进程运行期负责在拥有
     * 的 Magpie 意外退出后有限重试；显式停止 DSH / 关闭接入会取消该意图。
     */
    @Synchronized
    fun ensureGateway(ctx: Context, keepForDsh: Boolean = false): GatewayStatus {
        val app = ctx.applicationContext
        if (keepForDsh) wantedForDsh = true
        val current = session
        if (current != null && current.process.isAlive && current.externalUrl == desiredExternalUrl) {
            return if (gatewayHealthy(current.gatewayPort)) {
                lastStatus = GatewayStatus(true, true, current.gatewayPort, "本地网关运行中")
                lastStatus
            } else {
                lastStatus = GatewayStatus(false, true, current.gatewayPort, "Magpie 进程仍在，但网关未通过身份检查；请重试或查看 Magpie 配置")
                lastStatus
            }
        }
        if (current != null) stopLocked("切换 Magpie 配置服务连接模式")
        val gwPort = gatewayPort(app)
            ?: return unavailable("Magpie 的网关端口配置无效；未改动任何 DSH 配置")
        // 先探测已有健康实例。它可能是外部启动的 Magpie，也可能是启动器进程被系统回收后的遗留子进程。
        // 此时没有本进程可用的随机网页地址，但网关可以安全复用；不凭端口直接判成功。
        if (desiredExternalUrl == null && gatewayHealthy(gwPort)) {
            lastStatus = GatewayStatus(true, false, gwPort, "正在复用已有 Magpie 网关（非本次启动）")
            return lastStatus
        }
        val bin = installedBinary(app)
            ?: return unavailable("Magpie 未安装或不可执行")
        val started = startAttempt(app, bin, nextFreePort(), desiredExternalUrl)
        if (started.isSuccess) return lastStatus
        return unavailable(started.exceptionOrNull()?.message ?: "Magpie 网关启动失败")
    }

    /** 显式停止 DSH/关闭接入时调用：停止自有网关并取消自动重启；外部 Magpie 不动。 */
    @Synchronized
    fun onDshStopped() {
        wantedForDsh = false
        if (session != null) stopLocked("DSH 已停止，Magpie 网关已退出")
        else if (lastStatus.owned) lastStatus = GatewayStatus(false, false, lastStatus.port, "DSH 已停止")
    }

    /** 只停本次启动器拥有的进程；用于关闭接入成功之后。 */
    @Synchronized
    fun stopOwnedGateway() {
        wantedForDsh = false
        if (session != null) stopLocked("Magpie 接入已关闭")
    }

    /** 仅测试清理单例状态；不读写 DSH/Magpie 的配置或凭据。 */
    @Synchronized
    internal fun resetForTest() {
        wantedForDsh = false; desiredExternalUrl = null
        watchToken++
        val current = session
        session = null
        try {
            current?.process?.destroy()
            current?.process?.let { if (it.isAlive) it.waitFor(200L, TimeUnit.MILLISECONDS) }
        } catch (_: Throwable) {}
        testHooks = null
        lastStatus = GatewayStatus(false, false, null, "尚未启动")
    }

    private fun unavailable(message: String): GatewayStatus {
        lastStatus = GatewayStatus(false, false, null, message.take(300))
        return lastStatus
    }

    private fun stopLocked(detail: String) {
        val current = session ?: return
        session = null
        try {
            current.process.destroy()
            if (!current.process.waitFor(1200L, TimeUnit.MILLISECONDS)) {
                current.process.destroyForcibly()
                runCatching { current.process.waitFor(500L, TimeUnit.MILLISECONDS) }
            }
        } catch (_: Throwable) {}
        lastStatus = GatewayStatus(false, false, current.gatewayPort, detail)
    }

    private fun startAttempt(ctx: Context, bin: File, port: Int, externalUrl: String? = null): Result<Ready> {
        val home = TermuxRuntime.home(ctx).apply { mkdirs() }
        val gwPort = gatewayPort(ctx)
            ?: return Result.failure(IOException("Magpie 的网关端口配置无效"))
        lastStatus = GatewayStatus(false, false, gwPort, "正在启动本地 Magpie 网关")
        // 专属远程凭据：AndroidKeyStore 加密持久化；同一 key 供本机与用户显式复制的 Tailscale 链接使用。
        val key = MagpieRemoteAuth.getOrCreate(ctx)
        val command = listOf(bin.absolutePath, "web", "--no-open", "--addr", "127.0.0.1:$port")
        val childEnv = LinkedHashMap<String, String>(TermuxEnv.magpieDshEnv(ctx))
        // 只有 Magpie 得到网页临时 key；DSH 的 Web UI exports 与本进程环境均不注入它。
        childEnv["MAGPIE_WEB_KEY"] = key
        childEnv["NO_COLOR"] = "1"
        if (externalUrl != null) childEnv["MAGPIE_WEB_URL"] = externalUrl
        val process = try {
            val starter = testHooks?.startProcess
            if (starter != null) starter(command, home, childEnv)
            else {
                val pb = ProcessBuilder(command).directory(home).redirectErrorStream(true)
                val env = pb.environment()
                env.clear()
                // 真实 DSH_HOME/PATH 只给 Magpie 子进程；不修改 DSH 自身环境。
                env.putAll(childEnv)
                pb.start()
            }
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
        var gatewayOk = false
        while (System.nanoTime() < deadline) {
            url = readyLine.get()
            if (url != null && process.isAlive && loopbackOpen(port)) {
                if (gatewayHealthy(gwPort)) { gatewayOk = true; break }
            }
            if (!process.isAlive) break
            Thread.sleep(120)
        }
        if (url == null || !process.isAlive || !loopbackOpen(port) || !gatewayOk) {
            process.destroy()
            if (process.isAlive) process.destroyForcibly()
            runCatching { reader.join(300) }
            val detail = synchronized(outputTail) { outputTail.lastOrNull { it.isNotBlank() } }
                ?: if (url != null && process.isAlive) "Magpie 配置页已启动，但本地网关未通过身份检查"
                   else if (process.isAlive) "等待本地服务超时" else "Magpie 进程已退出（exit=${runCatching { process.exitValue() }.getOrNull() ?: "?"}）"
            return Result.failure(IOException(detail.take(300)))
        }
        // 启动日志 URL 在设置 MAGPIE_WEB_KEY 后不含 key；这里只发布健康网关会话，配置页打开时再单独解析认证链接。
        val ready = Session(process, null, port, gwPort, bin, home, LinkedHashMap(childEnv), externalUrl)
        session = ready
        lastStatus = GatewayStatus(true, true, gwPort, "本地网关运行中")
        armExitWatcher(ctx, process)
        return Result.success(Ready(url, port, false))
    }

    /** 只观察本次拥有的子进程退出。意外退出且仍被 DSH 需要时做有限退避重启，随后可见地失败。 */
    private fun armExitWatcher(ctx: Context, process: Process) {
        val token = ++watchToken
        Thread({
            try { process.waitFor() } catch (_: Throwable) {}
            val stillOurs = synchronized(this) {
                if (session?.process !== process || token != watchToken) return@Thread
                session = null
                lastStatus = GatewayStatus(false, false, null, "Magpie 网关意外退出，正在恢复")
                wantedForDsh
            }
            if (!stillOurs) return@Thread
            val delays = testHooks?.retryDelaysMs ?: WATCH_RETRY_DELAYS_MS
            for (delay in delays) {
                try { Thread.sleep(delay) } catch (_: InterruptedException) { return@Thread }
                if (!wantedForDsh || token != watchToken) return@Thread
                val status = synchronized(this) {
                    if (!wantedForDsh || token != watchToken) return@Thread
                    if (session != null) snapshot() else ensureGateway(ctx, keepForDsh = true)
                }
                if (status.running) return@Thread
                if (!wantedForDsh) return@Thread
            }
            synchronized(this) {
                if (session == null && wantedForDsh && token == watchToken) {
                    val why = lastStatus.detail.takeIf { it.isNotBlank() } ?: "启动失败"
                    lastStatus = GatewayStatus(false, false, lastStatus.port, "Magpie 多次恢复失败：$why")
                }
            }
        }, "magpie-exit-watch").apply { isDaemon = true; start() }
    }

    private fun installedBinary(ctx: Context): File? {
        val hook = testHooks?.installedBinary ?: return MagpieInstaller.installedBinary(ctx)
        return hook(ctx)
    }

    private fun nextFreePort(): Int = testHooks?.freePort?.invoke() ?: freeLoopbackPort()

    private fun gatewayHealthy(port: Int): Boolean {
        val hook = testHooks?.gatewayHealthy ?: return probeGateway(port)
        return hook(port)
    }

    private fun loopbackOpen(port: Int): Boolean {
        val hook = testHooks?.loopbackOpen ?: return probeLoopback(port)
        return hook(port)
    }

    private fun gatewayPort(ctx: Context): Int? {
        testHooks?.gatewayPort?.let { return it(ctx) }
        val settings = File(File(TermuxRuntime.home(ctx), ".config/magpie"), "settings.json")
        val raw = try { if (settings.isFile) settings.readText(Charsets.UTF_8) else null } catch (_: Throwable) { return null }
        return MagpieDshContract.gatewayPort(raw)
    }

    internal fun probeGateway(port: Int): Boolean {
        if (port !in 1..65535) return false
        val conn = try { URL("http://127.0.0.1:$port/api/hello").openConnection() as HttpURLConnection } catch (_: Throwable) { return false }
        return try {
            conn.connectTimeout = 400
            conn.readTimeout = 450
            conn.instanceFollowRedirects = false
            conn.requestMethod = "GET"
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(2048) }
            MagpieDshContract.isMagpieHello(code, body)
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { conn.disconnect() }
        }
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
    private fun linkCommand(bin: File, port: Int): List<String> = listOf(bin.absolutePath, "web", "link", "--addr", "127.0.0.1:$port")

    /** 只补齐当前会话缺失的认证链接；失败绝不销毁已健康进程或清除网关会话。 */
    private fun authenticatedUrl(current: Session): Result<String> {
        current.url?.let { return Result.success(it) }
        // 本机 WebView 始终使用回环认证链接；MAGPIE_WEB_URL 只给 web 进程用于识别反向代理外部 origin，link 子进程不继承它。
        val resolved = fetchAuthenticatedUrl(current.linkBin, current.linkHome, current.port, current.linkEnv.filterKeys { it != "MAGPIE_WEB_URL" })
        resolved.onSuccess { current.url = it }
        return resolved
    }

    /**
     * 用官方 magpie web link 取得带认证 key 的地址；子进程必须继承同一次启动的 HOME/PATH/MAGPIE_WEB_KEY。
     * 此函数及其异常绝不包含命令输出或 URL query；返回值只在 MagpieWebLauncher 内存会话中保存。
     */
    private fun fetchAuthenticatedUrl(bin: File, home: File, port: Int, env: Map<String, String>): Result<String> {
        val command = linkCommand(bin, port)
        val process = try {
            val runner = testHooks?.runLink
            if (runner != null) runner(command, home, LinkedHashMap(env))
            else {
                val pb = ProcessBuilder(command).directory(home)
                pb.environment().clear(); pb.environment().putAll(env)
                pb.redirectErrorStream(true).start()
            }
        } catch (_: Throwable) {
            return Result.failure(IOException("Magpie 配置页已启动，但无法运行官方 web link 命令，请重试；若仍失败请更新 Magpie"))
        }
        val captured = ByteArrayOutputStream()
        val overflow = AtomicBoolean(false)
        val reader = Thread({
            try {
                process.inputStream.use { input ->
                    val buf = ByteArray(2048)
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        if (captured.size() + n > LINK_OUTPUT_LIMIT) overflow.set(true)
                        else captured.write(buf, 0, n)
                    }
                }
            } catch (_: Throwable) {}
        }, "magpie-web-link").apply { isDaemon = true; start() }
        val finished = try { process.waitFor(LINK_TIMEOUT_MS, TimeUnit.MILLISECONDS) } catch (_: Throwable) { false }
        if (!finished) {
            runCatching { process.destroyForcibly() }
            runCatching { reader.join(300) }
            return Result.failure(IOException("Magpie 配置页已启动，但取得带认证链接超时，请重试；若仍失败请更新 Magpie"))
        }
        runCatching { reader.join(500) }
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        val text = if (!overflow.get() && exit == 0) captured.toString(Charsets.UTF_8.name()) else ""
        val url = extractAuthenticatedUrl(text, port)
        return if (url != null) Result.success(url) else Result.failure(IOException("Magpie 配置页已启动，但无法取得带认证的本机链接（exit=$exit），请重试；若仍失败请更新 Magpie"))
    }

    /**
     * 只接受官方 link 输出中 http 本机回环、端口精确一致的 URL，并要求非空 k 认证查询参数（真机 Magpie 0.1.8105 格式）。
     * bare URL（例如设置 MAGPIE_WEB_KEY 后的启动日志）不会被接受；错误绝不回显该字符串。
     */
    internal fun extractAuthenticatedUrl(raw: String, port: Int): String? {
        val clean = stripAnsi(raw)
        val pattern = Regex("http://(?:127\\.0\\.0\\.1|localhost):" + port + "(?:/[^\\s\"'<>]*)?")
        for (match in pattern.findAll(clean)) {
            val candidate = match.value.trimEnd('.', ',', ';', ')', ']', '}')
            if (candidate.any { it.code < 0x20 || it.code > 0x7e }) continue
            val uri = runCatching { java.net.URI(candidate) }.getOrNull() ?: continue
            if (!uri.scheme.equals("http", ignoreCase = true) || uri.port != port) continue
            val host = uri.host?.lowercase() ?: continue
            if (host != "127.0.0.1" && host != "localhost") continue
            val query = uri.rawQuery ?: continue
            // 真机 Magpie 0.1.8105 的官方 web link 使用单字母参数 k 携带认证 key（不是 key=）。
            val key = query.split('&').firstOrNull { it.startsWith("k=") }?.substringAfter('=') ?: continue
            if (key.length >= 16 && key.matches(Regex("[A-Za-z0-9._~-]+"))) return candidate
        }
        return null
    }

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

    private fun stripAnsi(raw: String): String = MagpieDshContract.stripAnsi(raw)
}
