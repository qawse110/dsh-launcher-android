package com.dsh.launcher.core

import android.content.Context
import android.content.Intent
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

/**
 * dsh 启动流程引擎（无 UI 依赖）。
 *
 * 从 ConsoleActivity 抽出，供两条入口复用同一份逻辑：
 * - 主界面自动启动流：首次启动 = 安装→启动→自动打开 WebUI；后续 = 启动→打开；
 * - 命令控制台手动触发（dsh / dsh_install / dsh_start extras）。
 *
 * 阶段（安装+启动全流程）：
 *   1) 确保内置 node 解压
 *   2) 复制 assets 内 install-dsh.mjs + prebuilt.tgz + extra-plugins（内置插件源）
 *   3) 官方 npm 安装/更新 @deepseek-ai/dsh，并用 `dsh plugin --profile web add` 装配内置插件
 *   4) 执行 stub-dsh.mjs（Android 兼容修复），后台启动 dsh web 并等待 HTTP 就绪
 *
 * 通过 onLog / onState / onDone 回调向调用方输出；busy 时幂等拒绝重复触发。
 *
 * v4.5 唯一环境：所有命令一律经内置 Termux bash 执行（完整 Linux 用户态），
 * 未就绪时自动准备、不再回退系统 sh；并为全部子进程指定可写工作目录，
 * 修复应用进程默认 cwd=/ 导致的相对路径 EACCES（「路径权限不足」的主要来源）。
 */
object DshFlow {

    enum class Mode { INSTALL_AND_START, INSTALL_ONLY, START_ONLY }

    /** 单 owner 闸门：线程异常终止可自愈，过期 owner 不会误清下一轮占用。 */
    internal val launchGate = FlowGate()
    /** 串行化正常启动与发布参数重启，保证 kill 不会发生在另一个流程持闸门时。 */
    private val publishRestartLock = Any()

    /** 是否有启动/安装流程正在执行（崩溃循环回滚判定用它避免抢跑）。 */
    fun isBusy(): Boolean = launchGate.isBusy()

    private const val INSTALL_TIMEOUT_SEC = 18L * 60
    private const val STUB_TIMEOUT_SEC = 5L * 60
    private const val LAUNCHER_TIMEOUT_SEC = 30L

    const val WEB_PORT = 3080

    /** 兼容旧调用点；实际版本由 asset dsh-runtime.json 单一来源提供。 */
    fun pinnedDshTag(ctx: Context): String = DshRuntimeSpec.get(ctx).dshVersion

    private fun bundleKey(ctx: Context): String {
        val spec = DshRuntimeSpec.get(ctx)
        return "${AssetSync.apkVersion(ctx)}:${spec.dshVersion}:r${spec.adapterRevision}"
    }

    /** 本次安装的 APK 是否尚未完成对应运行时/内置插件的完整装配（冷启动据此优先升级）。 */
    fun isRuntimeBundlePending(ctx: Context): Boolean =
        MarkerStore.get(ctx, "runtime-bundle-applied") != bundleKey(ctx)

    /** 统一日志文件名（files/logs/ 下，见 [FileLog]）。 */
    const val FLOW_LOG = "flow.log"
    const val WEB_LOG = "web.log"

    /** web 启动脚本模板（assets 内，@TOKENS@ 由 [TermuxEnv] 渲染）。 */
    private const val WEB_LAUNCHER_TPL = "web-launcher.sh.tpl"

    /** 模板资产读取失败时的兜底内联模板（内容与 tpl 保持一致）。 */
    private val DEFAULT_WEB_LAUNCHER_TPL = """
        #!/data/user/0/com.dsh.launcher/t/usr/bin/bash
        @EXPORTS@
        cd "@HOME@" || exit 1
        nohup @NODE_CMD@ > "@LOG_FILE@" 2>&1 &
        echo DSH_WEB_PID=${'$'}!
        """.trimIndent()

    fun dshCli(ctx: Context): File =
        File(File(ctx.filesDir, "dsh-prefix"), "node_modules/@deepseek-ai/dsh/lib/bin.js")

    /** dsh 是否已安装（官方 CLI 存在）。 */
    fun isInstalled(ctx: Context): Boolean = dshCli(ctx).exists()

    /** dsh web 是否已在运行（HTTP 真正可访问）。 */
    /**
     * 端口有 HTTP 响应且（提供 ctx 时）监听者不是其他 uid，才视为本启动器的服务在运行。
     * 不传 ctx 的旧调用保持纯探测语义；界面与冷启动路由传入 ctx 防止误认其他应用。
     */
    fun isWebUp(ctx: Context? = null): Boolean {
        if (!httpResponds(WEB_PORT)) return false
        if (ctx == null) return true
        return runCatching {
            PortConflictGuard.foreignListenersOnDevice(WEB_PORT, android.os.Process.myUid().toLong()).isEmpty()
        }.getOrDefault(true)
    }

    /**
     * 异步执行启动流程。同一时刻只允许一个流程（幂等）。
     * @param onLog   日志行（任意线程）
     * @param onState 阶段状态短语（任意线程，可空）
     * @param onDone  流程结束，参数=是否成功（任意线程，可空）
     */
    fun launch(
        context: Context,
        mode: Mode,
        onLog: (String) -> Unit,
        onState: ((String) -> Unit)? = null,
        onDone: ((Boolean) -> Unit)? = null,
        forceFullInstall: Boolean = false
    ): Boolean = synchronized(publishRestartLock) {
        val ctx = context.applicationContext
        if (!launchGate.tryAcquire()) {
            onLog(">> 已有启动流程在执行中，忽略本次触发")
            onDone?.invoke(false)
            return false
        }
        var worker: Thread? = null
        try {
            worker = Thread({
                var ok = false
                try {
                    ok = runFlow(ctx, mode, forceFullInstall, onLog, onState)
                } catch (t: Throwable) {
                    AppLog.e("DshFlow", "flow failed: " + (t.message ?: t.toString()))
                    onLog("FAIL: ${t.message}")
                    onState?.invoke(if (mode == Mode.INSTALL_ONLY) "出错" else "启动失败")
                } finally {
                    // 流程结束一次性导出流程日志到共享目录（替代旧的逐行 /sdcard 双写）
                    FileLog.exportToShared(ctx, FLOW_LOG)
                    // 先释放闸门，再通知 UI；onDone 抛错也不会把后续启动锁死。
                    launchGate.release(Thread.currentThread())
                    runCatching { onDone?.invoke(ok) }
                }
            }, "dsh-flow-${mode.name.lowercase()}")
            launchGate.attach(worker)
            worker.start()
            return true
        } catch (t: Throwable) {
            // 连线程都创建/启动不了（如资源耗尽）：必须撤销闸门，否则整个进程永久 busy。
            worker?.let { launchGate.release(it) } ?: launchGate.abortAcquire()
            AppLog.e("DshFlow", "launch worker failed: ${t.message ?: t.toString()}")
            onLog("FAIL: 无法启动后台流程：${t.message ?: t.toString()}")
            onState?.invoke(if (mode == Mode.INSTALL_ONLY) "出错" else "启动失败")
            runCatching { onDone?.invoke(false) }
            return false
        }
    }

    /** 流程主体（阻塞，后台线程调用）。 */
    private fun runFlow(ctx: Context, mode: Mode, forceFullInstall: Boolean, onLog: (String) -> Unit, onState: ((String) -> Unit)?): Boolean {
        // 统一文件日志：files/logs/flow.log（可读时间戳 + 自动轮转）；
        // 共享目录改为流程结束时一次性导出，不再逐行双写 /sdcard
        FileLog.reset(ctx, FLOW_LOG)
        // 资产清理：v4.7 前散落在 files 根的旧日志（新位置见 FileLog）
        runCatching { File(ctx.filesDir, "dsh-flow.log").delete() }
        runCatching { File(ctx.filesDir, "dsh-web.log").delete() }
        fun fl(msg: String) {
            FileLog.log(ctx, FLOW_LOG, msg)
            onLog(msg)
        }

        startKeepAlive(ctx)
        onState?.invoke(
            when (mode) {
                Mode.INSTALL_ONLY -> "安装/更新中…"
                Mode.START_ONLY -> "启动 dsh…"
                Mode.INSTALL_AND_START -> "启动 dsh 安装…"
            }
        )
        fl(
            when (mode) {
                Mode.INSTALL_ONLY -> ">> 安装/更新模式（完成后不启动 web）…"
                Mode.START_ONLY -> ">> 仅启动模式（跳过安装/装配）…"
                Mode.INSTALL_AND_START -> ">> 安装+启动模式…"
            }
        )

        val nodeDir = NodeRuntime.ensureExtracted(ctx)
        val apkVer = AssetSync.apkVersion(ctx)
        fl("OK 1/4 node=$nodeDir")
        val dshPrefix = File(ctx.filesDir, "dsh-prefix")

        // 仅启动模式：不安装，直接快速启动（要求已安装）
        if (mode == Mode.START_ONLY) {
            if (!isInstalled(ctx)) {
                fl("FAIL 尚未安装 dsh（${dshCli(ctx)} 不存在），请先执行安装")
                onState?.invoke("未安装")
                return false
            }
            reconcileWeaveCompanion(ctx, nodeDir, dshPrefix, ::fl)
            return if (quickStartWeb(ctx, nodeDir, dshPrefix, ::fl)) {
                fl("OK 启动完成 (http://127.0.0.1:$WEB_PORT)")
                DshUpdater.noteSuccessfulBoot(ctx, ::fl)
                onState?.invoke("运行中")
                BuildKeepAliveService.updateRunning(ctx)
                ensureBridge(ctx)
                true
            } else {
                fl("FAIL 启动：dsh web 未就绪（见上方日志尾部）")
                onState?.invoke("启动失败")
                false
            }
        }

        // 仅当本次 APK 的运行时规格已走过一次完整装配，才允许快速启动；
        // 这样旧 APK 留下的同版本/旧版本都会重新装配新内置插件，而用户回滚后的后续启动不会被强迫重升。
        val runtimeSpec = DshRuntimeSpec.get(ctx)
        val bundleKey = bundleKey(ctx)
        val bundleApplied = !isRuntimeBundlePending(ctx)
        if (mode == Mode.INSTALL_AND_START && !forceFullInstall && isInstalled(ctx) && bundleApplied) {
            fl(">> 快速启动：已安装 dsh v${DshUpdater.currentVersion(ctx)}，跳过 npm/插件装配…")
            reconcileWeaveCompanion(ctx, nodeDir, dshPrefix, ::fl)
            return if (quickStartWeb(ctx, nodeDir, dshPrefix, ::fl)) {
                fl("OK 快速启动完成 (http://127.0.0.1:$WEB_PORT)")
                DshUpdater.noteSuccessfulBoot(ctx, ::fl)
                onState?.invoke("运行中")
                BuildKeepAliveService.updateRunning(ctx)
                ensureBridge(ctx)
                true
            } else {
                fl("FAIL 快速启动：dsh web 未就绪（见上方日志尾部）")
                onState?.invoke("启动失败")
                false
            }
        }

        fl(">> 1.5/4 准备内置 Termux（bash/coreutils + git/rg/file）…")
        try {
            TermuxRuntime.ensureExtracted(ctx) { msg -> fl(msg) }
            TermuxRuntime.ensureHarnessTools(ctx) { msg -> fl(msg) }
            fl("OK 1.5/4 termux ready (bash + git + ripgrep + file)")
        } catch (t: Throwable) {
            fl("WARN 1.5/4 termux prepare failed: ${t.message}（继续 dsh 安装，dsh bash 工具可能不可用）")
        }
        fl("dsh 版本 v${DshUpdater.currentVersion(ctx)}")
        // 安装/更新统一交给 install-dsh.mjs 的 `npm install @deepseek-ai/dsh@latest`；
        val pluginsDir = File(ctx.filesDir, "plugins")

        fl(">> 2/4 复制官方安装脚本与内置插件源…")
        val installScript = File(ctx.filesDir, "install-dsh.mjs")
        try {
            ctx.assets.open("install-dsh.mjs").use { input ->
                installScript.outputStream().use { output -> input.copyTo(output) }
            }
            ctx.assets.open("dsh-runtime.json").use { input ->
                File(ctx.filesDir, "dsh-runtime.json").outputStream().use { output -> input.copyTo(output) }
            }
        } catch (t: Throwable) {
            fl("FAIL 2/4 assets copy install-dsh.mjs: ${t.message}")
            onState?.invoke("出错")
            return false
        }
        val prebuilt = File(ctx.filesDir, "prebuilt.tgz")
        if (AssetSync.isSynced(ctx, "prebuilt", "prebuilt.tgz", prebuilt, apkVer)) {
            fl("  内置插件源已是最新，跳过复制")
        } else if (AssetSync.copyAsset(ctx, "prebuilt.tgz", prebuilt)) {
            AssetSync.markSynced(ctx, "prebuilt", "prebuilt.tgz", apkVer)
            fl("  内置插件源 ${prebuilt.length() / 1024 / 1024}MB")
        } else {
            fl("  WARN assets 无 prebuilt.tgz，继续使用已有插件源")
        }
        val extraPluginsDir = File(ctx.filesDir, "extra-plugins")
        if (AssetSync.isSynced(ctx, "extra-plugins", "extra-plugins", extraPluginsDir, apkVer)) {
            fl("  额外桥接插件源已是最新，跳过复制")
        } else {
            try {
                if (AssetSync.copyAssetDir(ctx, "extra-plugins", extraPluginsDir, clearFirst = true)) {
                    AssetSync.markSynced(ctx, "extra-plugins", "extra-plugins", apkVer)
                    val count = extraPluginsDir.walkTopDown().count { it.isFile }
                    fl("  额外桥接插件源 $count 个文件")
                    if (count == 0) fl("  WARN extra-plugins 复制后 0 个文件（assets 可能为空）")
                } else {
                    fl("  WARN assets 无 extra-plugins")
                }
            } catch (t: Throwable) {
                fl("  WARN assets 无 extra-plugins：${t.message}")
            }
        }

        // —— 3/4~4/4 安装 + 启动（临时更新保护：异常时自动回滚一次，最多两轮）——
        // 第一轮用用户指定 tag（latest / next / 回滚版本）正常安装；
        // 若安装失败或 web 启动失败且处于临时更新窗口 → 自动置 tag=上一版本重装一次。
        var attempt = 0
        while (attempt < 2) {
            attempt++
            // dsh 本体版本来自 dsh-runtime.json（仅 UI 显式选择 tag 时才覆盖）
            val pinnedTag = pinnedDshTag(ctx)
            val tag = ctx.getSharedPreferences(AppState.Prefs.CONSOLE, Context.MODE_PRIVATE)
                .getString("dsh_install_tag", pinnedTag) ?: pinnedTag
            // 回滚重装（tag=精确旧版本）显式跳过基线记录：此时要回到的就是基线本身，
            // 记录会把它覆盖成回滚目标——此前行为正确只是靠 afterInstall 的 cur==prev
            // 分支兜底，这里把语义显式化。
            val isRollbackAttempt = tag != "latest" && tag != "next" && tag != pinnedTag
            if (isRollbackAttempt) {
                fl("  回滚重装 attempt：保持原基线，不重新记录")
            } else {
                // 走到这里必然执行 npm 安装 → 版本可能变化 → 记录回滚基线。
                // （自动回滚重装中被 auto-rolled 守卫跳过；未变化时 afterInstall 会撤销）
                DshUpdater.recordRollbackBaselineIfChanging(ctx, true, ::fl)
            }

            fl(">> 3/4 官方 npm 安装/更新 dsh + dsh plugin 装配内置插件…")
            if (tag != "latest" && tag != pinnedTag) fl("  （安装 dist-tag=$tag 预发布/回滚线）")
            else if (tag == pinnedTag) fl("  （dsh 版本钉死：$tag）")
            val installEnv = mapOf(
                "HOME" to ctx.filesDir.absolutePath,
                "NODE_BIN" to "$nodeDir/bin/node",
                "NPM_BIN" to "$nodeDir/bin/npm",
                "DSH_PREFIX" to dshPrefix.absolutePath,
                "DSH_PROFILE" to "web",
                "DSH_PREBUILT" to prebuilt.absolutePath,
                "DSH_PLUGINS_DIR" to pluginsDir.absolutePath,
                "DSH_EXTRA_PLUGINS_SRC" to extraPluginsDir.absolutePath,
                "DSH_TAG" to tag,
                "DSH_RUNTIME_SPEC" to File(ctx.filesDir, "dsh-runtime.json").absolutePath,
                "DSH_APK_VER" to apkVer.toString()
            )
            val installExit = exec(ctx, "$nodeDir/bin/node ${installScript.absolutePath}", installEnv, timeoutSec = INSTALL_TIMEOUT_SEC) { fl(it) }
            // 一次性安装 tag 已消费（无论成败），复位避免残留影响下次普通安装
            ctx.getSharedPreferences(AppState.Prefs.CONSOLE, Context.MODE_PRIVATE)
                .edit().remove("dsh_install_tag").apply()
            if (installExit != 0 || !dshCli(ctx).exists()) {
                fl("FAIL 3/4 install exit=$installExit / CLI missing，详见 install_log.txt")
                if (DshUpdater.maybeAutoRollback(ctx, ::fl)) continue
                onState?.invoke("出错")
                return false
            }
            DshUpdater.afterInstall(ctx, ::fl)
            fl("OK 3/4 dsh + builtin plugins installed")

            // 3.2/4 首装可选在线插件：仅在用户确认过 pending 时执行；失败不回滚已成功的基础安装。
            // 放在 Android stub 之前，在线安装若更新了依赖，随后的兼容补丁仍会作用于最终产物。
            PreinstallManager.runPending(ctx, nodeDir, installEnv, ::fl, onState)
            // Weave 的配套保护插件：每次安装/更新后对账，保证紧跟 Weave 且排在 profile.bundles 最后。
            reconcileWeaveCompanion(ctx, nodeDir, dshPrefix, ::fl)

            fl(">> 3.5/4 Android 兼容修复…")
            val stubScript = File(ctx.filesDir, "stub-dsh.mjs")
            try {
                ctx.assets.open("stub-dsh.mjs").use { input ->
                    stubScript.outputStream().use { output -> input.copyTo(output) }
                }
            } catch (t: Throwable) {
                fl("FAIL 3.5/4 assets copy stub-dsh.mjs: ${t.message}")
            }
            // SELinux 禁止 app 对 data 文件硬链接；dsh session 首次落盘用 link()。
            // 通过 Node loader 把 node:fs/promises 的 link 重定向为 rename 兼容实现。
            for (name in listOf("fs-register.mjs", "fs-loader.mjs", "fs-promises-compat.mjs")) {
                try {
                    ctx.assets.open(name).use { input ->
                        File(ctx.filesDir, name).outputStream().use { output -> input.copyTo(output) }
                    }
                } catch (t: Throwable) {
                    fl("WARN assets copy $name: ${t.message}")
                }
            }
            // stub 标记含 dsh 版本：回滚重装后版本变化会自动重新打补丁
            runAndroidStubOnce(ctx, nodeDir, dshPrefix, stubScript, ::fl)

            // 仅安装/更新模式：到此结束，不启动 web（不置 running，watchdog 不会拉起）
            if (mode == Mode.INSTALL_ONLY) {
                fl("OK 安装/更新完成（未启动 web，可随时一键启动）")
                onState?.invoke("安装完成")
                MarkerStore.put(ctx, "runtime-bundle-applied", bundleKey)
                startKeepAlive(ctx)
                return true
            }

            fl(">> 4/4 校验 dsh web…")
            // 全量装配后必须让新进程接管：旧 APK 的 Web 即使还存活也不能沿用旧代码。
            if (isPortListening(WEB_PORT)) {
                fl(">> 关闭旧 Web 进程以加载新装配…")
                killAllNode(ctx, ::fl)
                Thread.sleep(1500)
            }
            if (startDshWeb(ctx, nodeDir, dshPrefix, ::fl)) {
                MarkerStore.put(ctx, "runtime-bundle-applied", bundleKey)
                fl("OK 4/4 dsh web started (http://127.0.0.1:$WEB_PORT)")
                DshUpdater.noteSuccessfulBoot(ctx, ::fl)
                onState?.invoke("运行中")
                BuildKeepAliveService.updateRunning(ctx)
                ensureBridge(ctx)
                return true
            }
            fl("FAIL 4/4 dsh web 启动失败（见上方日志尾部）")
            if (DshUpdater.maybeAutoRollback(ctx, ::fl)) continue
            onState?.invoke("出错")
            return false
        }
        fl("FAIL 安装/启动连续失败且自动回滚未生效，请手动回滚或查看控制台日志")
        onState?.invoke("出错")
        return false
    }

    /** 前台服务保活，防止长时间 build 被系统回收。 */
    fun startKeepAlive(ctx: Context) {
        try {
            val i = Intent(ctx, BuildKeepAliveService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            AppLog.i("DshFlow", "keepalive started")
        } catch (t: Throwable) {
            AppLog.e("DshFlow", "keepalive start failed: ${t.message}")
        }
    }

    /** dsh 启动成功后联动拉起状态桥接服务（悬浮窗自动出现；尊重「悬浮窗显示」开关）。 */
    fun ensureBridge(ctx: Context) {
        if (!BridgePrefs(ctx).overlayEnabled()) return
        runCatching { StatusBridgeService.start(ctx) }
            .onSuccess { AppLog.i("DshFlow", "bridge started for overlay") }
            .onFailure { AppLog.e("DshFlow", "bridge start failed: ${it.message}") }
    }

    /** 快速启动：同步兼容脚本（fs-register/fs-loader/fs-promises/stub）→ 执行 stub → 启动 web。 */
    private fun quickStartWeb(ctx: Context, nodeDir: File, dshPrefix: File, fl: (String) -> Unit): Boolean {
        for (name in listOf("fs-register.mjs", "fs-loader.mjs", "fs-promises-compat.mjs", "stub-dsh.mjs")) {
            val target = File(ctx.filesDir, name)
            try {
                ctx.assets.open(name).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            } catch (t: Throwable) {
                fl("WARN copy $name: ${t.message}")
            }
        }
        val stubScript = File(ctx.filesDir, "stub-dsh.mjs")
        if (stubScript.exists()) {
            runAndroidStubOnce(ctx, nodeDir, dshPrefix, stubScript, fl)
        } else {
            fl("WARN 未找到 stub-dsh.mjs，继续尝试启动 web")
        }
        fl(">> 启动 dsh web…")
        return startDshWeb(ctx, nodeDir, dshPrefix, fl)
    }

    /**
     * Android 兼容修复（stub-dsh.mjs）按版本只跑一次：
     * marker 记录「APK 版本 + dsh 版本 + 适配层 revision + stub 内容哈希」；
     * 任一变化都会重跑，避免修了兼容脚本却被旧 marker 静默跳过。
     */
    private fun runAndroidStubOnce(ctx: Context, nodeDir: File, dshPrefix: File, stubScript: File, fl: (String) -> Unit) {
        val apkVer = AssetSync.apkVersion(ctx)
        val spec = DshRuntimeSpec.get(ctx)
        val stubHash = stubScript.readBytes().contentHashCode()
        val expected = "apk:$apkVer|dsh:${DshUpdater.currentVersion(ctx)}|adapter:${spec.adapterRevision}|stub:$stubHash"
        if (MarkerStore.get(ctx, "stub-applied") == expected) {
            fl(">> Android 兼容修复已应用（$expected），跳过 stub")
            return
        }
        val exit = exec(
            ctx, "$nodeDir/bin/node ${stubScript.absolutePath}",
            mapOf(
                "HOME" to ctx.filesDir.absolutePath,
                "NODE_DIR" to nodeDir.absolutePath,
                "DSH_PREFIX" to dshPrefix.absolutePath,
                "DSH_PROFILE" to "web",
                "DSH_APK_VER" to apkVer.toString()
            ),
            timeoutSec = STUB_TIMEOUT_SEC
        ) { fl(it) }
        if (exit == 0) {
            MarkerStore.put(ctx, "stub-applied", expected)
        } else {
            fl("WARN stub-dsh 退出码 $exit（不写 marker，下次重跑）")
        }
    }

    /** 后台启动 dsh web 并等待 HTTP 就绪。端口已有监听但无响应时清场重启（幂等但不再盲信）。 */
    private fun startDshWeb(ctx: Context, nodeDir: File, dshPrefix: File, onLog: (String) -> Unit): Boolean {
        val cli = dshCli(ctx)
        if (!cli.exists()) {
            onLog("✗ 未找到官方 dsh CLI（安装可能未完成）")
            return false
        }
        // 预检：会话存储根（files/.dsh/sessions）必须可写。
        // 真机故障：dsh 新建会话时 mkdir 报 EACCES permission denied——应用私有目录
        // 正常不可能 EACCES，多为换机/备份恢复把目录属主改乱。快速失败 + 能修则修。
        if (!ensureHomeWritable(ctx, onLog)) return false
        // 可选的 Magpie 接入：必须在 DSH 进入可请求状态前尝试准备回环网关。
        // 失败只记录警告，不阻断 DSH 自带直连；也绝不改写 DSH 的 provider 选择。
        if (MagpieDshIntegration.isEnabled(ctx)) {
            runCatching { MagpieDshIntegration.startForDsh(ctx, onLog) }
                .onFailure { onLog("WARN Magpie 准备异常（不阻断 DSH）：${it.javaClass.simpleName}") }
        }
        // v4.5 唯一环境：内置 Termux —— 未就绪时先准备（已就绪零开销），失败即中止
        if (!TermuxRuntime.isBashReady(ctx)) {
            onLog(">> 内置 Termux 未就绪，自动准备中（首次约 10~60 秒）…")
            try {
                TermuxRuntime.ensureExtracted(ctx) { onLog(it) }
            } catch (t: Throwable) {
                onLog("✗ 内置 Termux 准备失败（v4.5 起不再回退系统 sh）：${t.message}")
                return false
            }
        }
        // 幂等：3080 已有监听 → 只有 HTTP 真正响应才算已启动；
        // 残留（端口被占但 web 不响应）视为脏状态，先清理再重启。
        // （v4.9.1 起移除「环境代次」检测：衔接版 v4.9.0 已让全部存量进程完成迁移）
        if (isPortListening(WEB_PORT)) {
            // 端口固定为 3080：若监听者属于其他 uid，本应用无法终止它，也不是本应用的 dsh。
            // 不能把 HTTP 有响应误判成启动成功，否则 WebView 会带着自己的 token 访问别人的服务。
            val foreign = runCatching { PortConflictGuard.foreignListenersOnDevice(WEB_PORT, android.os.Process.myUid().toLong()) }.getOrDefault(emptyList())
            if (foreign.isNotEmpty()) {
                onLog("✗ 本地端口 $WEB_PORT 正被另一个应用占用，不是本启动器的 dsh 服务。")
                onLog("  请先停止其他使用端口 $WEB_PORT 的应用（如另一款 DSH 启动器），再返回重试。")
                return false
            }
            // 已有监听分支只看这 5 秒新写入的日志，历史致命错误不得误伤健康实例。
            val tailOffset = runCatching { File(FileLog.dir(ctx), WEB_LOG).length() }.getOrDefault(0L)
            if (waitForWebReady(ctx, 5_000, onLog, tailOffset)) {
                onLog(">> dsh web 已在运行 (http://127.0.0.1:$WEB_PORT)")
                runCatching { LanAccessRuntime.ensureForCurrentNetwork(ctx) }
                runCatching { FrpRuntime.ensure(ctx) }
                return true
            }
            onLog(">> 端口 $WEB_PORT 被残留进程占用但 web 无响应，清理后重新启动…")
            killAllNode(ctx, onLog)
            Thread.sleep(1500)
        }
        // 生成启动脚本（模板 assets/web-launcher.sh.tpl + TermuxEnv 渲染），由内置 Termux bash 后台执行
        File(ctx.filesDir, "tmp").mkdirs()
        val launcher = webLauncherFile(ctx)
        launcher.parentFile?.mkdirs()
        // 0.3 起 web 默认主动拉起系统浏览器，嵌入式 WebView 启动器不需要；--no-open 关闭。
        // 局域网访问开启时仍只绑定 127.0.0.1；通过官方 trusted-host/public-url 让固定域名入口被上游认可。
        val publishArgs = DshPublishing.args(ctx)
        val baseNodeCmd = "${nodeDir.absolutePath}/bin/node --expose-internals --import ${ctx.filesDir.absolutePath}/fs-register.mjs ${cli.absolutePath} web --no-open"
        val nodeCmd = if (publishArgs.isEmpty()) baseNodeCmd else baseNodeCmd + " " + publishArgs.joinToString(" ") + " "
        val tpl = runCatching { ctx.assets.open(WEB_LAUNCHER_TPL).use { it.readBytes().toString(Charsets.UTF_8) } }
            .getOrElse {
                onLog("WARN: 启动脚本模板缺失，回退内置模板")
                DEFAULT_WEB_LAUNCHER_TPL
            }
        launcher.writeText(
            tpl.replace("\r\n", "\n")
                .replace("@EXPORTS@", TermuxEnv.webProcessExports(ctx, nodeDir)
                .joinToString("") { (k, v) -> "export $k=$v\n" })
                .replace("@HOME@", ctx.filesDir.absolutePath)
                .replace("@NODE_CMD@", nodeCmd)
                .replace("@LOG_FILE@", File(FileLog.dir(ctx), WEB_LOG).absolutePath)
        )
        launcher.setExecutable(true)
        // 新进程启动前把上一轮 web.log 轮转为 .old：既保留排障证据，又保证
        // 本次失败检测只看到新进程输出，历史 EADDRINUSE 不会被误判。
        val webLog = File(FileLog.dir(ctx), WEB_LOG)
        DshStartupLog.rotateForFreshStart(webLog)
        val logOffsetBeforeStart = runCatching { webLog.length() }.getOrDefault(0L)
        // 唯一解释器：内置 Termux bash。启动脚本只负责 nohup 后立即退出；
        // 若解释器自身卡住，30 秒有界退出，后续 finally 释放闸门后可重试。
        val launchExit = exec(
            ctx, "${TermuxRuntime.bashPath(ctx).absolutePath} ${launcher.absolutePath}",
            timeoutSec = LAUNCHER_TIMEOUT_SEC
        ) { onLog(it) }
        if (launchExit != 0) {
            onLog("✗ 启动脚本执行失败（exit=$launchExit），请查看上方日志后重试")
            return false
        }
        onLog(">> dsh web 已后台启动，等待 web 就绪（http://127.0.0.1:$WEB_PORT）…")
        val ready = waitForWebReady(ctx, 90_000, onLog, logOffsetBeforeStart)
        if (ready) {
            runCatching { LanAccessRuntime.ensureForCurrentNetwork(ctx) }
            runCatching { FrpRuntime.ensure(ctx) }
        }
        return ready
    }

    /**
     * 预检 files/.dsh/sessions（dsh 会话存储根）可写。
     * 不存在则创建；不可写先尝试补 755 权限位（属主正常时有效）；
     * 仍失败则打印逐级属主/权限诊断并给出可读的处理建议，返回 false 中止启动。
     */
    private fun ensureHomeWritable(ctx: Context, onLog: (String) -> Unit): Boolean {
        val home = ctx.filesDir
        val chain = listOf(home, File(home, ".dsh"), File(home, ".dsh/sessions"))

        fun probe(): Boolean {
            val p = File(chain.last(), ".probe-${System.currentTimeMillis()}")
            return try {
                p.mkdirs() && p.delete()
            } catch (_: Throwable) {
                false
            }
        }

        runCatching { chain.last().mkdirs() }
        if (probe()) return true

        onLog(">> ${chain.last().absolutePath} 不可写，尝试修复权限位…")
        for (d in chain) {
            runCatching {
                d.setReadable(true, false)
                d.setWritable(true, false)
                d.setExecutable(true, false)
            }
        }
        if (probe()) {
            onLog("OK 已修复 .dsh 目录权限")
            return true
        }

        // 仍失败：逐级打印属主/权限，方便定位是哪一级坏了
        val myUid = android.os.Process.myUid()
        for (d in chain) {
            val diag = runCatching {
                val st = android.system.Os.stat(d.absolutePath)
                val mode = "%o".format(st.st_mode and 0xFFF)
                val owner = if (st.st_uid != myUid) " ←属主异常(应用uid=$myUid)" else ""
                "mode=$mode uid=${st.st_uid}$owner"
            }.getOrElse { "stat 失败: ${it.message}" }
            val rel = d.absolutePath.removePrefix(home.absolutePath).ifEmpty { "/" }
            onLog("DIAG ~$rel: $diag")
        }
        onLog("✗ 应用私有目录权限异常：dsh 无法保存会话（.dsh/sessions 不可写）。")
        onLog("  多为换机/备份恢复导致目录属主错乱，请到 系统设置 → 应用 → DeepSeek Harness → 存储 → 清除数据；无效则卸载重装。")
        return false
    }


    /**
     * dsh web 启动脚本唯一路径：优先外置私有目录（可执行），不可用时回退 filesDir。
     * Supervisor.reviveWebIfDue 与 startDshWeb 必须共用本函数——此前两处独立解析
     * （一处 null 崩溃 / 一处兜底），外置存储不可用时会崩溃或看门狗静默失效。
     */
    fun webLauncherFile(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "dsh-web.sh")

    /** 检测本机端口是否已有监听（用于幂等启动）。 */
    /**
     * 用 TCP connect 判断是否真的有进程监听。
     * 旧实现用 bind 探测，会把已退出进程留下的 TIME_WAIT 误报为占用，导致每次
     * 快速重启都白等 5 秒再清理；connect 收到 RST 时立即返回 false，少约 7 秒。
     */
    fun isPortListening(port: Int): Boolean = try {
        java.net.Socket().use { s ->
            s.connect(java.net.InetSocketAddress("127.0.0.1", port), 250)
            true
        }
    } catch (e: java.io.IOException) {
        false
    }

    /** 轮询等待 dsh web 的 HTTP 真正可访问，超时后打印 web 日志尾部。
     *  前 6 秒每 150ms 探测一次（node 冷启动通常 1~3s，尽快感知就绪），之后放宽到 500ms。 */
    private fun waitForWebReady(
        ctx: Context,
        timeoutMs: Long,
        onLog: (String) -> Unit,
        /** 本次启动开始前的日志长度：只据此后新写入的段判断致命退出。 */
        sinceOffset: Long = 0L,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastLog = 0L
        val webLog = File(FileLog.dir(ctx), WEB_LOG)
        while (System.currentTimeMillis() < deadline) {
            if (httpResponds(WEB_PORT)) return true
            // 进程已因致命错误退出时不再盲等 90 秒：释放闸门并给出真实原因，用户可直接重试。
            if (DshStartupLog.isFatalSince(webLog, sinceOffset)) {
                onLog("✗ dsh web 启动即失败（端口冲突、插件加载失败或 Node 已退出），日志尾部：")
                appendLogTail(webLog, 25, onLog)
                return false
            }
            val now = System.currentTimeMillis()
            if (now - lastLog >= 5000) {
                lastLog = now
                onLog("   等待 dsh web 就绪…（剩余 ${(deadline - now) / 1000}s）")
            }
            val elapsed = timeoutMs - (deadline - now)
            Thread.sleep(if (elapsed < 6_000) 150 else 500)
        }
        onLog("✗ dsh web 未在 ${timeoutMs / 1000} 秒内就绪，日志尾部：")
        appendLogTail(File(FileLog.dir(ctx), WEB_LOG), 25, onLog)
        return false
    }

    fun httpResponds(port: Int): Boolean {
        val conn = try {
            URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return false
        }
        return try {
            conn.connectTimeout = 800
            conn.readTimeout = 800
            conn.requestMethod = "GET"
            // 0.3 起无启动 token 的根路径返回 401（认证页），说明 HTTP 服务已就绪。
            conn.responseCode in 200..499
        } catch (e: Exception) {
            false
        } finally {
            // disconnect 必须放 finally：responseCode 抛异常时连接也要释放
            runCatching { conn.disconnect() }
        }
    }

    /** 仅从内存日志文本提取最后一次公告的 launch token；不输出日志原文或 token。 */
    internal fun extractWebLaunchToken(log: String): String? {
        val marker = "/?token="
        val idx = log.lastIndexOf(marker)
        if (idx < 0) return null
        val token = log.substring(idx + marker.length).take(128).takeWhile {
            it.isLetterOrDigit() || it == '-' || it == '_' || it == '='
        }
        return token.takeIf { it.isNotEmpty() }
    }

    /** 读取当前回环 web 进程公告的临时 token；失败返回 null，不把敏感异常文本抛给调用方。 */
    internal fun currentWebLaunchToken(ctx: Context): String? = try {
        extractWebLaunchToken(File(FileLog.dir(ctx), WEB_LOG).readText())
    } catch (_: Throwable) { null }

    /** 新版 Web 进程每次启动生成临时 token，入口 URL 会写入 web.log；供 WebView 首次认证换 cookie。 */
    fun webEntryUrl(ctx: Context): String {
        val base = "http://127.0.0.1:$WEB_PORT"
        val token = currentWebLaunchToken(ctx) ?: return base
        return "$base/?token=$token"
    }

    /** 串行重启回环 DSH 以应用最新发布参数；LAN 与 FRP 都不能绕过同一启动闸门。 */
    fun restartWebForPublishing(ctx: Context, log: (String) -> Unit = {}, onDone: ((Boolean) -> Unit)? = null): Boolean = synchronized(publishRestartLock) {
        if (isBusy()) {
            log("[publish] 另有启动/安装流程正在执行，未终止任何进程，稍后重试")
            return false
        }
        val app = ctx.applicationContext
        killAllNode(app) { log("[publish] $it") }
        val deadline = android.os.SystemClock.elapsedRealtime() + 4000L
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (!isPortListening(WEB_PORT)) break
            try { Thread.sleep(120) } catch (_: InterruptedException) { break }
        }
        return launch(
            context = app,
            mode = Mode.START_ONLY,
            onLog = { log("[publish] $it") },
            onDone = { ok ->
                if (ok) {
                    runCatching { LanAccessRuntime.ensureForCurrentNetwork(app) }
                    runCatching { FrpRuntime.ensure(app) }
                }
                onDone?.invoke(ok)
            },
        )
    }

    private fun appendLogTail(file: File, maxLines: Int, onLog: (String) -> Unit) {
        try {
            if (!file.exists()) {
                onLog("   （无日志文件：${file.path}）")
                return
            }
            val lines = file.readText().trim().lines()
            val tail = if (lines.size > maxLines) lines.takeLast(maxLines) else lines
            for (line in tail) onLog("   | $line")
        } catch (t: Throwable) {
            onLog("   （读取日志失败：${t.message}）")
        }
    }

    /** 杀掉全部 node 进程（web 与 flow 子进程一并结束），供更新后重启。 */
    fun killAllNode(ctx: Context, onLine: (String) -> Unit = {}) {
        runCatching {
            // 用 [n]ode 避免 grep 匹配到自身；不用 xargs -r，兼容 Android toybox
            val pb = ProcessBuilder(
                "/system/bin/sh", "-c",
                "ps -A | grep '[n]ode' | awk '{print \$2}' | while read pid; do kill \"\$pid\" 2>/dev/null; done"
            )
            pb.redirectErrorStream(true)
            val p = pb.start()
            p.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    onLine(line)
                    AppLog.i("DshFlow", line)
                }
            }
            p.waitFor()
            AppLog.i("DshFlow", "node processes killed")
        }
    }

    /**
     * 同步执行命令（阻塞直到结束），返回退出码；输出通过 onLine 实时回调。
     * 唯一执行环境为内置 Termux bash（未就绪自动准备，失败拒绝执行）；
     * 安装类命令自动放开 W^X。实现统一委托 [Proc]（P1-1 合并双执行器）。
     */
    fun exec(
        ctx: Context,
        raw: String,
        extraEnv: Map<String, String> = emptyMap(),
        timeoutSec: Long? = null,
        onLine: (String) -> Unit = {}
    ): Int = Proc.run(
        ProcSpec(
            ctx = ctx,
            command = raw,
            envOverrides = extraEnv,
            autoUnlockWxOnInstall = true,
            timeoutSec = timeoutSec,
            onLine = onLine,
        )
    )

    /**
     * 启动/更新前对账 Weave 与本地保护插件：Weave 已装配则确保保护插件已装且排最后；
     * 已移除则清理残留。沿用官方 dsh plugin CLI，环境与 PreinstallManager 一样补上 pnpm 工具目录、
     * TMP/TEMP，否则 Proc 继承的基础 TermuxEnv 不含 files/.tools，dsh plugin add/remove 可能找不到 pnpm。
     * 失败只记录，不阻断启动。
     */
    private fun reconcileWeaveCompanion(
        ctx: Context,
        nodeDir: File,
        dshPrefix: File,
        onLog: (String) -> Unit,
    ) {
        val cli = dshCli(ctx)
        if (!cli.isFile) return
        val node = File(File(nodeDir, "bin"), "node")
        if (!node.isFile) return
        val tools = File(ctx.filesDir, ".tools")
        val tmpDir = File(ctx.filesDir, "tmp").apply { mkdirs() }
        val env = TermuxEnv.childShellEnv(
            ctx,
            home = ctx.filesDir,
            tmpDir = tmpDir,
            extraPath = listOf(
                File(tools, "bin").absolutePath,
                File(tools, "lib/node_modules/.bin").absolutePath,
            ),
        ).toMutableMap().apply {
            put("TMP", getValue("TMPDIR"))
            put("TEMP", getValue("TMPDIR"))
            put("HOME", ctx.filesDir.absolutePath)
            put("NODE_BIN", "$nodeDir/bin/node")
            put("NPM_BIN", "$nodeDir/bin/npm")
            put("DSH_PREFIX", dshPrefix.absolutePath)
            put("DSH_PROFILE", "web")
        }
        runCatching {
            WeaveCompanionSync.reconcile(
                ctx = ctx,
                runPlugin = { args, label ->
                    onLog(">> $label")
                    val cmd = node.absolutePath + " " + cli.absolutePath + " plugin --profile web " + args.joinToString(" ")
                    Proc.run(
                        ProcSpec(
                            ctx = ctx,
                            command = cmd,
                            envOverrides = env,
                            autoUnlockWxOnInstall = args.firstOrNull() == "add",
                            timeoutSec = 120L,
                            onLine = { line -> onLog("   [weave-guard] $line") },
                        )
                    )
                },
                log = { message -> onLog(message) },
            )
        }.onFailure { onLog("WARN Weave 配套插件对账异常：" + it.message) }
    }
}
