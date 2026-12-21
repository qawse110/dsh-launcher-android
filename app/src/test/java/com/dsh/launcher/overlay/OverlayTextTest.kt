package com.dsh.launcher.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayTextTest {
    @Test fun `空白正文不产生片段`() {
        assertEquals("", OverlayText.snippet("   \n", false))
        assertEquals("", OverlayText.snippet("", true))
    }

    @Test fun `紧凑片段最多二十四字`() {
        val input = "一二三四五六七八九十".repeat(3)
        assertEquals(input.take(24), OverlayText.snippet(input, false))
        assertEquals(24, OverlayText.snippet(input, false).length)
    }

    @Test fun `完整片段最多一百六十字`() {
        val input = "甲".repeat(300)
        assertEquals(160, OverlayText.snippet(input, true).length)
        assertEquals(input.take(160), OverlayText.snippet(input.take(200), true))
    }

    @Test fun `短文本两种模式保持不变`() {
        assertEquals("正在整理结果。", OverlayText.snippet("正在整理结果。", false))
        assertEquals("正在整理结果。", OverlayText.snippet("正在整理结果。", true))
    }

    @Test fun `气泡按名称状态正文顺序拼接`() {
        assertEquals(
            "小助 · 调用工具 · 正在读取项目文件",
            OverlayText.petBubble("running", "正在读取项目文件", "tool/call", "小助", true, true, true)
        )
    }

    @Test fun `气泡三个显示项可独立关闭`() {
        assertEquals("调用工具 · 正在读取项目文件", OverlayText.petBubble("running", "正在读取项目文件", "tool/call", "小助", false, true, true))
        assertEquals("小助 · 正在读取项目文件", OverlayText.petBubble("running", "正在读取项目文件", "tool/call", "小助", true, false, true))
        assertEquals("小助 · 调用工具", OverlayText.petBubble("running", "正在读取项目文件", "tool/call", "小助", true, true, false))
    }

    @Test fun `气泡全部关闭不留下分隔符`() {
        assertEquals("", OverlayText.petBubble("running", "正文", "tool/call", "小助", false, false, false))
    }

    @Test fun `空白名称正文不留下分隔符`() {
        assertEquals("调用工具", OverlayText.petBubble("running", "  ", "tool/call", "  ", true, true, true))
        assertEquals("输出中 · 正文", OverlayText.petBubble("running", "正文", "assistant/message", "", true, true, true))
    }

    @Test fun `气泡状态映射保持工具事件与失败完成语义`() {
        assertTrue(OverlayText.petBubble("running", "", "tool/call", "小助", true, true, true).endsWith("调用工具"))
        assertTrue(OverlayText.petBubble("failed", "", "turn/end", "小助", false, true, false).contains("出错了"))
        assertEquals("AI 输出完成", OverlayText.petBubble("finished", "", null, "小助", false, true, false))
        assertEquals("dsh 空闲", OverlayText.petBubble("idle", "", null, "", false, true, false))
    }

    @Test fun `气泡最近输出最多四十字`() {
        val input = "字".repeat(60)
        val out = OverlayText.petBubble("running", input, "assistant/message", "", false, false, true)
        assertEquals(input.take(40), out)
        assertEquals(40, out.length)
    }

    @Test fun `状态条片段和气泡共用同一截断规则`() {
        val input = "测".repeat(180)
        assertEquals(input.take(160), OverlayText.snippet(input, true))
        assertEquals(input.take(40), OverlayText.petBubble("running", input, null, "", false, false, true))
    }
}
