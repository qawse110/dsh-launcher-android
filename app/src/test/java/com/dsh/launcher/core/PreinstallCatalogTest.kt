package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 首装可选目录身份、动态解析白名单与持久化编解码回归（纯 JVM，不联网）。 */
class PreinstallCatalogTest {
    private val npmBaselines = listOf(
        "@liustack/modsearch@5.10.17", "dsh-context@0.97.0", "@weibaohui/dsh-continue@0.3.13",
        "@michengai/dsh-archive-manager@1.10.3", "@michengai/dsh-btw@1.4.10", "@michengai/dsh-skills-manager@1.5.15",
        "@goodandready/dsh-goal@0.2.52", "@linxin666/dsh-client-ui-git-graph@0.4.14", "dshmarket@1.88.5",
        "dsh-compaction-weave@0.8.25", "dsh-better-sidebar@0.35.1", "dsh-perm-gate@5.10.85",
        "ds-harness-remote@0.6.11", "@xmanrui/dsh-im@5.14.0", "dsh-mobile-plugin@0.5.209",
        "dsh-rewind-plugin@0.29.0", "dsh-flash-presets@0.4.3", "dsh-ego-browser@0.17.3",
        "github:yjh051108/dsh-advisor#b517dda3c393bbec93aef8780c53d8298124f0d4",
    )

    @Test fun catalogKeepsIdentityBaselinesAndDescriptions() {
        assertEquals(19, PreinstallCatalog.plugins.size)
        assertEquals(npmBaselines, PreinstallCatalog.plugins.map { it.baselineSpec })
        assertEquals(19, PreinstallCatalog.plugins.map { it.packageName }.toSet().size)
        assertEquals("增强侧栏", PreinstallCatalog.find("dsh-better-sidebar")?.title)
        assertNull(PreinstallCatalog.find("dsh-bili-watch"))
        assertTrue(PreinstallCatalog.plugins.none { it.packageName.contains("bili", ignoreCase = true) })
        assertEquals("权限审批门控", PreinstallCatalog.find("dsh-perm-gate")?.title)
        assertEquals("远程访问", PreinstallCatalog.find("ds-harness-remote")?.title)
        assertEquals("IM 消息渠道", PreinstallCatalog.find("@xmanrui/dsh-im")?.title)
        assertEquals("移动桥接", PreinstallCatalog.find("dsh-mobile-plugin")?.title)
        assertEquals("顾问复核（开发版）", PreinstallCatalog.find("@yjh051108/dsh-advisor")?.title)
        val advisor = PreinstallCatalog.find("@yjh051108/dsh-advisor")!!
        assertEquals(PreinstallSource.GITHUB, advisor.source)
        assertEquals("1.2.0", advisor.version)
        assertTrue(advisor.summary.contains("默认分支最新提交") && advisor.summary.contains("需另配模型"))
        listOf("dsh-mole", "ds-bot", "multisim-mcp-dsh-plugin").forEach { assertNull(PreinstallCatalog.find(it)) }
        PreinstallCatalog.plugins.forEach {
            assertTrue(it.title.isNotBlank())
            assertTrue(it.summary.isNotBlank())
            assertNotNull(PreinstallCatalog.find(it.packageName))
            if (it.source == PreinstallSource.NPM) assertTrue(PluginUpdateLogic.validPackageName(it.packageName))
        }
    }

    @Test fun acceptsOnlyDynamicallyResolvedSpecForSameCatalogIdentity() {
        val modsearch = PreinstallCatalog.find("@liustack/modsearch")!!
        assertTrue(PreinstallCatalog.acceptsResolved(modsearch, "@liustack/modsearch@6.0.0"))
        assertTrue(PreinstallCatalog.acceptsResolved(modsearch, "@liustack/modsearch@5.10.17-rc.1+build.2"))
        // 动态允许最新版，但不是任意范围、其它包、模块名或 shell 片段。
        assertTrue(PreinstallCatalog.acceptsResolved(modsearch, modsearch.baselineSpec)) // registry latest 恰好等于基线也是合法精确版
        assertTrue(!PreinstallCatalog.acceptsResolved(modsearch, "@liustack/modsearch@latest"))
        assertTrue(!PreinstallCatalog.acceptsResolved(modsearch, "@liustack/modsearch@^5.10.17"))
        assertTrue(!PreinstallCatalog.acceptsResolved(modsearch, "@liustack/modsearch@6.0.0;rm -rf /"))
        assertTrue(!PreinstallCatalog.acceptsResolved(modsearch, "dsh-context@0.97.0"))
        assertTrue(!PreinstallCatalog.acceptsResolved(modsearch, "github:attacker/repo#" + "0".repeat(40)))
        assertTrue(!PreinstallCatalog.acceptsResolved(modsearch.copy(version = "9.9.9"), "@liustack/modsearch@6.0.0"))
        val advisor = PreinstallCatalog.find("@yjh051108/dsh-advisor")!!
        assertTrue(PreinstallCatalog.acceptsResolved(advisor, "github:yjh051108/dsh-advisor#" + "a".repeat(40)))
        assertTrue(!PreinstallCatalog.acceptsResolved(advisor, "github:attacker/repo#" + "a".repeat(40)))
        assertTrue(!PreinstallCatalog.acceptsResolved(advisor, "github:yjh051108/dsh-advisor#main"))
        assertTrue(!PreinstallCatalog.acceptsResolved(advisor, "github:yjh051108/dsh-advisor#" + "a".repeat(39)))
        assertTrue(!PreinstallCatalog.acceptsResolved(advisor, "@yjh051108/dsh-advisor@1.2.0"))
        assertTrue(!PreinstallCatalog.acceptsResolved(advisor.copy(githubRepo = "attacker/repo"), "github:attacker/repo#" + "a".repeat(40)))
    }

    @Test fun normalizeOnlyReturnsKnownCatalogIdsInCatalogOrder() {
        val raw = listOf("dshmarket", "dshmarket@latest", "dsh-context;rm -rf /", "unknown", "@liustack/modsearch", "dshmarket", "not a plugin")
        assertEquals(listOf("@liustack/modsearch", "dshmarket"), PreinstallCatalog.normalize(raw))
        assertEquals(emptyList<String>(), PreinstallCatalog.normalize(emptyList()))
        assertNull(PreinstallCatalog.find("dshmarket@1.88.5"))
        assertNull(PreinstallCatalog.find("dshmarket@latest"))
    }

    @Test fun idsCodecNormalizesOrderDuplicatesAndMalformedInput() {
        val raw = "dshmarket,unknown,dshmarket,@liustack/modsearch,something@1.0.0"
        val decoded = PreinstallCodec.decodeIds(raw)
        assertEquals(listOf("@liustack/modsearch", "dshmarket"), decoded)
        assertEquals("@liustack/modsearch,dshmarket", PreinstallCodec.encodeIds(listOf("dshmarket", "@liustack/modsearch", "dshmarket")))
        assertEquals(emptyList<String>(), PreinstallCodec.decodeIds(null))
        assertEquals("", PreinstallCodec.encodeIds(emptyList()))
    }

    @Test fun resultsRoundtripKeepsCatalogOrderAndValidStatusesOnly() {
        val input = listOf(
            PreinstallResult("dshmarket", PreinstallStatus.FAILED),
            PreinstallResult("dsh-context", PreinstallStatus.INSTALLED),
            PreinstallResult("@liustack/modsearch", PreinstallStatus.ALREADY_PRESENT),
            PreinstallResult("dshmarket", PreinstallStatus.INSTALLED),
            PreinstallResult("evil", PreinstallStatus.INSTALLED),
        )
        val decoded = PreinstallCodec.decodeResults(PreinstallCodec.encodeResults(input))
        assertEquals(listOf(
            PreinstallResult("@liustack/modsearch", PreinstallStatus.ALREADY_PRESENT),
            PreinstallResult("dsh-context", PreinstallStatus.INSTALLED),
            PreinstallResult("dshmarket", PreinstallStatus.FAILED),
        ), decoded)
        assertEquals(emptyList<PreinstallResult>(), PreinstallCodec.decodeResults("bad;|=;unknown=installed;dshmarket=hacked"))
    }

    @Test fun onlyFailedEntriesRemainPendingAndAlreadyMeansSuccess() {
        val results = listOf(
            PreinstallResult("dshmarket", PreinstallStatus.FAILED),
            PreinstallResult("dsh-context", PreinstallStatus.INSTALLED),
            PreinstallResult("@liustack/modsearch", PreinstallStatus.ALREADY_PRESENT),
            PreinstallResult("@weibaohui/dsh-continue", PreinstallStatus.FAILED),
        )
        assertEquals(listOf("@weibaohui/dsh-continue", "dshmarket"), PreinstallCodec.failedIds(results))
        assertEquals(emptyList<String>(), PreinstallCodec.failedIds(results.filter { it.status != PreinstallStatus.FAILED }))
    }

    @Test fun everyStatusHasStableNonEmptyWireValue() {
        PreinstallStatus.entries.forEach { assertTrue(it.wire.isNotBlank()) }
        assertEquals(3, PreinstallStatus.entries.map { it.wire }.toSet().size)
    }
}
