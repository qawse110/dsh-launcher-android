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
    )

    @Test fun `catalog matches verified running dsh snapshot with unique pinned specs`() {
        assertEquals(expectedSpecs, PreinstallCatalog.plugins.map { it.spec })
        assertEquals(10, PreinstallCatalog.plugins.map { it.packageName }.toSet().size)
        PreinstallCatalog.plugins.forEach {
            assertTrue(it.title.isNotBlank())
            assertTrue(it.summary.isNotBlank())
            assertTrue(it.spec.matches(Regex(".+@[0-9]+\\.[0-9]+\\.[0-9]+.*")))
            assertTrue(PreinstallCatalog.isSafeSpec(it))
            assertNotNull(PreinstallCatalog.find(it.packageName))
        }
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
