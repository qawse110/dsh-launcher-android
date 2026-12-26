package com.dsh.launcher.overlay

object OverlayText {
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
        progress: BridgeProgress? = null,
        progressElapsedMs: Long = 0L,
    ): String {
        val namePart = if (showName) name else ""
        val label = if (showStatus) (progressLabel(progress, status, progressElapsedMs) ?: statusLabel(status, event)) else ""
        val snippet = if (showLastText && text.isNotBlank()) text.take(40) else ""
        return listOf(namePart, label, snippet).filter { it.isNotBlank() }.joinToString(" · ")
    }
}
