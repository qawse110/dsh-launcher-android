package com.dsh.launcher.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetDisplaySizingTest {

    private fun screen(w: Int, h: Int, d: Float) = ScreenMetrics(w, h, d)

    @Test fun `参考机型三档缩小为小 40 中 56 大 76dp`() {
        val s = screen(1080, 2280, 3f)
        assertEquals(1f, PetDisplaySizing.scale(s), 0.001f)
        assertEquals(40, PetDisplaySizing.scaledVisibleHeightDp("small", s))
        assertEquals(56, PetDisplaySizing.scaledVisibleHeightDp("medium", s))
        assertEquals(76, PetDisplaySizing.scaledVisibleHeightDp("large", s))
        assertEquals(40, PetDisplaySizing.SMALL_VISIBLE_DP)
        assertEquals(56, PetDisplaySizing.MEDIUM_VISIBLE_DP)
        assertEquals(76, PetDisplaySizing.LARGE_VISIBLE_DP)
    }

    @Test fun `小屏高密度机按比例缩小`() {
        val s = screen(640, 1136, 2f)
        assertTrue(PetDisplaySizing.scale(s) < 1f)
        assertEquals(42, PetDisplaySizing.scaledVisibleHeightDp(56, s))
        assertEquals(30, PetDisplaySizing.scaledVisibleHeightDp(40, s))
    }

    @Test fun `大屏平板放大但不超过上限`() {
        val tablet = screen(1600, 2560, 2f)
        assertEquals(1.68f, PetDisplaySizing.scale(tablet), 0.01f)
        assertEquals(94, PetDisplaySizing.scaledVisibleHeightDp(56, tablet))
        assertEquals(67, PetDisplaySizing.scaledVisibleHeightDp(40, tablet))
    }

    @Test fun `横屏保持与竖屏相同档位尺寸且不超高度上限`() {
        val portrait = screen(1080, 2280, 3f)
        val landscape = screen(2280, 1080, 3f)
        assertEquals(PetDisplaySizing.scale(portrait), PetDisplaySizing.scale(landscape), 0.001f)
        for (size in listOf("small", "medium", "large")) {
            val portraitHeight = PetDisplaySizing.scaledVisibleHeightDp(size, portrait)
            val landscapeHeight = PetDisplaySizing.scaledVisibleHeightDp(size, landscape)
            assertEquals("横屏不再因方向缩小 " + size, portraitHeight, landscapeHeight)
            assertTrue(landscapeHeight <= PetDisplaySizing.maxHeightDp(landscape))
        }
        assertEquals(76, PetDisplaySizing.scaledVisibleHeightDp("large", landscape))
    }

    @Test fun `极小屏不会产生零尺寸`() {
        val tiny = screen(240, 320, 1f)
        assertTrue(PetDisplaySizing.scaledVisibleHeightDp(40, tiny) > 0)
        assertTrue(PetDisplaySizing.scaledVisibleHeightDp(76, tiny) > 0)
    }

    @Test fun `三档大小在手机与平板上都严格有序`() {
        for (s in listOf(screen(1080, 2280, 3f), screen(1600, 2560, 2f), screen(720, 1520, 2f))) {
            val small = PetDisplaySizing.scaledVisibleHeightDp("small", s)
            val medium = PetDisplaySizing.scaledVisibleHeightDp("medium", s)
            val large = PetDisplaySizing.scaledVisibleHeightDp("large", s)
            assertTrue("档位应递增: $small/$medium/$large", small < medium && medium < large)
        }
    }

    @Test fun `尺寸不超过屏幕高度的四分之一`() {
        for (s in listOf(screen(1080, 2280, 3f), screen(2280, 1080, 3f), screen(1440, 3200, 4f))) {
            assertTrue(PetDisplaySizing.scaledVisibleHeightDp("small", s) <= PetDisplaySizing.maxHeightDp(s))
            assertTrue(PetDisplaySizing.scaledVisibleHeightDp("large", s) <= PetDisplaySizing.maxHeightDp(s))
        }
    }
}
