package com.dsh.launcher.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import com.google.android.material.color.DynamicColors
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

/**
 * 插件管理页 —— 整页重构后的信息架构：
 *
 * ┌ 头部：标题 + dsh 服务实时状态 pill + 手动刷新
 * ├ 操作进度条（任何装配/重置/重启期间可见）
 * ├ 概览卡：内置 N · 扩展 M · 异常 K；主操作（一键重置修复[异常时] / 重新装配 / 重启服务）
 * ├ 内置插件：逐个健康卡（目录存在 / package.json 可解析 / 已装配），异常可单修
 * ├ 路由预设：router-spec / router-standard 安装状态
 * ├ 在线扩展：已装配扩展卡片 + 仓库安装入口（输入框内联在本区）
 * ├ 引导卡：插件源未就绪时提供「自动安装并启动」（复用 DshFlow 全量引擎）
 * └ 日志：可折叠控制台，操作输出实时回显
 *
 * 全部操作走 busy 锁防并发；后台线程只经 refreshListSafe 触碰视图。
 */
class PluginManagerActivity : AppCompatActivity() {

    companion object {
        // 内置插件（随 APK 分发；首次 flow 已通过 dsh plugin add 装配）
        // 与 install-dsh.mjs 的 BUILTIN_PLUGINS 保持一致（5 个）
        val BUNDLED = setOf(
            "dsh-web-mobile", "dsh-net-proxy",
            "dsh-status-bridge",
            "dsh-android-links",
            "dsh-advisor-mobile-patch",
        )
        val BUNDLED_DESC = mapOf(
            "dsh-web-mobile" to "移动端界面适配：抽屉、手势、键盘、返回与平板兼容（上游 dsh-web-mobile）",
            "dsh-net-proxy" to "为联网工具配置独立代理，适配无法使用系统 VPN 的场景",
            "dsh-status-bridge" to "把 DSH 运行状态显示在悬浮窗与通知中",
            "dsh-android-links" to "将共享存储软链到 dsh home，方便浏览工作区文件",
            "dsh-advisor-mobile-patch" to "顾问插件移动端界面补丁：修复竖屏设置行挤压、横向溢出并增大触控目标",
        )
        const val PRESET_DIR = "router-preset"
        const val PRESET_DESC = "思维模式路由预设 · router-spec / router-standard"
        private val BASE_BUNDLES = setOf(
            "@deepseek-ai/dsh-base",
            "@deepseek-ai/dsh-web-app",
            "@deepseek-ai/dsh-headless",
        )
    }

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var listBox: LinearLayout
    private lateinit var servicePill: TextView
    private lateinit var progress: ProgressBar
    private lateinit var input: EditText
    private lateinit var logView: TextView
    private lateinit var logBody: LinearLayout
    private lateinit var logToggle: TextView
    private val logSb = StringBuilder()
    private var logExpanded = false
    private var logScroll: ScrollView? = null

    private var resetBtn: View? = null
    private lateinit var wireBtn: View
    private lateinit var restartBtn: View
    private lateinit var installBtn: View

    @Volatile
    private var busy = false
    private var ui by androidx.compose.runtime.mutableStateOf(PluginManagerUiState())
    private var repoInput by androidx.compose.runtime.mutableStateOf("")

    /** 列表代数：异步健康检查回填前校验，避免旧结果覆盖新一轮刷新。 */
    @Volatile
    private var listGeneration = 0

    /** 内置源可用性缓存（key=apkVer:id）。tar -tzf 要解压 30MB tgz，重活只许在后台跑且须缓存。 */
    private val srcAvailCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private val nodeDir: File get() = NodeRuntime.ensureExtracted(this)

    private fun dshPrefix() = File(filesDir, "dsh-prefix")
    private fun dshCliFile() = File(dshPrefix(), "node_modules/@deepseek-ai/dsh/lib/bin.js")
    private fun pluginsDir() = File(filesDir, "plugins")
    private fun profileWebDir() = File(filesDir, ".dsh/profiles/web")
    private fun profilePkg() = File(profileWebDir(), "package.json")
    private fun presetsRoot() = File(filesDir, ".dsh/.agent-presets")

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!busy) refreshServiceState()
            handler.postDelayed(this, 3_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        Ui.applyDynamicColors(this)
        setMiuixContent {
            com.dsh.launcher.ui.miuix.components.MiuixPluginManagerScreen(
                state = ui,
                repoInput = repoInput,
                onRepoChange = { repoInput = it },
                onBack = { finish() },
                onRefresh = { onManualRefresh() },
                onBootstrap = { bootstrapNow() },
                onReset = { resetBuiltins() },
                onRewire = { rewireBuiltins() },
                onRestart = { restartFlow() },
                onBundledAction = { id, action ->
                    if (action == PluginRowAction.WIRE) wireBundled(id) else repairSingle(id)
                },
                onPresetRewire = { rewireBuiltins() },
                onUninstall = { uninstall(it) },
                onInstallRepo = { installFromRepo() },
                onToggleLog = { setLogExpanded(!ui.logExpanded) },
                onCopyLog = { copyLog() },
                onAcceptDialog = { acceptPluginDialog() },
                onDismissDialog = { ui = ui.copy(dialog = null) },
            )
        }
        appendLog("插件管理就绪（内置 ${BUNDLED.size} 个 + $PRESET_DIR 预设）")
        refreshList()
        handler.post(pollRunnable)
    }

    override fun onResume() {
        super.onResume()
        refreshServiceState()
        refreshList()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(pollRunnable)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ── UI 构建 ───────────────────────────────────────────

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
            setPadding(dp(20), dp(12), dp(20), dp(10))
        }

        // 统一页头：返回 + 标题/副标题，右侧刷新图标按钮。
        root.addView(Ui.subpageHeader(
            this, "插件与扩展", "内置组件与在线扩展",
            onBack = { finish() },
            trailing = Ui.iconButton(this, R.drawable.ic_ux_update, "刷新插件状态", { onManualRefresh() }, tint = Ui.BRAND)
        ), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        servicePill = Ui.badge(this, "检测中", Ui.TEXT_SECONDARY)
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(servicePill)
            addView(TextView(this@PluginManagerActivity).apply {
                text = "内置随包校验 · 在线安装走官方 dsh plugin"
                textSize = 12f
                setTextColor(Ui.TEXT_SECONDARY)
                setPadding(dp(10), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.BRAND)
        }
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(8) })

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(listBox)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })

        root.addView(buildLogCard(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        return root
    }

    /** 日志卡：默认折叠释放空间，执行操作时自动展开；等宽输出可复制。 */
    private fun buildLogCard(): View {
        val card = Ui.card(this, radiusDp = 16, background = Ui.SURFACE_CONTAINER_LOW,
            stroke = Ui.withAlpha(Ui.OUTLINE, 0x99), elevationDp = 0f).apply {
            setContentPadding(dp(10), dp(2), dp(6), dp(8))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(dp(4), 0, 0, 0)
        }
        head.addView(TextView(this).apply {
            text = "运行日志"
            textSize = 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_SECONDARY)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        logToggle = TextView(this).apply {
            text = "展开"
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.BRAND)
            setPadding(dp(10), dp(12), dp(10), dp(12))
        }
        head.addView(logToggle)
        head.addView(Ui.iconButton(this, R.drawable.ic_ux_copy_log, "复制运行日志", {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("插件管理日志", logSb.toString()))
            toast("已复制运行日志")
        }, tint = Ui.TEXT_SECONDARY, tonal = false), LinearLayout.LayoutParams(dp(44), dp(44)))
        col.addView(head)

        logBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        logView = TextView(this).apply {
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(2).toFloat(), 1f)
            setTextIsSelectable(true)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val scroll = ScrollView(this).apply {
            addView(logView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        logScroll = scroll
        logBody.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(136)).apply { topMargin = dp(2) })
        col.addView(logBody)
        logExpanded = false
        head.setOnClickListener { setLogExpanded(!logExpanded) }
        card.addView(col)
        return card
    }

    private fun setLogExpanded(expanded: Boolean) {
        logExpanded = expanded
        ui = ui.copy(logExpanded = expanded)
    }

    // ── 状态与列表渲染 ────────────────────────────────────

    private fun refreshServiceState() {
        thread {
            val up = runCatching { DshFlow.isWebUp(this) }.getOrDefault(false)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                ui = ui.copy(serviceUp = up)
            }
        }
    }

    private fun onManualRefresh() {
        if (busy) {
            toast("操作进行中，请稍候…")
            return
        }
        refreshServiceState()
        refreshList()
        toast("已刷新")
    }

    private fun refreshList() {
        val gen = ++listGeneration

        // 未就绪 → 引导卡
        if (!pluginsDir().exists()) {
            ui = ui.copy(ready = false, loading = false)
            return
        }

        // 骨架先上屏；重活（prebuilt.tgz 的 tar 探测等）全部移到后台——
        // 此前在主线程同步扫描曾把主线程卡过 ANR 阈值，被 ColorOS 直接杀进程（表现为闪退）
        ui = ui.copy(ready = true, loading = true)

        thread(name = "plugin-health-scan") {
            val bundled = BUNDLED.sorted().map { id -> Triple(id, healthOf(id), readVersion(id)) }
            val presetOk = listOf("router-spec", "router-standard").any { File(presetsRoot(), it).exists() }
            val extras = readBundles()
                .filter { name -> name !in BASE_BUNDLES && BUNDLED.none { d -> name == d || name == "@dsh-external/$d" } }
                .mapNotNull { name -> readInstalledPlugin(name) }
            val issues = mutableListOf<Pair<String, String>>()
            for ((id, h, _) in bundled) when {
                !h.dirExists -> issues.add(id to "目录缺失")
                !h.healthy -> issues.add(id to "副本损坏")
                !h.wired -> issues.add(id to "未装配")
            }
            if (!presetOk) issues.add(PRESET_DIR to "未安装")

            runOnUiThread {
                if (isFinishing || isDestroyed || gen != listGeneration) return@runOnUiThread
                renderList(bundled, presetOk, extras, issues)
            }
        }
    }

    /** 数据就绪后的完整渲染（主线程，纯视图构建无 IO）。 */
    private fun renderList(
        bundled: List<Triple<String, BundledHealth, String>>,
        presetOk: Boolean,
        extras: List<PluginInfo>,
        issues: List<Pair<String, String>>
    ) {
        val rows = bundled.map { (id, h, ver) ->
            val status = when {
                !h.dirExists -> if (h.srcOk) "缺失 · 可修复" else "未内置"
                !h.healthy -> if (h.srcOk) "已损坏 · 可修复" else "已损坏"
                !h.wired -> "待装配"
                else -> "已装配"
            }
            val action = when {
                !h.dirExists || !h.healthy -> if (h.srcOk) PluginRowAction.REPAIR else PluginRowAction.NONE
                !h.wired -> PluginRowAction.WIRE
                else -> PluginRowAction.NONE
            }
            PluginRowUi(id, PluginDisplay.title(id), BUNDLED_DESC[id] ?: "", ver, status, action)
        }
        val extraRows = extras.map { info -> PluginRowUi(info.name, PluginDisplay.title(info.name), info.desc, info.version, "已装配", PluginRowAction.UNINSTALL) }
        ui = ui.copy(
            ready = true, loading = false, bundledCount = bundled.size, extraCount = extras.size,
            builtins = rows, presetOk = presetOk, extras = extraRows,
            issues = issues.map { (id, why) -> PluginDisplay.title(id) + "：" + why },
        )
    }

    /** 健康检测期间的概览占位。 */
    private fun buildOverviewSkeleton(): View {
        val card = Ui.card(this, radiusDp = 24, background = Ui.SURFACE_CONTAINER_HIGH,
            stroke = Ui.withAlpha(Ui.OUTLINE, 0xAA), elevationDp = 0f).apply {
            setContentPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = "正在扫描插件健康状态…"
            textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
        })
        col.addView(TextView(this).apply {
            text = "正在检查目录、包元数据、装配状态与内置源。"
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(0, dp(5), 0, 0)
        })
        card.addView(col)
        return card
    }

    private fun sectionHeader(title: String, count: String?): View =
        Ui.sectionHeading(this, title, count).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20); bottomMargin = dp(9) }
        }

    /** 健康总览：一句话结论 + 三项指标 + 主次分明的维护动作。 */
    private fun buildOverviewCard(bundledCount: Int, extraCount: Int, issues: List<Pair<String, String>>): View {
        resetBtn = null
        val card = Ui.card(this, radiusDp = 24, background = Ui.SURFACE_CONTAINER_HIGH,
            stroke = Ui.withAlpha(if (issues.isEmpty()) Ui.SUCCESS else Ui.WARNING, 0x55), elevationDp = 0f).apply {
            setContentPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val headline = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        headline.addView(TextView(this).apply {
            text = if (issues.isEmpty()) "全部正常" else "发现 " + issues.size + " 项需要处理"
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headline.addView(Ui.badge(this, if (issues.isEmpty()) "健康" else "需处理", if (issues.isEmpty()) Ui.SUCCESS else Ui.WARNING))
        col.addView(headline)
        col.addView(TextView(this).apply {
            text = if (issues.isEmpty()) "内置组件与预设已装配，可在下方查看详情。" else "先尝试一键修复；失败时展开底部日志查看详情。"
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setPadding(0, dp(4), 0, 0)
        })

        val countsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        fun countBlock(num: Int, label: String, color: Int) {
            countsRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@PluginManagerActivity).apply {
                    text = num.toString()
                    textSize = 23f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(color)
                    gravity = android.view.Gravity.CENTER
                })
                addView(TextView(this@PluginManagerActivity).apply {
                    text = label
                    textSize = 12f
                    setTextColor(Ui.TEXT_SECONDARY)
                    gravity = android.view.Gravity.CENTER
                    setPadding(0, dp(1), 0, 0)
                })
            })
        }
        countBlock(bundledCount, "内置组件", Ui.TEXT_PRIMARY)
        countBlock(extraCount, "在线扩展", Ui.TEXT_PRIMARY)
        countBlock(issues.size, "待处理", if (issues.isEmpty()) Ui.SUCCESS else Ui.WARNING)
        col.addView(countsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        if (issues.isNotEmpty()) {
            col.addView(TextView(this).apply {
                text = issues.take(3).joinToString("\n") { "· " + PluginDisplay.title(it.first) + "：" + it.second } +
                    if (issues.size > 3) "\n· 另有 " + (issues.size - 3) + " 项，详见日志" else ""
                textSize = 12.5f
                setTextColor(Ui.WARNING)
                setLineSpacing(dp(2).toFloat(), 1f)
                background = Ui.rounded(this@PluginManagerActivity, Ui.withAlpha(Ui.WARNING, 0x14), 12)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            })
        }

        fun fullButton(b: View, topDp: Int) {
            col.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(topDp) })
        }
        if (issues.isNotEmpty()) {
            resetBtn = Ui.button(this, "一键重置修复", { resetBuiltins() }, filled = true).apply { textSize = 14.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
            fullButton(resetBtn!!, 14)
            wireBtn = Ui.button(this, "重新装配", { rewireBuiltins() }, filled = false)
            restartBtn = Ui.button(this, "重启服务", { restartFlow() }, filled = false)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(wireBtn, LinearLayout.LayoutParams(0, dp(46), 1f).apply { rightMargin = dp(8) })
            row.addView(restartBtn, LinearLayout.LayoutParams(0, dp(46), 1f))
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        } else {
            wireBtn = Ui.button(this, "重新装配内置组件", { rewireBuiltins() }, filled = true).apply { textSize = 14.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
            restartBtn = Ui.button(this, "重启本地服务", { restartFlow() }, filled = false)
            fullButton(wireBtn, 14)
            fullButton(restartBtn, 8)
        }

        card.addView(col)
        return card
    }

    /** 未就绪引导卡：清晰说明并复用完整自动安装引擎。 */
    private fun buildBootstrapCard(): View {
        val card = Ui.card(this, radiusDp = 24, background = Ui.SURFACE_CONTAINER_HIGH,
            stroke = Ui.withAlpha(Ui.WARNING, 0x77), elevationDp = 0f).apply {
            setContentPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Ui.badge(this, "尚未安装", Ui.WARNING), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(TextView(this).apply {
            text = "先准备运行环境"
            textSize = 20f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
            setPadding(0, dp(12), 0, 0)
        })
        col.addView(TextView(this).apply {
            text = "自动安装会解压内置 Node、在线获取 DSH、装配五个内置组件并启动服务，全程需联网。完成后这里会显示组件健康状态。"
            textSize = 13f
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(7), 0, dp(16))
        })
        col.addView(Ui.button(this, "自动安装并启动", { bootstrapNow() }, filled = true).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        })
        card.addView(col)
        return card
    }

    private fun bootstrapNow() {
        if (!guardBusy()) return
        setBusy(true)
        DshFlow.launch(
            this, DshFlow.Mode.INSTALL_AND_START,
            onLog = { line -> runOnUiThread { appendLog(line) } },
            onDone = { ok ->
                runOnUiThread {
                    setBusy(false)
                    toast(if (ok) "安装并启动完成" else "流程未完成，见日志")
                    refreshList()
                }
            }
        )
    }

    // ── 卡片工厂 ──────────────────────────────────────────

    private fun makeCard(name: String, desc: String, ver: String, status: String, actions: List<Pair<String, () -> Unit>>): View {
        val friendlyTitle = PluginDisplay.title(name)
        val card = Ui.card(this, radiusDp = 18, background = Ui.SURFACE_CONTAINER,
            stroke = Ui.withAlpha(Ui.OUTLINE, 0x99), elevationDp = 0f).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
            setContentPadding(dp(14), dp(13), dp(14), dp(12))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.TOP
        }
        val iconBadge = android.widget.FrameLayout(this).apply {
            background = Ui.rounded(this@PluginManagerActivity, Ui.withAlpha(Ui.BRAND, 0x1F), 12, Ui.withAlpha(Ui.BRAND, 0x36))
        }
        iconBadge.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_ux_plugins)
            imageTintList = android.content.res.ColorStateList.valueOf(Ui.BRAND)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, android.widget.FrameLayout.LayoutParams(dp(20), dp(20), android.view.Gravity.CENTER))
        row.addView(iconBadge, LinearLayout.LayoutParams(dp(36), dp(36)).apply { rightMargin = dp(11); topMargin = dp(1) })
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = friendlyTitle
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
            setLineSpacing(dp(1).toFloat(), 1f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
        titleRow.addView(Ui.badge(this, status, statusColor(status)))
        content.addView(titleRow)

        val metaParts = mutableListOf<String>()
        if (friendlyTitle != name) metaParts.add(name)
        if (ver.isNotBlank() && ver != "preset" && !ver.startsWith("未知")) metaParts.add(ver)
        if (metaParts.isNotEmpty()) content.addView(TextView(this).apply {
            text = metaParts.joinToString(" · ")
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Ui.TEXT_MUTED)
            setPadding(0, dp(3), 0, 0)
        })

        if (desc.isNotEmpty()) {
            content.addView(TextView(this).apply {
                text = desc
                textSize = 12.5f
                setTextColor(Ui.TEXT_SECONDARY)
                setPadding(0, dp(5), 0, 0)
                setLineSpacing(dp(2).toFloat(), 1f)
            })
        }
        if (actions.isNotEmpty()) {
            val actRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(8), 0, 0)
            }
            for ((label, fn) in actions) {
                val isDanger = label == "卸载"
                val b = Ui.button(this, label, { fn() }, filled = false, color = if (isDanger) Ui.DANGER else Ui.BRAND)
                b.textSize = 13.5f
                b.minimumWidth = dp(72)
                actRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply { rightMargin = dp(8) })
            }
            content.addView(actRow)
        }
        row.addView(content, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)
        return card
    }

    /** 在线安装入口：清晰的深色输入表面 + 显式主按钮，保留仓库校验与官方 add 逻辑。 */
    private fun buildInstallCard(): View {
        val card = Ui.card(this, radiusDp = 20, background = Ui.SURFACE_CONTAINER,
            stroke = Ui.withAlpha(Ui.OUTLINE, 0x99), elevationDp = 0f).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8); bottomMargin = dp(12) }
            setContentPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = "从 GitHub 安装"
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(Ui.TEXT_PRIMARY)
        })
        col.addView(TextView(this).apply {
            text = "输入 owner/repo 或完整仓库地址，通过官方 dsh plugin 在线安装。仅安装你信任的来源。"
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(5), 0, dp(10))
        })
        input = EditText(this).apply {
            hint = "例如 owner/repo"
            textSize = 14f
            setTextColor(Ui.TEXT_PRIMARY)
            setHintTextColor(Ui.TEXT_MUTED)
            background = Ui.rounded(this@PluginManagerActivity, Ui.SURFACE_INPUT, 14, Ui.withAlpha(Ui.OUTLINE, 0xCC))
            setPadding(dp(14), 0, dp(14), 0)
            setSingleLine(true)
            maxLines = 1
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            contentDescription = "GitHub 插件仓库地址"
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                    (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
                ) {
                    installFromRepo()
                    true
                } else false
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
        }
        col.addView(input)
        installBtn = Ui.button(this, "安装 / 更新", { installFromRepo() }, filled = true).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(10) }
            textSize = 14.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        col.addView(installBtn)
        card.addView(col)
        return card
    }

    // ── busy 锁 ───────────────────────────────────────────

    private fun guardBusy(): Boolean =
        if (busy) {
            toast("操作进行中，请稍候…")
            false
        } else true

    private fun setBusy(b: Boolean) {
        busy = b
        runOnUiThread {
            ui = ui.copy(busy = b, logExpanded = ui.logExpanded || b)
        }
    }

    private fun appendLog(m: String) {
        logSb.append("${System.currentTimeMillis() % 100000}\t$m\n")
        if (logSb.length > 20000) logSb.delete(0, logSb.length / 2)
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            ui = ui.copy(logText = logSb.toString())
        }
    }

    private fun copyLog() {
        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("插件管理日志", logSb.toString()))
        toast("已复制运行日志")
    }

    /** 后台线程安全版列表刷新。 */
    private fun refreshListSafe() {
        runOnUiThread { refreshList() }
    }

    // ── 健康检查 ──────────────────────────────────────────

    private data class BundledHealth(val dirExists: Boolean, val healthy: Boolean, val wired: Boolean, val srcOk: Boolean)

    /** 只许在后台线程调用（srcOk 的 tar 探测是重活，结果按 apkVer:id 缓存）。 */
    private fun healthOf(id: String): BundledHealth {
        val dir = File(pluginsDir(), id)
        val key = AssetSync.apkVersion(this).toString() + ":" + id
        val srcOk = srcAvailCache[key] ?: bundledSourceAvailable(id).also { srcAvailCache[key] = it }
        return BundledHealth(dir.isDirectory, bundleHealthy(dir), isWired(id), srcOk)
    }

    /** 目录健康：package.json 存在、可解析、name 非空（空壳损坏判定）。 */
    private fun bundleHealthy(dir: File): Boolean {
        val p = File(dir, "package.json")
        if (!p.isFile) return false
        val j = runCatching { JSONObject(p.readText()) }.getOrNull() ?: return false
        return j.optString("name").isNotBlank()
    }

    /** APK 内是否带有该插件的可用源：extra-plugins 直拷源，或 prebuilt.tgz 内 third_party 子树。 */
    private fun bundledSourceAvailable(id: String): Boolean {
        if (File(filesDir, "extra-plugins/$id/package.json").isFile) return true
        val tgz = File(filesDir, "prebuilt.tgz")
        if (!tgz.isFile) return false
        return runCatching {
            // v4.5 唯一 shell：内置 Termux bash
            val bash = TermuxRuntime.bashPath(this)
            if (!bash.isFile) return false
            val pb = ProcessBuilder(
                bash.absolutePath, "-c",
                "tar -tzf '${tgz.absolutePath}' './third_party/$id/package.json' 2>/dev/null | head -n 1"
            )
            pb.redirectErrorStream(true)
            val p = pb.start()
            val line = p.inputStream.bufferedReader().readLine()
            p.waitFor()
            !line.isNullOrBlank()
        }.getOrDefault(false)
    }

    /** 从内置源恢复单个插件目录：extra-plugins 直拷；否则 prebuilt.tgz 解包子树。 */
    private fun repairFromSource(id: String): Boolean {
        val dst = File(pluginsDir(), id)
        dst.deleteRecursively()
        val extraSrc = File(filesDir, "extra-plugins/$id")
        if (File(extraSrc, "package.json").isFile) {
            return runCatching {
                extraSrc.copyRecursively(dst, overwrite = true)
                bundleHealthy(dst)
            }.getOrDefault(false)
        }
        val tgz = File(filesDir, "prebuilt.tgz")
        if (!tgz.isFile) return false
        val tmp = File(filesDir, "tmp/repair-$id")
        tmp.deleteRecursively()
        tmp.mkdirs()
        val cmd = "tar -xzf '${tgz.absolutePath}' -C '${tmp.absolutePath}' './third_party/$id'"
        if (runProcess(cmd, baseEnv(), "解包 $id") != 0) return false
        val src = File(tmp, "third_party/$id")
        val ok = File(src, "package.json").isFile &&
            runCatching {
                src.copyRecursively(dst, overwrite = true)
                bundleHealthy(dst)
            }.getOrDefault(false)
        tmp.deleteRecursively()
        return ok
    }

    // ── 数据读取 ──────────────────────────────────────────

    private fun readBundles(): List<String> {
        return try {
            val j = JSONObject(profilePkg().readText())
            val arr = j.optJSONObject("dsh")?.optJSONObject("profile")?.optJSONArray("bundles") ?: return emptyList()
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
        } catch (t: Throwable) {
            emptyList()
        }
    }

    /** 装配判定：官方 dsh plugin add 后会在 profile node_modules 出现对应包。 */
    private fun isWired(d: String): Boolean {
        val nm = profileNm()
        if (File(nm, d).exists()) return true
        if (File(nm, "@dsh-external/$d").exists()) return true
        return readBundles().any { it == d || it == "@dsh-external/$d" }
    }

    private fun profileNm() = File(profileWebDir(), "node_modules")

    data class PluginInfo(val id: String, val name: String, val desc: String, val version: String)

    private fun readInstalledPlugin(name: String): PluginInfo? {
        val dir = resolvePackageDir(name) ?: return null
        val p = File(dir, "package.json")
        if (!p.exists()) return null
        return try {
            val j = JSONObject(p.readText())
            PluginInfo(
                name,
                j.optString("name", name),
                j.optString("description", "").take(80),
                j.optString("version", "?")
            )
        } catch (t: Throwable) {
            PluginInfo(name, name, "", "?")
        }
    }

    private fun resolvePackageDir(name: String): File? {
        if (File(profileNm(), name).isDirectory) return File(profileNm(), name)
        if (name.contains('/')) {
            val scoped = File(profileNm(), name.substringBefore('/') + "/" + name.substringAfter('/'))
            if (scoped.isDirectory) return scoped
        }
        return null
    }

    private fun readVersion(dir: String): String {
        val p = File(File(pluginsDir(), dir), "package.json")
        if (!p.exists()) return "?"
        return try {
            JSONObject(p.readText()).optString("version", "?")
        } catch (t: Throwable) {
            "?"
        }
    }

    /** 状态 pill 颜色显式映射（「已损坏」不得命中 contains(已) 变绿）。 */
    private fun statusColor(status: String): Int = when {
        status.contains("已装配") || status.contains("已安装") || status.contains("已连接") -> Ui.SUCCESS
        status.contains("损坏") || status.contains("缺失") -> Ui.DANGER
        status.contains("待") || status.contains("需") -> Ui.WARNING
        else -> Ui.TEXT_MUTED
    }

    // ── 操作：在线安装 ────────────────────────────────────

    private fun installFromRepo() {
        if (!guardBusy()) return
        val raw = repoInput.trim()
        val repo = parseRepo(raw)
        if (repo == null) {
            appendLog("仓库格式无效：$raw（应形如 owner/repo 或 https://github.com/owner/repo）")
            return
        }
        runDshPlugin(listOf("add", "github:$repo"), "安装 $repo")
    }

    private fun parseRepo(raw: String): String? {
        var r = raw.trim().removeSuffix("/").removeSuffix(".git")
        if (r.startsWith("github:")) r = r.removePrefix("github:")
        if (r.startsWith("https://github.com/")) r = r.removePrefix("https://github.com/")
        else if (r.startsWith("http://github.com/")) r = r.removePrefix("http://github.com/")
        if (r.startsWith("github.com/")) r = r.removePrefix("github.com/")
        val seg = r.split("/")
        if (seg.size < 2 || seg[0].isEmpty() || seg[1].isEmpty()) return null
        return "${seg[0]}/${seg[1]}"
    }

    // ── dsh plugin CLI ─────────────────────────────────────

    /** 同步执行 dsh plugin 子命令（阻塞；调用方负责线程与 busy）。 */
    private fun dshPluginSync(args: List<String>, label: String): Int {
        ensureHarnessTools()
        val cli = dshCliFile()
        if (!cli.exists()) {
            appendLog("   ✗ dsh 未安装（请先完成一次自动安装）")
            return -1
        }
        val node = File(File(nodeDir, "bin"), "node")
        val cmd = "${node.absolutePath} ${cli.absolutePath} plugin --profile web ${args.joinToString(" ")}"
        appendLog(">> $label …")
        appendLog("   $ ${cmd.replace(cli.absolutePath, "dsh")}")
        val code = runProcess(cmd, baseEnv(), label)
        appendLog(if (code == 0) "   ✓ $label 完成（exit=0）" else "   ✗ $label 失败（exit=$code）")
        return code
    }

    /** 异步包装（卸载/在线安装等独立操作）。 */
    private fun runDshPlugin(args: List<String>, label: String) {
        if (!guardBusy()) return
        setBusy(true)
        Thread {
            try {
                dshPluginSync(args, label)
                refreshListSafe()
            } catch (t: Throwable) {
                appendLog("$label 异常: ${t.message}")
            } finally {
                setBusy(false)
            }
        }.start()
    }

    /** 单个内置插件「装配」：目录健康但未注册进 profile。 */
    private fun wireBundled(id: String) {
        if (!guardBusy()) return
        setBusy(true)
        Thread {
            try {
                val path = File(pluginsDir(), id).absolutePath
                dshPluginSync(listOf("add", path), "装配 $id")
                refreshListSafe()
            } catch (t: Throwable) {
                appendLog("装配 $id 异常: ${t.message}")
            } finally {
                setBusy(false)
            }
        }.start()
    }

    /** 单个内置插件「修复/恢复」：清异常副本 → 从内置源恢复 → 注册进 profile。 */
    private fun repairSingle(id: String) {
        if (!guardBusy()) return
        setBusy(true)
        Thread {
            try {
                ensureHarnessTools()
                syncExtraPluginsSource()
                appendLog(">> 修复 $id …")
                if (!repairFromSource(id)) {
                    appendLog("   ✗ $id 恢复失败（无可用内置源或解包失败）")
                    return@Thread
                }
                val path = File(pluginsDir(), id).absolutePath
                dshPluginSync(listOf("add", path), "装配 $id")
                refreshListSafe()
            } catch (t: Throwable) {
                appendLog("修复 $id 异常: ${t.message}")
            } finally {
                setBusy(false)
            }
        }.start()
    }

    /** 重新装配内置插件：--plugins-only，不改 dsh 本体。 */
    private fun rewireBuiltins() {
        if (!guardBusy()) return
        ui = ui.copy(dialog = PluginConfirmUi(
            PluginConfirmKind.REWIRE, "重新装配内置插件",
            "跳过 npm 更新，仅重新装配全部内置插件与路由预设（--plugins-only）。继续？", "执行",
        ))
    }

    private fun acceptPluginDialog() {
        val request = ui.dialog ?: return
        ui = ui.copy(dialog = null)
        when (request.kind) {
            PluginConfirmKind.REWIRE -> executeRewireBuiltins()
            PluginConfirmKind.RESET -> executeResetBuiltins()
        }
    }

    private fun executeRewireBuiltins() {
        if (!guardBusy()) return
        setBusy(true)
        Thread {
            try {
                ensureHarnessTools()
                val code = rewireCore("重新装配")
                if (code == 0) appendLog("   ✓ 重新装配完成")
                refreshListSafe()
            } catch (t: Throwable) {
                appendLog("重新装配异常: ${t.message}")
            } finally { setBusy(false) }
        }.start()
    }

    /** 一键重置：同步源 → 修复异常副本 → 整体重新装配。 */
    private fun resetBuiltins() {
        if (!guardBusy()) return
        ui = ui.copy(dialog = PluginConfirmUi(
            PluginConfirmKind.RESET, "一键重置内置插件",
            "将清理损坏/缺失的插件副本并从 APK 内置源恢复，然后整体重新装配。\n不动 dsh 本体与已安装的在线扩展。继续？", "重置",
        ))
    }

    private fun executeResetBuiltins() {
        if (!guardBusy()) return
        setBusy(true)
        Thread {
            try {
                ensureHarnessTools()
                syncExtraPluginsSource()
                for (id in BUNDLED.sorted()) {
                    val h = healthOf(id)
                    val needsRepair = (!h.dirExists || !h.healthy) && h.srcOk
                    if (needsRepair) {
                        appendLog(">> 恢复 $id …")
                        appendLog(if (repairFromSource(id)) "   ✓ $id 已从内置源恢复" else "   ✗ $id 恢复失败")
                    } else if (h.dirExists && !h.healthy) {
                        appendLog("   ⚠ $id 损坏且无内置源可恢复，跳过")
                    }
                }
                val code = rewireCore("重置装配")
                appendLog(if (code == 0) "✓ 一键重置完成" else "✗ 重置装配失败（exit=$code），可再试或查看日志")
            } catch (t: Throwable) {
                appendLog("重置异常: ${t.message}")
            } finally {
                setBusy(false)
                refreshListSafe()
            }
        }.start()
    }

    /** 同步 assets 的 extra-plugins 源到 files（clearFirst 自愈坏拷贝）。 */
    private fun syncExtraPluginsSource() {
        val apkVer = AssetSync.apkVersion(this)
        val dest = File(filesDir, "extra-plugins")
        if (AssetSync.isSynced(this, "extra-plugins", "extra-plugins", dest, apkVer)) return
        try {
            if (AssetSync.copyAssetDir(this, "extra-plugins", dest, clearFirst = true)) {
                AssetSync.markSynced(this, "extra-plugins", "extra-plugins", apkVer)
                appendLog("   extra-plugins 源已同步（${dest.walkTopDown().count { it.isFile }} 个文件）")
            }
        } catch (t: Throwable) {
            appendLog("   WARN extra-plugins 同步失败：${t.message}")
        }
    }

    /** --plugins-only 核心（供「重新装配」与「一键重置」复用）。 */
    private fun rewireCore(label: String): Int {
        val apkVer = AssetSync.apkVersion(this)
        val installScript = File(filesDir, "install-dsh.mjs")
        if (!AssetSync.copyAsset(this, "install-dsh.mjs", installScript) && !installScript.exists()) {
            appendLog("   ✗ $label 失败：install-dsh.mjs 缺失")
            return -1
        }
        val prebuilt = File(filesDir, "prebuilt.tgz")
        if (AssetSync.isSynced(this, "prebuilt", "prebuilt.tgz", prebuilt, apkVer)) {
            appendLog("   内置插件源已是最新，跳过复制")
        } else if (AssetSync.copyAsset(this, "prebuilt.tgz", prebuilt)) {
            AssetSync.markSynced(this, "prebuilt", "prebuilt.tgz", apkVer)
            appendLog("   内置插件源 ${prebuilt.length() / 1024 / 1024}MB")
        } else {
            appendLog("   WARN 无法复制 prebuilt.tgz，继续使用已有源")
        }
        val node = File(File(nodeDir, "bin"), "node")
        val cmd = "${node.absolutePath} ${installScript.absolutePath} --plugins-only"
        val env = baseEnv().apply {
            put("DSH_PREFIX", dshPrefix().absolutePath)
            put("DSH_PROFILE", "web")
            put("DSH_PREBUILT", prebuilt.absolutePath)
            put("DSH_PLUGINS_DIR", pluginsDir().absolutePath)
            put("DSH_APK_VER", apkVer.toString())
        }
        return runProcess(cmd, env, label)
    }

    /** 卸载：官方 dsh plugin --profile web remove <package>。 */
    private fun uninstall(name: String) {
        runDshPlugin(listOf("remove", name), "卸载 $name")
    }

    /** 确保内置 Termux 与 Harness 工具就绪，失败仅记录不中断插件操作。 */
    private fun ensureHarnessTools() {
        try {
            if (!TermuxRuntime.isReady(this)) {
                appendLog(">> 准备内置 Termux 环境…")
                TermuxRuntime.ensureExtracted(this) { appendLog(it) }
            }
            TermuxRuntime.ensureHarnessTools(this) { appendLog(it) }
        } catch (t: Throwable) {
            appendLog("WARN ensureHarnessTools: ${t.message}")
        }
    }

    private fun baseEnv(): MutableMap<String, String> {
        val tools = File(filesDir, ".tools")
        val termux = File(filesDir, "termux/usr")
        // 基底环境统一来自 TermuxEnv（架构方案 P0-1）：HOME 用 filesDir（gitconfig 所在）、
        // TMPDIR 用 files/tmp、PATH 在 node/bin 后插入 pnpm 工具目录
        val env = TermuxEnv.childShellEnv(
            this,
            home = filesDir,
            tmpDir = File(filesDir, "tmp"),
            extraPath = listOf(
                File(tools, "bin").absolutePath,
                File(tools, "lib/node_modules/.bin").absolutePath,
            ),
        ).toMutableMap()
        val gitConfig = File(filesDir, ".gitconfig")
        if (!gitConfig.exists()) gitConfig.writeText("")
        env["GIT_EXEC_PATH"] = File(termux, "libexec/git-core").absolutePath
        env["GIT_CONFIG_NOSYSTEM"] = "1"
        env["GIT_CONFIG_GLOBAL"] = gitConfig.absolutePath
        env["TMP"] = env.getValue("TMPDIR")
        env["TEMP"] = env.getValue("TMPDIR")
        return env
    }

    private fun runProcess(cmd: String, env: Map<String, String>, label: String): Int {
        appendLog("   $ $cmd")
        return try {
            // v4.5 唯一 shell：内置 Termux bash
            val bash = TermuxRuntime.bashPath(this)
            if (!bash.isFile) {
                appendLog("   ✗ 内置 Termux 未就绪，命令未执行")
                return -1
            }
            val pb = ProcessBuilder(bash.absolutePath, "-c", cmd)
            pb.redirectErrorStream(true)
            // 可写工作目录：插件健康检查/重置命令的相对路径操作不受 cwd=/ 影响
            pb.directory(File(filesDir, "tmp").apply { mkdirs() })
            val e = pb.environment()
            env.forEach { (k, v) -> e[k] = v }
            val p = pb.start()
            val sb = StringBuilder()
            p.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    sb.append(line).append('\n')
                    if (sb.length > 4000) { appendLog(sb.toString()); sb.setLength(0) }
                }
            }
            val code = p.waitFor()
            if (sb.isNotEmpty()) appendLog(sb.toString())
            appendLog("   exit=$code ($label)")
            code
        } catch (t: Throwable) {
            appendLog("   $label 执行异常: ${t.message}")
            -1
        }
    }

    /** 重启 dsh：杀 node 后快速启动（秒级）。 */
    private fun restartFlow() {
        if (!guardBusy()) return
        setBusy(true)
        appendLog(">> 重启 dsh 服务（快速启动，不做安装）…")
        thread {
            DshFlow.killAllNode(this) { appendLog(it) }
            Thread.sleep(1500)
            runOnUiThread {
                DshFlow.launch(
                    this, DshFlow.Mode.START_ONLY,
                    onLog = { appendLog(it) },
                    onDone = { ok ->
                        setBusy(false)
                        refreshServiceState()
                        appendLog(if (ok) "✓ dsh 已重启（http://127.0.0.1:${DshFlow.WEB_PORT}）" else "✗ 重启失败，详见上方日志")
                    }
                )
            }
        }
    }
}

/** 插件行动作，由 Activity 映射回原有安装/修复实现。 */
internal enum class PluginRowAction { NONE, REPAIR, WIRE, UNINSTALL }

internal data class PluginRowUi(
    val id: String,
    val title: String,
    val description: String,
    val version: String,
    val status: String,
    val action: PluginRowAction,
)

internal data class PluginManagerUiState(
    val ready: Boolean = true,
    val loading: Boolean = false,
    val serviceUp: Boolean = false,
    val bundledCount: Int = 0,
    val extraCount: Int = 0,
    val issues: List<String> = emptyList(),
    val builtins: List<PluginRowUi> = emptyList(),
    val presetOk: Boolean = false,
    val extras: List<PluginRowUi> = emptyList(),
    val busy: Boolean = false,
    val logExpanded: Boolean = false,
    val logText: String = "",
    val dialog: PluginConfirmUi? = null,
)

internal enum class PluginConfirmKind { REWIRE, RESET }

internal data class PluginConfirmUi(val kind: PluginConfirmKind, val title: String, val message: String, val confirmText: String)
