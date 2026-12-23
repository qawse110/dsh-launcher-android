package com.dsh.launcher.pet.dshgo

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class DshGoReplaceConflict(
    val existing: DshGoInstalledPet,
    val incoming: DshGoValidation,
) : Exception("已安装同包 id 的其它来源宠物")

object DshGoPetStore {
    const val OVERLAY_PREFIX = "dshgo:"
    private const val ROOT_DIR = "dshgo-pets"
    private const val META_FILE = ".dshgo-install.json"
    private val KEY_REGEX = Regex("^[0-9a-f]{16}$")
    private val lock = Any()

    fun root(context: Context): File = File(context.filesDir, ROOT_DIR)

    /** 小/标准/大档按协议的可视身体高度（contentBox.h 的 dp 目标）。 */
    fun bodyHeightDpForSize(size: String): Int = when (size) {
        "small" -> 22
        "large" -> 40
        else -> 30
    }

    fun scan(context: Context): List<DshGoInstalledPet> {
        val dirs = root(context).listFiles { f -> f.isDirectory && KEY_REGEX.matches(f.name) } ?: return emptyList()
        return dirs.mapNotNull { loadDir(it) }.sortedWith(compareBy({ it.displayName.lowercase() }, { it.overlayId }))
    }

    fun findByOverlayId(context: Context, overlayId: String?): DshGoInstalledPet? {
        if (overlayId == null || !overlayId.startsWith(OVERLAY_PREFIX)) return null
        val key = overlayId.removePrefix(OVERLAY_PREFIX)
        if (!KEY_REGEX.matches(key)) return null
        val base = root(context).canonicalFile
        val dir = File(base, key).canonicalFile
        if (dir.parentFile != base) return null
        return loadDir(dir)
    }

    private fun loadDir(dir: File): DshGoInstalledPet? {
        if (!dir.isDirectory) return null
        return try {
            val pack = File(dir, "pack.json")
            if (!pack.isFile || pack.length() > DshGoManifestParser.MAX_PACK_JSON_BYTES) return null
            val manifest = DshGoManifestParser.parse(pack.readBytes())
            if (DshGoHash.overlayId(manifest.id) != OVERLAY_PREFIX + dir.name) return null
            val meta = readMeta(File(dir, META_FILE), manifest.id)
            DshGoInstalledPet(OVERLAY_PREFIX + dir.name, dir, manifest, meta)
        } catch (_: Exception) {
            null
        }
    }

    private fun readMeta(file: File, manifestId: String): DshGoInstallMeta? {
        if (!file.isFile) return null
        return try {
            val o = JSONObject(file.readText(Charsets.UTF_8))
            DshGoInstallMeta(
                installedFrom = o.optString("installedFrom", "local"),
                manifestId = o.optString("manifestId", manifestId),
                workshopItemId = o.optString("workshopItemId", null),
                version = o.optString("version", null),
                sha256 = o.optString("sha256", null),
                releaseUrl = o.optString("releaseUrl", null),
                installedAt = o.optLong("installedAt", 0L),
            )
        } catch (_: Exception) { null }
    }

    private fun metaJson(meta: DshGoInstallMeta): String {
        val o = JSONObject()
        o.put("installedFrom", meta.installedFrom)
        o.put("manifestId", meta.manifestId)
        meta.workshopItemId?.let { o.put("workshopItemId", it) }
        meta.version?.let { o.put("version", it) }
        meta.sha256?.let { o.put("sha256", it) }
        meta.releaseUrl?.let { o.put("releaseUrl", it) }
        o.put("installedAt", meta.installedAt)
        return o.toString()
    }

    /** 本机导入：完整校验 + 真实解码，成功才原子替换。同 id 再导入覆盖为新版。 */
    fun installLocalZip(context: Context, zipFile: File, maxArchiveBytes: Long = DshGoPackageValidator.MAX_ARCHIVE_BYTES): DshGoInstalledPet {
        val validation = DshGoPackageValidator.validate(zipFile, maxArchiveBytes, DshGoAndroidDecode::verify)
        val meta = DshGoInstallMeta("local", validation.manifest.id, installedAt = System.currentTimeMillis())
        return commit(context, zipFile, validation, meta, allowReplace = true)
    }

    /**
     * 工坊安装：同包 id 来自另一个工坊条目或本机导入时抛 DshGoReplaceConflict；
     * 用户在界面确认后传 allowReplace=true 再提交。
     */
    fun installWorkshopZip(context: Context, zipFile: File, validation: DshGoValidation, meta: DshGoInstallMeta, allowReplace: Boolean): DshGoInstalledPet {
        val targetId = DshGoHash.overlayId(validation.manifest.id)
        val existing = findByOverlayId(context, targetId)
        if (existing != null && !allowReplace) {
            val em = existing.meta
            val sameWorkshop = em != null && em.isWorkshop && meta.isWorkshop &&
                em.workshopItemId == meta.workshopItemId && em.sha256 == meta.sha256
            if (!sameWorkshop) throw DshGoReplaceConflict(existing, validation)
        }
        return commit(context, zipFile, validation, meta.copy(manifestId = validation.manifest.id), allowReplace = true)
    }

    fun commit(context: Context, zipFile: File, validation: DshGoValidation, meta: DshGoInstallMeta, allowReplace: Boolean): DshGoInstalledPet {
        synchronized(lock) {
            val root = root(context)
            if (!root.exists() && !root.mkdirs()) throw DshGoPetException("storage", "没能创建宠物目录", "检查应用存储空间")
            cleanupStaging(root)
            val manifest = validation.manifest
            val key = DshGoHash.overlayId(manifest.id).removePrefix(OVERLAY_PREFIX)
            val target = File(root, key)
            val existing = if (target.exists()) loadDir(target) else null
            if (existing != null && !allowReplace) throw DshGoReplaceConflict(existing, validation)
            val token = UUID.randomUUID().toString()
            val stage = File(root, ".stage-" + token)
            val backup = File(root, ".old-" + token)
            try {
                if (!stage.mkdirs()) throw DshGoPetException("storage", "没能创建临时安装目录", "检查存储空间与权限")
                val canonical = DshGoManifestParser.canonicalJson(manifest).toByteArray(Charsets.UTF_8)
                writeSynced(File(stage, "pack.json"), canonical)
                DshGoZipArchive.open(zipFile, DshGoPackageValidator.MAX_ARCHIVE_BYTES).use { archive ->
                    val packEntry = archive.entries.firstOrNull {
                        !it.directory && (it.name == "pack.json" || (it.name.endsWith("/pack.json") && it.name.count { c -> c == '/' } == 1))
                    } ?: throw DshGoPetException("pack-missing", "zip 里没有 pack.json", "重新选择宠物包")
                    val prefix = packEntry.name.removeSuffix("pack.json")
                    for (sheet in validation.sheets.keys) {
                        val entry = archive.findFile(prefix + sheet)
                            ?: throw DshGoPetException("sheet-missing", "zip 里少了序列帧图：" + sheet, "重新选择宠物包")
                        val bytes = archive.read(entry, DshGoPng.MAX_SHEET_BYTES)
                        writeSynced(File(stage, sheet), bytes)
                    }
                }
                writeSynced(File(stage, META_FILE), metaJson(meta).toByteArray(Charsets.UTF_8))
                if (target.exists()) {
                    if (!target.renameTo(backup)) throw DshGoPetException("storage", "没能替换旧的宠物包", "关闭占用或检查存储空间后重试")
                }
                if (!stage.renameTo(target)) {
                    if (backup.exists()) backup.renameTo(target)
                    throw DshGoPetException("storage", "没能保存到手机上", "检查存储空间后重试")
                }
                if (backup.exists()) backup.deleteRecursively()
                val installed = loadDir(target) ?: throw DshGoPetException("storage", "安装后的宠物无法读取", "重试导入")
                return installed
            } catch (e: DshGoPetException) {
                stage.deleteRecursively()
                if (!target.exists() && backup.exists()) backup.renameTo(target)
                throw e
            } catch (e: Exception) {
                stage.deleteRecursively()
                if (!target.exists() && backup.exists()) backup.renameTo(target)
                throw DshGoPetException("storage", "没能存到手机上", "检查存储空间后重试", e)
            }
        }
    }

    fun delete(context: Context, overlayId: String): Boolean {
        if (!overlayId.startsWith(OVERLAY_PREFIX)) return false
        val key = overlayId.removePrefix(OVERLAY_PREFIX)
        if (!KEY_REGEX.matches(key)) return false
        synchronized(lock) {
            val root = root(context).canonicalFile
            val dir = File(root, key).canonicalFile
            if (dir.parentFile != root || !dir.exists()) return false
            return dir.deleteRecursively()
        }
    }

    private fun writeSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { out ->
            out.write(bytes)
            out.flush()
            try { out.fd.sync() } catch (_: Exception) {}
        }
    }

    private fun cleanupStaging(root: File) {
        try {
            root.listFiles()?.forEach { f ->
                if (f.name.startsWith(".stage-") || f.name.startsWith(".old-")) {
                    if (f.isDirectory) f.deleteRecursively() else f.delete()
                }
            }
        } catch (_: Exception) {}
    }
}
