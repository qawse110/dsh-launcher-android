package com.dsh.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.material.color.DynamicColors
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import java.io.File
import kotlin.concurrent.thread
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R
import com.dsh.launcher.ui.miuix.components.TerminalMiuixScreen
import com.dsh.launcher.ui.miuix.components.setMiuixContent

/**
 * 内置终端：基于 Termux terminal-view/emulator，在单 App 内提供真实 PTY shell。
 *
 * 交互优化：
 *  - 顶栏：粘贴 / 字体缩放 / 重启 shell / 退出；
 *  - 底栏：常用符号与功能键快捷条（ESC/TAB/管道/引号/括号等），解决软键盘输入痛点；
 *  - shell 结束后可一键重启，不依赖强制返回重进；
 *  - 背景、配色跟随 dsh 主题，状态栏显示 shell 与 PID。
 */
class TerminalActivity : AppCompatActivity(), TerminalSessionClient, TerminalViewClient {

    private lateinit var terminalView: TerminalView
    private lateinit var statusLabel: TextView
    private lateinit var fontLabel: TextView
    private lateinit var ctrlBadge: TextView
    private var session: TerminalSession? = null
    private var currentTextSize = 16
    /** Termux 风格：按一下音量键 = Ctrl 修饰键（针对硬件键盘；软键盘用底部 CTRL 键）。
     *  下次任意字母键按下即发送 Ctrl+字母，并自动清除。 */
    private var ctrlModifier = false
    private var terminalUi by mutableStateOf(TerminalUiState())

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        Ui.applyDynamicColors(this)

        terminalView = TerminalView(this, null)
        terminalView.setTerminalViewClient(this)
        terminalView.setTextSize(currentTextSize)
        terminalView.setBackgroundColor(0xFF0B0B0F.toInt())
        terminalView.isFocusableInTouchMode = true
        terminalView.contentDescription = "dsh 内置终端"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }

        // ── 紧凑顶栏：返回 + 标题/会话状态 + 粘贴 + 更多 ──
        val titleLabel = TextView(this).apply {
            text = "终端"
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
        }
        statusLabel = TextView(this).apply {
            textSize = 11.5f
            setTextColor(Ui.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(1), 0, 0)
        }
        fontLabel = TextView(this).apply {
            text = currentTextSize.toString() + "sp"
            textSize = 11.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_SECONDARY)
            background = Ui.rounded(this@TerminalActivity, Ui.withAlpha(Ui.BRAND, 0x1F), 10)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            contentDescription = "当前终端字体大小 " + currentTextSize.toString() + "sp"
        }
        ctrlBadge = TextView(this).apply {
            text = "Ctrl"
            textSize = 11.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.BRAND)
            background = Ui.rounded(this@TerminalActivity, Ui.withAlpha(Ui.BRAND, 0x22), 10)
            setPadding(dp(8), dp(5), dp(8), dp(5))
            visibility = View.GONE
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.SURFACE_CONTAINER_HIGH)
            setPadding(dp(8), dp(4), dp(6), dp(4))
            addView(Ui.iconButton(this@TerminalActivity, R.drawable.ic_ux_back, "返回", { handleTerminalBack() }, tint = Ui.TEXT_PRIMARY, tonal = false), LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(LinearLayout(this@TerminalActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(titleLabel)
                addView(statusLabel)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(2); rightMargin = dp(6) })
            addView(ctrlBadge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(4) })
            addView(fontLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(2) })
            addView(Ui.iconButton(this@TerminalActivity, R.drawable.ic_ux_copy, "粘贴剪贴板", { pasteFromClipboard() }, tint = Ui.TEXT_PRIMARY, tonal = false), LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(Ui.iconButton(this@TerminalActivity, R.drawable.ic_ux_more, "更多终端操作", { showMoreMenu() }, tint = Ui.TEXT_PRIMARY, tonal = false), LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        root.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(60)))

        // ── 终端占满剩余空间 ─────────────────────────────
        root.addView(terminalView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ── 底栏快捷条：更大的触控与字号，CTRL 用品牌色区分 ──
        root.addView(buildKeyStrip(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
        ))

        // ── 提示条：12sp 可读说明，不再挤成 10sp 小字 ──
        root.addView(TextView(this).apply {
            text = "音量键=Ctrl · 长按终端可复制\n更多：调整字体 / 重启会话 / 退出"
            textSize = 12f
            setTextColor(Ui.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setLineSpacing(dp(1).toFloat(), 1f)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setBackgroundColor(Ui.SURFACE_CONTAINER_LOW)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        setContentView(root)

        setMiuixContent {
            TerminalMiuixScreen(
                terminalView = terminalView,
                state = terminalUi,
                onBack = { handleTerminalBack() },
                onPaste = { pasteFromClipboard() },
                onMore = { showMoreMenu() },
                onKey = { ch -> terminalView.requestFocus(); runCatching { session?.write(ch) } },
                onFontDecrease = { setFontSize(currentTextSize - 1); terminalUi = terminalUi.copy(dialog = null) },
                onFontIncrease = { setFontSize(currentTextSize + 1); terminalUi = terminalUi.copy(dialog = null) },
                onRestartRequest = { confirmRestartSession() },
                onExitRequest = { maybeExit() },
                onDismissDialog = { terminalUi = terminalUi.copy(dialog = null) },
                onAcceptDialog = {
                    val dialog = terminalUi.dialog
                    terminalUi = terminalUi.copy(dialog = null)
                    if (dialog == TerminalDialogKind.RESTART) restartSession() else if (dialog == TerminalDialogKind.EXIT) finish()
                },
            )
        }

        terminalView.post {
            try {
                attachNewSession()
            } catch (t: Throwable) {
                runOnUiThread {
                    session?.write(("内置终端启动失败: " + t.message + "\n"))
                    terminalUi = terminalUi.copy(status = "内置终端 · 启动失败")
                }
            }
            // Termux 风格：进入终端直接弹出软键盘，避免再点一次
            runOnUiThread {
                terminalView.requestFocus()
                val ime = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                ime.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    /** 创建 shell 会话；TerminalSession 只构造，真正的 PTY 由 attach 后的 size 回调创建。 */
    private fun createSession(): TerminalSession {
        // 唯一环境：内置 Termux —— 缺失时同步准备（首次 10~60 秒）
        if (!TermuxRuntime.isBashReady(this)) {
            android.widget.Toast.makeText(this, "正在准备内置 Termux 环境（10~60 秒）…", android.widget.Toast.LENGTH_SHORT).show()
            runCatching { TermuxRuntime.ensureExtracted(this) { } }
        }
        val shell = detectShell()
        val home = detectHome()
        // 环境统一由 TermuxEnv 构造（架构方案 P0-1）
        val env = TermuxEnv.terminalSessionEnv(this)
        return TerminalSession(shell, home, arrayOf("-l"), env, 2000, this)
    }

    private fun attachNewSession() {
        val newSession = createSession()
        session = newSession
        terminalView.attachSession(newSession)
        // attachSession 内部已调用 updateSize()；若仍未初始化则再强制一次
        terminalView.post { terminalView.updateSize() }
        updateStatusBar()
        val startupCmd = intent?.getStringExtra("cmd")
        if (!startupCmd.isNullOrBlank()) {
            thread {
                try { Thread.sleep(1800) } catch (ignored: InterruptedException) {}
                runOnUiThread { runCatching { session?.write(startupCmd + "\n") } }
            }
        }
    }

    private fun restartSession() {
        runCatching { session?.finishIfRunning() }
        try {
            attachNewSession()
        } catch (t: Throwable) {
            terminalUi = terminalUi.copy(status = "内置终端 · 重启失败: ${t.message}")
        }
    }

    private fun updateStatusBar() {
        val shell = detectShell().substringAfterLast('/')
        val pid = session?.getPid()?.takeIf { it > 0 } ?: 0
        terminalUi = terminalUi.copy(status = if (pid > 0) "$shell · pid $pid" else "$shell · 就绪")
    }

    override fun onDestroy() {
        runCatching { session?.finishIfRunning() }
        super.onDestroy()
    }

    /**
     * 按键可靠处理：
     * - 返回键：TerminalView 持有焦点时会拦截按键，导致系统返回不生效
     *   （表现为「进入终端后无法返回」）。这里在 Activity 层直接接管返回键：
     *   软键盘展开时先收键盘；否则退出（有运行中的命令先弹确认）。
     * - 音量键：Termux 风格——按一下音量下/上 = 激活 Ctrl 修饰（硬件键盘用），
     *   下一个字母键按下即发送 Ctrl+字母；激活时顶栏显示 ⌃ Ctrl 徽章。
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            useVolumeCtrl() &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)
        ) {
            ctrlModifier = true
            updateCtrlBadge()
            // 安全网：5 秒内没按下字母键则自动取消修饰，避免误触后残留
            terminalView.postDelayed({
                if (ctrlModifier) {
                    ctrlModifier = false
                    updateCtrlBadge()
                }
            }, 5000)
            return true // 拦截：不调节音量，作为 Ctrl 修饰
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            handleTerminalBack()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** 返回图标与系统返回键共用：先收键盘，再按需确认退出。 */
    private fun handleTerminalBack() {
        val ime = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (ime.isAcceptingText) {
            ime.hideSoftInputFromWindow(currentFocus?.windowToken, 0)
            terminalView.requestFocus()
        } else {
            maybeExit()
        }
    }

    /** 「更多」菜单收纳低频动作：字体缩放、重启、退出。 */
    private fun showMoreMenu() {
        terminalUi = terminalUi.copy(dialog = TerminalDialogKind.MORE)
    }

    private fun confirmRestartSession() {
        terminalUi = terminalUi.copy(dialog = TerminalDialogKind.RESTART)
    }

    /** 退出终端：会话里还有活动命令时先确认，避免误触返回键丢掉会话。 */
    private fun maybeExit() {
        val pid = session?.getPid()?.takeIf { it > 0 } ?: 0
        if (pid <= 0) {
            finish()
            return
        }
        terminalUi = terminalUi.copy(dialog = TerminalDialogKind.EXIT)
    }

    // ============ TerminalSessionClient ============
    override fun onTextChanged(changedSession: TerminalSession) { terminalView.onScreenUpdated() }
    override fun onTitleChanged(changedSession: TerminalSession) {
        val title = changedSession.title
        if (!title.isNullOrBlank()) terminalUi = terminalUi.copy(status = title)
    }
    override fun onSessionFinished(finishedSession: TerminalSession) {
        runOnUiThread {
            terminalUi = terminalUi.copy(status = "shell 已退出 · 可在更多菜单重启")
        }
    }
    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("terminal", text))
    }
    override fun onPasteTextFromClipboard(session: TerminalSession) { pasteFromClipboard() }
    override fun onBell(session: TerminalSession) {}
    override fun onColorsChanged(session: TerminalSession) {}
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = 0

    override fun logError(tag: String, message: String) { android.util.Log.e(tag, message) }
    override fun logWarn(tag: String, message: String) { android.util.Log.w(tag, message) }
    override fun logInfo(tag: String, message: String) { android.util.Log.i(tag, message) }
    override fun logDebug(tag: String, message: String) { android.util.Log.d(tag, message) }
    override fun logVerbose(tag: String, message: String) { android.util.Log.v(tag, message) }
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { android.util.Log.e(tag, message, e) }
    override fun logStackTrace(tag: String, e: Exception) { android.util.Log.e(tag, "stack", e) }

    // ============ TerminalViewClient ============
    override fun onScale(scale: Float): Float = scale
    override fun onSingleTapUp(e: MotionEvent) { terminalView.requestFocus() }
    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
    override fun shouldEnforceCharBasedInput(): Boolean = false
    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
    override fun isTerminalViewSelected(): Boolean = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
        // Termux 风格：ctrlModifier 激活后，下一个字母键按下即发送 Ctrl+字母并清除
        if (ctrlModifier) {
            ctrlModifier = false
            updateCtrlBadge()
            val c = ctrlCode(keyCode)
            if (c > 0) {
                session.write("" + c.toChar())
                return true
            }
            // 非字母键：当作取消修饰，继续默认处理
            return false
        }
        return false
    }
    override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false
    override fun onLongPress(event: MotionEvent): Boolean = false
    override fun readControlKey(): Boolean = false
    override fun readAltKey(): Boolean = false
    override fun readShiftKey(): Boolean = false
    override fun readFnKey(): Boolean = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean = false
    override fun onEmulatorSet() {}

    // ============ helpers ============

    private fun pasteFromClipboard() {
        terminalView.requestFocus()
        try {
            val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            if (clip != null && clip.itemCount > 0) {
                session?.write(clip.getItemAt(0).coerceToText(this).toString())
            }
        } catch (_: Throwable) {
        }
    }

    private fun setFontSize(size: Int) {
        currentTextSize = size.coerceIn(10, 24)
        terminalView.setTextSize(currentTextSize)
        terminalUi = terminalUi.copy(fontSize = currentTextSize)
        terminalView.post { terminalView.updateSize() }
    }

    private fun buildKeyStrip(): HorizontalScrollView {
        // 参考 Termux 快捷条：ESC/TAB、方向键（历史/行内移动）、常用符号、
        // CTRL 组合键（视觉高亮）——软键盘打不出的键都放这里
        val keys = arrayOf(
            "ESC" to "\u001b", "TAB" to "\t",
            "↑" to "\u001b[A", "↓" to "\u001b[B", "←" to "\u001b[D", "→" to "\u001b[C",
            "|" to "|", "/" to "/", "-" to "-", "_" to "_",
            "\"" to "\"", "'" to "'", "(" to "(", ")" to ")",
            "[" to "[", "]" to "]", "{" to "{", "}" to "}", "<" to "<", ">" to ">",
            "&" to "&", "!" to "!", "^" to "^", "=" to "=", "+" to "+",
            "%" to "%", "#" to "#", "$" to "$", "~" to "~", "." to ".", "," to ",",
            ":" to ":", ";" to ";", "?" to "?", "*" to "*", "@" to "@",
            "CTRL+C" to "\u0003", "CTRL+D" to "\u0004", "CTRL+Z" to "\u001A",
            "CTRL+L" to "\u000c", "CTRL+U" to "\u0015"
        )
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        for ((label, ch) in keys) {
            bar.addView(keyButton(label, ch))
        }
        return HorizontalScrollView(this).apply {
            setBackgroundColor(Ui.SURFACE_CONTAINER_HIGH)
            isHorizontalScrollBarEnabled = false
            addView(bar)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
        }
    }

    private fun keyButton(label: String, ch: String): TextView {
        val isCtrl = label.startsWith("CTRL")
        return TextView(this).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            if (isCtrl) {
                // CTRL 组合键高亮：品牌色描边文字，一眼区分
                setTextColor(Ui.BRAND)
                background = Ui.rounded(this@TerminalActivity, Ui.withAlpha(Ui.BRAND, 0x1F), 8)
            } else {
                setTextColor(Ui.TEXT_PRIMARY)
                background = Ui.rounded(this@TerminalActivity, Ui.withAlpha(Ui.SURFACE_CONTAINER_HIGHEST, 0xFF), 10)
            }
            setPadding(dp(12), 0, dp(12), 0)
            contentDescription = if (isCtrl) label else "输入符号 " + label
            setOnClickListener {
                terminalView.requestFocus()
                runCatching { session?.write(ch) }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT
            ).apply { rightMargin = dp(4) }
        }
    }

    // ---- Termux 风格音量=Ctrl 辅助 ----

    private fun termPrefs() = getSharedPreferences(AppState.Prefs.UI, Context.MODE_PRIVATE)

    /** 音量键 → Ctrl 修饰开关（默认开；设置页/未来 UI 可关）。 */
    private fun useVolumeCtrl(): Boolean = termPrefs().getBoolean("term_volume_ctrl", true)

    /** KEYCODE_A..Z → Ctrl 控制码（1..26）；其它键返回 -1。 */
    private fun ctrlCode(keyCode: Int): Int {
        val a = KeyEvent.KEYCODE_A
        val z = KeyEvent.KEYCODE_Z
        return if (keyCode in a..z) keyCode - a + 1 else -1
    }

    private fun updateCtrlBadge() {
        terminalUi = terminalUi.copy(ctrlActive = ctrlModifier)
    }

    /** v4.5 唯一 shell：内置 Termux bash（createSession 已确保就绪）。 */
    private fun detectShell(): String = File(filesDir, "termux/usr/bin/bash").absolutePath

    private fun detectHome(): String {
        val builtin = File(filesDir, "termux/home")
        if (builtin.exists() || builtin.mkdirs()) return builtin.absolutePath
        return filesDir.absolutePath
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
