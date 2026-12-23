package com.dsh.launcher.pet.dshgo

import java.io.File
import java.text.Normalizer
import java.util.Locale

/** 一张已校验的 ZIP 对应的原生宠物内容；所有体积/名称/引用/几何门都在落盘前完成。 */
object DshGoPackageValidator {
    const val MAX_ARCHIVE_BYTES = DshGoZipArchive.MAX_ARCHIVE_BYTES
    private const val MAX_SHEETS = 64
    private const val MAX_SHEET_BYTES = 8 * 1024 * 1024
    private const val MAX_TOTAL_SHEET_BYTES = 48L * 1024 * 1024

    fun validate(file: File, maxArchiveBytes: Long = MAX_ARCHIVE_BYTES, decode: ((ByteArray, Int, Int) -> Unit)? = null): DshGoValidation {
        DshGoZipArchive.open(file, maxArchiveBytes).use { zip -> return validate(zip, decode) }
    }

    fun validate(zip: DshGoZipArchive, decode: ((ByteArray, Int, Int) -> Unit)? = null): DshGoValidation {
        val packs = zip.entries.filter {
            !it.directory && (it.name == "pack.json" || (it.name.endsWith("/pack.json") && it.name.count { c -> c == '/' } == 1))
        }
        if (packs.size > 1) throw DshGoPetException("archive-pack-count", "zip 里出现了多个 pack.json", "只保留顶层或唯一一层文件夹里的一个 pack.json")
        if (packs.isEmpty()) {
            throw DshGoPetException("pack-missing", "zip 里没有 pack.json", "DSH-Go 原生宠物包必须含 pack.json；旧 Codex 文件夹继续用旧导入入口")
        }
        val packEntry = packs[0]
        if (packEntry.uncompressedSize > DshGoManifestParser.MAX_PACK_JSON_BYTES.toLong()) {
            throw DshGoPetException("pack-size", "pack.json 展开后超过 256 KiB", "精简 pack.json")
        }
        val packBytes = zip.read(packEntry, DshGoManifestParser.MAX_PACK_JSON_BYTES)
        val manifest = DshGoManifestParser.parse(packBytes)
        val prefix = packEntry.name.removeSuffix("pack.json")

        val sheetNames = manifest.sheetNames()
        if (sheetNames.size > MAX_SHEETS) throw DshGoPetException("sheet-count", "图集数量超过 64 张", "复用图集或减少动画")
        val aliases = HashSet<String>()
        for (name in sheetNames) {
            if (name.isEmpty() || name.length > 120 || name.startsWith(".") || !name.endsWith(".png") ||
                name.any { it == '/' || it == '\\' || it.code == 0 }) {
                throw DshGoPetException("sheet-name", "图集文件名不合法：" + name, "图集须是平铺、不以点开头的 .png 文件，最多 120 个 UTF-16 码元")
            }
            val alias = Normalizer.normalize(name, Normalizer.Form.NFC).uppercase(Locale.ROOT).lowercase(Locale.ROOT)
            if (!aliases.add(alias)) throw DshGoPetException("sheet-alias", "图集文件名归一化后重复：" + name, "不要让两张图只差大小写、宽窄或组合形式")
        }

        val infos = LinkedHashMap<String, DshGoSheetInfo>()
        var sheetBytes = 0L
        for (name in sheetNames) {
            val entry = zip.findFile(prefix + name)
                ?: throw DshGoPetException("sheet-missing", "zip 里少了序列帧图：" + name, "确认 sheet 文件名与 pack.json 一致")
            if (entry.uncompressedSize > MAX_SHEET_BYTES.toLong() || entry.compressedSize > MAX_SHEET_BYTES.toLong()) {
                throw DshGoPetException("sheet-size", "序列帧图过大：" + name, "单张 PNG 压缩前后都不能超过 8 MiB")
            }
            sheetBytes += entry.uncompressedSize
            if (sheetBytes > MAX_TOTAL_SHEET_BYTES) throw DshGoPetException("sheet-total-size", "全部图集合计超过 48 MiB", "减少图集数量或压缩 PNG")
            val bytes = zip.read(entry, MAX_SHEET_BYTES)
            val info = DshGoPng.validate(bytes)
            decode?.invoke(bytes, info.width, info.height)
            infos[name] = DshGoSheetInfo(name, info.width, info.height, info.bytes)
            for ((_, anim) in manifest.animations) {
                if (anim.sheet != name) continue
                val neededW = anim.cols.toLong() * anim.frameW.toLong()
                val maxI = anim.frames.maxOf { it.i }.toLong()
                val rows = (maxI / anim.cols) + 1
                val neededH = rows * anim.frameH.toLong()
                if (info.width.toLong() < neededW || info.height.toLong() < neededH) {
                    throw DshGoPetException("sheet-frame-bounds", "序列帧图 " + name + " 不足以容纳动画 " + anim.name + " 的帧", "图集宽至少 cols×frameW，高至少覆盖最大帧索引所在行")
                }
            }
        }
        var actualExpanded = packEntry.uncompressedSize
        for (name in sheetNames) actualExpanded += zip.findFile(prefix + name)?.uncompressedSize ?: 0L
        return DshGoValidation(manifest, infos, zip.entries.size, zip.fileSize, actualExpanded)
    }
}
