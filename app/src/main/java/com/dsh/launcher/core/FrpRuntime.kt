package com.dsh.launcher.core

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import kotlin.concurrent.thread

/** 托管官方 frpc 子进程：只转发本机 DSH；连接或退出错误不阻断本机访问。 */
object FrpRuntime {
    data class Status(
        val installed: FrpInstaller.InstalledFrp? = null,
        val enabled: Boolean = false,
        val configValid: Boolean = true,
        val validationErrors: List<String> = emptyList(),
        val certStatus: FrpCertStore.CertStatus = FrpCertStore.CertStatus(),
        val dshUp: Boolean = false,
        val processAlive: Boolean = false,
        val connected: Boolean = false,
        val retryPending: Boolean = false,
        val pid: Int? = null,
        val dnsServer: String? = null,
        val lastError: String? = null,
        val logs: List<String> = emptyList(),
    )
    data class ApplyResult(val ok: Boolean, val message: String)

    private data class Running(val process: Process, val hash: String, val pid: Int)
    private val lock = Any()
    @Volatile private var current: Running? = null
    @Volatile private var connected = false
    @Volatile private var lastDshUp = false
    private var failures = 0
    private var retryAt = 0L
    private var lastError: String? = null
    private var lastDnsServer: String? = null
    private var orphanChecked = false
    private val logs = ArrayDeque<String>()

    private fun pidFile(ctx: Context) = File(FrpPrefs.rootDir(ctx), "frpc.pid")

    internal fun redactToken(line: String, token: String): String = synchronized(lock) {
        if (token.isNotEmpty()) {
            if (token.length >= 4) line.replace(token, "***") else if (line.contains(token)) "[已隐藏包含凭据的日志行]" else line
        } else line
    }

    private fun appendLog(line: String, token: String) {
        synchronized(lock) {
            val safe = redactToken(line, token)
            if (logs.size >= 80) logs.removeFirst()
            logs.addLast(safe.take(300))
        }
    }

    /** 把 frpc 原始错误转为可操作原因；不把登录/协议失败误判为 DNS。 */
    internal fun describeErrorLine(line: String, token: String, dnsServer: String?): String {
        val safe = redactToken(line, token).trim().take(260)
        return when {
            line.contains("connect to server error") && (line.contains("lookup ") || line.contains("no such host") || line.contains("server misbehaving")) ->
                "无法解析 frps 域名（系统 DNS：" + (dnsServer ?: "未选择") + "）；请检查服务器地址、当前网络或系统 DNS 设置。"
            line.contains("login to server failed") -> "登录 frps 失败：" + safe
            else -> safe
        }
    }

    private fun stopLocked(ctx: Context) {
        val r = current
        current = null
        connected = false
        if (r != null) {
            runCatching { pidFile(ctx).delete() }
            runCatching { r.process.destroy() }
            if (runCatching { r.process.isAlive }.getOrDefault(false)) {
                runCatching { r.process.waitFor(1200L, java.util.concurrent.TimeUnit.MILLISECONDS) }
            }
            if (runCatching { r.process.isAlive }.getOrDefault(false)) runCatching { r.process.destroyForcibly() }
            runCatching { r.process.inputStream.close() }
        }
    }

    /** API30 没有 Process.pid()；以应用私有可执行/配置绝对路径扫描 /proc 精确识别本应用 frpc。 */
    private fun ownedPids(ctx: Context): List<Int> {
        val bin = FrpInstaller.target(ctx).absolutePath
        val cfg = FrpPrefs.configFile(ctx).absolutePath
        val result = ArrayList<Int>()
        val proc = File("/proc")
        val entries = runCatching { proc.listFiles() }.getOrNull() ?: return result
        for (entry in entries) {
            val pid = entry.name.toIntOrNull() ?: continue
            if (pid <= 0 || pid == android.os.Process.myPid()) continue
            val cmd = runCatching { File(entry, "cmdline").readBytes().toString(Charsets.UTF_8) }.getOrNull() ?: continue
            if (cmd.contains(bin) && cmd.contains(cfg)) result.add(pid)
        }
        return result
    }

    private fun cleanupOrphan(ctx: Context) {
        if (current != null) return
        val pids = ownedPids(ctx)
        for (pid in pids) runCatching { android.os.Process.sendSignal(pid, 9) }
        runCatching { pidFile(ctx).delete() }
    }

    private fun writeConfigIfNeeded(ctx: Context, settings: FrpConfig.Settings, proxyBase: String, dnsServer: String?): String {
        val text = FrpConfig.buildToml(settings, proxyBase, FrpCertStore.certFile(ctx).absolutePath, FrpCertStore.keyFile(ctx).absolutePath, dnsServer)
        val md = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        val hash = md.joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
        val file = FrpPrefs.configFile(ctx)
        val parent = file.parentFile ?: throw java.io.IOException("frpc 配置目录无效")
        if (!parent.exists()) parent.mkdirs()
        if (!file.isFile || runCatching { file.readText() }.getOrNull() != text) {
            val tmp = File(parent, file.name + ".tmp")
            FileOutputStream(tmp).use { out -> out.write(text.toByteArray(StandardCharsets.UTF_8)); out.flush(); out.fd.sync() }
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            tmp.setWritable(false, false); tmp.setWritable(true, true); tmp.setExecutable(false, false)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) { tmp.delete(); throw java.io.IOException("无法写入 frpc 配置") }
            file.setReadable(false, false); file.setReadable(true, true)
            file.setWritable(false, false); file.setWritable(true, true); file.setExecutable(false, false)
        }
        return hash
    }

    private fun startLocked(ctx: Context, installed: FrpInstaller.InstalledFrp, settings: FrpConfig.Settings, hash: String, dnsServer: String?) {
        val cfg = FrpPrefs.configFile(ctx)
        val proxyBase = FrpConfig.proxyBase(ctx)
        writeConfigIfNeeded(ctx, settings, proxyBase, dnsServer)
        val pb = ProcessBuilder(installed.binary.absolutePath, "-c", cfg.absolutePath)
            .directory(ctx.filesDir)
            .redirectErrorStream(true)
        pb.environment().put("GODEBUG", "netdns=go")
        val proc = try { pb.start() } catch (t: Throwable) {
            throw java.io.IOException("无法启动 frpc：" + (t.message ?: t.javaClass.simpleName))
        }
        var pid = -1
        repeat(8) {
            if (pid < 0) {
                pid = ownedPids(ctx).firstOrNull() ?: -1
                if (pid < 0) runCatching { Thread.sleep(15) }
            }
        }
        if (pid > 0) runCatching { pidFile(ctx).writeText(pid.toString()) }
        val run = Running(proc, hash, pid)
        current = run
        connected = false
        lastError = null
        failures = 0
        val token = settings.token
        thread(name = "frp-frpc-log", isDaemon = true) {
            var exitCode: Int = -1
            try {
                proc.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (line in lines) {
                        appendLog(line, token)
                        if (line.contains("login to server success") || line.contains("start proxy success")) {
                            connected = true; lastError = null
                        } else if (line.contains("try to connect to server") || line.contains("login to server failed") || line.contains("connect to server error") || (line.contains("proxy name") && line.contains("already in use"))) {
                            connected = false
                            if (!line.contains("try to connect to server")) lastError = describeErrorLine(line, token, dnsServer)
                        }
                    }
                }
                exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
            } catch (_: Throwable) {
                exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
            } finally {
                synchronized(lock) {
                    if (current?.process === proc) {
                        current = null
                        connected = false
                        runCatching { pidFile(ctx).delete() }
                        failures = (failures + 1).coerceAtMost(6)
                        val delay = (1000L shl (failures - 1)).coerceAtMost(30_000L)
                        retryAt = SystemClock.elapsedRealtime() + delay
                        lastError = "frpc 已退出（code=" + exitCode + "），" + (delay / 1000) + " 秒后重试"
                    }
                }
            }
        }
    }

    fun ensure(ctx: Context) {
        val app = ctx.applicationContext
        val restartDsh = synchronized(lock) { ensureLocked(app) }
        if (restartDsh) {
            runCatching {
                DshFlow.restartWebForPublishing(app, { msg -> AppLog.i("FrpRuntime", msg) }) { ok ->
                    if (ok) runCatching { ensure(app) }
                }
            }
        }
    }

    private fun ensureLocked(ctx: Context): Boolean {
        val app = ctx.applicationContext
        val installed = FrpInstaller.inspectInstalled(app)
        val settings = FrpPrefs.load(app)
        val certStatus = FrpCertStore.status(app)
        val validation = FrpConfig.validate(settings, certStatus.pairPresent)
        val dshUp = runCatching { DshFlow.isPortListening(LanAccessPolicy.WEB_PORT) && DshFlow.httpResponds(LanAccessPolicy.WEB_PORT) }.getOrDefault(false)
        lastDshUp = dshUp
        if (!orphanChecked) { orphanChecked = true; cleanupOrphan(app) }
        if (!settings.enabled) {
            if (current != null) stopLocked(app)
            retryAt = 0L; lastError = null; lastDnsServer = null
            return false
        }
        if (!validation.ok || installed == null) {
            if (current != null) stopLocked(app)
            retryAt = 0L; lastDnsServer = null
            return false
        }
        if (!dshUp) {
            if (current != null) stopLocked(app)
            retryAt = 0L
            return false
        }
        // 运行中的 DSH 若未加载当前合并参数，释放本锁后由调用方串行重启，不在错误 Host 下提前启动 frpc。
        if (!DshPublishing.scriptMatches(app)) {
            if (current != null) stopLocked(app)
            return true
        }
        val proxyBase = FrpConfig.proxyBase(app)
        // 域名解析必须使用当前 Android 网络下发的 DNS；DNS 变化要进入配置哈希以触发 frpc 重启。
        val dnsPlan = FrpDns.plan(app, settings)
        val dnsServer: String? = when (dnsPlan) {
            is FrpDns.Plan.NotNeeded -> null
            is FrpDns.Plan.Selected -> dnsPlan.server
            is FrpDns.Plan.Unavailable -> {
                if (current != null) stopLocked(app)
                lastDnsServer = null; retryAt = 0L; lastError = dnsPlan.message
                return false
            }
        }
        lastDnsServer = dnsServer
        val hash = try {
            val text = FrpConfig.buildToml(settings, proxyBase, FrpCertStore.certFile(app).absolutePath, FrpCertStore.keyFile(app).absolutePath, dnsServer)
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8)).joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
        } catch (t: Throwable) { lastError = "生成 frpc 配置失败：" + (t.message ?: t.javaClass.simpleName); return false }
        val existing = current
        if (existing != null) {
            if (existing.hash == hash && existing.process.isAlive) return false
            stopLocked(app)
        }
        val now = SystemClock.elapsedRealtime()
        if (now < retryAt) return false
        try {
            logs.clear()
            startLocked(app, installed, settings, hash, dnsServer)
        } catch (t: Throwable) {
            current = null; connected = false
            failures = (failures + 1).coerceAtMost(6)
            val delay = (1000L shl (failures - 1)).coerceAtMost(30_000L)
            retryAt = SystemClock.elapsedRealtime() + delay
            lastError = t.message ?: t.javaClass.simpleName
            appendLog(lastError ?: "frpc 启动失败", settings.token)
        }
        return false
    }

    /** 保存并应用；配置不合法/未安装时拒绝启用。DSH 参数变化时复用串行发布重启。 */
    fun apply(ctx: Context, next: FrpConfig.Settings, log: (String) -> Unit = {}): ApplyResult {
        val app = ctx.applicationContext
        val installed = FrpInstaller.inspectInstalled(app)
        val certs = FrpCertStore.status(app)
        if (next.enabled) {
            val v = FrpConfig.validate(next, certs.pairPresent)
            if (!v.ok) return ApplyResult(false, v.errors.joinToString("；"))
            if (installed == null) return ApplyResult(false, "请先在线下载并校验 frpc v" + FrpConfig.VERSION)
            if (next.token.isEmpty()) return ApplyResult(false, "Token 不能为空")
        }
        synchronized(lock) {
            FrpPrefs.save(app, next)
            stopLocked(app)
            failures = 0; retryAt = 0L; lastError = null; lastDnsServer = null
            if (!next.enabled) connected = false else logs.clear()
        }
        val dshRunning = runCatching { DshFlow.isPortListening(LanAccessPolicy.WEB_PORT) }.getOrDefault(false)
        val desired = DshPublishing.args(app)
        if (dshRunning && !DshPublishing.scriptMatches(app, desired)) {
            log("[frp] 重启 DSH 以应用远程访问 Host/入口参数")
            val launched = DshFlow.restartWebForPublishing(app, log) { ok -> if (ok) runCatching { ensure(app) } }
            return if (launched) ApplyResult(true, if (next.enabled) "设置已保存；正在重启 DSH 以应用公网入口参数…" else "FRP 已关闭；正在重启 DSH 撤下公网入口参数…")
            else ApplyResult(false, "设置已保存，但 DSH 重启未启动（可能另一启动流程正忙）；稍后会自动重试")
        }
        if (next.enabled && dshRunning) ensure(app) else if (!next.enabled) lastDshUp = dshRunning
        return ApplyResult(true, if (next.enabled) "设置已保存；frpc 正在/等待连接服务器…" else "FRP 已关闭；远端隧道立即断开")
    }

    fun clearAll(ctx: Context, log: (String) -> Unit = {}): ApplyResult {
        val app = ctx.applicationContext
        synchronized(lock) { stopLocked(app); failures = 0; retryAt = 0L; lastError = null; lastDnsServer = null; logs.clear() }
        FrpPrefs.clearSettings(app)
        val dshRunning = runCatching { DshFlow.isPortListening(LanAccessPolicy.WEB_PORT) }.getOrDefault(false)
        if (dshRunning && !DshPublishing.scriptMatches(app)) {
            val launched = DshFlow.restartWebForPublishing(app, log) { ok -> if (ok) runCatching { ensure(app) } }
            return ApplyResult(launched, if (launched) "FRP 配置、token 与证书已清除；正在重启 DSH 撤下公网入口参数" else "配置已清除，但 DSH 重启未启动；稍后重试")
        }
        return ApplyResult(true, "FRP 配置、token、证书与日志已清除")
    }

    fun status(ctx: Context): Status {
        val s = FrpPrefs.load(ctx)
        val installed = FrpInstaller.inspectInstalled(ctx)
        val certs = FrpCertStore.status(ctx)
        val v = FrpConfig.validate(s, certs.pairPresent)
        val r = current
        val alive = r != null && runCatching { r.process.isAlive }.getOrDefault(false)
        val now = SystemClock.elapsedRealtime()
        return Status(
            installed = installed, enabled = s.enabled, configValid = v.ok, validationErrors = v.errors, certStatus = certs,
            dshUp = lastDshUp, processAlive = alive, connected = alive && connected,
            retryPending = s.enabled && v.ok && installed != null && lastDshUp && !alive && now < retryAt,
            pid = if (alive) r?.pid else null, dnsServer = synchronized(lock) { lastDnsServer }, lastError = lastError, logs = synchronized(lock) { logs.toList() },
        )
    }

    internal fun resetForTest() {
        synchronized(lock) { current = null; connected = false; lastDshUp = false; failures = 0; retryAt = 0L; lastError = null; lastDnsServer = null; orphanChecked = false; logs.clear() }
    }
}
