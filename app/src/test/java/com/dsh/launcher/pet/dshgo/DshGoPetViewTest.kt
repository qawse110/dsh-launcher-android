package com.dsh.launcher.pet.dshgo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class DshGoPetViewTest {
    private lateinit var ctx: Context
    @Before fun setUp() { ctx = ApplicationProvider.getApplicationContext(); DshGoSheetCache.clear() }

    private fun install(extra: String = ""): DshGoInstalledPet {
        val m = DshGoManifestParser.parse(DshGoTestPacks.manifest(extra = extra))
        val zip = File(ctx.cacheDir, "view-test.zip").also { it.writeBytes(DshGoTestPacks.validZip(pack = DshGoManifestParser.canonicalJson(m).toByteArray())) }
        return DshGoPetStore.installLocalZip(ctx, zip)
    }

    @Test fun frameDrawingTapHitBoxesAndDragLifecycle() {
        val m = DshGoManifestParser.parse(DshGoTestPacks.manifest(extra = ",\"reactions\":{\"tapLeft\":[\"idle\"],\"tapRight\":[\"idle\"],\"tickle\":[\"idle\"],\"drag\":[\"idle\"]}"))
        val zip = File(ctx.cacheDir, "view-test2.zip").also { it.writeBytes(DshGoTestPacks.zipBytes("pack.json" to DshGoManifestParser.canonicalJson(m).toByteArray(), "cat.png" to DshGoTestPacks.png(2, 2))) }
        val installed = DshGoPetStore.installLocalZip(ctx, zip)
        var now = 1000L
        val view = DshGoPetView(ctx, installed, 40, { now }, Random(7))
        assertTrue(view.metrics.widthPx > 0 && view.metrics.heightPx > 0)
        view.layout(0, 0, view.metrics.widthPx, view.metrics.heightPx)
        // 先在离屏 Canvas 上真实走完 onDraw + BitmapFactory 解码（Robolectric native graphics）。
        val image = Bitmap.createBitmap(view.metrics.widthPx, view.metrics.heightPx, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        val centreX = view.width / 2f; val centreY = view.height / 2f
        assertTrue(view.hitTest(centreX, centreY, now))
        assertFalse(view.hitTest(-1f, -1f, now))
        assertFalse(view.onUserTouchDown(-1f, -1f, now))
        assertTrue(view.onUserTouchDown(centreX, centreY, now))
        assertFalse(view.handleTap(-1f, -1f, now))
        assertTrue(view.handleTap(centreX * 0.5f, centreY, now))
        assertTrue(view.handleTap(centreX * 0.5f, centreY, now + 200))
        // 第三次触发 tickle，1.1 秒窗口后重新计数。
        assertTrue(view.handleTap(centreX * 1.5f, centreY, now + 400))
        now += 2000
        assertTrue(view.handleTap(centreX, centreY, now))
        view.onDragStart(now)
        view.onTransport(10f, now + 10)
        view.onTransport(10f, now + 60)
        view.onTransport(-5f, now + 100)
        view.onTransportEnd()
        view.onAgentSignal("running", "tool/call", now + 200)
        view.onAgentSignal("finished", null, now + 400)
        view.onAgentSignal("failed", "error", now + 600)
        now += 10000
        view.draw(Canvas(image))
        view.onClearReaction()
        view.onForceIdle(now)
        view.stop()
        image.recycle()
    }

    @Test fun metricsScaleToBodyAndSleepWakeTouch() {
        val installed = install()
        val manifest = installed.manifest
        val a = DshGoMetrics.forManifest(2f, 30, manifest)
        assertTrue(a.widthPx >= 1 && a.heightPx >= 1)
        var now = 0L
        val view = DshGoPetView(ctx, installed, 30, { now }, Random(1))
        view.layout(0, 0, view.metrics.widthPx, view.metrics.heightPx)
        assertTrue(view.onUserTouchDown(1f, 1f, 0L))
        now = 10_000L
        // 持续活动工作状态不睡。
        view.onAgentSignal("running", "tool/call", now)
        now = 80_000L
        assertTrue(view.hitTest(1f, 1f, now))
        view.onAgentSignal("idle", null, now)
        now = 141_000L
        // 触摸能命中并唤醒；重复触摸仍是有效互动。
        assertTrue(view.onUserTouchDown(1f, 1f, now))
        assertNotNull(view.metrics)
        view.stop()
    }
}
