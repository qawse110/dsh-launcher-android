package com.dsh.launcher.overlay

import org.json.JSONObject

/**
 * 从 dsh-status-bridge /status 读取的结构化任务进度（PTC 子调用、普通工具、审批、压缩、重试）。
 * lastText 只承载 AI 正文，进度文本放在 activityText，绝不混入 TTS 正文朗读。
 */
data class BridgeProgress(
    val phase: String = "model",
    val activityText: String = "",
    val activityDetail: String? = null,
    val toolName: String? = null,
    val subToolName: String? = null,
    val ptcSubCalls: Int = 0,
    val ptcErrors: Int = 0,
    val stepIndex: Int? = null,
    val phaseStartedAt: Long = 0L,
    val progressUpdatedAt: Long = 0L,
    val actionId: Long = 0L,
    val actionKind: String? = null,
) {
    companion object {
        fun fromJson(obj: JSONObject?): BridgeProgress? {
            if (obj == null) return null
            val phase = obj.optString("phase", "model").ifBlank { "model" }
            val step = if (obj.has("stepIndex") && !obj.isNull("stepIndex")) obj.optInt("stepIndex") else null
            return BridgeProgress(
                phase = phase,
                activityText = obj.optString("activityText", ""),
                activityDetail = obj.optString("activityDetail", "").ifBlank { null },
                toolName = obj.optString("toolName", "").ifBlank { null },
                subToolName = obj.optString("subToolName", "").ifBlank { null },
                ptcSubCalls = obj.optInt("ptcSubCalls", 0),
                ptcErrors = obj.optInt("ptcErrors", 0),
                stepIndex = step,
                phaseStartedAt = obj.optLong("phaseStartedAt", 0L),
                progressUpdatedAt = obj.optLong("progressUpdatedAt", 0L),
                actionId = obj.optLong("actionId", 0L),
                actionKind = obj.optString("actionKind", "").ifBlank { null },
            )
        }
    }

    /** 距上次收到该 phase 新事件过去了多久（用于 PTC 长耗时心跳文案）。 */
    fun phaseElapsedMs(nowMs: Long): Long =
        if (phaseStartedAt <= 0L) 0L else (nowMs - phaseStartedAt).coerceAtLeast(0L)
}
