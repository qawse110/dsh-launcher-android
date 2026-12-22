package com.dsh.launcher.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.color.DynamicColors
import com.google.android.material.button.MaterialButton
import java.io.File
import kotlin.concurrent.thread
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

private typealias Phase = LauncherPhase
private const val REQ_PREINSTALL = 4301

/**
 * DeepSeek Harness 启动器主界面 —— 「打开即用」的自动启动流。
 *
 * 流程（v4.2 起）：
 * - 首次启动（未安装）：自动 解压内置 Node → npm 安装 dsh → 装配内置插件 →
 *   Android 兼容修复 → 启动 dsh web → 自动进入 WebUI；
 * - 后续启动：自动快速启动 dsh web（已运行则跳过）→ 自动进入 WebUI；
 * - 安装/更新、控制台等高级操作保留为次级入口。
 *
 * 启动引擎在 [DshFlow]（与命令控制台共用同一份逻辑），本类只负责状态展示与路由。
 */
class MainActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var phaseDot: View
    private lateinit var phaseTitle: TextView
    private lateinit var phaseSub: TextView
    private lateinit var progress: ProgressBar
    private lateinit var miniLog: TextView
    private lateinit var primaryBtn: View
    private lateinit var primaryText: TextView
    private lateinit var headerBadge: TextView
    private lateinit var logPanel: View
    private var stopBtn: View? = null
    /** 启动/安装计时，让等待有明确反馈；不参与业务判定。 */
    private var flowTimer: TextView? = null
    private var flowStartedAt = 0L
    private var contentRoot: LinearLayout? = null

    private val logSb = StringBuilder()
    private var phase = Phase.FIRST_INSTALL

    // ---- DSH 更新检测 ----
    private lateinit var updateLabel: TextView
    /** 「DSH 核心」磁贴；已有新版本时点击它执行更新，否则检查更新。 */
    private lateinit var updateBtn: View
    private var updateAvailable = false
    private var updateReady = false
    /** 临时更新回滚卡片（isTempWindow 时显示）。 */
    private lateinit var rollbackCard: ViewGroup
    /** 回滚卡片内容容器（renderRollbackCard 每次重建其子视图）。 */
    private lateinit var rollbackCardBody: LinearLayout
    private var flowing = false
    private var lastMode: DshFlow.Mode = DshFlow.Mode.INSTALL_AND_START

    /** 冷启动自动路由只做一次；从 WebUI 返回主界面不重复弹。 */
    private var autoRouteDone = false

    private var updateCheckCount = 0

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (flowing) {
                flowTimer?.let { tv ->
                    val sec = (android.os.SystemClock.elapsedRealtime() - flowStartedAt).coerceAtLeast(0L) / 1000
                    tv.text = "已用时 ${sec}s · 就绪后自动进入 WebUI"
                }
            } else refreshRunState(silent = true)
            // 回滚卡片动态刷新（boot 进度 / 观察期倒计时 / 崩溃循环进度随时间变化）
            if (!flowing) refreshRollbackCard()
            // 每 50 轮（~150s）做一次 npm 版本检查
            updateCheckCount++
            if (updateCheckCount >= 50 && !flowing && DshFlow.isInstalled(this@MainActivity)) {
                updateCheckCount = 0
                thread {
                    val latest = runCatching { DshUpdater.checkRemote(this@MainActivity, false) { } }.getOrNull()
                    if (latest != null) {
                        runOnUiThread {
                            updateAvailable = true
                            updateLabel.text = "可更新至 v$latest"
                            updateLabel.setTextColor(Ui.BRAND)
                            updateBtn.contentDescription = "DSH 核心，发现新版本 v$latest，点击更新"
                        }
                    }
                }
            }
            // 安装/启动期间以 500ms 刷新计时；空闲时 3s 轮询一次在线状态。
            handler.postDelayed(this, if (flowing) 500 else 3_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        Ui.applyDynamicColors(this)
        AppLog.init(this)
        AppLog.i("Main", "onCreate start, logPath=" + AppLog.logPath())
        // 支持 `am start -n com.dsh.launcher/.MainActivity --ez dsh true` 一键触发（旧入口兼容）
        if (intent?.getBooleanExtra("dsh", false) == true) {
            startActivity(Intent(this, ConsoleActivity::class.java)
                .putExtra("dsh", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
            return
        }
        setContentView(buildUi())
        // 只自动请求运行所需的存储权限。悬浮窗/电池优化等高影响授权改为「运行环境」里
        // 明确可见、按需点击的状态项，避免首次启动连续弹出多个系统设置页。
        requestStoragePermissions()
        // 悬浮窗自动恢复：app 关闭后再打开，只要「悬浮窗显示」开关还开着就自动拉起
        // 状态桥接服务（服务已运行时幂等；无障碍通道由系统自动连接，无需此处处理）
        if (BridgePrefs(this).overlayEnabled()) {
            runCatching { StatusBridgeService.start(this) }
        }
        // 冷启动自动路由：首次=安装+启动；已装=启动；已在跑=直接进 WebUI。
        // 从 WebView 的返回键显式回启动器时只刷新状态，不能再次自动跳回 WebUI。
        val returningFromWeb = intent?.getBooleanExtra(EXTRA_RETURN_FROM_WEB, false) == true
        if (returningFromWeb) refreshRunState() else autoRoute(coldStart = savedInstanceState == null)
    }

    override fun onStart() {
        super.onStart()
        // 仅 Activity 可见时轮询；进入 WebUI 或退到后台立即停，避免与前台页面抢资源。
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
    }

    override fun onStop() {
        handler.removeCallbacks(pollRunnable)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        // WebView 以 CLEAR_TOP|SINGLE_TOP 返回时复用本实例：停在启动器，仅刷新运行状态。
        if (intent?.getBooleanExtra(EXTRA_RETURN_FROM_WEB, false) == true) refreshRunState()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 清空全部待执行回调（pollRunnable + 延迟 beginFlow 等），防销毁后触达视图/流程
        handler.removeCallbacksAndMessages(null)
    }

    /** 冷启动自动流转：已在跑→直接进 WebUI；已装→自动快速启动；未装→自动完整安装。 */
    private fun autoRoute(coldStart: Boolean) {
        if (!coldStart) {
            // 旋转屏/从 WebUI 返回等重建场景：只刷新状态，不重复自动弹 WebUI
            refreshRunState()
            return
        }
        autoRouteDone = true
        thread {
                val installed = DshFlow.isInstalled(this)
                val up = installed && DshFlow.isWebUp(this)
                val bundlePending = DshFlow.isRuntimeBundlePending(this)
            handler.post {
                if (isFinishing || isDestroyed) return@post
                when {
                    // APK 升级后先完成官方安装/内置插件重装配，不能直接打开旧进程或只做快速启动。
                    installed && bundlePending -> beginFlow(DshFlow.Mode.INSTALL_AND_START)
                    up -> { applyPhase(Phase.RUNNING); openWeb() }
                    installed -> {
                        // 临时更新窗口内 web 起不来：自动触发回滚（每个临时窗口最多一次，
                        // 见 DshUpdater.maybeAutoRollback 的 autoRolled 守卫），
                        // 避免「更新后插件不兼容 → 程序打不开」的卡死
                        if (DshUpdater.isTempWindow(this) &&
                            DshUpdater.maybeAutoRollback(this) { /* 日志走 flow */ }
                        ) {
                            beginFlow(DshFlow.Mode.INSTALL_AND_START, forceFullInstall = true)
                        } else {
                            beginFlow(DshFlow.Mode.START_ONLY)
                        }
                    }
                    else -> {
                        applyPhase(Phase.FIRST_INSTALL)
                        openPreinstallPicker()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 从「所有文件访问」系统页回来后复查：没给就提示（可点「存储」芯片重试）
        if (awaitingAllFiles) {
            awaitingAllFiles = false
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                toast("存储权限未授予，安装/写入外部目录会失败；可点状态区的「存储」芯片重新授权")
            }
        }
        refreshEnvChips()
        refreshRollbackCard()
        maybeShowPreinstallReport()
    }

    @Deprecated("First-install selection uses the platform result channel")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PREINSTALL && resultCode == RESULT_OK) {
            // 选择页已原子写入 pending（含空列表）；从这里才真正进入原安装状态机。
            beginFlow(DshFlow.Mode.INSTALL_AND_START)
        }
    }

    private fun openPreinstallPicker() {
        if (flowing || DshFlow.isBusy()) return
        runCatching { startActivityForResult(Intent(this, PreinstallActivity::class.java), REQ_PREINSTALL) }
            .onFailure {
                toast("无法打开预装插件选择页：" + (it.message ?: "未知错误"))
                applyPhase(Phase.FIRST_INSTALL)
            }
    }

    /** 只在服务已就绪且安装流程结束后展示一次结果；从 WebUI 返回时可见，失败可显式重试。 */
    private fun maybeShowPreinstallReport() {
        if (flowing || DshFlow.isBusy() || !DshFlow.isInstalled(this)) return
        val report = PreinstallStore.consumeNotice(this) ?: return
        val failed = report.filter { it.status == PreinstallStatus.FAILED }
        val lines = report.joinToString("\n") { r ->
            val title = PreinstallCatalog.find(r.packageName)?.title ?: r.packageName
            val mark = if (r.status == PreinstallStatus.FAILED) "✗ " else "✓ "
            val tail = when (r.status) {
                PreinstallStatus.INSTALLED -> " · 在线安装完成"
                PreinstallStatus.ALREADY_PRESENT -> " · 已存在，保持原版本"
                PreinstallStatus.FAILED -> " · 未安装"
            }
            mark + title + tail
        }
        val builder = AlertDialog.Builder(this)
            .setTitle(if (failed.isEmpty()) "预装插件已就绪" else "部分预装插件未完成")
            .setMessage(
                lines + if (failed.isEmpty()) "\n\n选中的扩展已加入当前 DSH profile。"
                else "\n\n基础服务和已成功的插件不受影响。可以重试失败项；完整输出保留在命令控制台日志中。"
            )
        if (failed.isEmpty()) {
            builder.setPositiveButton("好的", null).show()
        } else {
            builder.setCancelable(false)
                .setPositiveButton("重试失败项") { _, _ ->
                    PreinstallStore.retryFailed(this, failed.map { it.packageName })
                    // 在线依赖可能影响启动，重试走完整重装配以重新应用 Android 兼容补丁并重启 Web。
                    beginFlow(DshFlow.Mode.INSTALL_AND_START, forceFullInstall = true)
                }
                .setNegativeButton("稍后") { _, _ -> PreinstallStore.dismissFailed(this) }
                .show()
        }
    }

    // ---------------- 自动启动流程 ----------------

    private fun beginFlow(mode: DshFlow.Mode, forceFullInstall: Boolean = false) {
        if (flowing) {
            toast("启动流程进行中，请稍候…")
            return
        }
        // 闸门可能由另一入口/尚未结束的后台流程持有。先判断再改 UI，
        // 不把“未被受理”误显示为本次启动失败；让轮询在真正结束后刷新状态。
        if (DshFlow.isBusy()) {
            toast("已有启动流程正在进行中，请稍候…")
            handler.removeCallbacks(pollRunnable)
            handler.post(pollRunnable)
            return
        }
        val previousPhase = phase
        flowing = true
        lastMode = mode
        flowStartedAt = android.os.SystemClock.elapsedRealtime()
        logSb.setLength(0)
        miniLog.text = ""
        miniLog.visibility = View.GONE
        logPanel.visibility = View.GONE
        val firstInstall = mode == DshFlow.Mode.INSTALL_AND_START && !DshFlow.isInstalled(this)
        val updatingRuntime = mode == DshFlow.Mode.INSTALL_AND_START && !firstInstall
        applyPhase(Phase.FLOWING,
            title = when {
                firstInstall -> "正在安装 DeepSeek Harness…"
                updatingRuntime -> "正在更新本地运行环境…"
                else -> "正在启动本地服务…"
            },
            sub = when {
                firstInstall -> "首次需联网下载并装配内置组件，全程自动，通常需几分钟。"
                updatingRuntime -> "正在同步应用版本与内置组件，完成后会自动打开工作台。"
                else -> "正在拉起本地服务，就绪后会自动打开工作台，通常约 10–20 秒。"
            }
        )
        primaryBtn.isEnabled = false
        primaryBtn.alpha = 0.55f
        primaryText.text = when { firstInstall -> "安装中…"; updatingRuntime -> "更新中…"; else -> "启动中…" }
        primaryBtn.contentDescription = primaryText.text
        (primaryBtn as? MaterialButton)?.setIconResource(if (firstInstall) R.drawable.ic_ux_download else R.drawable.ic_ux_play)
        flowTimer?.text = "已用时 0s · 就绪后自动进入 WebUI"
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)

        // launch() 同步返回是否受理。关闭回调先检查 accepted，避免被并发拒绝时
        // 同步回调把 UI 写成“本次失败”；受理后由 worker 的 onDone 正常收尾。
        var accepted = false
        val requested = DshFlow.launch(
            this, mode,
            onLog = { line -> runOnUiThread { if (accepted) appendMiniLog(line) } },
            onState = { s ->
                runOnUiThread {
                    if (!accepted || !flowing) return@runOnUiThread
                    phaseSub.text = s
                }
            },
            onDone = { ok ->
                runOnUiThread {
                    if (!accepted) return@runOnUiThread
                    flowing = false
                    primaryBtn.isEnabled = true
                    primaryBtn.alpha = 1f
                    if (ok && mode != DshFlow.Mode.INSTALL_ONLY) {
                        applyPhase(Phase.RUNNING)
                        refreshRollbackCard() // 更新后可能进入临时窗口：刷新回滚卡片
                        if (PreinstallStore.hasNotice(this@MainActivity)) {
                            val rep = PreinstallStore.peekReport(this@MainActivity)
                            val bad = rep.count { it.status == PreinstallStatus.FAILED }
                            val good = rep.size - bad
                            toast(if (bad == 0) "预装插件完成：" + good + " 个已就绪" else "预装插件：" + good + " 个成功，" + bad + " 个未完成，返回启动器可重试")
                        }
                        openWeb()
                    } else if (ok) {
                        // 仅安装模式（当前主界面不触发，防御性兜底）
                        refreshRunState()
                    } else {
                        applyPhase(Phase.ERROR)
                        toast("启动流程未完成，可点「重试」或查看控制台日志")
                    }
                }
            },
            forceFullInstall = forceFullInstall
        )
        accepted = requested
        if (!requested) {
            // 极端竞态下在检查与 launch 之间被别的入口抢先：恢复原界面并等待下一次轮询。
            flowing = false
            logSb.setLength(0)
            miniLog.text = ""
            miniLog.visibility = View.GONE
            logPanel.visibility = View.GONE
            applyPhase(if (previousPhase == Phase.FLOWING) Phase.STOPPED else previousPhase, silent = true)
            handler.removeCallbacks(pollRunnable)
            handler.post(pollRunnable)
            toast("已有启动流程正在进行中，请稍候…")
        }
    }

    private fun openWeb() {
        runCatching { startActivity(Intent(this, WebViewActivity::class.java)) }
            .onFailure { appendMiniLog("✗ 无法打开 WebUI：${it.message}") }
    }

    // ---------------- 状态渲染 ----------------

    private fun refreshRunState(silent: Boolean = false) {
        thread {
            val running = DshFlow.isWebUp(this)
            handler.post {
                if (flowing || isFinishing || isDestroyed) return@post
                val next = when {
                    running -> Phase.RUNNING
                    DshFlow.isInstalled(this) -> Phase.STOPPED
                    else -> Phase.FIRST_INSTALL
                }
                applyPhase(next, silent = silent)
            }
        }
    }

    private fun applyPhase(next: Phase, title: String? = null, sub: String? = null, silent: Boolean = false) {
        phase = next
        val copy = LauncherUiModel.present(
            phase = next,
            version = DshUpdater.currentVersion(this),
            port = DshFlow.WEB_PORT,
            flowTitle = title,
            flowSubtitle = sub,
        )
        val accent = when (next) {
            Phase.RUNNING -> Ui.SUCCESS
            Phase.STOPPED -> Ui.TEXT_MUTED
            Phase.FIRST_INSTALL -> Ui.BRAND
            Phase.FLOWING -> Ui.BRAND
            Phase.ERROR -> Ui.DANGER
        }
        phaseDot.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(accent)
            setStroke(dp(3), Ui.withAlpha(accent, 0x45))
        }
        phaseDot.contentDescription = copy.statusBadge
        phaseTitle.text = copy.title
        phaseTitle.setTextColor(if (next == Phase.ERROR) Ui.DANGER else Ui.TEXT_PRIMARY)
        phaseSub.text = copy.subtitle
        phaseSub.setTextColor(Ui.TEXT_SECONDARY)
        headerBadge.text = copy.statusBadge
        headerBadge.setTextColor(accent)
        headerBadge.background = Ui.rounded(
            this, Ui.withAlpha(accent, 0x1F), 16, Ui.withAlpha(accent, 0x55)
        )
        headerBadge.contentDescription = "服务状态：" + copy.statusBadge

        val busy = next == Phase.FLOWING
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        flowTimer?.visibility = if (busy) View.VISIBLE else View.GONE
        primaryBtn.isEnabled = !busy
        primaryBtn.alpha = if (busy) 0.55f else 1f
        primaryText.text = copy.primaryLabel
        primaryBtn.contentDescription = copy.primaryLabel
        (primaryBtn as? MaterialButton)?.setIconResource(when (next) {
            Phase.RUNNING -> R.drawable.ic_ux_arrow
            Phase.STOPPED -> R.drawable.ic_ux_play
            Phase.FIRST_INSTALL -> R.drawable.ic_ux_download
            Phase.FLOWING -> R.drawable.ic_ux_download
            Phase.ERROR -> R.drawable.ic_ux_update
        })
        if (Build.VERSION.SDK_INT >= 30) {
            primaryBtn.stateDescription = if (busy) "处理中，暂时不可点击" else copy.statusBadge
        }
        // 破坏性动作随状态出现/消失：离线或首次安装时无需展示停止按钮。
        stopBtn?.visibility = if (next == Phase.RUNNING || next == Phase.FLOWING) View.VISIBLE else View.GONE
        if (!silent && !busy) AppLog.i("Main", "phase=" + next)
        // 就绪后收起技术日志；错误时保留末尾日志，完整日志始终在控制台。
        if (next == Phase.RUNNING) {
            logPanel.visibility = View.GONE
            miniLog.visibility = View.GONE
            logSb.setLength(0)
        }
        if (next != Phase.FLOWING) syncCoreTile(DshFlow.isInstalled(this))
        refreshEnvChips()
    }

    /** 首装/未安装时禁用核心更新入口；首次安装成功后恢复版本号和可点击状态。 */
    private fun syncCoreTile(installed: Boolean) {
        if (!::updateBtn.isInitialized || !::updateLabel.isInitialized) return
        if (!installed) {
            updateReady = false
            updateAvailable = false
            updateBtn.isEnabled = false
            updateBtn.alpha = 0.55f
            updateLabel.text = "安装后在此检查更新"
            updateLabel.setTextColor(Ui.TEXT_SECONDARY)
            updateBtn.contentDescription = "DSH 核心，安装后可用"
        } else if (!updateReady) {
            updateReady = true
            updateAvailable = false
            updateBtn.isEnabled = true
            updateBtn.alpha = 1f
            updateLabel.text = "v" + DshUpdater.currentVersion(this)
            updateLabel.setTextColor(Ui.TEXT_SECONDARY)
            updateBtn.contentDescription = "DSH 核心，当前版本 " + DshUpdater.currentVersion(this) + "，点击检查更新"
        }
    }

    // ---------------- 权限 ----------------

    /** 申请存储权限（Android 11+ 走“所有文件访问”，旧版走运行时授权）。
     *  注意：不能用「只提示一次」的标记——用户第一次没授权（退出了系统页）
     *  之后 app 就再也不问，表现为“没有自动获取存储权限”。
     *  改为每次冷启动未授权就引导一次（仅 onCreate 触发，不会骚扰）。 */
    private var awaitingAllFiles = false

    private fun requestStoragePermissions() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Environment.isExternalStorageManager()) {
                awaitingAllFiles = true
                openAllFilesAccessSettings()
            }
            return
        }
        if (Build.VERSION.SDK_INT < 23) return
        val needed = mutableListOf<String>()
        if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            needed += android.Manifest.permission.READ_EXTERNAL_STORAGE
        if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            needed += android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), 1001)
        }
    }

    /** 打开 Android 11+ 的“所有文件访问”授权页。 */
    private fun openAllFilesAccessSettings() {
        try {
            startActivity(Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            ))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
            }
        }
    }

    // ---------------- UI ----------------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(dp(20), dp(16), dp(20), dp(30))
        }
        contentRoot = root

        // ---- 紧凑页头：品牌在左、当前健康状态在右，不再用占首屏的大号居中标题 ----
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.brandMark(this@MainActivity), LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "DeepSeek Harness"
                    textSize = 23f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Ui.TEXT_PRIMARY)
                    letterSpacing = -0.02f
                })
                addView(TextView(this@MainActivity).apply {
                    text = "本地智能体工作台"
                    textSize = 12.5f
                    setTextColor(Ui.TEXT_MUTED)
                    setPadding(0, dp(2), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })
            headerBadge = TextView(this@MainActivity).apply {
                text = "准备中"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(Ui.BRAND)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = Ui.rounded(this@MainActivity, Ui.withAlpha(Ui.BRAND, 0x1F), 16, Ui.withAlpha(Ui.BRAND, 0x55))
            }
            addView(headerBadge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })

        // ---- 主状态卡：一个状态、一句解释、一个主动作 ----
        val card = Ui.card(this, radiusDp = 24, background = Ui.SURFACE_CONTAINER_HIGH, stroke = Ui.withAlpha(Ui.OUTLINE, 0xAA), elevationDp = 0f).apply {
            setContentPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            phaseDot = Ui.dot(this@MainActivity, 12, Ui.TEXT_MUTED)
            addView(phaseDot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { rightMargin = dp(11) })
            phaseTitle = TextView(this@MainActivity).apply {
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Ui.TEXT_PRIMARY)
                setLineSpacing(dp(1).toFloat(), 1f)
            }
            addView(phaseTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        phaseSub = TextView(this).apply {
            textSize = 14f
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(8), 0, 0)
        }
        col.addView(phaseSub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.BRAND)
        }
        col.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply { topMargin = dp(16) })

        flowTimer = TextView(this).apply {
            textSize = 12f
            setTextColor(Ui.TEXT_MUTED)
            gravity = Gravity.END
            visibility = View.GONE
        }
        col.addView(flowTimer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        // 实时进度：安装/错误时才出现，就绪后整块隐藏，不与主 CTA 争抢注意力。
        val logBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(this@MainActivity, Ui.BG, 12, Ui.withAlpha(Ui.OUTLINE, 0x99))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        logPanel = logBox
        logBox.addView(TextView(this).apply {
            text = "实时进度"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_SECONDARY)
        })
        miniLog = TextView(this).apply {
            setTextColor(Ui.TEXT_SECONDARY)
            textSize = 10.5f
            setTypeface(Typeface.MONOSPACE)
            setPadding(0, dp(6), 0, 0)
            setLineSpacing(dp(2).toFloat(), 1f)
            maxLines = 5
            ellipsize = android.text.TextUtils.TruncateAt.START
            visibility = View.GONE
        }
        logBox.addView(miniLog, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(logBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })

        val btn = (Ui.button(this, "", { onPrimaryClicked() }, filled = true).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(14) }
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            cornerRadius = dp(18)
            iconPadding = dp(8)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconTint = android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE)
        } as MaterialButton)
        primaryBtn = btn
        primaryText = btn
        col.addView(btn)
        card.addView(col)
        root.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- 临时更新回滚卡片（仅临时窗口内可见；内容由 renderRollbackCard 动态刷新） ----
        rollbackCard = Ui.card(this, radiusDp = 18, background = Ui.SURFACE_CONTAINER, stroke = Ui.withAlpha(Ui.OUTLINE, 0x99), elevationDp = 0f).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        rollbackCardBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rollbackCard.addView(rollbackCardBody)
        root.addView(rollbackCard)
        refreshRollbackCard()

        // ---- 工具区：六张有图标/说明的轻量磁贴，取代原先一整块更新卡 + 六个同权蓝按钮 ----
        root.addView(Ui.sectionLabel(this, "快捷工具").apply {
            setTextColor(Ui.TEXT_SECONDARY)
            textSize = 12.5f
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12); bottomMargin = dp(6)
        })
        val coreInstalled = DshFlow.isInstalled(this)
        val updateTile = Ui.actionTile(
            this, R.drawable.ic_ux_update, "DSH 核心",
            if (coreInstalled) "v" + DshUpdater.currentVersion(this) else "安装后在此检查更新"
        ) { if (updateAvailable) startUpdate() else checkForUpdates(force = true) }
        updateLabel = updateTile.subtitle
        updateBtn = updateTile.view
        updateReady = coreInstalled
        updateBtn.isEnabled = coreInstalled
        updateBtn.alpha = if (coreInstalled) 1f else 0.55f
        updateBtn.contentDescription = if (coreInstalled) "DSH 核心，当前版本 " + DshUpdater.currentVersion(this) + "，点击检查更新" else "DSH 核心，安装后可用"
        val tiles = listOf(
            Ui.actionTile(this, R.drawable.ic_ux_console, "命令控制台", "日志与诊断") {
                startActivity(Intent(this@MainActivity, ConsoleActivity::class.java))
            },
            Ui.actionTile(this, R.drawable.ic_ux_terminal, "终端", "命令行工具") { openTerminal() },
            Ui.actionTile(this, R.drawable.ic_ux_plugins, "插件与扩展", "管理与安装") {
                startActivity(Intent(this@MainActivity, PluginManagerActivity::class.java))
            },
            Ui.actionTile(this, R.drawable.ic_ux_overlay, "悬浮窗与桌宠", "外观与显示") {
                startActivity(Intent(this@MainActivity, OverlaySettingsActivity::class.java))
            },
            Ui.actionTile(this, R.drawable.ic_ux_guide, "操作指南", "使用与保活") { toggleHelp() },
            Ui.actionTile(this, R.drawable.ic_ux_settings, "设置", "按需工具与选项") {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            },
            updateTile,
        )
        root.addView(Ui.buttonGrid(this, tiles.map { it.view }, columns = 2, rowSpacingDp = 8, colSpacingDp = 10),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 停止是破坏性动作：只在本机服务确实运行/启动中时出现，离主 CTA 最远，并有二次确认。
        val stop = (Ui.button(this, "停止本地服务", { confirmStopDsh() }, filled = false, color = Ui.DANGER).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(10) }
            textSize = 13.5f
            cornerRadius = dp(16)
            setIconResource(R.drawable.ic_ux_stop)
            iconPadding = dp(8)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            iconTint = android.content.res.ColorStateList.valueOf(Ui.DANGER)
            strokeColor = android.content.res.ColorStateList.valueOf(Ui.withAlpha(Ui.DANGER, 0x66))
            strokeWidth = dp(1)
            visibility = View.GONE
        } as MaterialButton)
        stopBtn = stop
        root.addView(stop)

        // ---- 运行环境：可换行、带文字状态的 48dp 胶囊，取代 10.5sp 的单行小标签 ----
        root.addView(Ui.sectionLabel(this, "运行环境").apply {
            setTextColor(Ui.TEXT_SECONDARY)
            textSize = 12.5f
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(14); bottomMargin = dp(4)
        })
        envChipsRow = Ui.flowRow(this).apply {
            setPadding(0, 0, 0, 0)
            chipSpacingVertical = dp(2)
        }
        root.addView(envChipsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 操作指南（默认收起）；权限说明与新的按需授权方式保持一致。
        helpBody = TextView(this).apply {
            text = """
                ① 首次使用：点「安装并启动」即可自动完成 Node 解压、dsh 安装、内置插件装配与兼容修复，随后启动服务并进入工作台。
                ② 之后每次打开会自动快速启动，就绪后直接进入 WebUI，通常约 10–20 秒。
                ③ 「命令控制台」查看完整安装/运行日志，「终端」提供命令行环境；「DSH 核心」可检查或执行更新。
                ④ 「停止本地服务」会结束后台进程与保活，正在运行的任务会被中断。

                提示：
                · 全程免 Termux 配置，内置 aarch64 Node 运行时。
                · 安装日志：/sdcard/Download/DshLauncher/install_log.txt
                · 悬浮窗、无障碍、电池优化可在「运行环境」点琥珀色状态项按需授权，不影响先进入工作台。
            """.trimIndent()
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(dp(4), dp(12), dp(4), dp(2))
            visibility = View.GONE
        }
        root.addView(helpBody, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        return ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(root)
        }
    }

    private lateinit var envChipsRow: ViewGroup
    private lateinit var helpBody: TextView

    /** 用户主动触发：强制查 npm 并显示结果。 */
    private fun checkForUpdates(force: Boolean) {
        if (!::updateLabel.isInitialized) return
        updateLabel.text = "正在检查更新…"
        updateLabel.setTextColor(Ui.TEXT_SECONDARY)
        thread {
            val latest = runCatching { DshUpdater.checkRemote(this@MainActivity, force) { /* 静默 */ } }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    latest != null -> {
                        updateAvailable = true
                        updateLabel.text = "可更新至 v$latest"
                        updateLabel.setTextColor(Ui.BRAND)
                        updateBtn.contentDescription = "DSH 核心，发现新版本 v$latest，点击更新"
                    }
                    else -> {
                        updateAvailable = false
                        updateLabel.text = "已是最新版本"
                        updateLabel.setTextColor(Ui.SUCCESS)
                        updateBtn.contentDescription = "DSH 核心，已是最新版本，点击重新检查"
                    }
                }
            }
        }
    }

    /** 一键更新 DSH 核心 + 插件，完成后自动重启 web。 */
    private fun startUpdate() {
        if (!guardBusy("update")) return
        setBusy(true)
        updateLabel.text = "正在更新…"
        updateLabel.setTextColor(Ui.BRAND)
        appendMiniLog(">> 开始更新 DSH 核心…")
        DshFlow.launch(
            this, DshFlow.Mode.INSTALL_ONLY,
            onLog = { line -> runOnUiThread { appendMiniLog(line) } },
            onDone = { ok ->
                runOnUiThread {
                    setBusy(false)
                    if (ok) {
                        updateLabel.text = "更新完成 · 重启中"
                        updateLabel.setTextColor(Ui.SUCCESS)
                        appendMiniLog("✓ 更新完成，正在重启服务…")
                        // 更新期间 web 一直在跑旧代码：必须先杀掉旧 node 进程，
                        // 否则 START_ONLY 检测到端口占用且 HTTP 响应正常会直接
                        // 视为「已在运行」返回，新版本永远不会被拉起（假更新）。
                        thread { DshFlow.killAllNode(this@MainActivity) { } }
                        handler.postDelayed({ beginFlow(DshFlow.Mode.START_ONLY) }, 1500)
                    } else {
                        updateAvailable = true
                        updateLabel.text = "更新失败 · 点击重试"
                        updateLabel.setTextColor(Ui.DANGER)
                        toast("更新失败，详见控制台日志")
                    }
                }
            }
        )
    }

    /** 回滚到上一版本：置安装 tag=上一版本并执行完整安装+启动（走 DshUpdater 回滚保护）。 */
    private fun confirmRollback() {
        val prev = DshUpdater.prevVersion(this) ?: run {
            toast("暂无可回滚版本")
            return
        }
        if (!guardBusy("rollback")) return
        AlertDialog.Builder(this)
            .setTitle("回滚到 v$prev？")
            .setMessage("将重新安装上一版本 dsh 并重启 web，当前临时版本会被替换。\n\n若插件与临时版本不兼容导致异常，回滚即可恢复。")
            .setPositiveButton("回滚") { _, _ ->
                appendMiniLog(">> 开始回滚到 v$prev …")
                // 手动回滚不走 maybeAutoRollback：该函数有每窗口一次（KEY_AUTO_ROLLED）守卫，
                // 自动回滚已触发过时它返回 false 且不置 tag，随后安装会用默认 latest
                // 把临时版本原样装回（「假回滚」）。手动回滚必须强制生效。
                DshUpdater.forceRollbackTag(this, prev)
                DshFlow.killAllNode(this) { }
                beginFlow(DshFlow.Mode.INSTALL_AND_START, forceFullInstall = true)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 用户确认当前临时版本稳定：关闭回滚保护。 */
    private fun confirmTempVersion() {
        DshUpdater.confirmVersion(this) { l -> appendMiniLog(l) }
        refreshRollbackCard()
        toast("已确认此版本，回滚保护关闭")
    }

    /**
     * 重建回滚卡片内容（主界面 3s 轮询 + onResume + 流程结束触发）。
     * 展示：回滚保护状态、boot 进度（n/3）、观察期倒计时（剩余小时/分钟）、
     * 崩溃循环进度（web 起不来时）、回滚/确认按钮。窗口关闭时整卡隐藏。
     */
    private fun refreshRollbackCard() {
        if (!::rollbackCard.isInitialized || !::rollbackCardBody.isInitialized) return
        val inWindow = DshUpdater.isTempWindow(this)
        rollbackCard.visibility = if (inWindow) View.VISIBLE else View.GONE
        if (!inWindow) return
        val ctx = this
        val prev = DshUpdater.prevVersion(ctx)
        val cur = DshUpdater.tempVersion(ctx) ?: DshUpdater.currentVersion(ctx)
        val boots = DshUpdater.tempBoots(ctx)
        val bootsLeft = DshUpdater.bootsRemaining(ctx)
        val observeLeftMs = DshUpdater.observeRemainingMs(ctx)
        val rolled = DshUpdater.autoRollbackUsed(ctx)
        val streak = Supervisor.failStreakCount(ctx)
        val streakLeft = Supervisor.CRASH_LOOP_ROLLBACK_STREAK_PUBLIC - streak

        rollbackCardBody.removeAllViews()
        rollbackCardBody.addView(TextView(ctx).apply {
            text = "⏪ 临时更新 · 回滚保护中"
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.WARNING)
        })
        // 状态行：版本 + 自动确认进度
        val confirmLine = buildString {
            append("dsh 已临时更新到 v$cur")
            if (prev != null) append("（可回滚到 v$prev）")
            append("\n自动确认：")
            append(
                when {
                    bootsLeft > 0 -> "稳定启动 $boots/$bootDotTotal${" ".repeat(0)}"
                    observeLeftMs > 0L -> "启动次数已满，观察期剩 " + formatDuration(observeLeftMs)
                    else -> "条件已满足，下次启动后确认"
                }
            )
            if (rolled) append("\n本窗口自动回滚已用过（升级失败时仅剩手动回滚）")
        }
        rollbackCardBody.addView(TextView(ctx).apply {
            text = confirmLine
            textSize = 12f
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(0, dp(6), 0, dp(4))
        })
        // 崩溃循环进度：仅当 web 未运行且已有拉起失败累计时显示
        if (!DshFlow.isWebUp(this) && streak > 0 && streakLeft > 0) {
            rollbackCardBody.addView(TextView(ctx).apply {
                text = "⚠ web 拉起失败 $streak/${Supervisor.CRASH_LOOP_ROLLBACK_STREAK_PUBLIC}，" +
                    "再失败 $streakLeft 次将自动回滚到 v$prev"
                textSize = 12f
                setTextColor(Ui.WARNING)
                setPadding(0, 0, 0, dp(4))
            })
        }
        rollbackCardBody.addView(
            Ui.buttonGrid(
                ctx,
                listOf(
                    Ui.button(
                        ctx,
                        if (prev != null) "回滚到 v$prev" else "回滚到上一版本",
                        { confirmRollback() },
                        filled = false, color = Ui.WARNING
                    ),
                    Ui.button(ctx, "确认此版本", { confirmTempVersion() }, filled = true)
                ),
                columns = 2
            )
        )
    }

    /** 秒数格式化成「Xh Ym / Ym Zs」短文案。 */
    private fun formatDuration(ms: Long): String {
        val totalMin = ms / 60_000
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    companion object {
        /** WebView 返回启动器时携带，避免冷启动自动路由又把用户送回 WebView。 */
        const val EXTRA_RETURN_FROM_WEB = "return_from_web"
        /** 与 DshUpdater.AUTO_CONFIRM_BOOTS 一致，仅用于文案展示。 */
        private const val bootDotTotal = 3
    }

    private fun guardBusy(action: String): Boolean =
        if (flowing) { toast("请等待当前操作完成"); false } else true

    private fun setBusy(b: Boolean) {
        flowing = b
        runOnUiThread {
            progress.visibility = if (b) View.VISIBLE else View.GONE
            primaryBtn.isEnabled = !b
            primaryBtn.alpha = if (b) 0.5f else 1f
            updateBtn.isEnabled = !b
            updateBtn.alpha = if (b) 0.55f else 1f
        }
    }

    private fun onPrimaryClicked() {
        when (phase) {
            Phase.FIRST_INSTALL -> openPreinstallPicker()
            Phase.STOPPED -> beginFlow(DshFlow.Mode.START_ONLY)
            Phase.RUNNING -> openWeb()
            Phase.ERROR -> beginFlow(lastMode)
            Phase.FLOWING -> Unit
        }
    }

    private fun toggleHelp() {
        helpBody.visibility = if (helpBody.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    /** 运行环境健康度：文字明确表达状态，警告项可按需点击直达系统设置。 */
    private fun refreshEnvChips() {
        if (!::envChipsRow.isInitialized) return
        envChipsRow.removeAllViews()
        fun chip(label: String, color: Int, onClick: (() -> Unit)? = null) {
            envChipsRow.addView(Ui.statusChip(this, label, color, onClick))
        }

        val nodeReady = hasNodeMarker()
        chip(if (nodeReady) "Node 就绪" else "Node 待准备", if (nodeReady) Ui.SUCCESS else Ui.TEXT_SECONDARY)
        val termuxReady = TermuxRuntime.isReady(this)
        chip(if (termuxReady) "Termux 就绪" else "Termux 待准备", if (termuxReady) Ui.SUCCESS else Ui.TEXT_SECONDARY)

        val storageOk = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
        chip(if (storageOk) "存储 已授权" else "存储 需授权", if (storageOk) Ui.SUCCESS else Ui.WARNING) {
            if (!storageOk) {
                awaitingAllFiles = true
                openAllFilesAccessSettings()
            }
        }

        val overlayGranted = Settings.canDrawOverlays(this)
        chip(if (overlayGranted) "悬浮窗 已开启" else "悬浮窗 需授权", if (overlayGranted) Ui.SUCCESS else Ui.WARNING) {
            if (!overlayGranted) openOverlayPermissionSettings()
        }

        val a11yEnabled = KeepAliveAccessibilityService.isEnabledInSystemSettings(this)
        val a11yFresh = a11yEnabled && KeepAliveAccessibilityService.isA11yChannelFresh(this)
        when {
            a11yFresh -> chip("无障碍 已连接", Ui.SUCCESS)
            a11yEnabled -> chip("无障碍 未连接", Ui.WARNING) { openAccessibilitySettings() }
            else -> chip("无障碍 未启用", Ui.TEXT_SECONDARY) { openAccessibilitySettings() }
        }

        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val batteryOk = runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)
        chip(if (batteryOk) "电池 已优化" else "电池 建议优化", if (batteryOk) Ui.SUCCESS else Ui.WARNING) {
            if (!batteryOk) openBatteryOptimizationSettings()
        }
    }

    private fun openOverlayPermissionSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName)))
        }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        }
    }

    private fun openAccessibilitySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    /** 只在用户点「电池 建议优化」时打开系统页；不再于首次启动自动打断安装流程。 */
    private fun openBatteryOptimizationSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + packageName)))
        }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun appendMiniLog(line: String) {
        // 轮询等待行每 5 秒重复一次，只更新计时器即可；完整日志仍保存在 files/logs/。
        val clean = line.trim()
        if (clean.startsWith("等待 dsh web 就绪")) return
        // 快速启动是常见路径：原始诊断（路径、APK/revision 哈希、PID）留给控制台，
        // 主卡只展示用户能理解的进度；安装/更新时仍显示安装器输出和错误。
        if (clean.startsWith(">> 仅启动模式") || clean.startsWith("OK 1/4") ||
            clean.startsWith(">> Android 兼容修复") || clean.startsWith(">> 启动 dsh web") ||
            clean.startsWith(">> dsh web 已后台启动") || clean.startsWith("DSH_WEB_PID=")) return
        if (logPanel.visibility == View.GONE && line.isNotBlank()) logPanel.visibility = View.VISIBLE
        if (miniLog.visibility == View.GONE && line.isNotBlank()) miniLog.visibility = View.VISIBLE
        logSb.append(line).append("\n")
        val lines = logSb.toString().split("\n")
        if (lines.size > 6) logSb.clear().append(lines.takeLast(6).joinToString("\n")).append("\n")
        miniLog.text = logSb.toString().trimEnd()
        AppLog.i("Main", line)
    }

    private fun openTerminal() {
        thread {
            if (!TermuxRuntime.isReady(this)) {
                try {
                    TermuxRuntime.ensureExtracted(this) { msg -> appendMiniLog(msg) }
                } catch (t: Throwable) {
                    appendMiniLog("✗ Termux 准备失败：${t.message}（回退系统 sh）")
                }
            }
            TermuxRuntime.ensureHarnessTools(this) { msg -> appendMiniLog(msg) }
            runOnUiThread { startActivity(Intent(this, TerminalActivity::class.java)) }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 是否有内置 Node 解压完成标记。 */
    private fun hasNodeMarker(): Boolean = MarkerStore.has(this, "node")

    /** 停止会中断任务：先用应用内对话框确认，取消是默认安全选择。 */
    private fun confirmStopDsh() {
        AlertDialog.Builder(this)
            .setTitle("停止本地服务？")
            .setMessage("正在运行的任务会被中断。本地文件和会话记录仍会保留，可以稍后重新启动。")
            .setNegativeButton("取消", null)
            .setPositiveButton("停止服务") { _, _ -> stopDshAll() }
            .show()
    }

    /** 已确认停止：杀 node 相关进程 + 停保活服务 + 刷新状态。 */
    private fun stopDshAll() {
        appendMiniLog("▶ 正在停止 dsh 相关进程…")
        thread {
            try {
                val pb = ProcessBuilder(
                    "/system/bin/sh", "-c",
                    "pkill -f 'dsh/lib/bin.js web'; pkill -f 'bin.js web'; pkill -f 'src/bin.ts'; true"
                )
                pb.redirectErrorStream(true)
                pb.start().waitFor()
            } catch (t: Throwable) {
                android.util.Log.w("DshMain", "kill failed: ${t.message}")
            }
            runOnUiThread {
                BuildKeepAliveService.markStopped(this@MainActivity)
                runCatching { stopService(Intent(this@MainActivity, BuildKeepAliveService::class.java)) }
                appendMiniLog("✓ 已停止 dsh 相关进程与服务")
                refreshRunState()
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
