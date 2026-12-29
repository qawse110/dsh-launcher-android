package com.dsh.launcher.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.dsh.launcher.ui.miuix.components.setMiuixContent
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*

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
            "dsh-android-control",
        )
        val BUNDLED_DESC = mapOf(
            "dsh-web-mobile" to "移动端界面适配：抽屉、手势、键盘、返回与平板兼容（上游 dsh-web-mobile）",
            "dsh-net-proxy" to "为联网工具配置独立代理，适配无法使用系统 VPN 的场景",
            "dsh-status-bridge" to "把 DSH 运行状态显示在悬浮窗与通知中",
            "dsh-android-links" to "将共享存储软链到 dsh home，方便浏览工作区文件",
            "dsh-advisor-mobile-patch" to "顾问插件移动端界面补丁：修复竖屏设置行挤压、横向溢出并增大触控目标",
            "dsh-android-control" to "手机操控（实验）：AI 经 phone_run_code 读屏/手势/输入；默认关闭，按应用原生确认，Root/Shizuku shell 每条确认",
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

    private val logSb = StringBuilder()
    private var logExpanded = false

    @Volatile
    private var busy = false
    private var ui by androidx.compose.runtime.mutableStateOf(PluginManagerUiState())
    private var repoInput by androidx.compose.runtime.mutableStateOf("")

    /** 列表代数：异步健康检查回填前校验，避免旧结果覆盖新一轮刷新。 */
    @Volatile
    private var listGeneration = 0
    /** 在线扩展当前来源（来自 profile dependencies），仅用于版本检查与更新执行。 */
    @Volatile
    private var installedSources: Map<String, PluginUpdateLogic.DependencySource> = emptyMap()
    /** 更新检查代数：旧网络响应/旧扫描不得覆盖新列表或取消的操作。 */
    @Volatile
    private var updateGeneration = 0
    private var pendingUpdateTargets: List<PluginUpdateLogic.DependencySource> = emptyList()
    private var pendingCatalogId: String? = null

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
        super.onCreate(savedInstanceState)
        setMiuixContent {
            com.dsh.launcher.ui.miuix.components.MiuixPluginManagerScreen(
                state = ui,
                repoInput = repoInput,
                onRepoChange = { repoInput = it },
                onBack = { finish() },
                onRefresh = { onManualRefresh() },
                onCheckUpdates = { onCheckUpdates() },
                onUpdatePlugin = { id -> requestUpdate(id) },
                onUpdateAll = { requestUpdateAll() },
                onInstallCatalog = { id -> requestInstallCatalog(id) },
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

    private fun toast(msg: String) { com.dsh.launcher.ui.miuix.components.MiuixFeedback.show(msg) }

    // ── UI 构建 ───────────────────────────────────────────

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
        ++updateGeneration

        // 未就绪 → 引导卡
        if (!pluginsDir().exists()) {
            ui = ui.copy(ready = false, loading = false)
            return
        }

        // 骨架先上屏；重活（prebuilt.tgz 的 tar 探测等）全部移到后台——
        // 此前在主线程同步扫描曾把主线程卡过 ANR 阈值，被 ColorOS 直接杀进程（表现为闪退）
        ui = ui.copy(ready = true, loading = true)

        thread(name = "plugin-health-scan") {
            // 每次扫描前对账 Weave 配套插件（Weave 在则补装并排最后，移除则清理）；
            // 任何失败都只入日志，不阻塞列表扫描。
            try { reconcileWeaveCompanion() } catch (t: Throwable) { appendLog("WARN Weave 配套插件对账异常：" + t.message) }
            val bundled = BUNDLED.sorted().map { id -> Triple(id, healthOf(id), readVersion(id)) }
            val presetOk = listOf("router-spec", "router-standard").any { File(presetsRoot(), it).exists() }
            val dependencies = readDependencies()
            val extras = readBundles()
                .filter { name -> name !in BASE_BUNDLES && BUNDLED.none { d -> name == d || name == "@dsh-external/$d" } }
                .mapNotNull { name -> readInstalledPlugin(name, dependencies[name].orEmpty()) }
            val issues = mutableListOf<Pair<String, String>>()
            for ((id, h, _) in bundled) when {
                !h.dirExists -> issues.add(id to "目录缺失")
                !h.healthy -> issues.add(id to "副本损坏")
                !h.wired -> issues.add(id to "未装配")
            }
            if (!presetOk) issues.add(PRESET_DIR to "未安装")

            runOnUiThread {
                if (isFinishing || isDestroyed || gen != listGeneration) return@runOnUiThread
                renderList(bundled, presetOk, extras, issues, dependencies)
            }
        }
    }

    /** 数据就绪后的完整渲染（主线程，纯视图构建无 IO）。 */
    private fun renderList(
        bundled: List<Triple<String, BundledHealth, String>>,
        presetOk: Boolean,
        extras: List<PluginInfo>,
        issues: List<Pair<String, String>>,
        dependencies: Map<String, String>,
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
        val sources = extras.associate { it.id to PluginUpdateLogic.dependencySource(it.id, dependencies[it.id].orEmpty()) }
        installedSources = sources
        val extraRows = extras.map { info ->
            val src = sources.getValue(info.id)
            val initial = when (src.kind) {
                PluginUpdateLogic.SourceKind.NPM -> PluginUpdateUi.Checking
                PluginUpdateLogic.SourceKind.GITHUB -> PluginUpdateUi.Checking
                PluginUpdateLogic.SourceKind.LOCAL -> PluginUpdateUi.Skipped(src.reason.ifBlank { "本地/随包来源，不跟 npm 更新" })
                PluginUpdateLogic.SourceKind.UNSUPPORTED -> PluginUpdateUi.Skipped(src.reason.ifBlank { "来源不支持自动更新" })
            }
            PluginRowUi(info.id, PluginDisplay.title(info.name), info.desc, info.version, "已装配", PluginRowAction.UNINSTALL, update = initial)
        }
        // 可选预装目录只按当前依赖实时判断：首装跳过/失败或后来卸载的项都重新可安装。
        val catalogRows = PreinstallCatalog.missingFrom(dependencies.keys).map { item ->
            val target = if (item.source == PreinstallSource.GITHUB) "GitHub · " + (item.githubRepo ?: "") + " 默认分支最新提交（安装时解析）" else "npm · " + item.packageName + "@latest（安装时解析）"
            PluginRowUi(item.packageName, item.title, item.summary + "\n" + target, "未安装", "可选", PluginRowAction.INSTALL)
        }
        ui = ui.copy(
            ready = true, loading = false, bundledCount = bundled.size, extraCount = extras.size,
            builtins = rows, presetOk = presetOk, extras = extraRows, catalogAvailable = catalogRows,
            issues = issues.map { (id, why) -> PluginDisplay.title(id) + "：" + why },
            updatesChecking = sources.values.any { it.isNpm || it.isGithub },
        )
        startUpdateCheck(entries = extras, sources = sources)
    }

    /** 后台联网检查 npm latest / GitHub HEAD；并发上限4，逐项回填且旧 generation 的结果直接丢弃。 */
    private fun startUpdateCheck(entries: List<PluginInfo>, sources: Map<String, PluginUpdateLogic.DependencySource>) {
        val gen = updateGeneration
        val targets = sources.filterValues { it.isNpm || it.isGithub }
        if (targets.isEmpty()) return
        val versions = entries.associate { it.id to it.version }
        val lockFile = File(profileWebDir(), "pnpm-lock.yaml")
        val lockText = runCatching { if (lockFile.isFile) lockFile.readText() else "" }.getOrDefault("")
        thread(name = "plugin-update-check") {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
            val latch = java.util.concurrent.CountDownLatch(targets.size)
            for ((id, src) in targets) {
                pool.execute {
                    val status: PluginUpdateUi = try {
                        when (src.kind) {
                            PluginUpdateLogic.SourceKind.NPM -> {
                                val installed = versions[id] ?: "?"
                                if (PluginUpdateLogic.parseSemver(installed) == null) PluginUpdateUi.Failed("已安装版本无法比较")
                                else {
                                    val release = PluginReleaseSource.resolveNpm(id)
                                    if (PluginUpdateLogic.npmHasUpdate(installed, release.version))
                                        PluginUpdateUi.Available("v" + release.version, "当前 v" + installed + " → 最新 v" + release.version)
                                    else PluginUpdateUi.UpToDate("已是最新 v" + installed)
                                }
                            }
                            PluginUpdateLogic.SourceKind.GITHUB -> {
                                val installed = src.pinnedCommit ?: PluginUpdateLogic.lockedGitCommit(lockText, id)
                                val release = PluginReleaseSource.resolveGithubHead(src.coordinate)
                                when {
                                    installed == null -> PluginUpdateUi.Available(release.commit.take(7), "无法确认当前提交，可重新安装最新提交 " + release.commit.take(7))
                                    installed == release.commit -> PluginUpdateUi.UpToDate("已是最新提交 " + installed.take(7))
                                    PluginUpdateLogic.gitHasUpdate(installed, release.commit) -> PluginUpdateUi.Available(release.commit.take(7), "当前 " + installed.take(7) + " → 最新 " + release.commit.take(7))
                                    else -> PluginUpdateUi.Failed("无法比较已安装提交与最新提交")
                                }
                            }
                            else -> PluginUpdateUi.Skipped(src.reason)
                        }
                    } catch (t: Throwable) {
                        PluginUpdateUi.Failed((t.message ?: t.javaClass.simpleName).take(180))
                    }
                    latch.countDown()
                    runOnUiThread {
                        if (isFinishing || isDestroyed || gen != updateGeneration) return@runOnUiThread
                        val next = ui.extras.map { row -> if (row.id == id) row.copy(update = status) else row }
                        ui = ui.copy(extras = next, updatesChecking = next.any { it.update is PluginUpdateUi.Checking })
                    }
                }
            }
            runCatching { latch.await() }
            pool.shutdown()
        }
    }

    private fun onCheckUpdates() {
        if (busy) {
            toast("操作进行中，请稍候…")
            return
        }
        refreshServiceState()
        refreshList()
        toast("正在重新检查在线扩展更新…")
    }

    private fun requestUpdate(id: String) {
        if (guardBusy()) {
            val src = installedSources[id] ?: return
            val row = ui.extras.firstOrNull { it.id == id } ?: return
            if (row.update !is PluginUpdateUi.Available) return
            pendingUpdateTargets = listOf(src)
            ui = ui.copy(dialog = PluginConfirmUi(
                PluginConfirmKind.UPDATE_ONE, "更新 " + PluginDisplay.title(row.title) + "？",
                "将重新解析并直接安装最新版本/最新 GitHub 提交。仅本次操作放开 pnpm 默认发布冷却期，可安装刚发布的版本；不修改全局配置，依赖构建脚本审批与 DSH 版本兼容检查仍然生效，因此仍可能安装失败。\n更新完成后需重启 DSH 才能加载新版本。继续？", "更新",
            ))
        }
    }

    private fun requestUpdateAll() {
        if (!guardBusy()) return
        val candidates = ui.extras.filter { it.update is PluginUpdateUi.Available }
        val targets = candidates.mapNotNull { installedSources[it.id] }
        if (targets.isEmpty()) {
            toast("当前没有可更新的在线扩展")
            return
        }
        pendingUpdateTargets = targets
        ui = ui.copy(dialog = PluginConfirmUi(
            PluginConfirmKind.UPDATE_ALL, "全部更新到最新版（" + targets.size + " 项）",
            "将依次重新解析并安装 " + targets.size + " 个在线扩展的最新版本/默认分支最新提交。仅更新子进程放开 pnpm 默认发布冷却期，可安装刚发布的版本；不修改全局配置，依赖构建脚本审批与 DSH 版本兼容检查仍然生效，失败项保留并继续其余项。\n更新完成后需重启 DSH 才能加载新版本。继续？", "全部更新",
        ))
    }

    private fun requestInstallCatalog(id: String) {
        if (!guardBusy()) return
        val item = PreinstallCatalog.find(id) ?: return
        if (readDependencies().containsKey(item.packageName)) {
            toast(item.title + " 已安装，无需重复安装")
            refreshList()
            return
        }
        pendingCatalogId = item.packageName
        ui = ui.copy(dialog = PluginConfirmUi(
            PluginConfirmKind.INSTALL_CATALOG, "安装 " + item.title + "？",
            "将重新解析并直接安装最新版本/默认分支最新 GitHub 提交；仅本次操作放开 pnpm 默认发布冷却期，可安装刚发布的版本。依赖构建脚本审批、可信度/异常来源与 DSH 兼容检查仍然生效，不修改全局配置，因此安装仍可能被保护拦截。\n安装完成后需重启 DSH 才能加载新插件。继续？", "安装",
        ))
    }

    /** 后续在插件页安装首装未选的可选目录项，复用 PreinstallManager 的最新版解析与保护边界。 */
    private fun executeCatalogInstall(id: String) {
        if (!guardBusy()) return
        val item = PreinstallCatalog.find(id) ?: return
        pendingCatalogId = null
        val wasUp = ui.serviceUp
        setBusy(true)
        ui = ui.copy(catalogNotice = null)
        thread(name = "plugin-catalog-install") {
            var status = PreinstallStatus.FAILED
            var failure: String? = null
            try {
                appendLog(">> 插件页安装可选预装项：" + item.title + "（仅放开 pnpm 发布冷却期，其余保护保持）")
                ensureHarnessTools()
                val result = PreinstallManager.installCatalogNow(this, nodeDir, baseEnv(), item.packageName, onLog = { appendLog(it) }, onState = { appendLog("   $it") })
                status = result.status
                if (status != PreinstallStatus.FAILED) {
                    runCatching { PreinstallStore.markInstalled(this, item.packageName) }
                        .onFailure { appendLog("WARN 预装历史对账失败：" + (it.message ?: it.javaClass.simpleName)) }
                    val actual = runCatching { readInstalledPlugin(item.packageName)?.version }.getOrNull()
                    if (!actual.isNullOrBlank()) appendLog("   实际清单版本：$actual")
                }
            } catch (t: Throwable) {
                failure = (t.message ?: t.javaClass.simpleName).take(180)
                appendLog("FAIL [catalog] " + item.title + " 安装异常：" + failure)
            }
            val installed = status == PreinstallStatus.INSTALLED
            val already = status == PreinstallStatus.ALREADY_PRESENT
            val ok = installed || already
            val notice = when {
                installed && wasUp -> "已安装 " + item.title + "，重启 DSH 后生效"
                installed -> "已安装 " + item.title + "，启动 DSH 后加载"
                already -> item.title + " 已存在，无需重复安装"
                else -> "安装失败：" + item.title + " 保持未安装" + (failure?.let { "（" + it + "）" } ?: "，详见日志/确认网络与保护提示")
            }
            appendLog((if (ok) "OK [catalog] " else "FAIL [catalog] ") + notice)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) ui = ui.copy(catalogNotice = notice, restartNeeded = ui.restartNeeded || (installed && wasUp))
            }
            setBusy(false)
            if (ok) runCatching { reconcileWeaveCompanion() }
            refreshListSafe()
        }
    }
    private fun executeUpdates(targets: List<PluginUpdateLogic.DependencySource>) {
        if (!guardBusy() || targets.isEmpty()) return
        val wasUp = ui.serviceUp
        setBusy(true)
        ui = ui.copy(updateNotice = null)
        thread(name = "plugin-updates") {
            var okCount = 0
            var failCount = 0
            try {
                appendLog(">> 更新在线扩展（" + targets.size + " 项）：仅放开 pnpm 发布冷却期")
                ensureHarnessTools()
                val cli = dshCliFile()
                val node = File(File(nodeDir, "bin"), "node")
                if (!cli.isFile) {
                    appendLog("   ✗ dsh 未安装（请先完成一次自动安装）")
                    failCount = targets.size
                } else {
                    val results = PluginUpdateManager.runSelected(targets, runner = { plan, label ->
                        val cmd = node.absolutePath + " " + cli.absolutePath + " plugin --profile web " + plan.args.joinToString(" ")
                        val env = baseEnv()
                        // 只放开最低发布年龄；pnpm 的构建审批、可信度/异常来源和 DSH 兼容性保持默认拦截。
                        env.putAll(plan.env)
                        val code = runProcess(cmd, env, label)
                        if (code == 0) {
                            val actual = readInstalledPlugin(plan.packageName)?.version
                            appendLog("   已安装：" + plan.target + (if (!actual.isNullOrBlank()) "（清单版本 " + actual + "）" else "（Git 提交以完整 SHA 固定）"))
                        }
                        code
                    }, onLog = { appendLog(it) })
                    okCount = results.count { it.second }
                    failCount = results.count { !it.second }
                }
            } catch (t: Throwable) {
                appendLog("更新异常：" + (t.message ?: t.javaClass.simpleName))
                failCount += targets.size - okCount
            } finally {
                val notice = when {
                    okCount > 0 && failCount > 0 -> "已更新 " + okCount + " 项，失败 " + failCount + " 项；失败项保持原版本，详见日志"
                    okCount > 0 -> "已更新 " + okCount + " 项" + (if (wasUp) "，重启 DSH 后生效" else "")
                    else -> "更新失败（" + failCount + " 项），原版本保持不变，详见日志"
                }
                appendLog(if (okCount > 0) "OK [update] " + notice else "FAIL [update] " + notice)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        ui = ui.copy(updateNotice = notice, restartNeeded = ui.restartNeeded || (okCount > 0 && wasUp))
                    }
                }
                setBusy(false)
                runCatching { reconcileWeaveCompanion() }
                refreshListSafe()
            }
        }
    }

    /** 健康检测期间的概览占位。 */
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

    data class PluginInfo(val id: String, val name: String, val desc: String, val version: String, val dependencySpec: String = "")

    private fun readDependencies(): Map<String, String> {
        return try {
            val deps = JSONObject(profilePkg().readText()).optJSONObject("dependencies") ?: return emptyMap()
            deps.keys().asSequence().associateWith { deps.optString(it, "") }
        } catch (_: Throwable) { emptyMap() }
    }

    private fun readInstalledPlugin(name: String, dependencySpec: String = ""): PluginInfo? {
        val dir = resolvePackageDir(name) ?: return null
        val p = File(dir, "package.json")
        if (!p.exists()) return null
        return try {
            val j = JSONObject(p.readText())
            PluginInfo(
                name,
                j.optString("name", name),
                j.optString("description", "").take(80),
                j.optString("version", "?"), dependencySpec
            )
        } catch (t: Throwable) {
            PluginInfo(name, name, "", "?", dependencySpec)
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
            PluginConfirmKind.UPDATE_ONE, PluginConfirmKind.UPDATE_ALL -> executeUpdates(pendingUpdateTargets)
            PluginConfirmKind.INSTALL_CATALOG -> pendingCatalogId?.let { executeCatalogInstall(it) }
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

    /**
     * Weave 配套保护插件对账：后台线程调用；复用官方 dsh plugin CLI 与当前日志输出。
     * DshFlow 在首装/启动前也会调用同一同步器，这里是插件管理页操作后的即时自维护。
     */
    private fun reconcileWeaveCompanion() {
        if (!dshCliFile().exists() || !profilePkg().isFile) return
        WeaveCompanionSync.reconcile(
            ctx = this,
            runPlugin = { args, label -> dshPluginSync(args, label) },
            log = { message -> appendLog(message) },
        )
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
                        if (ok && ui.restartNeeded) ui = ui.copy(restartNeeded = false, updateNotice = "DSH 已重启，更新后的插件已加载")
                        appendLog(if (ok) "✓ dsh 已重启（http://127.0.0.1:${DshFlow.WEB_PORT}）" else "✗ 重启失败，详见上方日志")
                    }
                )
            }
        }
    }
}

/** 插件行动作，由 Activity 映射回原有安装/修复实现。 */
internal enum class PluginRowAction { NONE, REPAIR, WIRE, UNINSTALL, INSTALL }

internal sealed interface PluginUpdateUi {
    data object None : PluginUpdateUi
    data object Checking : PluginUpdateUi
    data class UpToDate(val detail: String) : PluginUpdateUi
    data class Available(val targetLabel: String, val detail: String) : PluginUpdateUi
    data class Skipped(val reason: String) : PluginUpdateUi
    data class Failed(val reason: String) : PluginUpdateUi
}

internal data class PluginRowUi(
    val id: String,
    val title: String,
    val description: String,
    val version: String,
    val status: String,
    val action: PluginRowAction,
    val update: PluginUpdateUi = PluginUpdateUi.None,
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
    val catalogAvailable: List<PluginRowUi> = emptyList(),
    val catalogNotice: String? = null,
    val updatesChecking: Boolean = false,
    val updateNotice: String? = null,
    val restartNeeded: Boolean = false,
    val busy: Boolean = false,
    val logExpanded: Boolean = false,
    val logText: String = "",
    val dialog: PluginConfirmUi? = null,
)

internal enum class PluginConfirmKind { REWIRE, RESET, UPDATE_ONE, UPDATE_ALL, INSTALL_CATALOG }

internal data class PluginConfirmUi(val kind: PluginConfirmKind, val title: String, val message: String, val confirmText: String)
