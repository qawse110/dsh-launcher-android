package com.dsh.launcher.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodexContourSizingTest {

    private fun atlas(): CodexPetAtlas {
        // 8 列、2 行：每格 10×10，只在格子中间画 4×6 的不透明身体。
        val bmp = Bitmap.createBitmap(80, 20, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        for (row in 0 until 2) for (col in 0 until 8) {
            for (y in 2 until 8) for (x in 3 until 7) {
                bmp.setPixel(col * 10 + x, row * 10 + y, Color.WHITE)
            }
        }
        return CodexPetAtlas(bmp, 10, 10, 8)
    }

    @Test fun `行轮廓只包含不透明身体而不含整格留白`() {
        val a = atlas()
        assertEquals(VisualBounds(3, 2, 7, 8), a.rowBounds(0))
        assertEquals(VisualBounds(3, 2, 7, 8), a.idleBounds())
    }

    @Test fun `可见高度由轮廓决定且透明留白不命中`() {
        val scale = 76f / 6f
        val view = PetOverlayView(androidx.test.core.app.ApplicationProvider.getApplicationContext(), atlas(), scale, VisualBounds(3, 2, 7, 8))
        assertEquals(51, view.currentVisualBounds().width)
        assertEquals(77, view.currentVisualBounds().height)
        view.layout(0, 0, view.currentVisualBounds().width, view.currentVisualBounds().height)
        // 窗口布局宽度可能尚未由测试设置；命中按当前 crop 原点映射，身体内一定命中、外侧不命中。
        assertTrue(view.alphaHitTest(1f, 1f))
        assertFalse(view.alphaHitTest(60f, 1f))
    }

    @Test fun `裁剪后绘制仍完整落在窗口内`() {
        val scale = 76f / 6f
        val view = PetOverlayView(androidx.test.core.app.ApplicationProvider.getApplicationContext(), atlas(), scale, VisualBounds(3, 2, 7, 8))
        val bounds = view.currentVisualBounds()
        view.layout(0, 0, bounds.width, bounds.height)
        val canvas = Bitmap.createBitmap(bounds.width, bounds.height, Bitmap.Config.ARGB_8888)
        canvas.eraseColor(Color.TRANSPARENT)
        view.draw(Canvas(canvas))
        val ink = AlphaBoundsScanner.scan(canvas)
        assertEquals(0, ink!!.top)
        assertTrue(ink.height >= 74)
        assertTrue(ink.right <= bounds.width)
        canvas.recycle()
    }
}
