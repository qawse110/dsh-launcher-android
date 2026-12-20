package com.dsh.launcher.ui

/** 主界面语义状态；与 Activity 生命周期解耦，便于纯 JVM 测试。 */
enum class LauncherPhase { FIRST_INSTALL, STOPPED, RUNNING, FLOWING, ERROR }

/** 主卡的呈现文案。颜色/图标由界面层按 phase 选择，不进入纯模型。 */
data class LauncherPresentation(
    val title: String,
    val subtitle: String,
    val primaryLabel: String,
    val statusBadge: String,
)

/**
 * 主界面状态 → 文案的唯一映射。
 * 重构只改变排版与配色，不应悄悄改变服务状态或按钮含义。
 */
object LauncherUiModel {
    fun present(
        phase: LauncherPhase,
        version: String,
        port: Int,
        flowTitle: String? = null,
        flowSubtitle: String? = null,
    ): LauncherPresentation = when (phase) {
        LauncherPhase.RUNNING -> LauncherPresentation(
            title = "DeepSeek Harness 已就绪",
            subtitle = "本地服务运行中 · 127.0.0.1:" + port,
            primaryLabel = "打开 DeepSeek Harness",
            statusBadge = "在线",
        )
        LauncherPhase.STOPPED -> LauncherPresentation(
            title = "服务未运行",
            subtitle = "DSH v" + version + " 已安装。启动本地服务后会自动打开工作台。",
            primaryLabel = "启动服务",
            statusBadge = "离线",
        )
        LauncherPhase.FIRST_INSTALL -> LauncherPresentation(
            title = "先完成安装，再开始使用",
            subtitle = "首次可选择在线预装插件，再下载并装配本地服务，通常需几分钟。完成后会自动打开工作台。",
            primaryLabel = "选择预装插件并安装",
            statusBadge = "待安装",
        )
        LauncherPhase.FLOWING -> LauncherPresentation(
            title = flowTitle?.takeIf { it.isNotBlank() } ?: "正在准备…",
            subtitle = flowSubtitle?.takeIf { it.isNotBlank() }
                ?: "正在准备本地服务，就绪后会自动打开工作台。",
            primaryLabel = "请稍候…",
            statusBadge = "启动中",
        )
        LauncherPhase.ERROR -> LauncherPresentation(
            title = "启动未完成",
            subtitle = "可以重试，或到命令控制台查看完整日志后排查。",
            primaryLabel = "重试",
            statusBadge = "需要处理",
        )
    }
}
