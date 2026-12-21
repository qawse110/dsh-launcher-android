package com.dsh.launcher.overlay

/** 悬浮窗展示文本的纯格式化规则，状态条与设置页预览共用。 */
object OverlayText {
    /** 状态条最近输出片段：完整模式最多 160 字，紧凑模式 24 字。 */
    fun snippet(text: String, fullMode: Boolean): String {
        if (text.isBlank()) return ""
        return text.take(if (fullMode) 160 else 24)
    }

    /** 桌宠气泡：名称、状态标签、最近输出按开启项拼接；最近输出最多 40 字。 */
    fun petBubble(
        status: String,
        text: String,
        event: String?,
        name: String,
        showName: Boolean,
        showStatus: Boolean,
        showLastText: Boolean,
    ): String {
        val namePart = if (showName) name else ""
        val label = if (showStatus) statusLabel(status, event) else ""
        val snippet = if (showLastText && text.isNotBlank()) text.take(40) else ""
        return listOf(namePart, label, snippet).filter { it.isNotBlank() }.joinToString(" · ")
    }
}
