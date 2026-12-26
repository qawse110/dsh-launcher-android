package com.dsh.launcher.overlay

/**
 * 进度语音决策纯策略（便于 JVM 单测限频与去重）：
 * - 审批：最优先，同一 actionId 只提醒一次；
 * - 新 PTC 阶段：每次新顶层调用进入 ptc（actionId 改变）提示一次（20s 冷却内不连播）；
 * - 长任务（PTC/普通工具运行超 30s）：每 60s 最多提醒一次当前已用时长（首次满足阈值即播）。
 */
object ProgressSpeechPolicy {
    const val LONG_TASK_MS = 30_000L
    const val LONG_TASK_INTERVAL_MS = 60_000L
    const val PTC_COOLDOWN_MS = 20_000L

    data class State(
        val lastActionId: Long = -1L,
        val lastPhase: String? = null,
        val lastApprovalActionId: Long = -1L,
        val lastPtcAt: Long = 0L,
        val lastLongTaskAt: Long = -1L,
    )

    data class Cue(val text: String, val priority: Int) // priority 2 = approval/interrupt, 1 = normal append

    /** 若调用方因队列忙决定本次不播音，传 skip=true 返回不推进状态的 prev，避免吞掉该提示。 */
    fun next(status: String, progress: BridgeProgress?, elapsedMs: Long, nowMs: Long, prev: State, busyForNormal: Boolean = false): Pair<State, Cue?> {
        if (status != "running") {
            // 离开 running 时清 lastPhase，避免下一轮紧接着的 PTC 被误判为仍在同一段内。
            return prev.copy(lastPhase = null) to null
        }
        if (progress == null || progress.phaseStartedAt < 0L) return prev to null
        var st = prev.copy(lastPhase = progress.phase)
        if (progress.phase == "approval" && progress.actionId != prev.lastApprovalActionId) {
            st = st.copy(lastApprovalActionId = progress.actionId)
            return st to Cue("需要主人审批一下，打开看看哦", priority = 2)
        }
        val enteredPtc = progress.phase == "ptc" &&
            (prev.lastPhase != "ptc" || progress.actionId != prev.lastActionId)
        if (enteredPtc) {
            st = st.copy(lastActionId = progress.actionId)
            if (nowMs - prev.lastPtcAt >= PTC_COOLDOWN_MS) {
                if (busyForNormal) return prev to null
                st = st.copy(lastPtcAt = nowMs)
                return st to Cue("开始运行代码程序，有进展会告诉你", priority = 1)
            }
        }
        val longCooldownOk = prev.lastLongTaskAt < 0L || nowMs - prev.lastLongTaskAt >= LONG_TASK_INTERVAL_MS
        if ((progress.phase == "ptc" || progress.phase == "tool") && elapsedMs >= LONG_TASK_MS && longCooldownOk) {
            if (busyForNormal) return prev to null
            st = st.copy(lastLongTaskAt = nowMs)
            val min = (elapsedMs / 60000L).toInt()
            val sec = ((elapsedMs % 60000L) / 1000L).toInt()
            val dur = if (min > 0) "${min}分钟" else "${maxOf(sec, 30)}秒"
            return st to Cue("还在执行中，已经进行了$dur，别担心", priority = 1)
        }
        return st to null
    }
}
