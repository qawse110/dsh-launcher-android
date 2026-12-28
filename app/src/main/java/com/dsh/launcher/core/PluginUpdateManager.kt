package com.dsh.launcher.core

/** 执行期的更新计划：重新解析最新版并构造严格校验的官方 dsh plugin add 参数与环境。 */
object PluginUpdateManager {
    class UpdateException(message: String) : Exception(message)
    data class Plan(
        val packageName: String,
        val target: String,
        val args: List<String>,
        val env: Map<String, String>,
    )

    /** 仅放开 pnpm 默认发布冷却期；不放行构建脚本、不关闭 trustPolicy/exotic 检查、不豁免 DSH 兼容性。 */
    fun cooldownOnlyEnv(): Map<String, String> = mapOf("pnpm_config_minimum_release_age" to "0")

    fun planNpmUpdate(packageName: String, resolveLatest: (String) -> PluginReleaseSource.NpmRelease): Plan {
        val release = resolveLatest(packageName)
        if (release.packageName != packageName) throw UpdateException("解析返回的包名不一致")
        val spec = PluginUpdateLogic.npmExactSpec(packageName, release.version) ?: throw UpdateException("最新版本号不是合法精确 SemVer")
        if (release.registry != PluginReleaseSource.REGISTRY_OFFICIAL && release.registry != PluginReleaseSource.REGISTRY_MIRROR) throw UpdateException("registry 来源不在白名单")
        val args = listOf("add", spec, "--save-exact", "--registry=" + release.registry)
        return Plan(packageName, spec, args, cooldownOnlyEnv())
    }

    fun planGithubUpdate(packageName: String, slug: String, resolveHead: (String) -> PluginReleaseSource.GitRelease): Plan {
        val parts = slug.split("/")
        if (parts.size != 2) throw UpdateException("GitHub 仓库格式不合法")
        val release = resolveHead(slug)
        if (release.slug != slug) throw UpdateException("解析返回的仓库不一致")
        val spec = PluginUpdateLogic.gitExactSpec(parts[0], parts[1], release.commit) ?: throw UpdateException("GitHub 最新提交不是合法 40 位 SHA")
        return Plan(packageName, spec, listOf("add", spec), emptyMap())
    }

    fun plan(target: PluginUpdateLogic.DependencySource): Plan = when (target.kind) {
        PluginUpdateLogic.SourceKind.NPM -> planNpmUpdate(target.packageName) { PluginReleaseSource.resolveNpm(it) }
        PluginUpdateLogic.SourceKind.GITHUB -> planGithubUpdate(target.packageName, target.coordinate) { PluginReleaseSource.resolveGithubHead(it) }
        else -> throw UpdateException(target.reason.ifBlank { "该插件来源不支持更新" })
    }

    /**
     * 顺序执行选中项；每项执行前重新解析，失败不阻断后续。runner 返回官方 dsh CLI 退出码。
     * 不把 CLI 失败当作更新成功；调用方负责依据退出码刷新安装清单。
     */
    fun runSelected(
        targets: List<PluginUpdateLogic.DependencySource>,
        runner: (Plan, String) -> Int,
        onLog: (String) -> Unit,
        planner: (PluginUpdateLogic.DependencySource) -> Plan = { plan(it) },
    ): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        for (target in targets) {
            try {
                val plan = planner(target)
                onLog(">> 更新 " + target.packageName + " → " + plan.target)
                val code = runner(plan, "更新 " + target.packageName)
                val ok = code == 0
                onLog((if (ok) "✓ " else "✗ ") + target.packageName + " 更新" + (if (ok) "完成" else "失败（exit=" + code + "）"))
                out.add(target.packageName to ok)
            } catch (t: Throwable) {
                onLog("✗ " + target.packageName + " 更新失败：" + (t.message ?: t.javaClass.simpleName).take(240))
                out.add(target.packageName to false)
            }
        }
        return out
    }
}
