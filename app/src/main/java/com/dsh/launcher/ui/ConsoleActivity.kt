package com.dsh.launcher.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.material.color.DynamicColors
import java.io.File
import kotlin.concurrent.thread
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.ui.miuix.components.MiuixConsoleScreen
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import com.dsh.launcher.R

/**
 * 内置命令控制台（基于 Java ProcessBuilder，不依赖受限的 PTY 原生库）。
 *
 * 说明：libtermux.so 的 createSubprocess 在第三方 app 中受 Android seccomp
 * 限制，无法可靠 fork/exec shell，导致 PTY 终端黑屏。这里改用 ProcessBuilder，
 * 稳定启动内置 Termux bash 或内置 Node，并实时回显 stdout/stderr。
 */
class ConsoleActivity : AppCompatActivity() {

    private lateinit var output: TextView
    private lateinit var input: EditText
    private lateinit var stateView: TextView
    private lateinit var servicePill: TextView
    private lateinit var outputScroll: ScrollView
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cmdHistory = ArrayDeque<String>()
    private var histCursor = -1
    private val servicePoll = object : Runnable {
        override fun run() {
            refreshServicePill()
            mainHandler.postDelayed(this, 3_000)
        }
    }
    private val sb = StringBuilder()
    private var consoleUi by mutableStateOf(ConsoleUiState())
    private var consoleInput by mutableStateOf("")

    companion object {
        /** 控制台自身 prefs：一次性安装 tag（dsh_install_tag=next）等。 */
        private const val CONSOLE_PREFS = "dsh_console"
        private const val KEY_HISTORY = "cmd_history"
        private const val KEY_DRAFT = "draft_command"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        Ui.applyDynamicColors(this)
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

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(dp(20), dp(12), dp(20), dp(8))
        }
        root.addView(Ui.subpageHeader(
            this, "命令控制台", "内置 Termux · 实时输出",
            onBack = { finish() }
        ), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        servicePill = Ui.badge(this, "检测中", Ui.TEXT_SECONDARY)
        stateView = Ui.badge(this, "空闲", Ui.TEXT_SECONDARY)
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(servicePill)
            addView(View(this@ConsoleActivity), LinearLayout.LayoutParams(0, 1, 1f))
            addView(stateView)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })

        val quick = Ui.flowRow(this).apply {
            setPadding(0, 0, 0, 0)
            chipSpacingVertical = dp(6)
        }
        val advancedBtn = Ui.statusChip(this, "高级工具", Ui.TEXT_SECONDARY)
        quick.addView(Ui.statusChip(this, "启动服务", Ui.BRAND) { runDshFlow(startOnly = true) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        quick.addView(Ui.statusChip(this, "重启", Ui.BRAND) { confirmRestartDsh() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        quick.addView(Ui.statusChip(this, "停止", Ui.DANGER) { confirmStopDsh() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        quick.addView(Ui.statusChip(this, "服务状态", Ui.TEXT_SECONDARY) { checkServiceStatus() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        quick.addView(advancedBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(quick, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        val outputCard = Ui.card(this, radiusDp = 20, background = Ui.SURFACE_CONTAINER_LOW,
            stroke = Ui.withAlpha(Ui.OUTLINE, 0x99), elevationDp = 0f).apply {
            setContentPadding(dp(10), dp(6), dp(10), dp(8))
        }
        val outputCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outputCol.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@ConsoleActivity).apply {
                text = "输出"
                textSize = 12f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(Ui.TEXT_SECONDARY)
                letterSpacing = 0.06f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Ui.iconButton(this@ConsoleActivity, R.drawable.ic_ux_copy, "复制全部输出", { copyOutput() }, tint = Ui.TEXT_SECONDARY, tonal = false))
            addView(Ui.iconButton(this@ConsoleActivity, R.drawable.ic_ux_clear, "清空屏幕输出", { clearOutput() }, tint = Ui.TEXT_SECONDARY, tonal = false), LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(2) })
        })
        output = TextView(this).apply {
            setTextColor(0xFFDDE3ED.toInt())
            textSize = 13f
            setTypeface(android.graphics.Typeface.MONOSPACE)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setTextIsSelectable(true)
        }
        outputScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            addView(output, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        outputCol.addView(outputScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        outputCard.addView(outputCol, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(outputCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })

        val advancedPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = Ui.rounded(this@ConsoleActivity, Ui.SURFACE_CONTAINER, 18, Ui.withAlpha(Ui.OUTLINE, 0x99))
            setPadding(dp(12), dp(10), dp(12), dp(12))
        }
        advancedPanel.addView(TextView(this).apply {
            text = "高级工具 · Node、终端、插件与更新"
            textSize = 12f
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(dp(2), 0, dp(2), dp(8))
        })
        val nodeBtn = Ui.button(this, "Node 版本", { runNodeCmd() }, filled = false)
        val termBtn = Ui.button(this, "打开终端", {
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
        }, filled = false)
        val pluginBtn = Ui.button(this, "插件管理", {
            startActivity(Intent(this@ConsoleActivity, PluginManagerActivity::class.java))
        }, filled = false)
        val updateBtn = Ui.button(this, "检查更新", { startUpdateCheck(true) }, filled = false)
        val updateNextBtn = Ui.button(this, "更新 next（预发布）", { startUpdateCheckNext(true) }, filled = false)
        val clearHistoryBtn = Ui.button(this, "清空命令历史", { confirmClearHistory() }, filled = false)
        val closeBtn = Ui.button(this, "退出控制台", { finish() }, filled = false, color = Ui.DANGER)
        advancedPanel.addView(Ui.buttonGrid(this, listOf(nodeBtn, termBtn, pluginBtn, updateBtn, updateNextBtn, clearHistoryBtn, closeBtn), columns = 2))
        root.addView(advancedPanel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        advancedBtn.setOnClickListener {
            val show = advancedPanel.visibility != View.VISIBLE
            advancedPanel.visibility = if (show) View.VISIBLE else View.GONE
            advancedBtn.text = if (show) "收起工具" else "高级工具"
            advancedBtn.contentDescription = if (show) "收起高级工具" else "展开高级工具"
            if (show) outputScroll.post { outputScroll.fullScroll(View.FOCUS_DOWN) }
        }

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        input = EditText(this).apply {
            hint = "输入命令…"
            textSize = 14f
            setTextColor(Ui.TEXT_PRIMARY)
            setHintTextColor(Ui.TEXT_MUTED)
            background = Ui.rounded(this@ConsoleActivity, Ui.SURFACE_INPUT, 14, Ui.withAlpha(Ui.OUTLINE, 0xCC))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setSingleLine(true)
            maxLines = 1
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
            contentDescription = "命令输入框"
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                    actionId == android.view.inputmethod.EditorInfo.IME_NULL ||
                    (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
                ) {
                    execInput()
                    true
                } else false
            }
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(6) })
        val prev = Ui.iconButton(this, R.drawable.ic_ux_up, "上一条历史命令", { historyPrev() }, tint = Ui.TEXT_SECONDARY)
        val next = Ui.iconButton(this, R.drawable.ic_ux_down, "下一条历史命令", { historyNext() }, tint = Ui.TEXT_SECONDARY)
        val runBtn = Ui.button(this, "运行", { execInput() }, filled = true, compact = true).apply {
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            contentDescription = "运行输入的命令"
        }
        inputRow.addView(prev, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(4) })
        inputRow.addView(next, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(6) })
        inputRow.addView(runBtn, LinearLayout.LayoutParams(dp(82), dp(48)))
        root.addView(inputRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        return root
    }

    private fun copyOutput() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("DSH 控制台输出", sb.toString()))
        android.widget.Toast.makeText(this, "已复制控制台输出", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun clearOutput() {
        sb.setLength(0)
        consoleUi = consoleUi.copy(output = "")
        android.widget.Toast.makeText(this, "已清屏（日志文件未删除）", android.widget.Toast.LENGTH_SHORT).show()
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
                android.widget.Toast.makeText(this, "已清空命令历史", android.widget.Toast.LENGTH_SHORT).show()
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
            android.widget.Toast.makeText(this, "还没有可清空的命令历史", android.widget.Toast.LENGTH_SHORT).show()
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
        val display = if (line.length > 200) line.take(197) + "…" else line
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            sb.append(display).append("\n")
            if (sb.length > 240_000) sb.delete(0, sb.length - 120_000)
            consoleUi = consoleUi.copy(output = sb.toString())
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
