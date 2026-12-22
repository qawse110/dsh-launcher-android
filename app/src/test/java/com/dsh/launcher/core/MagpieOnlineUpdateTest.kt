package com.dsh.launcher.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** 在线 Release 解析、下载主机策略、校验原子安装/更新失败保留旧版（纯 JVM，不访问公网）。 */
class MagpieOnlineUpdateTest {
    @get:Rule val temp = TemporaryFolder()
    private val newPayload = ByteArray(700_000) { (it % 251).toByte() }
    private val oldPayload = "old-magpie-binary".toByteArray()

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun feedJson(
        version: String = "0.1.7060",
        assetName: String = OptionalEnvironment.MAGPIE_ASSET_NAME,
        digest: String? = sha256(newPayload),
        size: Long = newPayload.size.toLong(),
        assetUrl: String = "https://usemagpie.ai/files/v$version/magpie-cli-android-arm64",
        github: String? = "https://github.com/yetone/magpie-releases/releases/download/v$version/magpie-cli-android-arm64",
    ): String {
        val root = JSONObject().put("version", version)
        val assets = JSONObject()
        if (assetName.isNotEmpty()) {
            val a = JSONObject().put("url", assetUrl).put("size", size)
            if (digest != null) a.put("sha256", digest)
            if (github != null) a.put("github", github)
            assets.put(assetName, a)
        }
        root.put("assets", assets)
        return root.toString()
    }

    /** GitHub releases/latest 形态，用于官方更新源失败时的备用解析回归。 */
    private fun apiJson(
        tag: String = "v0.1.7060",
        assetName: String = OptionalEnvironment.MAGPIE_ASSET_NAME,
        digest: String? = "sha256:" + sha256(newPayload),
        size: Long = newPayload.size.toLong(),
        draft: Boolean = false,
        prerelease: Boolean = false,
        state: String = "uploaded",
        extraAsset: JSONObject? = null,
    ): String {
        val root = JSONObject().put("tag_name", tag).put("draft", draft).put("prerelease", prerelease)
        val arrays = JSONArray()
        if (assetName.isNotEmpty()) {
            val a = JSONObject().put("name", assetName).put("size", size).put("state", state)
                .put("browser_download_url", "https://evil.example/must-be-ignored")
            if (digest != null) a.put("digest", digest)
            arrays.put(a)
        }
        if (extraAsset != null) arrays.put(extraAsset)
        root.put("assets", arrays)
        return root.toString()
    }

    private fun release(payload: ByteArray = newPayload, tag: String = "v0.1.7060") =
        MagpieReleaseSource.parseLatestFeed(feedJson(version = tag.removePrefix("v"), digest = sha256(payload), size = payload.size.toLong())).getOrThrow()

    private fun oldBinary(dir: File): File = File(dir, "magpie").apply { writeBytes(oldPayload); setExecutable(true, false) }

    @Test fun `official feed arm64 metadata selects official site asset, GitHub fallback and normalized sha256`() {
        val r = MagpieReleaseSource.parseLatestFeed(feedJson(digest = sha256(newPayload).uppercase())).getOrThrow()
        assertEquals("v0.1.7060", r.tag)
        assertEquals("0.1.7060", r.version)
        assertEquals(OptionalEnvironment.MAGPIE_ASSET_NAME, r.assetName)
        assertEquals(newPayload.size.toLong(), r.sizeBytes)
        assertEquals(sha256(newPayload), r.sha256)
        assertEquals("https://usemagpie.ai/files/v0.1.7060/magpie-cli-android-arm64", r.assetUrl)
        assertEquals("https://github.com/yetone/magpie-releases/releases/download/v0.1.7060/magpie-cli-android-arm64", r.fallbackUrl)
        assertEquals(listOf(r.assetUrl, r.fallbackUrl), r.downloadUrls)
        assertFalse(r.downloadUrls.any { it.contains("evil.example") })
        // github 是可选备用地址：没有它只使用官方站点的 HTTPS 资产。
        val noFallback = MagpieReleaseSource.parseLatestFeed(feedJson(github = null)).getOrThrow()
        assertNull(noFallback.fallbackUrl); assertEquals(listOf(noFallback.assetUrl), noFallback.downloadUrls)
    }

    @Test fun `official feed refuses missing or malformed sha256, missing arm64 asset and unsafe URLs`() {
        listOf(
            feedJson(digest = null), feedJson(digest = ""), feedJson(digest = "sha256:" + sha256(newPayload)),
            feedJson(digest = "0".repeat(63)), feedJson(digest = "z".repeat(64)),
            feedJson(assetName = "magpie-linux-amd64"), feedJson(assetName = ""),
            feedJson(assetUrl = "http://usemagpie.ai/files/v0.1.7060/magpie-cli-android-arm64"),
            feedJson(assetUrl = "https://evil.example/magpie-cli-android-arm64"),
            feedJson(github = "http://github.com/yetone/magpie-releases/releases/download/v0.1.7060/magpie-cli-android-arm64"),
            feedJson(github = "https://evil.example/magpie-cli-android-arm64"),
            "{}", "{\"version\":\"0.1.7060\"}", "{\"version\":\"0.1.7060\",\"assets\":[]}", "{not-json",
        ).forEach { body -> assertTrue("应拒绝: $body", MagpieReleaseSource.parseLatestFeed(body).isFailure) }
        assertTrue(MagpieReleaseSource.parseLatestFeed(feedJson(assetName = "other")).exceptionOrNull()?.message?.contains("magpie-cli-android-arm64") == true)
    }

    @Test fun `official feed rejects malformed versions and abnormal asset sizes`() {
        listOf(
            feedJson(version = "v0.1.7060"), feedJson(version = "0.1.7060-rc1"), feedJson(version = "0.1"), feedJson(version = "../0.1.7060"),
            feedJson(size = 0L), feedJson(size = -1L), feedJson(size = MagpieReleaseSource.MAX_ASSET_BYTES + 1L),
        ).forEach { body -> assertTrue("应拒绝: $body", MagpieReleaseSource.parseLatestFeed(body).isFailure) }
    }

    @Test fun `GitHub fallback parser still requires stable release exact asset and sha256 digest`() {
        val r = MagpieReleaseSource.parseLatest(apiJson()).getOrThrow()
        assertEquals("v0.1.7060", r.tag); assertEquals(sha256(newPayload), r.sha256)
        assertEquals("https://github.com/yetone/magpie/releases/download/v0.1.7060/magpie-cli-android-arm64", r.assetUrl)
        listOf(
            apiJson(digest = null), apiJson(digest = ""), apiJson(digest = "md5:" + sha256(newPayload)),
            apiJson(digest = "sha256:" + "0".repeat(63)), apiJson(assetName = "magpie-linux-amd64"),
            apiJson(draft = true), apiJson(prerelease = true), apiJson(tag = "v0.1.7060-rc1"), apiJson(tag = "0.1.7060"),
            apiJson(size = 0L), apiJson(size = MagpieReleaseSource.MAX_ASSET_BYTES + 1L), apiJson(state = "starter"), "{not-json", "{}",
        ).forEach { body -> assertTrue("应拒绝: $body", MagpieReleaseSource.parseLatest(body).isFailure) }
    }

    @Test fun `download policy allows only official HTTPS port 443 hosts and rejects lookalikes`() {
        listOf(
            "https://github.com/yetone/magpie/releases/download/v0.1.7060/magpie-cli-android-arm64",
            "https://objects.githubusercontent.com/github-production-release-asset/123",
            "https://release-assets.githubusercontent.com/signed?token=opaque",
            "https://usemagpie.ai/files/v0.1.7060/magpie-cli-android-arm64",
            "https://usemagpie.ai:443/files/v0.1.7060/magpie-cli-android-arm64",
        ).forEach { assertTrue(it, MagpieUrlPolicy.isAllowedDownloadUrl(it)) }
        listOf(
            "http://github.com/yetone/magpie/releases/download/v1/magpie-cli-android-arm64",
            "https://github.com:8443/yetone/magpie/releases/download/v1/x",
            "https://github.com.evil.test/yetone/magpie", "https://evilgithub.com/yetone/magpie",
            "https://github.com@evil.test/yetone/magpie", "https://raw.githubusercontent.com.evil.test/x",
            "https://githubusercontent.com/x", "https://evil.example/github.com", "https://api.github.com/repos/yetone/magpie",
            "http://objects.githubusercontent.com/x", "ftp://github.com/x", "not-a-url",
            "http://usemagpie.ai/files/v0.1.7060/magpie-cli-android-arm64",
            "https://usemagpie.ai:8443/files/v0.1.7060/magpie-cli-android-arm64",
            "https://sub.usemagpie.ai/files/magpie-cli-android-arm64",
            "https://usemagpie.ai.evil.test/files/magpie-cli-android-arm64",
            "https://evil-usemagpie.ai/files/magpie-cli-android-arm64",
            "https://usemagpie.ai@evil.test/files/magpie-cli-android-arm64",
        ).forEach { assertFalse(it, MagpieUrlPolicy.isAllowedDownloadUrl(it)) }
    }

    @Test fun `fresh install streams verified executable and reports progress without temp leftovers`() {
        val dir = temp.newFolder("bin-install"); val progress = ArrayList<Pair<Long, Long>>(); val logs = ArrayList<String>()
        val result = MagpieInstaller.installFromStream(dir, release(), ByteArrayInputStream(newPayload), { logs += it }) { d, t -> progress += d to t }
        assertEquals(PreinstallStatus.INSTALLED, result.status)
        val dest = File(dir, "magpie")
        assertTrue(dest.isFile && dest.canExecute())
        assertEquals(sha256(newPayload), MagpieInstaller.sha256Hex(dest))
        assertEquals(newPayload.size.toLong(), dest.length())
        assertFalse(File(dir, ".magpie.download").exists()); assertFalse(File(dir, ".magpie.previous").exists())
        assertTrue(progress.isNotEmpty()); assertEquals(newPayload.size.toLong(), progress.last().first); assertEquals(newPayload.size.toLong(), progress.last().second)
        assertEquals(sha256(newPayload), result.installed?.sha256)
        assertTrue(logs.any { it.contains("安装成功") })
    }

    @Test fun `update replaces executable only after digest and size verification leaving no backup`() {
        val dir = temp.newFolder("bin-update"); oldBinary(dir)
        val result = MagpieInstaller.installFromStream(dir, release(), ByteArrayInputStream(newPayload))
        assertEquals(PreinstallStatus.INSTALLED, result.status)
        val dest = File(dir, "magpie")
        assertEquals(sha256(newPayload), MagpieInstaller.sha256Hex(dest)); assertTrue(dest.canExecute())
        assertFalse(File(dir, ".magpie.download").exists()); assertFalse(File(dir, ".magpie.previous").exists())
        assertTrue(result.message.contains("v0.1.7060")); assertTrue(result.message.contains("正在运行") || result.message.contains("下一次"))
    }

    @Test fun `already latest does not consume stream and cleans stale temp files`() {
        val dir = temp.newFolder("bin-current")
        File(dir, "magpie").apply { writeBytes(newPayload); setExecutable(true, false) }
        File(dir, ".magpie.download").writeText("stale partial"); File(dir, ".magpie.previous").writeBytes(oldPayload)
        val stream = object : InputStream() { override fun read(): Int = throw AssertionError("已是最新时不得读取/下载") }
        val result = MagpieInstaller.installFromStream(dir, release(), stream)
        assertEquals(PreinstallStatus.ALREADY_PRESENT, result.status)
        assertEquals(sha256(newPayload), MagpieInstaller.sha256Hex(File(dir, "magpie")))
        assertFalse(File(dir, ".magpie.download").exists()); assertFalse(File(dir, ".magpie.previous").exists())
        assertTrue(result.message.contains("未重复下载"))
    }

    @Test fun `digest mismatch preserves old executable and removes partial download`() {
        val dir = temp.newFolder("bin-bad-digest"); val old = oldBinary(dir); val original = old.readBytes()
        val other = ByteArray(newPayload.size) { ((it * 7) % 251).toByte() }
        val logs = ArrayList<String>()
        val result = MagpieInstaller.installFromStream(dir, release(), ByteArrayInputStream(other), onLog = { logs += it })
        assertEquals(PreinstallStatus.FAILED, result.status)
        assertTrue(old.canExecute()); assertTrue(original.contentEquals(old.readBytes()))
        assertEquals(sha256(oldPayload), result.installed?.sha256)
        assertFalse(File(dir, ".magpie.download").exists()); assertFalse(File(dir, ".magpie.previous").exists())
        assertTrue(result.message.contains("已保留原版本")); assertTrue(result.message.contains("SHA-256")); assertTrue(logs.any { it.contains("SHA-256") })
    }

    @Test fun `truncated or oversized stream fails safely without replacing old executable`() {
        val dir = temp.newFolder("bin-length"); val old = oldBinary(dir); val original = old.readBytes()
        val shortInput = newPayload.copyOf(newPayload.size - 137)
        val truncated = MagpieInstaller.installFromStream(dir, release(), ByteArrayInputStream(shortInput))
        assertEquals(PreinstallStatus.FAILED, truncated.status); assertTrue(truncated.message.contains("长度"))
        assertTrue(original.contentEquals(old.readBytes())); assertFalse(File(dir, ".magpie.download").exists()); assertFalse(File(dir, ".magpie.previous").exists())
        val bigger = newPayload + "unexpected-extra-bytes".toByteArray()
        val oversized = MagpieInstaller.installFromStream(dir, release(), ByteArrayInputStream(bigger))
        assertEquals(PreinstallStatus.FAILED, oversized.status); assertTrue(oversized.message.contains("超过"))
        assertTrue(original.contentEquals(old.readBytes())); assertTrue(old.canExecute())
        assertFalse(File(dir, ".magpie.download").exists()); assertFalse(File(dir, ".magpie.previous").exists())
    }

    @Test fun `fresh install failure leaves neither executable nor half-written file`() {
        val dir = temp.newFolder("bin-fresh-fail")
        val bad = newPayload.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        val result = MagpieInstaller.installFromStream(dir, release(), ByteArrayInputStream(bad))
        assertEquals(PreinstallStatus.FAILED, result.status); assertNull(result.installed)
        assertFalse(File(dir, "magpie").exists()); assertFalse(File(dir, ".magpie.download").exists()); assertFalse(File(dir, ".magpie.previous").exists())
        assertTrue(result.message.contains("未写入可执行文件"))
    }

    @Test fun `interrupted earlier update recovers backup before applying or preserving old on failure`() {
        val dir = temp.newFolder("bin-recover")
        val backup = File(dir, ".magpie.previous").apply { writeBytes(oldPayload); setExecutable(true, false) }
        File(dir, ".magpie.download").writeText("orphan temp")
        assertTrue(backup.isFile)
        val bad = newPayload.copyOf(newPayload.size - 99)
        val failed = MagpieInstaller.installFromStream(dir, release(), ByteArrayInputStream(bad))
        assertEquals(PreinstallStatus.FAILED, failed.status)
        assertTrue(oldPayload.contentEquals(File(dir, "magpie").readBytes())); assertFalse(backup.exists()); assertFalse(File(dir, ".magpie.download").exists())
        val recoveredDir = temp.newFolder("bin-recover-update")
        File(recoveredDir, ".magpie.previous").apply { writeBytes(oldPayload); setExecutable(true, false) }
        val ok = MagpieInstaller.installFromStream(recoveredDir, release(), ByteArrayInputStream(newPayload))
        assertEquals(PreinstallStatus.INSTALLED, ok.status)
        assertEquals(sha256(newPayload), MagpieInstaller.sha256Hex(File(recoveredDir, "magpie")))
        assertFalse(File(recoveredDir, ".magpie.previous").exists()); assertFalse(File(recoveredDir, ".magpie.download").exists())
    }

    @Test fun `error descriptions remain sanitized and do not echo URLs or secrets`() {
        val generic = MagpieOnlineClient.describeError(IOException("https://github.com/private?token=very-secret-value"))
        assertFalse(generic.contains("very-secret-value")); assertFalse(generic.contains("https://")); assertFalse(generic.contains("github.com"))
        assertEquals("SHA-256 校验不一致，已拒绝替换", MagpieOnlineClient.describeError(IOException("SHA-256 校验不一致，已拒绝替换")))
        assertEquals("在线操作失败，请稍后重试", MagpieOnlineClient.describeError(RuntimeException("不能把任意异常文本直接带给页面")))
    }
}
