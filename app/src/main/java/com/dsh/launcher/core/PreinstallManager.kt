package com.dsh.launcher.core

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 首次安装的可选插件在线安装器。
 * - 规格只来自 PreinstallCatalog 的固定 npm 精确版本或白名单 GitHub 固定提交；持久化 id 只用于查目录，绝不直接进命令。
 * - 使用当前安装同一套内置 Node / 官方 dsh CLI / Termux 环境。
 * - 单个插件失败（网络、超时、版本、引擎等）不会抛出到 DshFlow 主流程，也不回滚已成功的基础安装。
 */
object PreinstallManager {
    /** 单项在线安装上限；Proc 超时会清理残留 node 进程并返回 -124。 */
    private const val PLUGIN_TIMEOUT_SEC = 240L

    private val profilePackageFile: (Context) -> File = { ctx ->
        File(ctx.filesDir, ".dsh/profiles/web/package.json")
    }

    /** Android web profile 已登记的依赖名；解析失败按空集合处理（不会把未知状态误记为已安装）。 */
    private fun installedNames(file: File): Set<String> {
        if (!file.isFile) return emptySet()
        return try {
            val deps = JSONObject(file.readText()).optJSONObject("dependencies") ?: return emptySet()
            deps.keys().asSequence().toSet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    /**
     * 处理 PreinstallStore.pending 中的全部目录项，并原子记录结果。
     * @return null 表示本次没有待处理项（明确跳过或已在之前完成）。
     */
    fun runPending(
        ctx: Context,
        nodeDir: File,
        env: Map<String, String>,
        onLog: (String) -> Unit,
        onState: ((String) -> Unit)? = null,
    ): List<PreinstallResult>? {
        val pending = PreinstallStore.pending(ctx)
        if (pending.isEmpty()) {
            onLog("[preinstall] optional plugins skipped: no selection pending")
            return null
        }
        val cli = DshFlow.dshCli(ctx)
        if (!cli.isFile) {
            val failed = pending.map { PreinstallResult(it, PreinstallStatus.FAILED) }
            PreinstallStore.recordRun(ctx, failed)
            onLog("WARN [preinstall] dsh CLI missing, " + failed.size + " optional plugin(s) not installed")
            return failed
        }
        val node = File(File(nodeDir, "bin"), "node")
        // 官方 dsh plugin 会用 pnpm 改 profile；pnpm wrapper 位于 files/.tools，必须与
        // PluginManagerActivity.baseEnv() 一样显式放进 PATH（Proc 默认 PATH 不含该目录）。
        val tools = File(ctx.filesDir, ".tools")
        val effectiveEnv = TermuxEnv.childShellEnv(
            ctx,
            home = ctx.filesDir,
            tmpDir = File(ctx.filesDir, "tmp").apply { mkdirs() },
            extraPath = listOf(
                File(tools, "bin").absolutePath,
                File(tools, "lib/node_modules/.bin").absolutePath,
            ),
        ).toMutableMap().apply {
            put("TMP", getValue("TMPDIR"))
            put("TEMP", getValue("TMPDIR"))
            putAll(env) // 首次安装的 NODE_BIN/NPM_BIN/DSH_PREFIX 等优先
            // 仅本次预装子进程放开 pnpm 默认发布冷却期；不写全局配置、不放行构建脚本、不绕过 DSH 兼容性检查。
            put("pnpm_config_minimum_release_age", "0")
        }
        val profileFile = profilePackageFile(ctx)
        var installed = installedNames(profileFile)
        val results = ArrayList<PreinstallResult>(pending.size)

        for ((index, id) in pending.withIndex()) {
            val item = PreinstallCatalog.find(id)
            if (item == null || PreinstallCatalog.find(id) != item) {
                results.add(PreinstallResult(id, PreinstallStatus.FAILED))
                onLog("WARN [preinstall] rejected unknown plugin id")
                continue
            }
            onState?.invoke("安装预装插件 " + (index + 1) + "/" + pending.size + "…")
            if (item.packageName in installed) {
                results.add(PreinstallResult(item.packageName, PreinstallStatus.ALREADY_PRESENT))
                onLog("   ✓ 预装在线插件已存在，跳过：" + item.baselineSpec)
                continue
            }
            // 解析发生在真正安装前：npm 取 latest，GitHub 取默认分支 HEAD；失败不退回旧固定版。
            val resolved = try {
                when (item.source) {
                    PreinstallSource.NPM -> {
                        val rel = PluginReleaseSource.resolveNpm(item.packageName)
                        val spec = PluginUpdateLogic.npmExactSpec(item.packageName, rel.version) ?: error("解析出的 npm 规格不合法")
                        if (!PreinstallCatalog.acceptsResolved(item, spec)) error("解析结果不在目录身份白名单")
                        Triple(spec, rel.registry, "registry-latest")
                    }
                    PreinstallSource.GITHUB -> {
                        val slug = item.githubRepo ?: error("目录缺少仓库坐标")
                        val parts = slug.split("/")
                        val rel = PluginReleaseSource.resolveGithubHead(slug)
                        val spec = PluginUpdateLogic.gitExactSpec(parts[0], parts[1], rel.commit) ?: error("解析出的 GitHub 提交不合法")
                        if (!PreinstallCatalog.acceptsResolved(item, spec)) error("解析结果不在目录仓库白名单")
                        Triple(spec, null, "GitHub " + slug + " 默认分支 " + rel.commit.take(12))
                    }
                }
            } catch (t: Throwable) {
                val why = (t.message ?: t.javaClass.simpleName).take(240)
                results.add(PreinstallResult(id, PreinstallStatus.FAILED))
                onLog("FAIL [preinstall] " + item.title + " 无法解析最新版：" + why)
                continue
            }
            val spec = resolved.first
            onLog(">> 预装在线插件 (" + (index + 1) + "/" + pending.size + "): " + item.title + " [" + spec + "] · " + resolved.third)
            val registryArg = resolved.second?.let { " --registry=" + it } ?: ""
            val cmd = node.absolutePath + " " + cli.absolutePath + " plugin --profile web add " + spec + " --save-exact" + registryArg
            var exit = -1
            try {
                exit = Proc.run(
                    ProcSpec(
                        ctx = ctx,
                        command = cmd,
                        envOverrides = effectiveEnv,
                        // 与安装流程一致：只读取/安装当前 profile；自动临时放开安装所需 W^X。
                        autoUnlockWxOnInstall = true,
                        timeoutSec = PLUGIN_TIMEOUT_SEC,
                        onLine = { onLog("   " + it) },
                    )
                )
            } catch (t: Throwable) {
                onLog("   ✗ " + item.title + " 安装异常：" + (t.message ?: t.toString()))
            }
            installed = installedNames(profileFile)
            val present = item.packageName in installed
            val status = if (exit == 0 && present) PreinstallStatus.INSTALLED else PreinstallStatus.FAILED
            results.add(PreinstallResult(item.packageName, status))
            if (status == PreinstallStatus.INSTALLED) {
                onLog("OK [preinstall] " + spec + " installed online")
            } else {
                onLog("FAIL [preinstall] " + spec + " failed (exit=" + exit + ", profileDep=" + present + ")，不影响内置服务")
            }
        }
        // 所有勾选项装完后再对账 Weave 的配套保护插件：保证它排在 profile.bundles 最后，
        // 这样稍后插入的 flash 预设行也会被它的 patch 层覆盖。失败只记录，不影响已装项。
        runCatching {
            WeaveCompanionSync.reconcile(
                ctx = ctx,
                runPlugin = { args, label ->
                    onLog(">> $label (dsh plugin --profile web ${args.joinToString(" ")})")
                    val cmd = node.absolutePath + " " + cli.absolutePath + " plugin --profile web " + args.joinToString(" ")
                    val writing = args.firstOrNull() == "add"
                    Proc.run(
                        ProcSpec(
                            ctx = ctx,
                            command = cmd,
                            envOverrides = effectiveEnv,
                            autoUnlockWxOnInstall = writing,
                            timeoutSec = 120L,
                            onLine = { line -> onLog("   [weave-guard] $line") },
                        )
                    )
                },
                log = { message -> onLog(message) },
            )
        }.onFailure { onLog("WARN [preinstall] Weave 配套插件对账异常：" + it.message) }
        PreinstallStore.recordRun(ctx, results)
        val okCount = results.count { it.status != PreinstallStatus.FAILED }
        onLog("OK [preinstall] finished: " + okCount + " ok, " + (results.size - okCount) + " failed / " + results.size + " selected")
        return results
    }
}
