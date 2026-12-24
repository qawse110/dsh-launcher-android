package com.dsh.launcher.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetDisplaySizingTest {

    private fun screen(w: Int, h: Int, d: Float) = ScreenMetrics(w, h, d)

    @Test fun `参考机型不缩放`() {
        val s = screen(1080, 2280, 3f)
        assertEquals(1f, PetDisplaySizing.scale(s), 0.001f)
        assertEquals(76, PetDisplaySizing.scaledVisibleHeightDp("medium", s))
        assertEquals(56, PetDisplaySizing.scaledVisibleHeightDp("small", s))
        assertEquals(100, PetDisplaySizing.scaledVisibleHeightDp("large", s))
    }

    @Test fun `小屏高密度机按比例缩小`() {
        val s = screen(640, 1136, 2f)
        assertTrue(PetDisplaySizing.scale(s) < 1f)
        assertEquals(57, PetDisplaySizing.scaledVisibleHeightDp(76, s))
        assertEquals(42, PetDisplaySizing.scaledVisibleHeightDp(56, s))
    }

    @Test fun `大屏平板放大但不超过上限`() {
        val tablet = screen(1600, 2560, 2f)
        assertEquals(1.68f, PetDisplaySizing.scale(tablet), 0.01f)
        assertEquals(128, PetDisplaySizing.scaledVisibleHeightDp(76, tablet))
        assertEquals(94, PetDisplaySizing.scaledVisibleHeightDp(56, tablet))
    }

    @Test fun `横屏按高度收紧而不是被裁掉`() {
        val portrait = screen(1080, 2280, 3f)
        val landscape = screen(2280, 1080, 3f)
        val portraitHeight = PetDisplaySizing.scaledVisibleHeightDp(100, portrait)
        val landscapeHeight = PetDisplaySizing.scaledVisibleHeightDp(100, landscape)
        assertTrue(landscapeHeight < portraitHeight)
        assertTrue(landscapeHeight <= PetDisplaySizing.maxHeightDp(landscape))
        assertEquals(50, landscapeHeight)
    }

    @Test fun `极小屏不会产生零尺寸`() {
        val tiny = screen(240, 320, 1f)
        assertTrue(PetDisplaySizing.scaledVisibleHeightDp(56, tiny) > 0)
        assertTrue(PetDisplaySizing.scaledVisibleHeightDp(100, tiny) > 0)
    }

    @Test fun `三档大小在手机与平板上都严格有序`() {
        for (s in listOf(screen(1080, 2280, 3f), screen(1600, 2560, 2f), screen(720, 1520, 2f))) {
            val small = PetDisplaySizing.scaledVisibleHeightDp(56, s)
            val medium = PetDisplaySizing.scaledVisibleHeightDp(76, s)
            val large = PetDisplaySizing.scaledVisibleHeightDp(100, s)
            assertTrue("档位应递增: $small/$medium/$large", small < medium && medium < large)
        }
    }

    @Test fun `尺寸不超过屏幕高度的四分之一`() {
        for (s in listOf(screen(1080, 2280, 3f), screen(2280, 1080, 3f), screen(1440, 3200, 4f))) {
            assertTrue(PetDisplaySizing.scaledVisibleHeightDp(56, s) <= PetDisplaySizing.maxHeightDp(s))
            assertTrue(PetDisplaySizing.scaledVisibleHeightDp(100, s) <= PetDisplaySizing.maxHeightDp(s))
        }
    }
}
