package com.dsh.launcher.core

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 可选的 Magpie → DSH 接入。只调用 Magpie 官方 CLI 并托管它的回环服务：
 * DSH 的路由、模型目录和本地网关凭据由 Magpie 自己写入/恢复，启动器不代写。
 */
object MagpieDshIntegration {
    private const val PREFS = "magpie_dsh_integration"
    private const val KEY_ENABLED = "enabled"
    private const val CLI_PROBE_TIMEOUT_MS = 8_000L
    private const val CLI_DISCONNECT_TIMEOUT_MS = 20_000L

    private data class CliResult(val exit: Int, val output: String, val timedOut: Boolean)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 默认关闭，且这里是唯一持久化状态；网页 key、网关 key 和模型选择都不进启动器设置。 */
    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ENABLED, false)

    /** 只读能力探测：官方帮助必须列出 DSH，并且状态入口确实发现本机 DSH profile。 */
    fun probe(ctx: Context): Result<String> {
        val app = ctx.applicationContext
        val home = TermuxRuntime.home(app).apply { mkdirs() }
        if (MagpieInstaller.installedBinary(app) == null) return Result.failure(IllegalStateException("请先安装官方 Magpie CLI"))
        val cliDir = File(app.filesDir, "dsh-prefix/node_modules/.bin")
        if (!File(cliDir, "dsh").isFile) return Result.failure(IllegalStateException("尚未安装 DSH CLI，无法接入"))
        val help = runCli(app, home, listOf("dsh", "--help"), CLI_PROBE_TIMEOUT_MS)
        if (help.timedOut || !MagpieDshContract.recognizesDshHelp(help.exit, help.output)) {
            return Result.failure(IllegalStateException("当前 Magpie 不包含可用的 DSH 接入；请先更新 Magpie"))
        }
        val status = runCli(app, home, listOf("dsh"), CLI_PROBE_TIMEOUT_MS)
        val dshHome = File(app.filesDir, ".dsh").absolutePath
        if (status.timedOut || !MagpieDshContract.recognizesDsh(status.exit, status.output, dshHome, cliDir.absolutePath)) {
            return Result.failure(IllegalStateException("Magpie 未识别到这台设备的 DSH profile；请确认 DSH 已安装后重试"))
        }
        return Result.success("Magpie 已识别 DeepSeek Harness")
    }

    /** 开启只保存用户意图；连接网关与选模型由 DSH 启动或配置网页触发。 */
    @Synchronized
    fun enable(ctx: Context): Result<String> {
        val app = ctx.applicationContext
        val probe = probe(app)
        if (probe.isFailure) return Result.failure(probe.exceptionOrNull() ?: IllegalStateException("能力探测失败"))
        prefs(app).edit().putBoolean(KEY_ENABLED, true).apply()
        return Result.success("Magpie 接入已开启。")
    }

    /** DSH 各启动路径调用。失败只返回原因，不阻止 DSH 自带模型启动，也不改路由。 */
    fun startForDsh(ctx: Context, log: (String) -> Unit = {}): Result<String> {
        if (!isEnabled(ctx)) return Result.success("Magpie 接入未开启")
        val status = MagpieWebLauncher.ensureGateway(ctx, keepForDsh = true)
        return if (status.running) {
            log("OK Magpie：${status.detail}（127.0.0.1:${status.port}）")
            Result.success(status.detail)
        } else {
            val msg = "Magpie 网关不可用：${status.detail}"
            log("WARN $msg。DSH 仍可启动，自带直连模型不受影响；使用 Magpie 的模型会失败。")
            Result.failure(IllegalStateException(msg))
        }
    }

    /**
     * 关闭前先让官方适配器断开并确认成功，然后才取消开启并停自有网关。
     * 确认失败时保持开启，避免留下指向已停网关的 DSH 路由；外部 Magpie 不会被停止。
     */
    @Synchronized
    fun disable(ctx: Context): Result<String> {
        val app = ctx.applicationContext
        if (!isEnabled(app)) {
            MagpieWebLauncher.stopOwnedGateway()
            return Result.success("Magpie 接入已关闭")
        }
        val gateway = MagpieWebLauncher.ensureGateway(app, keepForDsh = false)
        if (!gateway.running) {
            return Result.failure(IllegalStateException("无法连接 Magpie 网关来确认断开 DSH，接入保持开启：${gateway.detail}"))
        }
        val result = runCli(app, TermuxRuntime.home(app).apply { mkdirs() }, listOf("dsh", "disconnect"), CLI_DISCONNECT_TIMEOUT_MS)
        if (result.timedOut) {
            return Result.failure(IllegalStateException("Magpie 断开 DSH 超时；接入保持开启，请重试"))
        }
        if (result.exit != 0) {
            val detail = summary(result.output)
            return Result.failure(IllegalStateException("Magpie 未确认断开 DSH（exit=${result.exit}）${if (detail.isBlank()) "" else "：$detail"}；接入保持开启"))
        }
        prefs(app).edit().putBoolean(KEY_ENABLED, false).apply()
        MagpieWebLauncher.stopOwnedGateway()
        return Result.success("已关闭接入并断开 DSH。原有直连 provider 不受影响；已在 Magpie 路由上的旧会话仍可能保留原模型，请新开会话。")
    }

    private fun runCli(ctx: Context, home: File, args: List<String>, timeoutMs: Long): CliResult {
        val bin = MagpieInstaller.installedBinary(ctx)
            ?: return CliResult(-1, "Magpie 未安装", false)
        val process = try {
            val pb = ProcessBuilder(listOf(bin.absolutePath) + args).directory(home).redirectErrorStream(true)
            val env = pb.environment()
            env.clear()
            env.putAll(TermuxEnv.magpieDshEnv(ctx))
            env["NO_COLOR"] = "1"
            pb.start()
        } catch (t: Throwable) {
            return CliResult(-1, "无法执行 Magpie CLI（${t.javaClass.simpleName}）", false)
        }
        val output = StringBuilder()
        val drain = Thread({
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(1024)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        if (output.length < 32_768) output.append(buf, 0, minOf(n, 32_768 - output.length))
                    }
                }
            } catch (_: Throwable) {}
        }, "magpie-dsh-cli").apply { isDaemon = true; start() }
        val finished = try { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { false }
        if (!finished) {
            process.destroyForcibly()
            runCatching { process.waitFor(500L, TimeUnit.MILLISECONDS) }
            runCatching { drain.join(300L) }
            return CliResult(-1, "", true)
        }
        runCatching { drain.join(500L) }
        val exit = runCatching { process.exitValue() }.getOrDefault(-1)
        val text = synchronized(output) { output.toString() }
        return CliResult(exit, text, false)
    }

    /** 界面只显示脱敏后的最后一条非空输出，不打印 CLI 全量环境或配置。 */
    private fun summary(raw: String): String {
        val line = MagpieDshContract.stripAnsi(raw).lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: return ""
        return MagpieWebLauncher.sanitizeOutputLine(line).take(160)
    }
}
