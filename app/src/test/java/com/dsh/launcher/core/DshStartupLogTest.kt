package com.dsh.launcher.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 只让本次启动写入的致命错误触发快速失败，旧日志不能永久误伤。 */
class DshStartupLogTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `启动偏移之前的旧 EADDRINUSE 不误判`() {
        val f = temp.newFile("web.log")
        f.writeText("old EADDRINUSE 127.0.0.1:3080\nNode.js v24.24.0\n")
        val offset = f.length()
        f.appendText("dsh web: http://127.0.0.1:3080\n")
        assertFalse(DshStartupLog.isFatalSince(f, offset))
    }

    @Test fun `本次启动的致命标记全部识别`() {
        for (marker in listOf("Error: listen EADDRINUSE: address already in use", "Node.js v24.24.0", "dsh: startup failed: 2 required plugins did not activate")) {
            val f = temp.newFile("fatal-${marker.hashCode()}.log")
            f.writeText("booting normally\n$marker\n")
            assertTrue(marker, DshStartupLog.isFatalSince(f, 0))
        }
    }

    @Test fun `本次正常等待日志和缺失文件不误判`() {
        val f = temp.newFile("normal.log")
        f.writeText("等待 dsh web 就绪…\ndsh web: http://127.0.0.1:3080/?token=abc\nlistening on 3190\n")
        assertFalse(DshStartupLog.isFatalSince(f, 0))
        assertFalse(DshStartupLog.isFatalSince(File(temp.root, "missing.log"), 0))
    }

    @Test fun `文件被截断短于旧偏移时仍检查新内容`() {
        val f = temp.newFile("truncated.log")
        f.writeText("x".repeat(200))
        val oldOffset = f.length()
        f.writeText("EADDRINUSE\n")
        assertTrue(DshStartupLog.isFatalSince(f, oldOffset))
    }

    @Test fun `旧错误在前而新日志在尾部时不误判`() {
        val f = temp.newFile("large.log")
        f.writeText("EADDRINUSE\n" + "x".repeat(20_000))
        val offset = f.length()
        f.appendText("normal start output\n")
        assertFalse(DshStartupLog.isFatalSince(f, offset))
        f.appendText("fresh Node.js v24.24.0 exit\n")
        assertTrue(DshStartupLog.isFatalSince(f, offset))
    }

    @Test fun `启动前轮转旧日志使新文件从干净内容开始`() {
        val f = temp.newFile("web.log")
        val old = File(f.parentFile, "web.log.old")
        old.writeText("stale-old-backup")
        f.writeText("EADDRINUSE from previous run\n")
        DshStartupLog.rotateForFreshStart(f)
        assertFalse(f.exists())
        assertTrue(old.readText().contains("previous run"))
        f.writeText("normal fresh run\n")
        assertFalse(DshStartupLog.isFatalSince(f, 0))
    }
}
