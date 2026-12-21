package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首装可选目录与持久化编解码回归（纯 JVM，不联网）。 */
class PreinstallCatalogTest {
    private val expectedSpecs = listOf(
        "@liustack/modsearch@5.10.17",
        "dsh-context@0.97.0",
        "@weibaohui/dsh-continue@0.3.13",
        "@michengai/dsh-archive-manager@1.10.3",
        "@michengai/dsh-btw@1.4.10",
        "@michengai/dsh-skills-manager@1.5.15",
        "@goodandready/dsh-goal@0.2.52",
        "@linxin666/dsh-client-ui-git-graph@0.4.14",
        "dshmarket@1.88.5",
        "dsh-compaction-weave@0.8.25",
        "dsh-better-sidebar@0.35.1",
        "dsh-perm-gate@5.10.85",
        "ds-harness-remote@0.6.11",
        "@xmanrui/dsh-im@5.14.0",
        "dsh-mobile-plugin@0.5.209",
        "dsh-rewind-plugin@0.29.0",
        "dsh-flash-presets@0.4.3",
        "dsh-ego-browser@0.17.3",
        "github:yjh051108/dsh-advisor#b517dda3c393bbec93aef8780c53d8298124f0d4",
    )

    @Test fun `catalog matches verified running dsh snapshot with unique pinned specs`() {
        assertEquals(expectedSpecs, PreinstallCatalog.plugins.map { it.spec })
        assertEquals(19, PreinstallCatalog.plugins.map { it.packageName }.toSet().size)
        assertEquals("增强侧栏", PreinstallCatalog.find("dsh-better-sidebar")?.title)
        assertNull(PreinstallCatalog.find("dsh-bili-watch"))
        assertTrue(PreinstallCatalog.plugins.none { it.packageName.contains("bili", ignoreCase = true) })
        assertEquals("权限审批门控", PreinstallCatalog.find("dsh-perm-gate")?.title)
        assertTrue(PreinstallCatalog.find("dsh-perm-gate")?.summary?.contains("高级选项") == true)
        assertEquals("远程访问", PreinstallCatalog.find("ds-harness-remote")?.title)
        assertEquals("IM 消息渠道", PreinstallCatalog.find("@xmanrui/dsh-im")?.title)
        assertEquals("移动桥接", PreinstallCatalog.find("dsh-mobile-plugin")?.title)
        assertTrue(PreinstallCatalog.find("ds-harness-remote")?.summary?.startsWith("高级选项") == true)
        assertTrue(PreinstallCatalog.find("@xmanrui/dsh-im")?.summary?.startsWith("进阶选项") == true)
        assertTrue(PreinstallCatalog.find("dsh-mobile-plugin")?.summary?.startsWith("进阶选项") == true)
        assertEquals("会话回滚", PreinstallCatalog.find("dsh-rewind-plugin")?.title)
        assertEquals("精简预设组合", PreinstallCatalog.find("dsh-flash-presets")?.title)
        assertEquals("Agent 浏览器", PreinstallCatalog.find("dsh-ego-browser")?.title)
        assertEquals("顾问复核（开发版）", PreinstallCatalog.find("@yjh051108/dsh-advisor")?.title)
        listOf("dsh-rewind-plugin", "dsh-flash-presets", "dsh-ego-browser").forEach {
            assertTrue(PreinstallCatalog.find(it)?.summary?.startsWith("实验选项") == true)
        }
        val advisor = PreinstallCatalog.find("@yjh051108/dsh-advisor")!!
        assertEquals("1.2.0", advisor.version)
        assertTrue(advisor.summary.contains("固定提交") && advisor.summary.contains("需另配模型"))
        // 桌面专属、未启用或本地 link 的非候选仍不进入目录。
        listOf("dsh-mole", "ds-bot", "multisim-mcp-dsh-plugin").forEach { assertNull(PreinstallCatalog.find(it)) }
        PreinstallCatalog.plugins.forEach {
            assertTrue(it.title.isNotBlank())
            assertTrue(it.summary.isNotBlank())
            if (it.gitCommit == null) {
                assertEquals(it.packageName + "@" + it.version, it.spec)
                assertTrue(it.spec.matches(Regex(".+@[0-9]+\\.[0-9]+\\.[0-9]+.*")))
            } else {
                assertEquals("github:yjh051108/dsh-advisor#b517dda3c393bbec93aef8780c53d8298124f0d4", it.spec)
            }
            assertTrue(PreinstallCatalog.isSafeSpec(it))
            assertNotNull(PreinstallCatalog.find(it.packageName))
        }
    }

    @Test fun `advisor source is pinned to the verified commit and cannot be retargeted`() {
        val advisor = PreinstallCatalog.find("@yjh051108/dsh-advisor")!!
        assertEquals("github:yjh051108/dsh-advisor#b517dda3c393bbec93aef8780c53d8298124f0d4", advisor.spec)
        assertTrue(PreinstallCatalog.isSafeSpec(advisor))
        assertTrue(PreinstallCatalog.isSafeSpec(advisor.copy()))
        // 即使仍是 40 位十六进制，换一个提交也不再通过白名单校验。
        assertTrue(!PreinstallCatalog.isSafeSpec(advisor.copy(gitCommit = "0".repeat(40))))
        assertTrue(!PreinstallCatalog.isSafeSpec(advisor.copy(gitCommit = "main")))
        assertTrue(!PreinstallCatalog.isSafeSpec(advisor.copy(gitCommit = "b517dda3c393bbec93aef8780c53d8298124f0d4;rm")))
        assertTrue(!PreinstallCatalog.isSafeSpec(advisor.copy(version = "1.2.1")))
        assertTrue(!PreinstallCatalog.isSafeSpec(advisor.copy(packageName = "other-plugin")))
        assertEquals(emptyList<String>(), PreinstallCatalog.specsFor(listOf("dsh-bili-watch", "@yjh051108/dsh-advisor@1.2.0", "github:attacker/repo#b517dda3c393bbec93aef8780c53d8298124f0d4")))
        assertEquals(listOf(advisor.spec), PreinstallCatalog.specsFor(listOf("@yjh051108/dsh-advisor")))
    }

    @Test fun `specs for selection ignores unknown ranges and payloads`() {
        val raw = listOf(
            "dshmarket", "dshmarket@latest", "dsh-context;rm -rf /", "unknown",
            "@liustack/modsearch", "dshmarket", "not a plugin",
        )
        assertEquals(listOf("@liustack/modsearch@5.10.17", "dshmarket@1.88.5"), PreinstallCatalog.specsFor(raw))
        assertEquals(emptyList<String>(), PreinstallCatalog.specsFor(emptyList()))
        assertNull(PreinstallCatalog.find("dshmarket@1.88.5"))
    }

    @Test fun `ids codec normalizes order duplicates and malformed input`() {
        val raw = "dshmarket,unknown,dshmarket,@liustack/modsearch,something@1.0.0"
        val decoded = PreinstallCodec.decodeIds(raw)
        assertEquals(listOf("@liustack/modsearch", "dshmarket"), decoded)
        assertEquals("@liustack/modsearch,dshmarket", PreinstallCodec.encodeIds(listOf("dshmarket", "@liustack/modsearch", "dshmarket")))
        assertEquals(emptyList<String>(), PreinstallCodec.decodeIds(null))
        assertEquals("", PreinstallCodec.encodeIds(emptyList()))
    }

    @Test fun `results roundtrip keeps catalog order and valid statuses only`() {
        val input = listOf(
            PreinstallResult("dshmarket", PreinstallStatus.FAILED),
            PreinstallResult("dsh-context", PreinstallStatus.INSTALLED),
            PreinstallResult("@liustack/modsearch", PreinstallStatus.ALREADY_PRESENT),
            PreinstallResult("dshmarket", PreinstallStatus.INSTALLED), // duplicate ignored
            PreinstallResult("evil", PreinstallStatus.INSTALLED),
        )
        val encoded = PreinstallCodec.encodeResults(input)
        val decoded = PreinstallCodec.decodeResults(encoded)
        assertEquals(
            listOf(
                PreinstallResult("@liustack/modsearch", PreinstallStatus.ALREADY_PRESENT),
                PreinstallResult("dsh-context", PreinstallStatus.INSTALLED),
                PreinstallResult("dshmarket", PreinstallStatus.FAILED),
            ),
            decoded,
        )
        assertEquals(emptyList<PreinstallResult>(), PreinstallCodec.decodeResults("bad;|=;unknown=installed;dshmarket=hacked"))
    }

    @Test fun `only failed entries remain pending and already means success`() {
        val results = listOf(
            PreinstallResult("dshmarket", PreinstallStatus.FAILED),
            PreinstallResult("dsh-context", PreinstallStatus.INSTALLED),
            PreinstallResult("@liustack/modsearch", PreinstallStatus.ALREADY_PRESENT),
            PreinstallResult("@weibaohui/dsh-continue", PreinstallStatus.FAILED),
        )
        assertEquals(listOf("@weibaohui/dsh-continue", "dshmarket"), PreinstallCodec.failedIds(results))
        assertEquals(emptyList<String>(), PreinstallCodec.failedIds(results.filter { it.status != PreinstallStatus.FAILED }))
    }

    @Test fun `every status has a stable non empty wire value`() {
        PreinstallStatus.entries.forEach { assertTrue(it.wire.isNotBlank()) }
        assertEquals(3, PreinstallStatus.entries.map { it.wire }.toSet().size)
    }
}
