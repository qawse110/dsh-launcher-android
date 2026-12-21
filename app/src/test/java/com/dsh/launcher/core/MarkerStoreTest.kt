package com.dsh.launcher.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** MarkerStore：键值读写、持久化重载、旧点文件一次性导入（P1-4 收尾的回归保险）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MarkerStoreTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before fun reset() = MarkerStore.resetForTest()
    @After fun cleanup() {
        File(ctx.filesDir, "state").deleteRecursively()
        // 旧点文件若被测试重建也一并清掉
        listOf(".termux-ok", ".node-ok", ".prebuilt-ok", ".extra-plugins-ok", ".harness-tools-ok", ".stub-applied")
            .forEach { File(ctx.filesDir, it).delete() }
        MarkerStore.resetForTest()
    }

    @Test fun `put get remove 基本语义`() {
        MarkerStore.put(ctx, "k1", "v1")
        assertEquals("v1", MarkerStore.get(ctx, "k1"))
        assertTrue(MarkerStore.has(ctx, "k1"))
        MarkerStore.remove(ctx, "k1")
        assertFalse(MarkerStore.has(ctx, "k1"))
        assertNull(MarkerStore.get(ctx, "k1"))
    }

    @Test fun `put 后重新加载能从盘恢复（持久化）`() {
        MarkerStore.put(ctx, "termux", "6")
        MarkerStore.resetForTest() // 模拟进程重启：仅清缓存，不删盘
        assertEquals("6", MarkerStore.get(ctx, "termux"))
    }

    @Test fun `remove 后重载不复活`() {
        MarkerStore.put(ctx, "node", "ok")
        MarkerStore.remove(ctx, "node")
        MarkerStore.resetForTest()
        assertNull(MarkerStore.get(ctx, "node"))
    }


    @Test fun `已有 json 时直接加载，不读取历史点文件`() {
        MarkerStore.put(ctx, "existing", "1") // 触发 json 创建
        File(ctx.filesDir, ".termux-ok").writeText("9")
        MarkerStore.resetForTest()
        assertNull(MarkerStore.get(ctx, "termux")) // 不导入
        assertTrue(File(ctx.filesDir, ".termux-ok").exists()) // 原文件保留不动
    }

    @Test fun `AssetSync 键值接口与 apk 版本判定`() {
        val asset = "dsh-runtime.json"
        val target = File(ctx.cacheDir, "asset.bin").apply { writeBytes(ctx.assets.open(asset).readBytes()) }
        assertFalse(AssetSync.isSynced(ctx, "prebuilt", asset, target, 29L))
        assertTrue(AssetSync.markSynced(ctx, "prebuilt", asset, 29L))
        assertTrue(AssetSync.isSynced(ctx, "prebuilt", asset, target, 29L))
        assertFalse(AssetSync.isSynced(ctx, "prebuilt", asset, target, 30L))
        assertFalse(AssetSync.isSynced(ctx, "prebuilt", asset, File(ctx.cacheDir, "missing"), 29L))
    }

    @Test fun `AssetSync 同 versionCode 的 APK 换包即使旧目标未变也判定未同步`() {
        val asset = "dsh-runtime.json"
        // 模拟旧 APK 留下的 marker：指纹是旧磁盘目标（旧归档）而非当前 APK 的资产。
        val oldTarget = File(ctx.cacheDir, "asset-old-source.tgz").apply { writeText("old bundled archive") }
        MarkerStore.put(ctx, "prebuilt", "apk:29#${legacyTargetFingerprint(oldTarget)}")
        assertFalse(AssetSync.isSynced(ctx, "prebuilt", asset, oldTarget, 29L))
        // 重新从当前 APK 资产拷贝并记录源指纹后，才允许跳过下一次复制。
        assertTrue(AssetSync.copyAsset(ctx, asset, oldTarget))
        assertTrue(AssetSync.markSynced(ctx, "prebuilt", asset, 29L))
        assertTrue(AssetSync.isSynced(ctx, "prebuilt", asset, oldTarget, 29L))
    }

    @Test fun `AssetSync 目标被篡改时判定未同步`() {
        val asset = "dsh-runtime.json"
        val target = File(ctx.cacheDir, "asset-target-fp.bin").apply { writeText("v1") }
        AssetSync.markSynced(ctx, "prebuilt", asset, 29L)
        assertFalse(AssetSync.isSynced(ctx, "prebuilt", asset, target, 29L))
        // 换成当前 APK 的真实内容后命中源指纹。
        assertTrue(AssetSync.copyAsset(ctx, asset, target))
        assertTrue(AssetSync.isSynced(ctx, "prebuilt", asset, target, 29L))
        // 同 versionCode，目标又被改写 → 必须重新拷贝。
        target.writeText("v2 with different content and length")
        assertFalse(AssetSync.isSynced(ctx, "prebuilt", asset, target, 29L))
    }

    @Test fun `AssetSync 旧格式 marker（无指纹）视为未同步并可通过重新标记升级`() {
        val asset = "dsh-runtime.json"
        val target = File(ctx.cacheDir, "asset-legacy.bin").apply { writeBytes(ctx.assets.open(asset).readBytes()) }
        // 模拟旧版本写入的 marker
        MarkerStore.put(ctx, "extra-plugins", "apk:29")
        assertFalse(AssetSync.isSynced(ctx, "extra-plugins", asset, target, 29L))
        assertTrue(AssetSync.markSynced(ctx, "extra-plugins", asset, 29L))
        assertTrue(AssetSync.isSynced(ctx, "extra-plugins", asset, target, 29L))
    }

    @Test fun `AssetSync 目录指纹：源目录拷贝、标记与目标变化回归`() {
        val dir = File(ctx.cacheDir, "asset-fp-dir")
        dir.deleteRecursively()
        assertFalse(AssetSync.isSynced(ctx, "extra-plugins", "extra-plugins", dir, 29L))
        assertTrue(AssetSync.copyAssetDir(ctx, "extra-plugins", dir, clearFirst = true))
        assertTrue(dir.walkTopDown().count { it.isFile } > 0)
        assertFalse(AssetSync.isSynced(ctx, "extra-plugins", "extra-plugins", dir, 29L))
        assertTrue(AssetSync.markSynced(ctx, "extra-plugins", "extra-plugins", 29L))
        assertTrue(AssetSync.isSynced(ctx, "extra-plugins", "extra-plugins", dir, 29L))
        // 增加一个文件 → 目标指纹变化，判定未同步。
        File(dir, "sub/c.txt").apply { parentFile!!.mkdirs() }.writeText("ccc")
        assertFalse(AssetSync.isSynced(ctx, "extra-plugins", "extra-plugins", dir, 29L))
        dir.deleteRecursively()
    }

    /** 旧 AssetSync 写入目标指纹的算法，仅用于构造升级前设备上的真实旧 marker。 */
    private fun legacyTargetFingerprint(f: File): String {
        val crc = java.util.zip.CRC32()
        val bytes = f.readBytes()
        crc.update(f.length().toString().toByteArray())
        crc.update(bytes, 0, minOf(bytes.size, 64 * 1024))
        return java.lang.Long.toHexString(crc.value)
    }
}
