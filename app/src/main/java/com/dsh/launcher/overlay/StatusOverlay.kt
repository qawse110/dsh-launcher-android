package com.dsh.launcher.overlay

import com.dsh.launcher.core.*
import com.dsh.launcher.overlay.*
import com.dsh.launcher.service.*
import com.dsh.launcher.tts.*
import com.dsh.launcher.ui.*
import com.dsh.launcher.R

/**
 * dsh 状态悬浮窗的内容格式化。
 * 把 status + lastEvent + 结构化进度转成可读中文，并拼接最近输出片段。
 */
fun statusLabel(status: String, event: String? = null): String = when (status) {
    "running" -> when (event) {
        "turn/start" -> "思考中"
        "user/message" -> "收到消息"
        "assistant/message" -> "输出中"
        "tool/call" -> "调用工具"
        "tool/ptc-dispatch-start" -> "运行工具"
        else -> "dsh 运行中"
    }
    "finished" -> "AI 输出完成"
    "failed" -> "出错了"
    else -> "dsh 空闲"
}

private fun formatElapsedCn(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60
    val s = totalSec % 60
    return if (m > 0) "%d分%02d秒".format(m, s) else "%d秒".format(s)
}

/**
 * 把结构化进度转成简短阶段标签；无有效进度时返回 null 交由 statusLabel 兜底。
 * elapsedMs 为该 phase 已持续时长（用于长时间无子事件时提示仍在跑而非假死）。
 */
fun progressLabel(progress: BridgeProgress?, status: String, elapsedMs: Long = 0L): String? {
    if (status != "running" || progress == null) return null
    val act = progress.activityText.ifBlank { null } ?: return null
    return when {
        progress.phase == "approval" -> act
        progress.phase == "ptc" -> {
            val tail = if (elapsedMs >= 20_000L) " · 已用 ${formatElapsedCn(elapsedMs)}" else ""
            act + tail
        }
        progress.phase == "tool" -> {
            val detail = progress.activityDetail?.takeIf { it.isNotBlank() }?.take(20)
            if (detail != null && !act.contains(detail)) "$act · $detail" else act
        }
        else -> act
    }
}

fun buildOverlayText(
    status: String,
    event: String?,
    text: String,
    showStatus: Boolean,
    showLastText: Boolean,
    fullMode: Boolean,
    progress: BridgeProgress? = null,
    progressElapsedMs: Long = 0L,
): String {
    val pLabel = progressLabel(progress, status, progressElapsedMs)
    val statusText = if (showStatus) (pLabel ?: statusLabel(status, event)) else ""
    val snippet = if (showLastText) OverlayText.snippet(text, fullMode) else ""
    return listOf(statusText, snippet).filter { it.isNotBlank() }.joinToString(" · ")
}
