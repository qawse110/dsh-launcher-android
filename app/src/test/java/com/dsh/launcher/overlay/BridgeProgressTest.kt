package com.dsh.launcher.overlay

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeProgressTest {
    @Test fun `解析 PTC 进度 JSON 并在缺失字段时给默认值`() {
        val obj = JSONObject()
            .put("status", "running")
            .put("phase", "ptc")
            .put("activityText", "PTC 调用 运行命令 · 第 3 次")
            .put("subToolName", "bash")
            .put("ptcSubCalls", 3)
            .put("phaseStartedAt", 1000L)
            .put("progressUpdatedAt", 9000L)
        val p = BridgeProgress.fromJson(obj)!!
        assertEquals("ptc", p.phase)
        assertEquals(3, p.ptcSubCalls)
        assertEquals("bash", p.subToolName)
        assertEquals(10000L, p.phaseElapsedMs(11000L))
        assertNull(BridgeProgress.fromJson(null))
    }

    @Test fun `PTC 子调用阶段展示次数与超过20秒后的已用时长`() {
        val base = BridgeProgress(phase = "ptc", activityText = "PTC 调用 读取文件 · 第 6 次", subToolName = "read", ptcSubCalls = 6)
        assertEquals("PTC 调用 读取文件 · 第 6 次", progressLabel(base, "running", 5_000L))
        assertEquals("PTC 调用 读取文件 · 第 6 次 · 已用 25秒", progressLabel(base, "running", 25_000L))
        // 非 running 状态不显示进度，回落到普通状态标签
        assertNull(progressLabel(base, "finished"))
        assertNull(progressLabel(null, "running"))
    }

    @Test fun `工具阶段拼接安全参数摘要且不重复拼接`() {
        val tool = BridgeProgress(phase = "tool", activityText = "调用 读取文件", activityDetail = "MainActivity.kt")
        assertEquals("调用 读取文件 · MainActivity.kt", progressLabel(tool, "running", 1000L))
        val ap = BridgeProgress(phase = "approval", activityText = "等待审批：bash", actionKind = "approval")
        assertEquals("等待审批：bash", progressLabel(ap, "running", 1_000_000L))
    }

    @Test fun `气泡优先显示进度但不污染正文段且无进度时行为不变`() {
        val p = BridgeProgress(phase = "ptc", activityText = "PTC 调用 运行命令 · 第 2 次", subToolName = "bash", ptcSubCalls = 2)
        val bubble = OverlayText.petBubble("running", "前面的正文。", "tool/call", "小助", true, true, true, p, 3000L)
        assertEquals("小助 · PTC 调用 运行命令 · 第 2 次 · 前面的正文。", bubble)
        val noProgress = OverlayText.petBubble("running", "正在读取项目文件", "tool/call", "小助", true, true, true)
        assertEquals("小助 · 调用工具 · 正在读取项目文件", noProgress)
        val full = buildOverlayText("running", "tool/call", "正文", true, true, false, p, 1000L)
        assertTrue(full.startsWith("PTC 调用 运行命令 · 第 2 次 · "))
        assertFalse(full.contains("PTC 调用") && full.split(" · ").count { it == "PTC 调用 运行命令" } > 1)
    }

    @Test fun `语音策略只在关键节点触发且严格限频`() {
        val pPtc = BridgeProgress(phase = "ptc", actionId = 10L, phaseStartedAt = 1000L)
        // 用 uptimeMs 初始值 100s 模拟系统启动已超过 PTC 冷却期（0 是开机瞬间）。
        val startNow = 100_000L
        val r1 = ProgressSpeechPolicy.next("running", pPtc, 0L, startNow, ProgressSpeechPolicy.State())
        assertTrue(r1.second != null)
        assertTrue(r1.second!!.text.contains("代码程序"))

        // 同一 PTC 阶段持续轮询，不再重复播“开始运行代码程序”
        val r2 = ProgressSpeechPolicy.next("running", pPtc, 15_000L, startNow + 15_000L, r1.first)
        // 25s 时还不足 30s 长任务阈值，也没有新事件，不应触发任何提示
        assertNull(r2.second)

        // 达到 30s 触发长任务提醒；随后 40s（累计70s但距上次仅40s）不再重复
        val r3 = ProgressSpeechPolicy.next("running", pPtc, 30_000L, startNow + 30_000L, r2.first)
        assertNotNull(r3.second)
        val r4 = ProgressSpeechPolicy.next("running", pPtc, 40_000L, startNow + 70_000L, r3.first)
        assertNull(r4.second)

        // 审批总是立即触发 interrupt 优先级
        val ap = BridgeProgress(phase = "approval", actionId = 99L, phaseStartedAt = 1000L)
        val r5 = ProgressSpeechPolicy.next("running", ap, 1000L, 81_000L, r4.first)
        assertEquals(2, r5.second!!.priority)
        assertTrue(r5.second!!.text.contains("审批"))
        assertNull(ProgressSpeechPolicy.next("finished", pPtc, 30_000L, 90_000L, r5.first).second)
    }
@Test fun `繁忙时不吞掉 PTC 提示而会在后续空闲轮次补播`() {
        val p = BridgeProgress(phase = "ptc", actionId = 1L, phaseStartedAt = 1000L)
        val busy = ProgressSpeechPolicy.next("running", p, 0L, 100_000L, ProgressSpeechPolicy.State(), busyForNormal = true)
        assertNull(busy.second)
        assertEquals("忙碌跳过时不应提前消费 lastActionId", -1L, busy.first.lastActionId)
        val free = ProgressSpeechPolicy.next("running", p, 2000L, 102_000L, busy.first, busyForNormal = false)
        assertTrue(free.second != null && free.second!!.text.contains("代码程序"))
    }
}
