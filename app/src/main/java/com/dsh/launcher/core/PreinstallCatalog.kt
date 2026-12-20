package com.dsh.launcher.core

/** 首装可选的一个在线插件；版本固定为运行中的 desktop DSH 0.3.0-rc.4 实际启用版本。 */
data class PreinstallPlugin(
    val packageName: String,
    val version: String,
    val title: String,
    val summary: String,
) {
    /** 传给 dsh plugin add 的精确 npm 规格，不接受范围或额外参数。 */
    val spec: String get() = packageName + "@" + version
}

/**
 * 首装预装插件目录（v4.16）。
 * 来源：正在运行的 DSH 0.3.0-rc.4 desktop profile 的 dsh.profile.bundles 与实际安装版本，
 * 仅保留纯 JS/Web、无需桌面浏览器/Windows 运行时/额外原生二进制的已启用插件。
 * 清单随 APK 固定；用户不选的插件不会下载，内置四项不在此列表内。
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
            "增量摘要并保留进度，让长会话更耐用。",
        ),
    )

    private val byName: Map<String, PreinstallPlugin> = plugins.associateBy { it.packageName }

    // 固定清单只允许这些字符；用于安装前再次断言，避免 shell 解释器接触元字符。
    private val safeSpec = Regex("""^(@[a-z0-9._-]+/)?[a-z0-9._-]+@[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z.-]+)?$""")

    fun find(packageName: String): PreinstallPlugin? = byName[packageName]

    /** 只保留目录中存在的 id，按清单顺序去重，不信任预持久化内容。 */
    fun normalize(ids: Iterable<String>): List<String> {
        val wanted = ids.toSet()
        return plugins.map { it.packageName }.filter { it in wanted }
    }

    fun isSafeSpec(item: PreinstallPlugin): Boolean =
        byName[item.packageName] === item && safeSpec.matches(item.spec)

    /** 生成 shell 参数前的唯一入口：未知 id 一律丢弃，且规格来自固定目录。 */
    fun specsFor(ids: Iterable<String>): List<String> =
        normalize(ids).map { byName.getValue(it).spec }
}
