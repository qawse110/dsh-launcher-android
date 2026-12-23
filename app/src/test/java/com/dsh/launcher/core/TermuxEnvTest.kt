package com.dsh.launcher.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** TermuxEnv：web 进程 export 集与子 shell 环境的契约测试（P0-1 单源化的回归保险）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TermuxEnvTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val nodeDir get() = File(ctx.filesDir, "node")

    @Before fun setup() {
        File(ctx.filesDir, "termux/usr/bin").apply { deleteRecursively(); mkdirs() }
        File(ctx.filesDir, "state").deleteRecursively()
        MarkerStore.resetForTest()
    }

    @Test fun `childShellEnv 包含全部必需键且 LD 顺序正确`() {
        val env = TermuxEnv.childShellEnv(ctx)
        val usr = File(ctx.filesDir, "termux/usr").absolutePath
        assertEquals(usr, env["PREFIX"])
        assertTrue(env.getValue("HOME").startsWith(ctx.filesDir.absolutePath))
        // JVM 单测在 Windows 上运行时盘符含冒号，不能按冒号 split 整个 PATH。
        val rawPath = env.getValue("PATH")
        assertTrue(rawPath.startsWith("$usr/bin:"))
        assertTrue(rawPath.contains(File(ctx.filesDir, "node/bin").absolutePath))
        val rawLd = env.getValue("LD_LIBRARY_PATH")
        assertTrue(rawLd.startsWith(File(ctx.filesDir, "node/lib").absolutePath + ":"))
        assertTrue(rawLd.endsWith(":$usr/lib"))
        assertEquals(TermuxRuntime.tmp(ctx).absolutePath, env["TMPDIR"])
        assertEquals("/dev/null", env["OPENSSL_CONF"])
    }

    @Test fun `webProcessExports 的 PATH 以 node bin 开头且含 tools 目录`() {
        val exports = TermuxEnv.webProcessExports(ctx, nodeDir).toMap()
        val rawPath = exports.getValue("PATH")
        assertTrue(rawPath.startsWith(File(nodeDir, "bin").absolutePath + ":"))
        assertTrue(rawPath.contains(File(ctx.filesDir, ".tools/bin").absolutePath))
        assertTrue(exports.containsKey("PREFIX"))
        // 未装 termux-exec 时不应出现 LD_PRELOAD 键
        assertFalse(exports.containsKey("LD_PRELOAD"))
    }

    @Test fun `webProcessExports 仅当内置 Chromium 存在时注入 EGO_LINUX_CHROME`() {
        val chromium = File(ctx.filesDir, "termux/usr/lib/chromium/chrome")
        chromium.delete()
        try {
            assertFalse(TermuxEnv.webProcessExports(ctx, nodeDir).toMap().containsKey("EGO_LINUX_CHROME"))
            chromium.parentFile!!.mkdirs()
            chromium.writeText("fake executable")
            val env = TermuxEnv.webProcessExports(ctx, nodeDir).toMap()
            assertEquals(chromium.absolutePath, env["EGO_LINUX_CHROME"])
            assertEquals(1, env.keys.count { it == "EGO_LINUX_CHROME" })
        } finally {
            chromium.delete()
        }
    }

    @Test fun `安装 termux-exec 后 LD_PRELOAD 注入子 shell 环境`() {
        val lib = File(ctx.filesDir, "termux/usr/lib").apply { mkdirs() }
        File(lib, "libtermux-exec-ld-preload.so").writeText("fake")
        MarkerStore.resetForTest()
        val env = TermuxEnv.childShellEnv(ctx)
        assertEquals(
            File(ctx.filesDir, "termux/usr/lib/libtermux-exec-ld-preload.so").absolutePath,
            env["LD_PRELOAD"]
        )
    }

    @Test fun `Magpie 的网页临时密钥不进入 DSH exports 且专用环境仅隔离补齐真实路径`() {
        val dshExports = TermuxEnv.webProcessExports(ctx, nodeDir).toMap()
        assertFalse(dshExports.containsKey("MAGPIE_WEB_KEY"))
        assertFalse(dshExports.containsKey("DSH_HOME"))
        val shell = TermuxEnv.childShellEnv(ctx)
        assertFalse(shell.containsKey("MAGPIE_WEB_KEY"))
        assertFalse(shell.containsKey("DSH_HOME"))
        val magpie = TermuxEnv.magpieDshEnv(ctx)
        assertEquals(File(ctx.filesDir, ".dsh").absolutePath, magpie["DSH_HOME"])
        val cliDir = File(ctx.filesDir, "dsh-prefix/node_modules/.bin").absolutePath
        assertTrue(magpie.getValue("PATH").startsWith(cliDir + ":"))
        assertEquals(shell["HOME"], magpie["HOME"])
        assertFalse(magpie.containsKey("MAGPIE_WEB_KEY"))
        // DSH 自身的环境基线不可被 Magpie 专用视图原地修改。
        assertFalse(shell.containsKey("DSH_HOME"))
    }
}
