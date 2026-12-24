package com.dsh.launcher.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayGeometryTest {
    private val screen = OverlaySize(1080, 2400)
    private val window = OverlaySize(200, 100)

    @Test fun `桌宠透明区域不允许拖动但状态条整条可拖`() {
        assertFalse(OverlayGeometry.allowsDrag("pet", downOnPet = false))
        assertTrue(OverlayGeometry.allowsDrag("pet", downOnPet = true))
        assertTrue(OverlayGeometry.allowsDrag("pill", downOnPet = false))
    }

    @Test fun `夹紧保留屏内位置`() {
        assertEquals(OverlayPoint(500, 700), OverlayGeometry.clampToScreen(OverlayPoint(500, 700), window, screen))
    }

    @Test fun `夹紧修复负坐标`() {
        assertEquals(OverlayPoint(0, 0), OverlayGeometry.clampToScreen(OverlayPoint(-30, -10), window, screen))
    }

    @Test fun `夹紧修复右越界与下越界`() {
        assertEquals(OverlayPoint(880, 2300), OverlayGeometry.clampToScreen(OverlayPoint(1000, 2390), window, screen))
    }

    @Test fun `夹紧带边距时保留安全距离`() {
        assertEquals(OverlayPoint(10, 10), OverlayGeometry.clampToScreen(OverlayPoint(0, 0), window, screen, 10))
        assertEquals(OverlayPoint(870, 2290), OverlayGeometry.clampToScreen(OverlayPoint(2000, 3000), window, screen, 10))
    }

    @Test fun `窗口大于屏幕不产生反向坐标`() {
        assertEquals(OverlayPoint(0, 0), OverlayGeometry.clampToScreen(OverlayPoint(500, 500), OverlaySize(1200, 2500), screen))
    }

    @Test fun `窗口大于屏幕时边距仍作为左上界`() {
        assertEquals(OverlayPoint(10, 10), OverlayGeometry.clampToScreen(OverlayPoint(500, 500), OverlaySize(1200, 2500), screen, 10))
    }

    @Test fun `负边距按零处理`() {
        assertEquals(OverlayGeometry.clampToScreen(OverlayPoint(-5, 2500), window, screen), OverlayGeometry.clampToScreen(OverlayPoint(-5, 2500), window, screen, -20))
    }

    @Test fun `左半屏吸附左侧并保留纵向`() {
        assertEquals(OverlayPoint(0, 500), OverlayGeometry.snapToEdge(OverlayPoint(300, 500), window, screen))
    }

    @Test fun `右半屏吸附右侧并保留纵向`() {
        assertEquals(OverlayPoint(880, 500), OverlayGeometry.snapToEdge(OverlayPoint(700, 500), window, screen))
    }

    @Test fun `左右等距时留在左侧`() {
        assertEquals(OverlayPoint(0, 500), OverlayGeometry.snapToEdge(OverlayPoint(440, 500), window, screen))
    }

    @Test fun `吸附同时把纵向夹紧屏幕`() {
        assertEquals(OverlayPoint(880, 0), OverlayGeometry.snapToEdge(OverlayPoint(500, -50), window, screen))
        assertEquals(OverlayPoint(880, 2300), OverlayGeometry.snapToEdge(OverlayPoint(500, 9999), window, screen))
    }

    @Test fun `带边距的贴边保留相同边距`() {
        assertEquals(OverlayPoint(8, 300), OverlayGeometry.snapToEdge(OverlayPoint(430, 300), window, screen, 8))
        assertEquals(OverlayPoint(872, 300), OverlayGeometry.snapToEdge(OverlayPoint(450, 300), window, screen, 8))
        assertEquals(OverlayPoint(8, 300), OverlayGeometry.snapToEdge(OverlayPoint(440, 300), window, screen, 8))
    }

    @Test fun `极窄屏幕贴边不小于边距`() {
        assertEquals(OverlayPoint(8, 8), OverlayGeometry.snapToEdge(OverlayPoint(100, 100), OverlaySize(400, 400), OverlaySize(300, 300), 8))
    }

    @Test fun `默认状态条位置沿用旧偏移`() {
        assertEquals(OverlayPoint(30, 450), OverlayGeometry.defaultPosition("pill", screen, 3f))
        assertEquals(OverlayPoint(15, 225), OverlayGeometry.defaultPosition("unknown", OverlaySize(720, 1280), 1.5f))
    }

    @Test fun `默认桌宠位置沿用旧偏移`() {
        assertEquals(OverlayPoint(630, 1140), OverlayGeometry.defaultPosition("pet", screen, 3f))
        assertEquals(OverlayPoint(495, 650), OverlayGeometry.defaultPosition("pet", OverlaySize(720, 1280), 1.5f))
    }

    @Test fun `极小屏默认桌宠不产生负坐标`() {
        assertEquals(OverlayPoint(0, 0), OverlayGeometry.defaultPosition("pet", OverlaySize(100, 200), 3f))
    }

    @Test fun `气泡优先放右半屏宠物上方并靠内侧对齐`() {
        val result = OverlayGeometry.placeBubble(OverlayPoint(800, 1000), OverlaySize(200, 300), OverlaySize(300, 100), screen, 12, 24)
        assertEquals(BubblePlacement(700, 888, true), result)
    }

    @Test fun `左半屏气泡与宠物左沿对齐`() {
        val result = OverlayGeometry.placeBubble(OverlayPoint(50, 1000), OverlaySize(200, 300), OverlaySize(300, 100), screen, 12, 24)
        assertEquals(BubblePlacement(50, 888, true), result)
    }

    @Test fun `上方空间不足时翻到宠物下方`() {
        val result = OverlayGeometry.placeBubble(OverlayPoint(50, 100), OverlaySize(200, 300), OverlaySize(300, 100), screen, 12, 24)
        assertEquals(BubblePlacement(50, 412, false), result)
    }

    @Test fun `上下都放不下且下方更宽时贴底夹紧`() {
        val result = OverlayGeometry.placeBubble(OverlayPoint(50, 1000), OverlaySize(200, 300), OverlaySize(300, 3000), screen, 12, 24)
        assertFalse(result.abovePet)
        assertEquals(50, result.x)
        assertEquals(24, result.y)
    }

    @Test fun `上下都放不下且上方更宽时贴顶夹紧`() {
        val result = OverlayGeometry.placeBubble(OverlayPoint(800, 2100), OverlaySize(200, 300), OverlaySize(300, 3000), screen, 12, 24)
        assertTrue(result.abovePet)
        assertEquals(700, result.x)
        assertEquals(24, result.y)
    }

    @Test fun `气泡超宽时水平夹紧到屏幕`() {
        val result = OverlayGeometry.placeBubble(OverlayPoint(1000, 1000), OverlaySize(100, 200), OverlaySize(300, 100), screen, 12, 24)
        assertEquals(780, result.x)
        assertTrue(result.abovePet)
    }

    @Test fun `速度样本少于三个视为无效`() {
        assertEquals(0f, OverlayGeometry.estimateThrowVelocity(emptyList()), 0f)
        assertEquals(0f, OverlayGeometry.estimateThrowVelocity(listOf(MotionSample(0f, 0f, 0), MotionSample(100f, 0f, 100))), 0f)
    }

    @Test fun `水平抛掷速度按首末采样与毫秒差估算`() {
        val samples = listOf(MotionSample(0f, 0f, 1000), MotionSample(40f, 0f, 1050), MotionSample(100f, 0f, 1100))
        assertEquals(1000f, OverlayGeometry.estimateThrowVelocity(samples), 0.001f)
    }

    @Test fun `斜向抛掷速度取位移向量的模长`() {
        val samples = listOf(MotionSample(0f, 0f, 100), MotionSample(15f, 20f, 150), MotionSample(30f, 40f, 200))
        assertEquals(500f, OverlayGeometry.estimateThrowVelocity(samples), 0.001f)
    }

    @Test fun `时间差边界外与倒流视为无效`() {
        val x = { t: Long -> listOf(MotionSample(0f, 0f, 0), MotionSample(10f, 0f, 10), MotionSample(30f, 0f, t)) }
        assertEquals(0f, OverlayGeometry.estimateThrowVelocity(x(30)), 0f)
        assertEquals(0f, OverlayGeometry.estimateThrowVelocity(x(350)), 0f)
        assertEquals(0f, OverlayGeometry.estimateThrowVelocity(x(-30)), 0f)
        assertTrue(OverlayGeometry.estimateThrowVelocity(x(31)) > 0f)
        assertTrue(OverlayGeometry.estimateThrowVelocity(x(349)) > 0f)
    }

    @Test fun `零位移样本速度为零`() {
        val samples = listOf(MotionSample(10f, 10f, 0), MotionSample(10f, 10f, 50), MotionSample(10f, 10f, 100))
        assertEquals(0f, OverlayGeometry.estimateThrowVelocity(samples), 0f)
    }

    @Test fun `抛掷向量各分量按上限裁剪`() {
        val fast = listOf(MotionSample(0f, 0f, 0), MotionSample(200f, -50f, 50), MotionSample(400f, -100f, 100))
        assertEquals(3200f to -1000f, OverlayGeometry.throwVector(fast, 3200f))
        val slow = listOf(MotionSample(0f, 0f, 0), MotionSample(10f, -5f, 50), MotionSample(20f, -10f, 100))
        assertEquals(200f to -100f, OverlayGeometry.throwVector(slow, 3200f))
    }

    @Test fun `无效样本不产生抛掷向量`() {
        val one = listOf(MotionSample(0f, 0f, 0))
        assertNull(OverlayGeometry.throwVector(one, 3200f))
        val boundary = listOf(MotionSample(0f, 0f, 0), MotionSample(10f, 0f, 15), MotionSample(20f, 0f, 30))
        assertNull(OverlayGeometry.throwVector(boundary, 3200f))
    }
}
