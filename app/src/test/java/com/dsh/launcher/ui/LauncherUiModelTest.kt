package com.dsh.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UI 重构回归：状态语义、主按钮标签与标题不被排版改动破坏。 */
class LauncherUiModelTest {
    private val version = "0.3.0-rc.4"
    private val port = 3080

    @Test fun `running offers one clear primary action`() {
        val p = LauncherUiModel.present(LauncherPhase.RUNNING, version, port)
        assertEquals("在线", p.statusBadge)
        assertEquals("打开 DeepSeek Harness", p.primaryLabel)
        assertTrue(p.subtitle.contains("127.0.0.1:3080"))
    }

    @Test fun `stopped keeps installed version in copy`() {
        val p = LauncherUiModel.present(LauncherPhase.STOPPED, version, port)
        assertEquals("离线", p.statusBadge)
        assertEquals("启动服务", p.primaryLabel)
        assertTrue(p.subtitle.contains(version))
    }

    @Test fun `first install explains network and automatic entry`() {
        val p = LauncherUiModel.present(LauncherPhase.FIRST_INSTALL, version, port)
        assertEquals("待安装", p.statusBadge)
        assertEquals("选择预装插件并安装", p.primaryLabel)
        assertTrue(p.subtitle.contains("预装插件"))
    }

    @Test fun `flowing uses live stage title and non empty fallback`() {
        val live = LauncherUiModel.present(
            LauncherPhase.FLOWING, version, port,
            flowTitle = "正在启动本地服务…", flowSubtitle = "正在拉起 dsh web",
        )
        assertEquals("正在启动本地服务…", live.title)
        assertEquals("正在拉起 dsh web", live.subtitle)
        assertEquals("启动中", live.statusBadge)

        val fallback = LauncherUiModel.present(LauncherPhase.FLOWING, version, port)
        assertEquals("正在准备…", fallback.title)
        assertFalse(fallback.subtitle.isBlank())
    }

    @Test fun `error is retryable and points to console`() {
        val p = LauncherUiModel.present(LauncherPhase.ERROR, version, port)
        assertEquals("需要处理", p.statusBadge)
        assertEquals("重试", p.primaryLabel)
        assertTrue(p.subtitle.contains("命令控制台"))
    }

    @Test fun `every state has non empty accessible copy`() {
        LauncherPhase.entries.forEach { phase ->
            val p = LauncherUiModel.present(phase, version, port)
            listOf(p.title, p.subtitle, p.primaryLabel, p.statusBadge).forEach {
                assertTrue("empty copy for " + phase, it.isNotBlank())
            }
        }
    }
}
