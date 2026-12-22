package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 可选环境工具已改为在线来源：APK 不携带固定二进制，首装仍排除 Magpie。 */
class OptionalEnvironmentTest {
    @Test fun `magpie metadata describes official online arm64 source and license`() {
        val tool = OptionalEnvironment.magpie
        assertEquals("magpie", tool.id)
        assertEquals("magpie-cli-android-arm64", tool.assetName)
        assertEquals("yetone/magpie", tool.repository)
        assertEquals("https://github.com/yetone/magpie/releases", tool.releasesUrl)
        assertEquals("MIT", tool.license)
        assertEquals("optional-tools/magpie-LICENSE.txt", tool.licenseAssetPath)
        assertEquals("yetone/magpie", tool.source)
        assertEquals("magpie", tool.spec)
        assertTrue(OptionalEnvironment.isTrusted(tool))
        assertTrue(OptionalEnvironment.isKnown(tool))
        assertTrue(OptionalEnvironment.requiresInternet(tool))
    }

    @Test fun `online metadata cannot be retargeted to another asset repository license or scheme`() {
        val tool = OptionalEnvironment.magpie
        assertFalse(OptionalEnvironment.isTrusted(tool.copy(assetName = "magpie-linux-x64")))
        assertFalse(OptionalEnvironment.isTrusted(tool.copy(repository = "evil/magpie")))
        assertFalse(OptionalEnvironment.isTrusted(tool.copy(releasesUrl = "http://yetone.example/magpie")))
        assertFalse(OptionalEnvironment.isTrusted(tool.copy(license = "Proprietary")))
        assertFalse(OptionalEnvironment.isTrusted(tool.copy(source = "mirror.example")))
        assertFalse(OptionalEnvironment.isTrusted(tool.copy(id = "dshmarket")))
    }

    @Test fun `arm64 is required and selection normalizes to magpie only`() {
        assertTrue(OptionalEnvironment.supportsAbi(listOf("arm64-v8a")))
        assertTrue(OptionalEnvironment.supportsAbi(listOf("armeabi-v7a", "ARM64-V8A")))
        assertFalse(OptionalEnvironment.supportsAbi(listOf("x86_64")))
        assertFalse(OptionalEnvironment.supportsAbi(emptyList()))
        assertEquals(listOf("magpie"), OptionalEnvironment.normalize(listOf("magpie", "unknown", "magpie")))
        assertEquals(emptyList<String>(), OptionalEnvironment.normalize(listOf("unknown")))
        assertEquals("magpie", OptionalEnvironment.find("magpie")?.id)
        assertNull(OptionalEnvironment.find("dshmarket"))
        assertNull(OptionalEnvironment.find(null))
    }

    @Test fun `first install codec excludes magpie and rejects unknown ids`() {
        assertEquals("dshmarket", PreinstallCodec.encodeIds(listOf("magpie", "unknown", "dshmarket", "magpie")))
        assertEquals(listOf("dshmarket"), PreinstallCodec.decodeIds("unknown,magpie,dshmarket"))
        assertEquals("", PreinstallCodec.encodeIds(listOf("magpie")))
        assertTrue(PreinstallCodec.decodeIds("magpie").isEmpty())
        val results = listOf(
            PreinstallResult("magpie", PreinstallStatus.FAILED),
            PreinstallResult("dshmarket", PreinstallStatus.INSTALLED),
            PreinstallResult("evil", PreinstallStatus.INSTALLED),
        )
        assertEquals(listOf("dshmarket"), PreinstallCodec.decodeResults(PreinstallCodec.encodeResults(results)).map { it.packageName })
        assertTrue(PreinstallCodec.failedIds(results).isEmpty())
    }
}
