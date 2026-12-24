package com.dsh.launcher.pet.dshgo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DshGoContourSizingTest {
    private lateinit var ctx: Context
    @Before fun setUp() { ctx = ApplicationProvider.getApplicationContext(); DshGoSheetCache.clear() }

    private fun install(
        canvas: Int,
        contentH: Int,
        ink: Int,
        cornersOnly: Boolean = false,
        inkX: Int = 0,
        inkY: Int = 0,
        inkW: Int = ink,
        inkH: Int = ink,
    ): DshGoInstalledPet {
        val manifest = "{\"schema\":1,\"id\":\"contour-pet\",\"name\":\"轮廓宠物\",\"author\":\"Tester\",\"license\":\"CC0-1.0\",\"source\":\"https://example.org/contour\",\"canvas\":{\"w\":$canvas,\"h\":$canvas},\"contentBox\":{\"x\":0,\"y\":${canvas - contentH},\"w\":$canvas,\"h\":$contentH},\"animations\":{\"idle\":{\"sheet\":\"cat.png\",\"frameW\":$canvas,\"frameH\":$canvas,\"cols\":1,\"box\":{\"x\":0,\"y\":0,\"w\":$canvas,\"h\":$canvas},\"frames\":[{\"i\":0,\"ms\":100}]}},\"states\":" + DshGoTestPacks.CORE_STATES + "}"
        val png = DshGoTestPacks.png(canvas, canvas, Color.TRANSPARENT)
        // 中央画一个 ink×ink 的不透明方块，模拟不同分辨率的真实身体。
        val bmp = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size).copy(Bitmap.Config.ARGB_8888, true)
        if (cornersOnly) {
            for (y in 0 until 3) for (x in 0 until 3) bmp.setPixel(x, y, Color.WHITE)
            for (y in ink - 3 until ink) for (x in ink - 3 until ink) bmp.setPixel(x, y, Color.WHITE)
        } else {
            for (y in inkY until (inkY + inkH).coerceAtMost(canvas)) {
                for (x in inkX until (inkX + inkW).coerceAtMost(canvas)) bmp.setPixel(x, y, Color.WHITE)
            }
        }
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        val zip = File(ctx.cacheDir, "contour-$canvas.zip").also {
            it.writeBytes(DshGoTestPacks.zipBytes("pack.json" to manifest.toByteArray(), "cat.png" to out.toByteArray()))
        }
        return DshGoPetStore.installLocalZip(ctx, zip)
    }

    @Test fun `同一可见高度下 1x 与 2x 图集显示尺寸一致`() {
        val a = install(40, 40, 40)
        val b = install(80, 80, 80)
        val va = DshGoPetView(ctx, a, 76, { 1000L }, Random(1))
        val vb = DshGoPetView(ctx, b, 76, { 1000L }, Random(1))
        assertEquals(76 * ctx.resources.displayMetrics.density, va.metrics.pxPerArt * 40, 0.6f)
        assertEquals(76 * ctx.resources.displayMetrics.density, vb.metrics.pxPerArt * 80, 0.6f)
        assertTrue(kotlin.math.abs(va.preferredHeight - vb.preferredHeight) <= 1)
    }

    @Test fun `透明留白不命中不透明身体命中`() {
        val pet = install(40, 40, 40, cornersOnly = true)
        val v = DshGoPetView(ctx, pet, 76, { 1000L }, Random(1))
        v.layout(0, 0, v.preferredWidth, v.preferredHeight)
        val canvas = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(canvas))
        // 只有左上/右下两个 3×3 小方块：窗口 bbox 内含大片透明区，中心空白不命中。
        assertTrue(v.hitTest(1f, 1f, 1000L))
        assertFalse(v.hitTest(v.width / 2f, v.height / 2f, 1000L))
        canvas.recycle()
    }

    @Test fun `可见高度按墨迹而不是 contentBox 计算`() {
        // contentBox 高 40，但实际身体只有 20 像素：窗口应按身体收紧，而不是按协议框放大。
        val pet = install(40, 40, ink = 0, inkW = 20, inkH = 20)
        val v = DshGoPetView(ctx, pet, 76, { 1000L }, Random(1))
        val density = ctx.resources.displayMetrics.density
        val expected = (76 * density).toInt().coerceAtLeast(1)
        assertEquals("墨迹高度应等于 76dp", expected.toDouble(), v.preferredHeight.toDouble(), 1.0)
        assertEquals("身体宽度按墨迹 20 像素", expected.toDouble(), v.preferredWidth.toDouble(), 1.0)
    }

    @Test fun `非镜像动画不会因镜像空间撑宽窗口`() {
        // 靠左的 10×30 身体，如果无条件并入镜像空间，宽度会接近 30 像素。
        val pet = install(40, 30, ink = 0, inkX = 0, inkY = 0, inkW = 10, inkH = 30)
        val v = DshGoPetView(ctx, pet, 76, { 1000L }, Random(1))
        val density = ctx.resources.displayMetrics.density
        val ppp = 76 * density / 30f
        val expected = kotlin.math.ceil(10 * ppp).toInt()
        assertEquals("非镜像画面只应覆盖 10 像素", expected.toDouble(), v.preferredWidth.toDouble(), 1.0)
        assertTrue("不应被镜像空间扩到接近整格", v.preferredWidth < kotlin.math.ceil(20 * ppp).toInt())
    }
}
