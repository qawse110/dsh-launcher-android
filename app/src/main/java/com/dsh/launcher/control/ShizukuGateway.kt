package com.dsh.launcher.control

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * 唯一 Shizuku/SUI 集成层。rikka.shizuku:provider 的 AndroidManifest 入口由启动器声明，
 * provider onCreate 接收 binder 并自动初始化 SUI；这里不缓存“已授权”为 UI Ready。
 */
object ShizukuGateway {
    data class Snapshot(val binderAlive: Boolean, val preV11: Boolean, val cachedGranted: Boolean)
    data class ProbeResult(val ok: Boolean, val uid: Int?, val detail: String?, val stale: Boolean = false)

    private val probeLock = Any()
    @Volatile var verified: Boolean? = null
        private set
    @Volatile var probeError: String? = null
        private set
    @Volatile var lastProbeAt: Long = 0L
        private set
    @Volatile private var verifiedBinder: IBinder? = null
    @Volatile private var lastBinder: IBinder? = null
    @Volatile private var generation: Long = 0L

    fun currentGeneration(): Long = generation

    fun snapshot(): Snapshot {
        var alive = false; var pre = false; var granted = false
        runCatching {
            alive = Shizuku.pingBinder()
            if (alive) {
                pre = Shizuku.isPreV11()
                if (!pre) granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        }
        return Snapshot(alive, pre, granted)
    }

    @Synchronized fun clearVerification() { generation++; verified = null; probeError = null; verifiedBinder = null; lastBinder = null; lastProbeAt = 0L }

    /** 兼容旧代码/单测的授权请求封装；真正请求的是系统 Shizuku/SUI 权限。 */
    fun requestPermission(requestCode: Int): Result<Unit> = runCatching { Shizuku.requestPermission(requestCode) }

    /** 现有私有 API 新进程：保持原调用参数，异常由调用方/探测转成明确错误。 */
    @Suppress("PrivateApi", "DiscouragedPrivateApi")
    @Throws(Throwable::class)
    fun startProcess(command: String): Process {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        return m.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
    }

    /**
     * ShizukuRemoteProcess 没有覆写 Java Process.waitFor(timeout,unit)：父类默认实现会在极短时间内抛错/返回 false，
     * 并非真正等待超时。必须显式调用它自己的 waitForTimeout；普通 root Process 继续用标准 waitFor。
     */
    fun awaitProcess(p: Process, timeoutMs: Long): Boolean {
        return try {
            if (p is ShizukuRemoteProcess) p.waitForTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            else p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) { false }
    }

    private fun runRaw(command: String, timeoutMs: Long): ExecResult {
        val p = try { startProcess(command) } catch (t: Throwable) {
            return ExecResult(-1, ByteArray(0), "无法启动 shizuku：" + (t.cause?.message ?: t.message ?: t.javaClass.simpleName))
        }
        val out = ByteArrayOutputStream(); val err = ByteArrayOutputStream()
        val t1 = Thread { runCatching { p.inputStream.use { it.copyTo(out) } } }
        val t2 = Thread { runCatching { p.errorStream.use { it.copyTo(err) } } }
        t1.start(); t2.start()
        val finished = awaitProcess(p, timeoutMs)
        if (!finished) { runCatching { p.destroyForcibly() }; return ExecResult(-124, out.toByteArray(), "执行超时，已终止。\n" + err.toString(Charsets.UTF_8.name())) }
        t1.join(800); t2.join(800)
        return ExecResult(runCatching { p.exitValue() }.getOrDefault(-1), out.toByteArray(), err.toString(Charsets.UTF_8.name()).take(4_000))
    }

    private fun cleanError(text: String, exit: Int): String {
        val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "exit=$exit"
        return line.filter { it.code in 0x20..0x7e || it.code in 0x4e00..0x9fff }.take(180)
    }

    /** 用只读 id -u 验证真实 shell uid 能力；成功仅接受 uid 2000（shell）或 0（管理器提供 root）。 */
    fun probe(): ProbeResult = synchronized(probeLock) {
        val startGeneration = generation
        val s = snapshot()
        if (!s.binderAlive) return record(false, null, "未检测到 Shizuku/SUI binder").also { clearBinder() }
        if (s.preV11) return record(false, null, "Shizuku v11 以前不支持")
        // SUI/Shizuku 冷启动 app_process 可能明显超过数秒；实测 SUI 约4秒内未完成，过短会反复强杀导致永远无法验证。
        val r = runRaw("id -u", 45_000)
        if (startGeneration != generation) return ProbeResult(false, null, "验证状态已刷新，忽略过期探测结果", stale = true)
        val text = r.text.trim()
        val uid = text.toIntOrNull()
        val ok = r.exit == 0 && (uid == 2000 || uid == 0)
        val detail = if (ok) null else cleanError(r.stderr.ifBlank { r.text }.ifBlank { "exit=undefined" }, r.exit)
        record(ok, if (ok) uid else null, detail)
    }

    private fun clearBinder() { verifiedBinder = null }

    private fun record(ok: Boolean, uid: Int?, detail: String?): ProbeResult {
        val current = runCatching { Shizuku.getBinder() }.getOrNull()
        verified = ok; probeError = if (ok) null else detail
        verifiedBinder = if (ok) current else null
        lastBinder = current
        lastProbeAt = SystemClock.elapsedRealtime()
        return ProbeResult(ok, uid, if (ok) null else detail)
    }

    private fun binderMatches(): Boolean = runCatching { verifiedBinder != null && verifiedBinder == Shizuku.getBinder() }.getOrDefault(false)

    fun isVerified(): Boolean = verified == true && snapshot().let { it.binderAlive && !it.preV11 && it.cachedGranted } && binderMatches()

    private fun fresh(maxAgeMs: Long): Boolean = isVerified() && SystemClock.elapsedRealtime() - lastProbeAt <= maxAgeMs

    /**
     * 供 Activity onResume/ticker/回调使用的轻量决策：需要时由调用方在后台线程调用 probe()，不阻塞主线程。
     * 返回 true 表示应重新探测：已启用且缓存授权仍为真，但未验证、验证失败重试窗口已过或 binder 已变化。
     */
    fun needsProbe(appAllowed: Boolean, retryIntervalMs: Long = 10_000L): Boolean {
        val s = snapshot()
        val current = runCatching { Shizuku.getBinder() }.getOrNull()
        return shouldProbe(appAllowed, s.binderAlive, s.preV11, s.cachedGranted, verified, lastBinder != null && current != lastBinder, lastProbeAt, SystemClock.elapsedRealtime(), retryIntervalMs)
    }

    /** 纯限频策略：成功后 ticker 永不重复执行；仅未验证/binder 重绑/失败重试窗口过期时探测。 */
    fun shouldProbe(appAllowed: Boolean, binderAlive: Boolean, preV11: Boolean, cachedGranted: Boolean, verified: Boolean?, binderChanged: Boolean, lastProbeAt: Long, now: Long, retryIntervalMs: Long = 10_000L): Boolean {
        if (!appAllowed || !binderAlive || preV11 || !cachedGranted) return false
        if (verified == null) return true
        if (binderChanged) return true
        if (verified == true) return false
        return now - lastProbeAt >= retryIntervalMs
    }

    /** AI 调用特权后端前同步确认；最多执行一次只读探测，拒绝/撤销时不会返回伪 ready。 */
    fun ready(ctx: Context, allowBlockingProbe: Boolean = true): Boolean {
        if (!ControlPrefs.allowShizuku(ctx) || ControlPrefs.shizukuRevoked(ctx)) return false
        if (fresh(60_000L)) return true
        val s = snapshot()
        if (!s.binderAlive || s.preV11 || !s.cachedGranted) return false
        if (!allowBlockingProbe) return false
        probe()
        return isVerified()
    }
}
