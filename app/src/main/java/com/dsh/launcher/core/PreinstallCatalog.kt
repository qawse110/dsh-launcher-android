package com.dsh.launcher.core

/** 首装可选的一个在线插件；版本固定在经核对可安装的精确版本，不跟随 latest。 */
data class PreinstallPlugin(
    val packageName: String,
    val version: String,
    val title: String,
    val summary: String,
    /** 仅 @yjh051108/dsh-advisor 使用：从用户指定 GitHub 源按 40 位提交安装，不解析手机上的 link: 路径。 */
    val gitCommit: String? = null,
) {
    /** 传给 dsh plugin add 的精确 npm 规格或白名单 GitHub 固定提交，不接受范围或额外参数。 */
    val spec: String
        get() = if (gitCommit != null) GITHUB_REPO + "#" + gitCommit else packageName + "@" + version

    companion object {
        const val GITHUB_REPO = "github:yjh051108/dsh-advisor"
        const val GITHUB_COMMIT = "b517dda3c393bbec93aef8780c53d8298124f0d4"
    }
}

/**
 * 首装预装插件目录（v4.16 创建 10 项；v4.19 +3；v4.20 +3；v4.21 移除 B 站并纳入四项试验/开发候选，共 19 项）。
 * 来源：在运行的 DSH 0.3.0-rc.4 desktop profile 中实际启用；npm 项固定精确版本，顾问开发版从用户指定 GitHub 源固定提交安装。
 * v4.21 起部分项属实验/桌面能力：会话回滚缺 Android 原生存储、精简预设缺非 Windows 的 fl_bash、Agent 浏览器依赖桌面 Chrome，摘要与 README 明示预期边界；安装成功不等于功能可用。
 * 所有项默认不选，由用户知情后选择；清单随 APK 固定，用户不选的插件不会下载，内置四项不在此列表内。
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
            "从 GitHub v1.2.0 固定提交安装的源码开发版：按需/周期/交付前二轮模型复核，需另配模型。",
            gitCommit = PreinstallPlugin.GITHUB_COMMIT,
        ),
    )

    private val byName: Map<String, PreinstallPlugin> = plugins.associateBy { it.packageName }

    // 固定清单只允许这些字符；用于安装前再次断言，避免 shell 解释器接触元字符。
    private val safeSpec = Regex("""^(@[a-z0-9._-]+/)?[a-z0-9._-]+@[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z.-]+)?$""")
    private val safeGitCommit = Regex("""^[0-9a-f]{40}$""")

    fun find(packageName: String): PreinstallPlugin? = byName[packageName]

    /** 只保留目录中存在的 id，按清单顺序去重，不信任预持久化内容。 */
    fun normalize(ids: Iterable<String>): List<String> {
        val wanted = ids.toSet()
        return plugins.map { it.packageName }.filter { it in wanted }
    }

    fun isSafeSpec(item: PreinstallPlugin): Boolean {
        // 目录条目按值不可变：等价副本仍安全，任何字段篡改都与目录不再相等。
        if (byName[item.packageName] != item) return false
        val commit = item.gitCommit
        if (commit != null) {
            // 只允许目录已核实的顾问仓库 + 固定 40 位提交；版本用于展示/结果核验，不参与拼接。
            return item.packageName == "@yjh051108/dsh-advisor" &&
                item.version == "1.2.0" &&
                item.spec.startsWith(PreinstallPlugin.GITHUB_REPO + "#") &&
                safeGitCommit.matches(commit) && commit == PreinstallPlugin.GITHUB_COMMIT
        }
        return safeSpec.matches(item.spec)
    }

    /** 生成 shell 参数前的唯一入口：未知 id 一律丢弃，且规格来自固定目录。 */
    fun specsFor(ids: Iterable<String>): List<String> =
        normalize(ids).map { byName.getValue(it).spec }
}
