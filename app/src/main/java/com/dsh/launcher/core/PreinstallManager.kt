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

    data class CatalogPlan(val spec: String, val registry: String?, val sourceNote: String)

    /** 解析并校验当前最新目标；仅存在于该共享入口，首装与插件页后续单项安装使用同一规则。 */
    internal fun planCatalogInstall(
        item: PreinstallPlugin,
        resolveNpm: (String) -> PluginReleaseSource.NpmRelease = { PluginReleaseSource.resolveNpm(it) },
        resolveGithub: (String) -> PluginReleaseSource.GitRelease = { PluginReleaseSource.resolveGithubHead(it) },
    ): CatalogPlan {
        if (PreinstallCatalog.find(item.packageName) != item) throw CatalogInstallException("插件不在内置目录或条目不一致")
        return when (item.source) {
            PreinstallSource.NPM -> {
                val rel = resolveNpm(item.packageName)
                if (rel.packageName != item.packageName) throw CatalogInstallException("解析返回的 npm 包名不一致")
                val spec = PluginUpdateLogic.npmExactSpec(item.packageName, rel.version) ?: throw CatalogInstallException("解析出的 npm 规格不合法")
                if (!PreinstallCatalog.acceptsResolved(item, spec)) throw CatalogInstallException("解析结果不在目录身份白名单")
                if (rel.registry != PluginReleaseSource.REGISTRY_OFFICIAL && rel.registry != PluginReleaseSource.REGISTRY_MIRROR) throw CatalogInstallException("npm registry 不在白名单")
                CatalogPlan(spec, rel.registry, "registry-latest")
            }
            PreinstallSource.GITHUB -> {
                val slug = item.githubRepo ?: throw CatalogInstallException("目录缺少仓库坐标")
                val parts = slug.split("/")
                if (parts.size != 2) throw CatalogInstallException("目录仓库坐标不合法")
                val rel = resolveGithub(slug)
                if (rel.slug != slug) throw CatalogInstallException("解析返回的 GitHub 仓库不一致")
                val spec = PluginUpdateLogic.gitExactSpec(parts[0], parts[1], rel.commit) ?: throw CatalogInstallException("解析出的 GitHub 提交不合法")
                if (!PreinstallCatalog.acceptsResolved(item, spec)) throw CatalogInstallException("解析结果不在目录仓库白名单")
                CatalogPlan(spec, null, "GitHub " + slug + " 默认分支 " + rel.commit.take(12))
            }
        }
    }

    class CatalogInstallException(message: String) : Exception(message)

    private fun effectiveEnv(ctx: Context, env: Map<String, String>): MutableMap<String, String> {
        val tools = File(ctx.filesDir, ".tools")
        return TermuxEnv.childShellEnv(
            ctx,
            home = ctx.filesDir,
            tmpDir = File(ctx.filesDir, "tmp").apply { mkdirs() },
            extraPath = listOf(
                File(tools, "bin").absolutePath,
                File(tools, "lib/node_modules/.bin").absolutePath,
            ),
        ).toMutableMap().apply {
            put("TMP", getValue("TMPDIR")); put("TEMP", getValue("TMPDIR"))
            putAll(env)
            // 仅子进程放开 pnpm 默认发布冷却期；不写全局配置、不放行构建脚本、不绕过 DSH 兼容性检查。
            put("pnpm_config_minimum_release_age", "0")
        }
    }

    private fun reconcileWeave(ctx: Context, node: File, cli: File, effectiveEnv: Map<String, String>, onLog: (String) -> Unit) {
        runCatching {
            WeaveCompanionSync.reconcile(
                ctx = ctx,
                runPlugin = { args, label ->
                    onLog(">> $label (dsh plugin --profile web ${args.joinToString(" ")})")
                    val cmd = node.absolutePath + " " + cli.absolutePath + " plugin --profile web " + args.joinToString(" ")
                    val writing = args.firstOrNull() == "add"
                    Proc.run(ProcSpec(ctx = ctx, command = cmd, envOverrides = effectiveEnv, autoUnlockWxOnInstall = writing, timeoutSec = 120L, onLine = { line -> onLog("   [weave-guard] $line") }))
                },
                log = { message -> onLog(message) },
            )
        }.onFailure { onLog("WARN [preinstall] Weave 配套插件对账异常：" + it.message) }
    }

    /** 共享单项执行器：只从目录对象解析最新精确目标；安装后以 profile 依赖实际出现为成功。 */
    private fun installOne(ctx: Context, node: File, cli: File, effectiveEnv: Map<String, String>, item: PreinstallPlugin, label: String, onLog: (String) -> Unit): PreinstallResult {
        val profileFile = profilePackageFile(ctx)
        if (item.packageName in installedNames(profileFile)) {
            onLog("   ✓ 可选预装插件已存在，跳过：" + item.title)
            return PreinstallResult(item.packageName, PreinstallStatus.ALREADY_PRESENT)
        }
        val plan = try { planCatalogInstall(item) } catch (t: Throwable) {
            onLog("FAIL [preinstall] " + item.title + " 无法解析最新版：" + (t.message ?: t.javaClass.simpleName).take(240))
            return PreinstallResult(item.packageName, PreinstallStatus.FAILED)
        }
        onLog(">> " + label + ": " + item.title + " [" + plan.spec + "] · " + plan.sourceNote)
        val registryArg = plan.registry?.let { " --registry=" + it } ?: ""
        val cmd = node.absolutePath + " " + cli.absolutePath + " plugin --profile web add " + plan.spec + " --save-exact" + registryArg
        var exit = -1
        try {
            exit = Proc.run(ProcSpec(ctx = ctx, command = cmd, envOverrides = effectiveEnv, autoUnlockWxOnInstall = true, timeoutSec = PLUGIN_TIMEOUT_SEC, onLine = { onLog("   " + it) }))
        } catch (t: Throwable) {
            onLog("   ✗ " + item.title + " 安装异常：" + (t.message ?: t.toString()))
        }
        val present = item.packageName in installedNames(profileFile)
        val status = if (exit == 0 && present) PreinstallStatus.INSTALLED else PreinstallStatus.FAILED
        if (status == PreinstallStatus.INSTALLED) onLog("OK [preinstall] " + plan.spec + " installed online")
        else onLog("FAIL [preinstall] " + plan.spec + " failed (exit=" + exit + ", profileDep=" + present + ")，不影响内置服务")
        return PreinstallResult(item.packageName, status)
    }

    /** 插件页后续安装：与首装共用最新版解析/白名单/隔离环境；只改精确目标，不改变保护边界。成功由调用方对账 Store。 */
    fun installCatalogNow(ctx: Context, nodeDir: File, env: Map<String, String>, packageName: String, onLog: (String) -> Unit, onState: ((String) -> Unit)? = null): PreinstallResult {
        val item = PreinstallCatalog.find(packageName) ?: return PreinstallResult(packageName, PreinstallStatus.FAILED).also { onLog("FAIL [catalog] 拒绝不在内置目录的插件") }
        val cli = DshFlow.dshCli(ctx)
        val node = File(File(nodeDir, "bin"), "node")
        if (!cli.isFile || !node.isFile) {
            onLog("FAIL [catalog] " + item.title + " 未能安装：DSH/Node 运行环境尚未就绪")
            return PreinstallResult(item.packageName, PreinstallStatus.FAILED)
        }
        onState?.invoke("安装可选插件 " + item.title + "…")
        val effectiveEnv = effectiveEnv(ctx, env)
        val result = installOne(ctx, node, cli, effectiveEnv, item, "插件页可选安装", onLog)
        if (result.status != PreinstallStatus.FAILED) reconcileWeave(ctx, node, cli, effectiveEnv, onLog)
        return result
    }
    /** 处理 PreinstallStore.pending 中的全部目录项，并原子记录结果。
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
        // 与 PluginManagerActivity.baseEnv() 一样显式把 files/.tools 放进 PATH，沿用同一隔离环境与仅冷却期例外。
        val effectiveEnv = effectiveEnv(ctx, env)
        val results = ArrayList<PreinstallResult>(pending.size)

        for ((index, id) in pending.withIndex()) {
            val item = PreinstallCatalog.find(id)
            if (item == null || PreinstallCatalog.find(id) != item) {
                results.add(PreinstallResult(id, PreinstallStatus.FAILED))
                onLog("WARN [preinstall] rejected unknown plugin id")
                continue
            }
            onState?.invoke("安装预装插件 " + (index + 1) + "/" + pending.size + "…")
            results.add(installOne(ctx, node, cli, effectiveEnv, item, "预装在线插件 (" + (index + 1) + "/" + pending.size + ")", onLog))
        }
        // 所有勾选项装完后再对账 Weave 的配套保护插件：保证它排在 profile.bundles 最后。失败只记录，不影响已装项。
        reconcileWeave(ctx, node, cli, effectiveEnv, onLog)
        PreinstallStore.recordRun(ctx, results)
        val okCount = results.count { it.status != PreinstallStatus.FAILED }
        onLog("OK [preinstall] finished: " + okCount + " ok, " + (results.size - okCount) + " failed / " + results.size + " selected")
        return results
    }
}
