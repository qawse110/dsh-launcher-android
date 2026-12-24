package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Weave 配套保护插件的资产契约：与上游 0.8.25 / 0.4.3 的固定约定。 */
class WeaveCompanionContractTest {
    private val dirName = WeaveCompanionPolicy.COMPANION_DIR

    private fun projectFile(rel: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidates = listOf(File(dir, rel), File(dir, "app/$rel"))
            candidates.firstOrNull { it.isFile }?.let { return it }
            dir = dir.parentFile
        }
        error("找不到项目文件: $rel (user.dir=${System.getProperty("user.dir")})")
    }

    private fun pluginFile(name: String) = projectFile("src/main/assets/extra-plugins/$dirName/$name")

    @Test fun `清单固定为 @dsh-external 本地补丁插件`() {
        val text = pluginFile("package.json").readText()
        assertTrue(text.contains("\"name\": \"@dsh-external/dsh-weave-compaction-guard\""))
        assertTrue(text.contains("\"version\": \"0.1.0\""))
        assertTrue(text.contains("\"type\": \"module\""))
        assertTrue(text.contains("\"main\": \"lib/index.js\""))
        assertTrue(text.contains("\"patch\": \"./cordis.patch.yml\""))
        // 配套插件不占首装可选目录条目，也不应被误列为独立产品选项。
        assertNull(PreinstallCatalog.find(WeaveCompanionPolicy.COMPANION_PACKAGE))
    }

    @Test fun `补丁显式钉住 Weave 四项默认值且不改其它 engine 字段`() {
        val lines = pluginFile("cordis.patch.yml").readText().lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val block = lines.joinToString("\n")
        val gate = listOf(
            "- id: compaction-weave-gate",
            "name: dsh-compaction-weave",
            "config:",
            "mode: replace",
            "engine:",
            "auto: true",
            "thresholdRatio: 0.8",
            "retainTokens: null",
            "compactionRetries: 1",
        )
        for (line in gate) assertTrue("缺少约定行: $line", lines.contains(line))
        // engine 下只允许这四项，防止意外把用户/预设的其它压缩参数钉死。
        val engineStart = lines.indexOf("engine:")
        val engineEnd = lines.indexOfFirst { it.startsWith("- id:") && lines.indexOf(it) > engineStart }
        val engineKeys = lines.subList(engineStart + 1, if (engineEnd < 0) lines.size else engineEnd)
        assertEquals(listOf("auto: true", "thresholdRatio: 0.8", "retainTokens: null", "compactionRetries: 1"), engineKeys)
    }

    @Test fun `补丁给两个 flash 预设行加 gate 注入并插入自身`() {
        val lines = pluginFile("cordis.patch.yml").readText().lines().map { it.trim() }
        for (id in listOf("preset-flash-lean-ptc-v3-5", "preset-flash-lean-ptc-v3-5-balance")) {
            val i = lines.indexOf("- id: $id")
            assertTrue("未找到 flash 预设行: $id", i >= 0)
            assertEquals("inject: [compactionWeaveGate]", lines[i + 1])
        }
        val joined = lines.joinToString("\n")
        assertTrue(joined.contains("- insert:"))
        assertTrue(joined.contains("id: dsh-weave-compaction-guard"))
        assertTrue(joined.contains("name: '@dsh-external/dsh-weave-compaction-guard'"))
    }

    @Test fun `入口为空实现只负责提供独立插件行`() {
        val text = pluginFile("lib/index.js").readText()
        assertTrue(text.contains("export const name = 'dsh-weave-compaction-guard'"))
        assertTrue(text.contains("export const inject = []"))
        assertTrue(text.contains("export function apply() {}"))
        assertFalse(text.contains("require("))
        assertNotNull(pluginFile("README.md"))
        assertTrue(pluginFile("LICENSE").exists())
    }
}
