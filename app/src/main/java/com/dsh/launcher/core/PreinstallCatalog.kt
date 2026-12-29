package com.dsh.launcher.core

enum class PreinstallSource { NPM, GITHUB }

/** 首装可选的一个在线插件；身份与说明随目录固定，安装版本/提交在执行时从官方来源解析。 */
data class PreinstallPlugin(
    val packageName: String,
    /** 原验证基线与文档参考，不再作为运行期安装版本；npm 实际安装 latest，GitHub 安装默认分支最新提交。 */
    val version: String,
    val title: String,
    val summary: String,
    val source: PreinstallSource = PreinstallSource.NPM,
    /** 仅顾问开发版使用：固定 GitHub owner/repo 坐标，提交在安装/更新时解析默认分支 HEAD。 */
    val githubRepo: String? = null,
) {
    /** 仅用于展示/文档的历史已验证基线，不能直接传给安装命令。 */
    val baselineSpec: String
        get() = if (source == PreinstallSource.GITHUB) GITHUB_REPO + "#b517dda3c393bbec93aef8780c53d8298124f0d4" else packageName + "@" + version

    companion object {
        const val GITHUB_SLUG = "yjh051108/dsh-advisor"
        const val GITHUB_REPO = "github:yjh051108/dsh-advisor"
    }
}

/**
 * 首装预装插件目录（19 项，身份/摘要白名单）。
 * v4.30 起 npm 项在首次安装执行时解析 registry latest，GitHub 项解析默认分支最新提交；
 * 原精确版本与提交值仅作为已验证基线和文档参考。安装规格仍由解析器 + acceptsResolved 严格重建/校验。
 * v4.21 起部分项属实验/桌面能力：会话回滚缺 Android 原生存储、精简预设缺非 Windows 的 fl_bash、Agent 浏览器依赖桌面 Chrome，摘要与 README 明示预期边界；安装成功不等于功能可用。
 * 所有项默认不选，由用户知情后选择；白名单身份随 APK 固定，版本/提交在安装时解析，用户不选的插件不会下载，内置组件不在此列表内。
 */
object PreinstallCatalog {
    const val SOURCE_DSH_VERSION = "0.3.0-rc.4"
    const val SOURCE_PROFILE = "desktop"

    val plugins: List<PreinstallPlugin> = listOf(
        PreinstallPlugin(
            "@liustack/modsearch", "5.10.17", "联网搜索",
            "为模型补充搜索、X 搜索与网页抓取。",
        ),
        PreinstallPlugin(
            "dsh-context", "0.97.0", "上下文洞察",
            "查看 token、成本与缓存命中统计。",
        ),
        PreinstallPlugin(
            "@weibaohui/dsh-continue", "0.3.13", "自动续跑",
            "中断后自动续跑，支持限流退避。",
        ),
        PreinstallPlugin(
            "@michengai/dsh-archive-manager", "1.10.3", "会话归档",
            "归档、恢复、收藏并诊断会话日志。",
        ),
        PreinstallPlugin(
            "@michengai/dsh-btw", "1.4.10", "只读旁问",
            "基于当前上下文只读提问，不打断主会话。",
        ),
        PreinstallPlugin(
            "@michengai/dsh-skills-manager", "1.5.15", "技能管理",
            "安全加载并管理本机的 Agent Skills。",
        ),
        PreinstallPlugin(
            "@goodandready/dsh-goal", "0.2.52", "目标管理",
            "设置 Token 预算、里程碑与复盘。",
        ),
        PreinstallPlugin(
            "@linxin666/dsh-client-ui-git-graph", "0.4.14", "Git 图谱",
            "查看 Git 图，在空白会话中选择分支。",
        ),
        PreinstallPlugin(
            "dshmarket", "1.88.5", "插件市场",
            "在 DSH 内按需发现、安装社区插件。",
        ),
        PreinstallPlugin(
            "dsh-compaction-weave", "0.8.25", "上下文压缩",
            "增量摘要并保留进度；自动附带保护插件，隔离 flash 预设的压缩偏好改写。",
        ),
        PreinstallPlugin(
            "dsh-better-sidebar", "0.35.1", "增强侧栏",
            "文件预览、Git、任务与终端工作台，窄屏自动收为抽屉。",
        ),
        PreinstallPlugin(
            "dsh-perm-gate", "5.10.85", "权限审批门控",
            "高级选项：改变工具审批方式，增加自动审查与人工确认档位。",
        ),
        PreinstallPlugin(
            "ds-harness-remote", "0.6.11", "远程访问",
            "高级选项：经端到端加密 P2P，从其他设备访问本机会话与工作区。",
        ),
        PreinstallPlugin(
            "@xmanrui/dsh-im", "5.14.0", "IM 消息渠道",
            "进阶选项：连接微信、飞书、钉钉、QQ、Telegram 等，需配置账号。",
        ),
        PreinstallPlugin(
            "dsh-mobile-plugin", "0.5.209", "移动桥接",
            "进阶选项：为官方 DSH 移动 App 提供连接桥接，需另配移动端。",
        ),
        PreinstallPlugin(
            "dsh-rewind-plugin", "0.29.0", "会话回滚",
            "实验选项：回滚会话并恢复工作区文件；Android 缺可用原生存储，文件恢复预计不可用。",
        ),
        PreinstallPlugin(
            "dsh-flash-presets", "0.4.3", "精简预设组合",
            "实验选项：精简·混合 Flash 预设；随包 fl_bash 仅 Windows，Android 将缺少该工具。",
        ),
        PreinstallPlugin(
            "dsh-ego-browser", "0.17.3", "Agent 浏览器",
            "实验选项：浏览器自动化与观察窗；依赖桌面 Chrome/Chromium，手机端可能无法启动。",
        ),
        PreinstallPlugin(
            "@yjh051108/dsh-advisor", "1.2.0", "顾问复核（开发版）",
            "从 GitHub 默认分支最新提交安装的源码开发版：按需/周期/交付前二轮模型复核，需另配模型。",
            source = PreinstallSource.GITHUB, githubRepo = PreinstallPlugin.GITHUB_SLUG,
        ),
    )

    private val byName: Map<String, PreinstallPlugin> = plugins.associateBy { it.packageName }

    fun find(packageName: String): PreinstallPlugin? = byName[packageName]

    /** 当前 profile 尚不存在的可选目录项（按目录顺序）；仅按实时安装状态，不受首装跳过/失败历史限制。 */
    fun missingFrom(installedNames: Iterable<String>): List<PreinstallPlugin> {
        val installed = installedNames.toSet()
        return plugins.filter { it.packageName !in installed }
    }

    /** 只保留目录中存在的 id，按清单顺序去重，不信任预持久化内容。 */
    fun normalize(ids: Iterable<String>): List<String> {
        val wanted = ids.toSet()
        return plugins.map { it.packageName }.filter { it in wanted }
    }

    /** 运行期解析出的精确 npm 版本或固定仓库的 40 位 GitHub 提交必须与目录身份完全一致。 */
    fun acceptsResolved(item: PreinstallPlugin, resolvedSpec: String): Boolean {
        if (byName[item.packageName] != item) return false
        return when (item.source) {
            PreinstallSource.NPM -> {
                if (item.githubRepo != null || !PluginUpdateLogic.validPackageName(item.packageName)) return false
                val prefix = item.packageName + "@"
                if (!resolvedSpec.startsWith(prefix)) return false
                PluginUpdateLogic.validNpmExactSpec(item.packageName, resolvedSpec.removePrefix(prefix))
            }
            PreinstallSource.GITHUB -> item.packageName == "@yjh051108/dsh-advisor" && item.githubRepo == PreinstallPlugin.GITHUB_SLUG && PluginUpdateLogic.validGitSpec(resolvedSpec, PreinstallPlugin.GITHUB_SLUG)
        }
    }
}
