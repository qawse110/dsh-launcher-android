package com.dsh.launcher.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import java.util.ArrayDeque
import kotlin.concurrent.thread
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.ui.miuix.components.MiuixConsoleScreen
import com.dsh.launcher.ui.miuix.components.setMiuixContent

/**
 * 内置命令控制台（基于 Java ProcessBuilder，不依赖受限的 PTY 原生库）。
 *
 * 说明：libtermux.so 的 createSubprocess 在第三方 app 中受 Android seccomp
 * 限制，无法可靠 fork/exec shell，导致 PTY 终端黑屏。这里改用 ProcessBuilder，
 * 稳定启动内置 Termux bash 或内置 Node，并实时回显 stdout/stderr。
 */
class ConsoleActivity : AppCompatActivity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val cmdHistory = ArrayList<String>()
    private var histCursor = -1
    private val servicePoll = object : Runnable {
        override fun run() {
            refreshServicePill()
            mainHandler.postDelayed(this, 3_000)
        }
    }
    private val sb = StringBuilder()
    private val outputLines = ArrayDeque<ConsoleLineUi>()
    private var outputLineChars = 0
    private var nextOutputLineId = 0L
    private var consoleUi by mutableStateOf(ConsoleUiState())
    private var consoleInput by mutableStateOf("")

    companion object {
        /** 控制台自身 prefs：一次性安装 tag（dsh_install_tag=next）等。 */
        private const val CONSOLE_PREFS = "dsh_console"
        private const val KEY_HISTORY = "cmd_history"
        private const val KEY_DRAFT = "draft_command"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.init(this)
        loadHistory()
        setMiuixContent {
            MiuixConsoleScreen(
                state = consoleUi,
                input = consoleInput,
                onInputChange = { consoleInput = it },
                onBack = { finish() },
                onQuickStart = { runDshFlow(startOnly = true) },
                onRestart = { confirmRestartDsh() },
                onStop = { confirmStopDsh() },
                onCheckService = { checkServiceStatus() },
                onToggleAdvanced = { consoleUi = consoleUi.copy(advanced = !consoleUi.advanced) },
                onCopy = { copyOutput() },
                onClear = { clearOutput() },
                onRun = { execInput() },
                onPrevHistory = { historyPrev() },
                onNextHistory = { historyNext() },
                onNodeVersion = { runNodeCmd() },
                onTerminal = { openTerminalFromConsole() },
                onPlugins = { startActivity(Intent(this@ConsoleActivity, PluginManagerActivity::class.java)) },
                onCheckUpdate = { startUpdateCheck(true) },
                onCheckUpdateNext = { startUpdateCheckNext(true) },
                onClearHistory = { confirmClearHistory() },
                onExit = { finish() },
                onDismissConfirm = { consoleUi = consoleUi.copy(confirm = null) },
                onAcceptConfirm = { acceptConsoleConfirm() },
            )
        }
        restoreDraft()
        appendLine("== 内置命令控制台（基于 ProcessBuilder）==")
        handleIntentExtras()
        mainHandler.post(servicePoll)
    }

    /** 处理 intent extras（onCreate 与 onNewIntent 共用，支持复用 Activity 时执行新命令）。 */
    private fun handleIntentExtras() {
        val runNode = intent?.getBooleanExtra("node", false) ?: false
        val runDsh = intent?.getBooleanExtra("dsh", false) ?: false
        val runDshInstall = intent?.getBooleanExtra("dsh_install", false) ?: false
        val runDshStart = intent?.getBooleanExtra("dsh_start", false) ?: false
        val cmd = intent?.getStringExtra("cmd")
        when {
            runDshInstall -> { appendLine(">> 触发 dsh 安装/更新（不启动 web）…"); AppLog.i("Console", "auto dsh install"); runDshFlow(installOnly = true) }
            runDshStart -> { appendLine(">> 触发 dsh 启动（不安装）…"); AppLog.i("Console", "auto dsh start"); runDshFlow(startOnly = true) }
            runDsh -> { appendLine(">> 触发 dsh 安装+启动…"); AppLog.i("Console", "auto dsh run"); runDshFlow() }
            runNode -> { appendLine(">> 触发内置 Node 解压+运行…"); AppLog.i("Console", "auto node run"); runNodeCmd() }
            !cmd.isNullOrBlank() -> {
                appendLine(">> " + cmd)
                AppLog.i("Console", "auto cmd: $cmd")
                runCommand(cmd)
            }
            else -> {
                appendLine("输入命令后回车执行，例如：")
                appendLine("  node --version")
                appendLine("  ls -la")
                appendLine("  echo hello")
            }
        }
    }

    /** 复用 Activity 时（同一进程再次 am start）接收新 intent 并执行。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras()
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(servicePoll)
    }

    private fun copyOutput() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("DSH 控制台输出", sb.toString()))
        com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("已复制控制台输出")
    }

    private fun clearOutput() {
        sb.setLength(0)
        outputLines.clear()
        outputLineChars = 0
        consoleUi = consoleUi.copy(lines = emptyList())
        com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("已清屏（日志文件未删除）")
    }

    private fun checkServiceStatus() {
        thread {
            val up = runCatching { DshFlow.isWebUp(this) }.getOrDefault(false)
            runOnUiThread {
                appendLine("dsh web：" + if (up) "运行中（http://127.0.0.1:3080）" else "未运行")
                setState(if (up) "运行中" else "已停止")
            }
        }
    }

    private fun confirmRestartDsh() {
        consoleUi = consoleUi.copy(confirm = ConsoleConfirmUi(
            ConsoleConfirmKind.RESTART, "重启本地服务？", "正在运行的任务会被中断，服务重启后需要重新进入工作台。", "重启",
        ))
    }

    private fun confirmStopDsh() {
        consoleUi = consoleUi.copy(confirm = ConsoleConfirmUi(
            ConsoleConfirmKind.STOP, "停止本地服务？", "正在运行的任务会被中断。本地文件和会话记录仍会保留。", "停止服务",
        ))
    }

    private fun acceptConsoleConfirm() {
        val request = consoleUi.confirm ?: return
        consoleUi = consoleUi.copy(confirm = null)
        when (request.kind) {
            ConsoleConfirmKind.RESTART -> {
                appendLine(">> 重启 dsh 服务…")
                thread {
                    DshFlow.killAllNode(this@ConsoleActivity) { l -> runOnUiThread { appendLine(l) } }
                    Thread.sleep(1200)
                    runOnUiThread { runDshFlow(startOnly = true) }
                }
            }
            ConsoleConfirmKind.STOP -> {
                appendLine(">> 停止 dsh 相关进程…")
                thread {
                    DshFlow.killAllNode(this@ConsoleActivity) { l -> runOnUiThread { appendLine(l) } }
                    BuildKeepAliveService.markStopped(this@ConsoleActivity)
                    runOnUiThread { appendLine("✓ 已停止。可用「启动服务」重新拉起") }
                }
            }
            ConsoleConfirmKind.CLEAR_HISTORY -> {
                cmdHistory.clear()
                histCursor = -1
                consolePrefs().edit().remove(KEY_HISTORY).apply()
                com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("已清空命令历史")
            }
        }
    }

    private fun openTerminalFromConsole() {
        thread {
            if (!TermuxRuntime.isReady(this@ConsoleActivity)) {
                appendLine(">> 准备内置 Termux 环境（首次约 10~60 秒）…")
                try {
                    TermuxRuntime.ensureExtracted(this@ConsoleActivity) { msg -> appendLine(msg) }
                    TermuxRuntime.ensureHarnessTools(this@ConsoleActivity) { msg -> appendLine(msg) }
                    appendLine(">> 打开终端…")
                } catch (t: Throwable) {
                    appendLine("✗ Termux 准备失败：" + t.message + "，将回退系统 sh")
                    android.util.Log.e("Console", "termux ensure failed", t)
                }
            } else {
                TermuxRuntime.ensureHarnessTools(this@ConsoleActivity) { msg -> appendLine(msg) }
            }
            runOnUiThread { startActivity(Intent(this@ConsoleActivity, TerminalActivity::class.java)) }
        }
    }

    private fun refreshServicePill() {
        thread {
            val up = runCatching { DshFlow.isWebUp(this) }.getOrDefault(false)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                consoleUi = consoleUi.copy(serviceUp = up)
            }
        }
    }

    private fun consolePrefs() = getSharedPreferences(CONSOLE_PREFS, MODE_PRIVATE)

    /** 只在本机恢复最近命令；损坏的 JSON 不影响控制台启动。 */
    private fun loadHistory() {
        cmdHistory.clear()
        histCursor = -1
        val raw = consolePrefs().getString(KEY_HISTORY, null) ?: return
        val stored = runCatching {
            val arr = org.json.JSONArray(raw)
            buildList { for (i in 0 until arr.length()) { arr.optString(i, "").takeIf { it.isNotEmpty() }?.let(::add) } }
        }.getOrDefault(emptyList())
        cmdHistory.addAll(ConsoleHistoryModel.sanitize(stored))
    }

    private fun persistHistory() {
        val arr = org.json.JSONArray()
        for (item in cmdHistory) arr.put(item)
        consolePrefs().edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    private fun restoreDraft() {
        val draft = consolePrefs().getString(KEY_DRAFT, "") ?: ""
        if (draft.isNotEmpty()) consoleInput = draft
    }

    override fun onPause() {
        consolePrefs().edit().putString(KEY_DRAFT, consoleInput).apply()
        super.onPause()
    }

    private fun confirmClearHistory() {
        if (cmdHistory.isEmpty()) {
            com.dsh.launcher.ui.miuix.components.MiuixFeedback.show("还没有可清空的命令历史")
            return
        }
        consoleUi = consoleUi.copy(confirm = ConsoleConfirmUi(
            ConsoleConfirmKind.CLEAR_HISTORY, "清空命令历史？", "将删除保存在本机的全部已执行命令记录，不影响当前输出、设置或草稿。", "清空",
        ))
    }

    private fun historyPrev() {
        if (cmdHistory.isEmpty()) return
        histCursor = if (histCursor == -1) cmdHistory.lastIndex else (histCursor - 1).coerceAtLeast(0)
        consoleInput = cmdHistory[histCursor]
    }

    private fun historyNext() {
        if (histCursor == -1) return
        histCursor++
        if (histCursor >= cmdHistory.size) {
            histCursor = -1
            consoleInput = ""
            return
        }
        consoleInput = cmdHistory[histCursor]
    }

    private fun execInput() {
        val cmd = consoleInput.trim()
        if (cmd.isNotEmpty()) {
            appendLine("$ $cmd")
            val previous = cmdHistory.toList()
            val updated = ConsoleHistoryModel.append(previous, cmd)
            if (updated != previous) {
                cmdHistory.clear()
                cmdHistory.addAll(updated)
                persistHistory()
            }
            histCursor = -1
            consoleInput = ""
            runCommand(cmd)
        }
    }

    /** 用内置 Node 运行时执行命令。 */
    private fun runNodeCmd() {
        appendLine(">> 正在准备内置 Node 运行时…")
        setState("正在解压/准备 Node…")
        thread {
            try {
                val nodeDir = NodeRuntime.ensureExtracted(this)
                val cmd = "${NodeRuntime.nodeEnvPrefix(this)} $nodeDir/bin/node --version"
                appendLine("$ " + cmd.replace(";", " && "))
                runCommand(cmd)
            } catch (t: Throwable) {
                appendLine("✗ Node 准备失败：${t.message}")
                setState("出错")
            }
        }
    }






    /**
     * dsh 安装/启动流程：具体步骤统一在 [DshFlow] 引擎中（主界面自动启动与
     * 控制台手动触发共用同一份逻辑）。通过 intent extras 触发：
     *   `--ez dsh true`          安装+启动（兼容旧入口：通知/插件管理/am 快捷方式）
     *   `--ez dsh_install true`  仅安装/更新（npm + 插件装配，不启动 web）
     *   `--ez dsh_start true`    仅启动（跳安装，要求已安装）
     */
    private fun runDshFlow(installOnly: Boolean = false, startOnly: Boolean = false, forceFullInstall: Boolean = false) {
        val mode = when {
            installOnly -> DshFlow.Mode.INSTALL_ONLY
            startOnly -> DshFlow.Mode.START_ONLY
            else -> DshFlow.Mode.INSTALL_AND_START
        }
        DshFlow.launch(
            this, mode,
            onLog = { line -> appendLine(line) },
            onState = { s -> setState(s) },
            forceFullInstall = forceFullInstall
        )
    }

    /** 同步执行命令（阻塞直到结束），返回退出码；输出实时回显（引擎见 [DshFlow.exec]，唯一环境为内置 Termux）。 */
    private fun runCommandAndWait(raw: String, extraEnv: Map<String, String> = emptyMap()): Int {
        setState("运行中…")
        val exit = DshFlow.exec(this, raw, extraEnv) { line -> appendLine(line) }
        AppLog.i("Console", "exit code: $exit")
        setState("完成（退出码 $exit）")
        appendLine("[退出码: $exit]")
        appendLine("")
        return exit
    }

    /** 通过 ProcessBuilder 执行命令，实时回显输出。 */
    private fun runCommand(raw: String) {
        setState("运行中…")
        AppLog.i("Console", "cmd: $raw")
        thread {
            // 用户命令默认走内置 Termux bash；首次自动解压 bootstrap
            if (!TermuxRuntime.isReady(this)) {
                appendLine(">> 首次使用内置 Termux：正在解压官方 bootstrap（约 30MB，10~60 秒）…")
                try {
                    TermuxRuntime.ensureExtracted(this) { msg -> appendLine(msg) }
                    appendLine(">> Termux 环境已就绪（bash + coreutils + apt 等）")
                } catch (t: Throwable) {
                    appendLine("✗ Termux 环境准备失败：${t.message}")
                    android.util.Log.e("Console", "termux ensure failed", t)
                    setState("出错")
                    return@thread
                }
            }
            TermuxRuntime.ensureHarnessTools(this) { msg -> appendLine(msg) }
            runCommandAndWait(raw)
        }
    }

    /**
     * 主动检查 dsh 更新（「更新」按钮，force=true 忽略 6h 间隔）。
     * 发现新版本时杀掉 node 进程并重启 flow，由 install-dsh.mjs 执行 npm 官方更新。
     */
    private fun startUpdateCheck(force: Boolean, onLog: ((String) -> Unit)? = null) {
        val log: (String) -> Unit = onLog ?: { appendLine(it) }
        thread {
            val version = DshUpdater.checkRemote(this, force, log)
            if (version != null) {
                log("发现 dsh v$version，重启流程执行 npm 官方更新…")
                Thread.sleep(3_000)
                DshFlow.killAllNode(this@ConsoleActivity) { appendLine(it) }
                runOnUiThread { runDshFlow(forceFullInstall = true) }
            }
        }
    }

    /**
     * 更新到 next 预发布线（「更新 next」按钮）：检查 dist-tag=next，
     * 有更新则置一次性安装 tag=next 并重启安装流程（install-dsh.mjs 按 DSH_TAG 安装）。
     * 安装完成后 tag 自动复位为 latest。
     */
    private fun startUpdateCheckNext(force: Boolean, onLog: ((String) -> Unit)? = null) {
        val log: (String) -> Unit = onLog ?: { appendLine(it) }
        thread {
            val version = DshUpdater.checkRemoteNext(this, force, log)
            if (version != null) {
                log("发现 dsh 预发布 v$version（next），重启流程安装…")
                getSharedPreferences(CONSOLE_PREFS, Context.MODE_PRIVATE)
                    .edit().putString("dsh_install_tag", "next").apply()
                Thread.sleep(3_000)
                DshFlow.killAllNode(this@ConsoleActivity) { appendLine(it) }
                runOnUiThread { runDshFlow(forceFullInstall = true) }
            } else {
                log("next 线暂无更新（或已是最新预发布版）")
            }
        }
    }



    private fun setState(s: String) {
        val tone = when {
            s.contains("出错") || s.contains("失败") -> ConsoleTone.ERROR
            s.contains("运行中") || s.contains("完成") -> ConsoleTone.SUCCESS
            s.contains("安装") || s.contains("启动") || s.contains("更新") || s.contains("准备") || s.contains("检查") -> ConsoleTone.ACCENT
            else -> ConsoleTone.MUTED
        }
        runOnUiThread { if (!isFinishing && !isDestroyed) consoleUi = consoleUi.copy(stateText = s, stateTone = tone) }
    }

    private fun appendLine(line: String) {
        // 单行只防御异常超长输出；结构化行列表保持最新、按字符总量回收旧行，避免每次重组渲染整段日志。
        val display = if (line.length > 1200) line.take(1197) + "…" else line
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            sb.append(display).append("\n")
            if (sb.length > 240_000) sb.delete(0, sb.length - 120_000)
            outputLines.addFirst(ConsoleLineUi(nextOutputLineId++, display))
            outputLineChars += display.length
            while (outputLines.size > 3000 || outputLineChars > 400_000) {
                val removed = outputLines.removeLast()
                outputLineChars -= removed.text.length
            }
            consoleUi = consoleUi.copy(lines = outputLines.toList())
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
