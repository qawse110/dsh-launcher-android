package com.dsh.launcher.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import android.graphics.Bitmap
import android.graphics.Color
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PetVisualBoundsTest {

    private fun sheet(w: Int, h: Int, rects: List<IntArray>): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        for (r in rects) {
            for (y in r[1] until r[3]) for (x in r[0] until r[2]) bmp.setPixel(x, y, Color.WHITE)
        }
        return bmp
    }

    @Test fun `alpha 扫描忽略透明边框与低 alpha`() {
        val bmp = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        bmp.setPixel(3, 4, Color.WHITE)
        bmp.setPixel(7, 8, Color.argb(10, 255, 255, 255))
        val b = AlphaBoundsScanner.scan(bmp)
        assertEquals(VisualBounds(3, 4, 4, 5), b)
    }

    @Test fun `全透明返回 null`() {
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        assertEquals(null, AlphaBoundsScanner.scan(bmp))
    }

    @Test fun `多列多行按行动画并集归一为格内坐标`() {
        val bmp = sheet(20, 24, listOf(
            intArrayOf(0, 0, 2, 2),
            intArrayOf(12, 0, 14, 2),
        ))
        val b = AlphaBoundsScanner.scanCells(bmp, 10, 12, 0, 2)
        assertEquals(0, b!!.left)
        assertEquals(0, b.top)
        assertEquals(4, b.right)
        assertEquals(2, b.bottom)
    }

    @Test fun `可见高度与缩放换算不受画布留白影响`() {
        val box = VisualBounds(4, 10, 40, 74)
        // 轮廓高 64px → 目标 76dp×3 = 228px，缩放 3.5625，换算后高度正好 228。
        val (scale, px) = AlphaBoundsScanner.scaledHeightPx(box, 76, 3f)
        assertEquals(228f / 64f, scale, 0.001f)
        assertEquals(228, px)
        assertTrue(AlphaBoundsScanner.isOpaque(sheet(4, 4, listOf(intArrayOf(1, 1, 3, 3))), 1, 1))
        assertFalse(AlphaBoundsScanner.isOpaque(sheet(4, 4, listOf(intArrayOf(1, 1, 3, 3))), 0, 0))
    }
}
