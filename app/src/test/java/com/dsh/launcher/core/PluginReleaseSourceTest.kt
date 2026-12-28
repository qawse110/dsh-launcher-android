package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PluginReleaseSourceTest {
    private val pkg = "dshmarket"
    private val manifest = """{"name":"dshmarket","dist-tags":{"latest":"2.3.4"},"versions":{"2.3.4":{"name":"dshmarket","version":"2.3.4"}}}"""

    @Test fun resolvesRegistryLatestFromOfficialFirst() {
        val seen = ArrayList<String>()
        val r = PluginReleaseSource.resolveNpm(pkg) { url, accept -> seen.add(url + "|" + accept); PluginReleaseSource.HttpResponse(200, manifest) }
        assertEquals("2.3.4", r.version)
        assertEquals(PluginReleaseSource.REGISTRY_OFFICIAL, r.registry)
        assertEquals(1, seen.size)
        assertTrue(seen[0].startsWith("https://registry.npmjs.org/dshmarket|application/vnd.npm.install-v1+json"))
    }

    @Test fun fallsBackToMirrorWhenOfficialUnavailableOrInvalid() {
        val seen = ArrayList<String>()
        val r = PluginReleaseSource.resolveNpm("@scope/tool") { url, _ ->
            seen.add(url)
            if (url.startsWith(PluginReleaseSource.REGISTRY_OFFICIAL)) throw IOException("down")
            PluginReleaseSource.HttpResponse(200, """{"name":"@scope/tool","dist-tags":{"latest":"1.0.0"},"versions":{"1.0.0":{}}}""")
        }
        assertEquals(PluginReleaseSource.REGISTRY_MIRROR, r.registry)
        assertEquals("1.0.0", r.version)
        assertEquals(2, seen.size)
        assertTrue(seen[0].contains("%40scope%2Ftool"))
        assertTrue(seen[1].contains("%40scope%2Ftool"))
    }

    @Test fun rejectsWrongNameInvalidLatestAndMalformedMetadataWithoutTrustingIt() {
        val bad = listOf(
            """{"name":"other","dist-tags":{"latest":"1.0.0"}}""",
            """{"name":"dshmarket","dist-tags":{"latest":"latest"},"versions":{"latest":{}}}""",
            """{"name":"dshmarket","dist-tags":{"latest":"1.0.0;rm"},"versions":{"1.0.0;rm":{}}}""",
            """{"name":"dshmarket","dist-tags":{"latest":"1.0.0"},"versions":{"0.9.0":{}}}""",
            """not json at all""",
        )
        for (body in bad) {
            var calls = 0
            val err = runCatching { PluginReleaseSource.resolveNpm(pkg) { _, _ -> calls++; PluginReleaseSource.HttpResponse(200, body) } }.exceptionOrNull()
            assertTrue(err?.message?.contains("获取 npm 最新版失败") == true)
            assertEquals(2, calls)
        }
        val httpErr = runCatching { PluginReleaseSource.resolveNpm(pkg) { _, _ -> PluginReleaseSource.HttpResponse(503, "x") } }.exceptionOrNull()
        assertTrue(httpErr?.message?.contains("HTTP 503") == true)
    }

    @Test fun resolvesGithubDefaultBranchHeadAsFullSha() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        var seen = ""
        val r = PluginReleaseSource.resolveGithubHead("owner/repo-name") { url, accept ->
            seen = url + "|" + accept
            PluginReleaseSource.HttpResponse(200, """{"sha":"$sha","commit":{"message":"x"}}""")
        }
        assertEquals(sha, r.commit)
        assertEquals("owner/repo-name", r.slug)
        assertEquals("https://api.github.com/repos/owner/repo-name/commits/HEAD|application/vnd.github+json", seen)
    }

    @Test fun rejectsGithubRateLimitBadShaOrInvalidSlug() {
        val err403 = runCatching { PluginReleaseSource.resolveGithubHead("owner/repo") { _, _ -> PluginReleaseSource.HttpResponse(403, "{}") } }.exceptionOrNull()
        assertTrue(err403?.message?.contains("API 限频") == true)
        val badSha = runCatching { PluginReleaseSource.resolveGithubHead("owner/repo") { _, _ -> PluginReleaseSource.HttpResponse(200, """{"sha":"main"}""") } }.exceptionOrNull()
        assertTrue(badSha?.message?.contains("40 位") == true)
        val badSlug = runCatching { PluginReleaseSource.resolveGithubHead("../evil") { _, _ -> error("must not request") } }.exceptionOrNull()
        assertTrue(badSlug != null)
        val io = runCatching { PluginReleaseSource.resolveGithubHead("owner/repo") { _, _ -> throw IOException("offline") } }.exceptionOrNull()
        assertTrue(io?.message?.contains("网络不可用") == true)
    }
}
