package com.dsh.launcher.pet.workshop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import com.dsh.launcher.pet.dshgo.DshGoAndroidDecode
import com.dsh.launcher.pet.dshgo.DshGoHash
import com.dsh.launcher.pet.dshgo.DshGoPackageValidator
import com.dsh.launcher.pet.dshgo.DshGoPetException
import com.dsh.launcher.pet.dshgo.DshGoPng
import com.dsh.launcher.pet.dshgo.DshGoValidation
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID

data class CachedWorkshopCatalog(
    val catalog: WorkshopCatalog,
    val fetchedAt: Long,
    val etag: String?,
    val rawCatalog: String,
)

data class WorkshopCatalogRefresh(
    val cached: CachedWorkshopCatalog?,
    val error: String?,
)

data class DownloadedWorkshopZip(
    val file: File,
    val entry: WorkshopEntry,
    val validation: DshGoValidation,
) : AutoCloseable {
    override fun close() {
        try { file.delete() } catch (_: Exception) {}
    }
}

/**
 * 只读公开工坊：目录/预览/包均来自固定 origin，不开重定向，不带账号或 Cookie。
 * 缓存与临时文件在应用私有目录；下载失败不触碰已安装宠物。
 */
class WorkshopRepository(
    private val rootDir: File,
    private val transport: WorkshopTransport,
    private val decoder: ((ByteArray, Int, Int) -> Unit)?,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    @Volatile
    var capabilities: WorkshopCapabilities? = null
        private set

    private val catalogFile: File get() = File(rootDir, "catalog.json")
    private val previewDir: File get() = File(rootDir, "previews")
    private val tmpDir: File get() = File(rootDir, "tmp")

    companion object {
        const val JSON_ACCEPT = "application/json"
        fun forContext(context: Context): WorkshopRepository {
            val ua = try {
                val pi = context.packageManager.getPackageInfo(context.packageName, 0)
                "DshLauncher/" + (pi.versionName ?: "android")
            } catch (_: Exception) { "DshLauncher-Android" }
            return WorkshopRepository(
                File(context.applicationContext.filesDir, "dsh-workshop"),
                OkHttpWorkshopTransport(ua),
                DshGoAndroidDecode::verify,
            )
        }
    }

    fun readCache(): CachedWorkshopCatalog? {
        try {
            if (!catalogFile.isFile || catalogFile.length() > 10L * 1024 * 1024) return null
            val wrapper = JSONObject(catalogFile.readText(Charsets.UTF_8))
            if (wrapper.optInt("schema", 0) != 1) return null
            val raw = wrapper.optString("catalog", "")
            if (raw.isEmpty()) return null
            val catalog = WorkshopModels.parseCatalog(raw.toByteArray(Charsets.UTF_8))
            val fetched = wrapper.optLong("fetchedAt", 0L).takeIf { it > 0L } ?: return null
            val etag = wrapper.optString("etag", "").takeIf { it.isNotEmpty() && it.length <= 512 && '\n' !in it && '\r' !in it }
            return CachedWorkshopCatalog(catalog, fetched, etag, raw)
        } catch (_: Exception) {
            return null
        }
    }

    private fun writeCache(catalog: WorkshopCatalog, raw: String, etag: String?, fetchedAt: Long) {
        rootDir.mkdirs()
        val wrapper = JSONObject()
        wrapper.put("schema", 1)
        wrapper.put("fetchedAt", fetchedAt)
        if (etag != null) wrapper.put("etag", etag)
        wrapper.put("catalog", raw)
        val tmp = File(rootDir, "catalog.json.tmp")
        val backup = File(rootDir, "catalog.json.old")
        FileOutputStream(tmp).use { out ->
            out.write(wrapper.toString().toByteArray(Charsets.UTF_8))
            out.flush()
            try { out.fd.sync() } catch (_: Exception) {}
        }
        if (catalogFile.exists()) {
            if (backup.exists()) backup.delete()
            if (!catalogFile.renameTo(backup)) { catalogFile.delete() }
        }
        if (!tmp.renameTo(catalogFile)) {
            if (backup.exists()) backup.renameTo(catalogFile)
            tmp.delete()
        } else if (backup.exists()) backup.delete()
    }

    /** 先查能力，再取目录；304 复用缓存，旧 generatedAt/丢撤回项的目录拒绝覆盖。失败保留旧缓存。 */
    fun refreshCatalog(): WorkshopCatalogRefresh {
        val cached = readCache()
        return try {
            val capResp = transport.get(
                WorkshopModels.ORIGIN + WorkshopModels.CAPABILITIES_PATH,
                mapOf("Accept" to JSON_ACCEPT), 1024L * 1024L,
            )
            if (capResp.status != 200) throw httpError(capResp.status, "能力信息")
            val caps = WorkshopModels.parseCapabilities(capResp.body)
            if (!caps.supportsPet) throw WorkshopException("workshop_unsupported", "当前工坊未启用宠物品类")
            capabilities = caps
            val headers = LinkedHashMap<String, String>()
            headers["Accept"] = JSON_ACCEPT
            if (cached?.etag != null) headers["If-None-Match"] = cached.etag
            val resp = transport.get(
                WorkshopModels.ORIGIN + WorkshopModels.CATALOG_PATH,
                headers, WorkshopModels.MAX_CATALOG_BYTES.toLong(),
            )
            if (resp.status == 304) {
                if (cached == null) throw WorkshopException("workshop_bad_catalog", "工坊返回 304，但本地没有可用缓存")
                val now = clock()
                writeCache(cached.catalog, cached.rawCatalog, cached.etag, now)
                return WorkshopCatalogRefresh(cached.copy(fetchedAt = now), null)
            }
            if (resp.status != 200) throw httpError(resp.status, "宠物目录")
            val raw = String(resp.body, Charsets.UTF_8)
            val catalog = WorkshopModels.parseCatalog(resp.body)
            if (cached != null) {
                val oldEpoch = WorkshopModels.parseIsoUtcMillis(cached.catalog.generatedAt) ?: 0L
                val newEpoch = WorkshopModels.parseIsoUtcMillis(catalog.generatedAt) ?: -1L
                if (newEpoch < oldEpoch) throw WorkshopException("workshop_catalog_rollback", "工坊目录时间回退，已拒绝覆盖本地缓存")
                if (!catalog.blockedKeys().containsAll(cached.catalog.blockedKeys())) {
                    throw WorkshopException("workshop_catalog_rollback", "新目录缺少已记录的撤回/屏蔽版本，已拒绝覆盖本地缓存")
                }
            }
            val etag = resp.etag?.takeIf { it.length <= 512 && '\n' !in it && '\r' !in it }
            val now = clock()
            writeCache(catalog, raw, etag, now)
            WorkshopCatalogRefresh(CachedWorkshopCatalog(catalog, now, etag, raw), null)
        } catch (e: Exception) {
            WorkshopCatalogRefresh(cached, friendlyError(e))
        }
    }

    private fun httpError(status: Int, what: String): WorkshopException = when (status) {
        429 -> WorkshopException("workshop_rate_limit", "工坊请求过于频繁，请稍后重试")
        in 500..599 -> WorkshopException("workshop_server", "工坊服务暂时不可用（HTTP " + status + "）")
        in 300..399 -> WorkshopException("workshop_redirect", "工坊返回了不允许的重定向")
        else -> WorkshopException("workshop_http", "获取" + what + "失败（HTTP " + status + "）")
    }

    private fun friendlyError(e: Exception): String = when (e) {
        is WorkshopException -> e.message ?: "工坊请求失败"
        is WorkshopCancelled -> "已取消"
        is SocketTimeoutException, is InterruptedIOException -> "连接工坊超时，请稍后重试"
        is UnknownHostException, is ConnectException -> "无法连接工坊，请检查网络"
        is IOException -> "工坊网络异常，请稍后重试"
        else -> "工坊数据异常，请稍后重试"
    }

    fun previewFile(descriptor: WorkshopPreviewDescriptor): File = File(previewDir, descriptor.sha256 + ".png")

    /** 取公开 PNG 预览：磁盘缓存也复核字节数/摘要/PNG 结构，失败返回占位图而非崩溃。 */
    fun fetchPreviewBytes(descriptor: WorkshopPreviewDescriptor): ByteArray {
        val file = previewFile(descriptor)
        if (file.isFile && file.length() == descriptor.size.toLong()) {
            try {
                val cachedBytes = file.readBytes()
                if (DshGoHash.sha256Hex(cachedBytes) == descriptor.sha256) {
                    val info = DshGoPng.validate(cachedBytes)
                    if (info.width == descriptor.width && info.height == descriptor.height) return cachedBytes
                }
            } catch (_: Exception) {}
            try { file.delete() } catch (_: Exception) {}
        }
        val resp = try {
            transport.get(WorkshopModels.ORIGIN + descriptor.path, mapOf("Accept" to "image/png"), descriptor.size.toLong())
        } catch (e: WorkshopException) { throw e } catch (e: Exception) { throw WorkshopException("workshop_network", friendlyError(e)) }
        if (resp.status != 200) throw httpError(resp.status, "预览图")
        val bytes = resp.body
        if (bytes.size != descriptor.size || DshGoHash.sha256Hex(bytes) != descriptor.sha256) {
            throw WorkshopException("workshop_preview_mismatch", "预览图长度或摘要与目录不一致")
        }
        val info = try {
            DshGoPng.validate(bytes)
        } catch (e: DshGoPetException) {
            throw WorkshopException("workshop_bad_preview", "预览图 PNG 校验失败：" + (e.message ?: "格式错误"), e.hint)
        }
        if (info.width != descriptor.width || info.height != descriptor.height) {
            throw WorkshopException("workshop_preview_mismatch", "预览图尺寸与目录不一致")
        }
        try {
            previewDir.mkdirs()
            val tmp = File(previewDir, descriptor.sha256 + ".tmp")
            FileOutputStream(tmp).use { it.write(bytes) }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) tmp.delete()
            prunePreviews()
        } catch (_: Exception) {}
        return bytes
    }

    private fun prunePreviews() {
        try {
            val files = previewDir.listFiles { f -> f.isFile && f.name.endsWith(".png") }?.sortedByDescending { it.lastModified() } ?: return
            var total = 0L
            for (f in files) {
                total += f.length()
                if (total > 8L * 1024 * 1024) f.delete()
            }
        } catch (_: Exception) {}
    }

    private fun decodeThumbnail(bytes: ByteArray, descriptor: WorkshopPreviewDescriptor, maxEdge: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth != descriptor.width || bounds.outHeight != descriptor.height) {
            throw WorkshopException("workshop_preview_decode", "预览图无法解码")
        }
        var sample = 1
        while (descriptor.width / (sample * 2) >= maxEdge && descriptor.height / (sample * 2) >= maxEdge) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: throw WorkshopException("workshop_preview_decode", "预览图无法解码")
        val largest = maxOf(decoded.width, decoded.height)
        if (largest <= maxEdge) return decoded
        val scale = maxEdge.toFloat() / largest.toFloat()
        val w = (decoded.width * scale).toInt().coerceAtLeast(1)
        val h = (decoded.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, w, h, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    /** 仅用于列表/详情缩略图，调用方可能来自后台线程；内存缓存上限 8 MiB。 */
    fun loadPreviewBitmap(descriptor: WorkshopPreviewDescriptor, maxEdgePx: Int = 160): Bitmap {
        val target = maxEdgePx.coerceIn(32, 512)
        val key = descriptor.hashCode().toString() + ":" + target
        synchronized(previewMem) { previewMem[key]?.let { return it } }
        val bytes = fetchPreviewBytes(descriptor)
        val bmp = decodeThumbnail(bytes, descriptor, target)
        synchronized(previewMem) {
            var total = 0L
            for (b in previewMem.values) total += b.allocationByteCount.toLong()
            if (total + bmp.allocationByteCount > 8L * 1024 * 1024) previewMem.clear()
            previewMem[key] = bmp
        }
        return bmp
    }

    /** 下载到私有 temp，核声明大小、字节数、SHA-256、ZIP/PNG 全部校验；返回的临时包由调用方关闭清理。 */
    fun downloadAndValidate(
        entry: WorkshopEntry,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): DownloadedWorkshopZip {
        if (isCancelled()) throw WorkshopCancelled()
        val caps = capabilities
        if (entry.size > WorkshopModels.MAX_ARCHIVE_BYTES || (caps != null && entry.size > caps.maxArchiveBytes)) {
            throw WorkshopException("workshop_archive_size", "宠物包超过当前工坊允许的大小")
        }
        tmpDir.mkdirs()
        val dest = File(tmpDir, "download-" + UUID.randomUUID().toString() + ".zip")
        try {
            val result = try {
                transport.download(
                    WorkshopModels.ORIGIN + entry.urlPath,
                    mapOf("Accept" to "application/zip"),
                    entry.size, dest, onProgress, isCancelled,
                )
            } catch (e: Exception) {
                throw when (e) {
                    is WorkshopException, is WorkshopCancelled -> e
                    else -> WorkshopException("workshop_network", friendlyError(e))
                }
            }
            if (result.status != 200) throw httpError(result.status, "宠物包")
            if (result.bytesWritten != entry.size) throw WorkshopException("workshop_size_mismatch", "下载包实际长度与目录不一致")
            if (result.contentLength != null && result.contentLength != entry.size) throw WorkshopException("workshop_size_mismatch", "下载包 Content-Length 与目录不一致")
            if (isCancelled()) throw WorkshopCancelled()
            val actualSha = DshGoHash.sha256File(dest)
            if (actualSha != entry.sha256) throw WorkshopException("workshop_sha_mismatch", "下载包 SHA-256 与目录不一致，已丢弃")
            val validation = try {
                DshGoPackageValidator.validate(dest, entry.size, decoder)
            } catch (e: DshGoPetException) {
                throw WorkshopException("workshop_invalid_pet", "宠物包校验失败：" + e.message + (if (e.hint.isNotEmpty()) "；" + e.hint else ""))
            }
            return DownloadedWorkshopZip(dest, entry, validation)
        } catch (e: Exception) {
            try { dest.delete() } catch (_: Exception) {}
            throw e
        }
    }

    private val previewMem = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
            var total = 0L
            for (b in values) total += b.allocationByteCount.toLong()
            return total > 8L * 1024 * 1024
        }
    }
}
