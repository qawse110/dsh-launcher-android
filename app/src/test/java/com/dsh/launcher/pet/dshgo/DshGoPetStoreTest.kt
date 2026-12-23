package com.dsh.launcher.pet.dshgo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DshGoPetStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var ctx: Context

    @Before fun setUp() { ctx = ApplicationProvider.getApplicationContext(); DshGoPetStore.scan(ctx).forEach { DshGoPetStore.delete(ctx, it.overlayId) } }

    @Test fun realBitmapDecodeAndLocalInstallCommitPreservesExactPng() {
        val sheet = DshGoTestPacks.png(2, 2)
        val zip = tmp.newFile("pet.zip").also { it.writeBytes(DshGoTestPacks.validZip(sheet = sheet)) }
        DshGoAndroidDecode.verify(sheet, 2, 2)
        val installed = DshGoPetStore.installLocalZip(ctx, zip)
        assertEquals("test-pet", installed.manifest.id)
        assertEquals("测试团子", installed.manifest.name)
        assertEquals("local", installed.meta?.installedFrom)
        assertTrue(installed.dir.isDirectory)
        assertArrayEquals(sheet, File(installed.dir, "cat.png").readBytes())
        assertTrue(File(installed.dir, "pack.json").isFile)
        val loaded = DshGoPetStore.findByOverlayId(ctx, installed.overlayId)
        assertNotNull(loaded)
        assertEquals(installed.displayName, loaded!!.displayName)
        assertEquals("Tester", loaded.manifest.author)
        assertEquals(1, DshGoPetStore.scan(ctx).size)
    }

    @Test fun realDecodeRejectsDimensionLieAndInvalidImage() {
        val sheet = DshGoTestPacks.png(2, 2)
        try { DshGoAndroidDecode.verify(sheet, 3, 2); fail("size mismatch should fail") } catch (_: DshGoPetException) {}
        // 结构损坏/CRC 由 DshGoPng 安装门拒绝；单独调用实际解码器时，伪造 PNG 头也必须失败。
        val forged = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52)
        try { DshGoAndroidDecode.verify(forged, 2, 2); fail("forged png should fail") } catch (_: DshGoPetException) {}
    }

    @Test fun workshopInstallConflictAndExplicitReplaceThenDelete() {
        val zipFile = tmp.newFile("pet.zip").also { it.writeBytes(DshGoTestPacks.validZip()) }
        val v = DshGoPackageValidator.validate(zipFile, decode = DshGoAndroidDecode::verify)
        val meta = DshGoInstallMeta("workshop", v.manifest.id, "test-pet", "1.0.0", DshGoHash.sha256File(zipFile), "https://go.chimneys.ai/market/workshop/pet/test-pet/1.0.0/" + DshGoHash.sha256File(zipFile) + ".zip", 123L)
        val first = DshGoPetStore.installWorkshopZip(ctx, zipFile, v, meta, allowReplace = false)
        assertEquals("workshop", first.meta?.installedFrom)
        // 同一工坊来源同包内容可幂等重装，不需要弹冲突。
        val again = DshGoPetStore.installWorkshopZip(ctx, zipFile, v, meta.copy(installedAt = 456L), allowReplace = false)
        assertEquals(456L, again.meta?.installedAt)
        // 换成声明另一版本/摘要时，未确认必须冲突且保留旧安装。
        try { DshGoPetStore.installWorkshopZip(ctx, zipFile, v, meta.copy(workshopItemId = "another-item"), allowReplace = false); fail("conflict expected") }
        catch (e: DshGoReplaceConflict) { assertEquals("1.0.0", e.existing.meta?.version); assertEquals(v.manifest.id, e.incoming.manifest.id) }
        assertEquals("1.0.0", DshGoPetStore.findByOverlayId(ctx, first.overlayId)?.meta?.version)
        // 用户确认后替换；本地再次导入始终可更新同 id。
        val replaced = DshGoPetStore.installWorkshopZip(ctx, zipFile, v, meta.copy(version = "2.0.0", workshopItemId = "another-item"), allowReplace = true)
        assertEquals("2.0.0", replaced.meta?.version)
        val local = DshGoPetStore.installLocalZip(ctx, zipFile)
        assertEquals("local", local.meta?.installedFrom)
        assertEquals("测试团子", local.displayName)
        // 只剩一个活动目录，没有 staging/backup；删除后旧 overlayId 不可加载。
        assertEquals(1, DshGoPetStore.root(ctx).listFiles()?.count { it.isDirectory && !it.name.startsWith(".") } ?: 0)
        assertTrue(DshGoPetStore.delete(ctx, local.overlayId)); assertFalse(DshGoPetStore.delete(ctx, local.overlayId))
        assertEquals(null, DshGoPetStore.findByOverlayId(ctx, local.overlayId))
        assertFalse(DshGoPetStore.delete(ctx, overloadPrefix + "../../etc"))
    }

    companion object { private const val overloadPrefix = DshGoPetStore.OVERLAY_PREFIX }
}
