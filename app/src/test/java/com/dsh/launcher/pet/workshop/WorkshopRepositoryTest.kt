package com.dsh.launcher.pet.workshop

import com.dsh.launcher.pet.dshgo.DshGoHash
import com.dsh.launcher.pet.dshgo.DshGoTestPacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class WorkshopRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeTransport : WorkshopTransport {
        var zip: ByteArray = ByteArray(0)
        var catalog: String = ""
        var generated = "2026-08-01T00:00:00Z"
        var etag: String? = "v1"
        var notModified = false
        var preview: ByteArray = ByteArray(0)
        var forceStatus: Int? = null
        val requested = ArrayList<String>()
        val headers = ArrayList<Map<String, String>>()
        override fun get(url: String, headers: Map<String, String>, maxBytes: Long): WorkshopHttpResponse {
            requested.add(url); this.headers.add(headers)
            if (forceStatus != null) return WorkshopHttpResponse(forceStatus!!, ByteArray(0), null, null, null)
            if (url.endsWith("/capabilities")) return WorkshopHttpResponse(200, "{\"schema\":1,\"kinds\":[\"pet\"],\"preview\":{\"sources\":[\"pet-idle\"],\"format\":\"png\"},\"limits\":{\"archiveBytes\":52428800}}".toByteArray(), null, "application/json", null)
            if (url.endsWith("/workshop.json")) {
                if (notModified) return WorkshopHttpResponse(304, ByteArray(0), null, null, null)
                return WorkshopHttpResponse(200, catalog.toByteArray(), etag, "application/json", null)
            }
            if (url.contains("/preview/")) return WorkshopHttpResponse(200, preview, null, "image/png", null)
            return WorkshopHttpResponse(404, ByteArray(0), null, null, null)
        }
        override fun download(url: String, headers: Map<String, String>, maxBytes: Long, destination: File, onProgress: (Long, Long?) -> Unit, isCancelled: () -> Boolean): WorkshopDownloadResult {
            requested.add(url); this.headers.add(headers)
            if (forceStatus != null) return WorkshopDownloadResult(forceStatus!!, 0, null)
            if (zip.size > maxBytes) return WorkshopDownloadResult(200, 0, null)
            destination.writeBytes(zip); onProgress(zip.size.toLong(), zip.size.toLong()); return WorkshopDownloadResult(200, zip.size.toLong(), zip.size.toLong())
        }
    }

    private fun catalog(sha: String, size: Long, pngSha: String, pngSize: Int, generated: String = "2026-08-01T00:00:00Z"): String {
        val e = JSONObject()
            .put("kind", "pet").put("id", "test-pet").put("version", "1.0.0").put("minApp", "1.0.0")
            .put("title", JSONObject().put("zh", "团子").put("en", "Dumpling"))
            .put("author", "Tester").put("category", "original").put("license", "CC0-1.0").put("source", "https://example.org/art")
            .put("sha256", sha).put("size", size)
            .put("url", "/market/workshop/pet/test-pet/1.0.0/" + sha + ".zip")
            .put("tags", JSONArray().put("fluffy"))
            .put("previewSource", "pet-idle")
            .put("preview", JSONObject().put("path", "/market/workshop/pet/test-pet/1.0.0/" + sha + "/preview/" + pngSha + ".png").put("sha256", pngSha).put("size", pngSize).put("width", 2).put("height", 2))
            .put("blockedVersions", JSONArray())
        return JSONObject().put("schema", 1).put("generatedAt", generated).put("entries", JSONArray().put(e)).toString()
    }

    @Test fun catalogRefreshCapsEtagCacheAndRollbackProtection() {
        val zip = DshGoTestPacks.validZip()
        val png = DshGoTestPacks.png(2, 2)
        val sha = DshGoHash.sha256Hex(zip)
        val psha = DshGoHash.sha256Hex(png)
        val fake = FakeTransport().apply { this.zip = zip; this.preview = png; catalog = catalog(sha, zip.size.toLong(), psha, png.size) }
        var now = 1000L
        val repo = WorkshopRepository(File(tmp.root, "repo"), fake, null) { now }
        val r = repo.refreshCatalog()
        assertEquals(null, r.error)
        assertEquals(1, r.cached?.catalog?.petEntries()?.size)
        assertEquals("团子", r.cached?.catalog?.petEntries()?.first()?.title())
        assertEquals(1000L, repo.readCache()?.fetchedAt)
        assertTrue(fake.requested[0].endsWith("/api/workshop/v1/capabilities"))
        assertTrue(fake.requested[1].endsWith("/market/workshop.json"))
        assertFalse(fake.headers[1].containsKey("Authorization"))
        assertEquals("52428800", repo.capabilities?.maxArchiveBytes.toString())
        now = 2000L
        fake.notModified = true
        val r304 = repo.refreshCatalog()
        assertEquals(null, r304.error)
        assertEquals(2000L, r304.cached?.fetchedAt)
        assertEquals("v1", fake.headers[3]["If-None-Match"])
        assertNotNull(r304.cached?.rawCatalog)
        // 时间回退必须被拒绝，不覆盖 fetchedAt / raw。
        fake.notModified = false; fake.etag = "v2"; fake.catalog = catalog(sha, zip.size.toLong(), psha, png.size, "2026-07-01T00:00:00Z"); now = 3000L
        val rollback = repo.refreshCatalog()
        assertTrue(rollback.error?.contains("回退") == true)
        assertEquals(2000L, repo.readCache()?.fetchedAt)
        assertEquals("v1", repo.readCache()?.etag)
    }

    @Test fun previewValidatesBytesShaAndPng() {
        val fake = FakeTransport(); val png = DshGoTestPacks.png(2, 2); fake.preview = png
        val d = WorkshopPreviewDescriptor("/market/workshop/pet/test-pet/1.0.0/" + "a".repeat(64) + "/preview/" + DshGoHash.sha256Hex(png) + ".png", DshGoHash.sha256Hex(png), png.size, 2, 2)
        val repo = WorkshopRepository(File(tmp.root, "repo2"), fake, null)
        assertEquals(png.size, repo.fetchPreviewBytes(d).size)
        assertEquals(DshGoHash.sha256Hex(png) + ".png", repo.previewFile(d).name)
        // 第二次命中磁盘缓存，不再发请求。
        val count = fake.requested.size
        repo.fetchPreviewBytes(d); assertEquals(count, fake.requested.size)
        fake.preview = png.copyOf().also { it[it.size - 3] = 0x7F }
        val bad = d.copy(sha256 = DshGoHash.sha256Hex(fake.preview), size = fake.preview.size)
        try { repo.fetchPreviewBytes(bad); fail("bad png should fail") } catch (e: WorkshopException) { assertEquals("workshop_bad_preview", e.code) }
    }

    @Test fun downloadEnforcesSizeHashAndReturnsValidatedZip() {
        val fake = FakeTransport(); val zip = DshGoTestPacks.validZip(); fake.zip = zip
        val png = DshGoTestPacks.png(2, 2); val sha = DshGoHash.sha256Hex(zip); val psha = DshGoHash.sha256Hex(png)
        fake.catalog = catalog(sha, zip.size.toLong(), psha, png.size)
        val repo = WorkshopRepository(File(tmp.root, "repo3"), fake, null)
        val entry = repo.refreshCatalog().cached!!.catalog.petEntries().first()
        var reportedDone = 0L; var reportedTotal: Long? = null
        val downloaded = repo.downloadAndValidate(entry, { d, t -> reportedDone = d; reportedTotal = t })
        assertEquals(zip.size.toLong(), reportedDone); assertEquals(zip.size.toLong(), reportedTotal)
        assertEquals("test-pet", downloaded.validation.manifest.id)
        assertTrue(downloaded.file.isFile)
        downloaded.close(); assertFalse(downloaded.file.exists())
        // 同声明 bytes 但内容被替换：散列拒绝且清理临时文件。
        fake.zip = DshGoTestPacks.validZip(sheet = DshGoTestPacks.png(2, 2, 0x80112233.toInt()))
        try { repo.downloadAndValidate(entry); fail("sha mismatch should fail") } catch (e: WorkshopException) { assertEquals("workshop_sha_mismatch", e.code) }
        val leftovers = File(tmp.root, "repo3/tmp").listFiles().orEmpty().filter { it.name.endsWith(".zip") }
        assertTrue(leftovers.isEmpty())
    }
}
