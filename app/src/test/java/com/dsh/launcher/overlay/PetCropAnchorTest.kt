package com.dsh.launcher.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetCropAnchorTest {
    private val screen = OverlaySize(1080, 2280)

    @Test fun `动作变大时保持底部中心且不越出屏幕`() {
        val p = OverlayPoint(400, 1600)
        val current = OverlaySize(100, 200)
        val next = OverlaySize(160, 320)
        val bottom = p.y + current.height
        val cx = p.x + current.width / 2
        val target = OverlayGeometry.clampToScreen(
            OverlayPoint(cx - next.width / 2, bottom - next.height),
            next,
            screen,
        )
        assertEquals(370, target.x)
        assertEquals(1480, target.y)
        assertTrue(target.y + next.height <= screen.height)
    }

    @Test fun `贴底动作变小时仍以脚底为锚`() {
        val p = OverlayPoint(400, 2080)
        val current = OverlaySize(100, 200)
        val next = OverlaySize(100, 100)
        val bottom = p.y + current.height
        val cx = p.x + current.width / 2
        val target = OverlayGeometry.clampToScreen(
            OverlayPoint(cx - next.width / 2, bottom - next.height),
            next,
            screen,
        )
        assertEquals(400, target.x)
        assertEquals(2180, target.y)
        assertEquals(bottom, target.y + next.height)
    }
}
