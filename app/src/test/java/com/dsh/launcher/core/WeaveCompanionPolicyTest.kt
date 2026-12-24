package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Weave 配套保护插件的配对与排序纯策略回归。 */
class WeaveCompanionPolicyTest {
    private val companion = WeaveCompanionPolicy.COMPANION_PACKAGE
    private fun snap(deps: List<String>, bundles: List<String>) = WeaveCompanionPolicy.Snapshot(deps, bundles)

    @Test fun `未安装 Weave 且无 companion 时健康且无需动作`() {
        val d = WeaveCompanionPolicy.decide(snap(listOf("dsh-web-mobile"), listOf("dsh-web-mobile", "dsh-flash-presets")))
        assertFalse(d.weavePresent)
        assertTrue(d.flashPresent)
        assertFalse(d.installCompanion)
        assertFalse(d.removeCompanion)
        assertFalse(d.reorderCompanion)
        assertTrue(d.healthy)
    }

    @Test fun `安装 Weave 后缺 companion 需要装配且未就绪`() {
        val d = WeaveCompanionPolicy.decide(snap(listOf("dsh-compaction-weave"), listOf("dsh-compaction-weave", "dsh-flash-presets")))
        assertTrue(d.weavePresent)
        assertTrue(d.installCompanion)
        assertFalse(d.removeCompanion)
        assertFalse(d.reorderCompanion)
        assertFalse(d.healthy)
    }

    @Test fun `companion 已装且在最后时健康`() {
        val d = WeaveCompanionPolicy.decide(snap(listOf("dsh-compaction-weave", companion), listOf("dsh-flash-presets", "dsh-compaction-weave", companion)))
        assertFalse(d.installCompanion)
        assertFalse(d.reorderCompanion)
        assertFalse(d.removeCompanion)
        assertTrue(d.healthy)
    }

    @Test fun `companion 不在最后时需要重排且重排后位于最后`() {
        val bundles = listOf(companion, "dsh-compaction-weave", "dsh-flash-presets")
        val d = WeaveCompanionPolicy.decide(snap(listOf("dsh-compaction-weave", companion), bundles))
        assertTrue(d.weavePresent)
        assertFalse(d.installCompanion)
        assertTrue(d.reorderCompanion)
        assertFalse(d.healthy)
        val out = WeaveCompanionPolicy.canonicalBundles(bundles)
        assertEquals(listOf("dsh-compaction-weave", "dsh-flash-presets", companion), out)
        assertTrue(WeaveCompanionPolicy.decide(snap(listOf("dsh-compaction-weave", companion), out)).healthy)
    }

    @Test fun `重复的 companion 会被收拢成唯一且排最后`() {
        val bundles = listOf(companion, "dsh-compaction-weave", companion, "dsh-flash-presets")
        val out = WeaveCompanionPolicy.canonicalBundles(bundles)
        assertEquals(listOf("dsh-compaction-weave", "dsh-flash-presets", companion), out)
        assertTrue(WeaveCompanionPolicy.decide(snap(listOf("dsh-compaction-weave", companion), bundles)).reorderCompanion)
    }

    @Test fun `仅有依赖或仅残留 bundles 时都需要重新装配`() {
        val onlyDep = WeaveCompanionPolicy.decide(snap(listOf("dsh-compaction-weave", companion), listOf("dsh-compaction-weave")))
        assertTrue(onlyDep.installCompanion)
        assertFalse(onlyDep.healthy)
        val onlyBundle = WeaveCompanionPolicy.decide(snap(listOf("dsh-compaction-weave"), listOf("dsh-compaction-weave", companion)))
        assertTrue(onlyBundle.installCompanion)
        assertFalse(onlyBundle.healthy)
    }

    @Test fun `移除 Weave 后 companion 残留会触发清理且不健康`() {
        val d = WeaveCompanionPolicy.decide(snap(listOf("dsh-flash-presets", companion), listOf("dsh-flash-presets", companion)))
        assertFalse(d.weavePresent)
        assertTrue(d.removeCompanion)
        assertFalse(d.installCompanion)
        assertFalse(d.reorderCompanion)
        assertFalse(d.healthy)
    }

    @Test fun `强制摘除只删除 companion 保留其它 bundle 顺序`() {
        val bundles = listOf("dsh-flash-presets", companion, "dsh-web-mobile")
        assertEquals(listOf("dsh-flash-presets", "dsh-web-mobile"), WeaveCompanionPolicy.bundlesWithoutCompanion(bundles))
    }
}
