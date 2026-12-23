package com.dsh.launcher.pet.dshgo

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.text.Normalizer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * 只读取并验证标准单卷 ZIP 的中央目录、局部文件头与成员数据；不把归档路径交给解压 API。
 */
class DshGoZipArchive private constructor(
    private val raf: RandomAccessFile,
    val entries: List<Entry>,
    val fileSize: Long,
    val declaredExpandedBytes: Long,
) : AutoCloseable {
    data class Entry(
        val name: String,
        val normalized: String,
        val directory: Boolean,
        val method: Int,
        val flags: Int,
        val crc: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localOffset: Long,
        val dataOffset: Long,
    )

    fun findFile(name: String): Entry? = entries.firstOrNull { !it.directory && it.name == name }

    /** 定向读取一个已通过结构检查的成员，严格核对实际展开长度和 CRC。 */
    fun read(entry: Entry, maxBytes: Int): ByteArray {
        if (entry.directory) throw DshGoPetException("archive-type", "请求的 ZIP 成员是目录", "重新打包为普通文件")
        if (entry.uncompressedSize > maxBytes.toLong() || entry.compressedSize > 64L * 1024 * 1024) {
            throw DshGoPetException("archive-member-size", "ZIP 成员过大：" + entry.name, "降低单张图片/清单体积")
        }
        val expected = entry.uncompressedSize.toInt()
        val compressed = ByteArray(entry.compressedSize.toInt())
        synchronized(raf) {
            raf.seek(entry.dataOffset)
            raf.readFully(compressed)
        }
        val out = when (entry.method) {
            0 -> {
                if (entry.compressedSize != entry.uncompressedSize) throw DshGoPetException("archive-size", "存储成员长度不一致：" + entry.name, "重新打包 ZIP")
                compressed
            }
            8 -> inflateRaw(compressed, expected, entry.name)
            else -> throw DshGoPetException("archive-method", "ZIP 只允许 store/deflate", "用标准 deflate 或 store 重新打包")
        }
        if (out.size != expected) throw DshGoPetException("archive-size", "ZIP 成员实际长度与声明不符：" + entry.name, "重新打包 ZIP")
        val crc = CRC32().apply { update(out) }.value
        if (crc != entry.crc) throw DshGoPetException("archive-crc", "ZIP 成员 CRC 不正确：" + entry.name, "ZIP 已损坏，请重新打包")
        return out
    }

    private fun inflateRaw(compressed: ByteArray, expected: Int, name: String): ByteArray {
        val inf = Inflater(true)
        try {
            inf.setInput(compressed)
            val out = ByteArrayOutputStream(expected.coerceAtMost(1 shl 20))
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = inf.inflate(buf)
                if (n > 0) {
                    total += n
                    if (total > expected.toLong()) throw DshGoPetException("archive-size", "ZIP 成员展开超过声明长度：" + name, "重新打包 ZIP，不要使用异常压缩文件")
                    out.write(buf, 0, n)
                    continue
                }
                if (inf.finished()) break
                if (inf.needsDictionary()) throw DshGoPetException("archive-method", "ZIP deflate 需要不支持的字典", "重新打包 ZIP")
                if (inf.needsInput()) throw DshGoPetException("archive-truncated", "ZIP 成员压缩数据被截断：" + name, "重新打包 ZIP")
                throw DshGoPetException("archive-inflate", "ZIP 成员无法解压：" + name, "重新打包 ZIP")
            }
            if (!inf.finished() || inf.remaining != 0) throw DshGoPetException("archive-size", "ZIP 成员压缩数据未精确结束：" + name, "重新打包 ZIP")
            return out.toByteArray()
        } catch (e: DshGoPetException) {
            throw e
        } catch (e: Exception) {
            throw DshGoPetException("archive-inflate", "ZIP 成员解压失败：" + name, "文件已损坏或不是 ZIP", e)
        } finally {
            inf.end()
        }
    }

    override fun close() {
        try { raf.close() } catch (_: Exception) {}
    }

    companion object {
        const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
        const val MAX_EXPANDED_BYTES = 64L * 1024 * 1024
        const val MAX_ENTRIES = 256

        fun open(file: File, maxArchiveBytes: Long = MAX_ARCHIVE_BYTES): DshGoZipArchive {
            if (!file.isFile) throw DshGoPetException("archive-invalid", "这不是可读取的 zip 文件", "选择本地 .zip 宠物包")
            val len = file.length()
            if (len < 22 || len > maxArchiveBytes) {
                throw DshGoPetException(if (len > maxArchiveBytes) "archive-size" else "archive-header", "ZIP 文件为空或超过 " + (maxArchiveBytes / (1024 * 1024)) + " MiB", "降低压缩包体积")
            }
            val raf = RandomAccessFile(file, "r")
            try {
                return parse(raf, len, maxArchiveBytes)
            } catch (e: Exception) {
                try { raf.close() } catch (_: Exception) {}
                if (e is DshGoPetException) throw e
                throw DshGoPetException("archive-invalid", "ZIP 结构读取失败", "用标准 zip 工具重新打包", e)
            }
        }

        private fun parse(raf: RandomAccessFile, len: Long, maxArchiveBytes: Long): DshGoZipArchive {
            val tailLen = minOf(len, 22L + 65535L).toInt()
            val tail = ByteArray(tailLen)
            raf.seek(len - tailLen)
            raf.readFully(tail)
            var eocd = -1
            for (p in tailLen - 22 downTo 0) {
                if (le32(tail, p) == 0x06054b50L) { eocd = p; break }
            }
            if (eocd < 0) throw fail("archive-header", "找不到 ZIP 中央目录结束记录；可能不是 zip 或已截断")
            val disk = le16(tail, eocd + 4)
            val cdDisk = le16(tail, eocd + 6)
            val entriesDisk = le16(tail, eocd + 8)
            val entriesTotal = le16(tail, eocd + 10)
            val cdSize = le32(tail, eocd + 12)
            val cdOffset = le32(tail, eocd + 16)
            val commentLen = le16(tail, eocd + 20)
            if (disk != 0 || cdDisk != 0 || entriesDisk != entriesTotal) throw fail("archive-multidisk", "不接受分卷 ZIP")
            if (entriesTotal == 0xFFFF || entriesTotal > MAX_ENTRIES) throw fail("archive-entries", "ZIP 条目超过 256 个或使用 ZIP64")
            if (cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) throw fail("archive-type", "不接受 ZIP64 中央目录")
            val eocdPos = len - tailLen + eocd
            if (eocd + 22 + commentLen != tailLen) throw fail("archive-header", "EOCD 注释长度不一致或文件有尾随数据")
            if (cdOffset < 0 || cdOffset + cdSize != eocdPos || cdOffset > eocdPos) throw fail("archive-header", "ZIP 中央目录偏移不合法")
            if (cdOffset > Int.MAX_VALUE || cdSize > Int.MAX_VALUE) throw fail("archive-size", "ZIP 中央目录过大")
            val cd = ByteArray(cdSize.toInt())
            raf.seek(cdOffset)
            raf.readFully(cd)
            val entries = ArrayList<Entry>(entriesTotal)
            val keys = HashMap<String, Boolean>()
            val ranges = ArrayList<LongArray>()
            var p = 0
            var expanded = 0L
            for (idx in 0 until entriesTotal) {
                if (cdSize - p < 46 || le32(cd, p) != 0x02014b50L) throw fail("archive-header", "ZIP 中央目录记录不合法")
                val madeBy = le16(cd, p + 4)
                val flags = le16(cd, p + 8)
                val method = le16(cd, p + 10)
                val crc = le32(cd, p + 16)
                val comp = le32(cd, p + 20)
                val uncomp = le32(cd, p + 24)
                val nameLen = le16(cd, p + 28)
                val extraLen = le16(cd, p + 30)
                val commentLenC = le16(cd, p + 32)
                val diskStart = le16(cd, p + 34)
                val extAttrs = le32(cd, p + 38)
                val localOffset = le32(cd, p + 42)
                val recLen = 46 + nameLen + extraLen + commentLenC
                if (recLen > cdSize - p) throw fail("archive-header", "ZIP 中央目录条目被截断")
                val nameBytes = cd.copyOfRange(p + 46, p + 46 + nameLen)
                if ((flags and 0x0001) != 0 || (flags and 0x0040) != 0 || (flags and 0x2000) != 0) throw fail("archive-encrypted", "ZIP 含加密成员，不支持")
                val allowedFlags = 0x0008 or 0x0006 or 0x0800
                if ((flags and allowedFlags.inv()) != 0) throw fail("archive-type", "ZIP 使用不支持的通用标志位")
                if (method != 0 && method != 8) throw fail("archive-method", "ZIP 只允许 store/deflate，成员方法=" + method)
                if (diskStart != 0) throw fail("archive-multidisk", "ZIP 成员来自其它分卷")
                if (comp == 0xFFFFFFFFL || uncomp == 0xFFFFFFFFL || localOffset == 0xFFFFFFFFL) throw fail("archive-type", "不接受 ZIP64 成员大小")
                val name = decodeName(nameBytes)
                if (name.isEmpty() || name.length > 4096) throw fail("archive-path", "ZIP 成员路径为空或过长")
                if (name.any { it.code == 0 || it.code == 92 || it == ':' } || name.startsWith("/")) throw fail("archive-path", "ZIP 成员路径含 NUL/反斜杠/冒号或绝对路径")
                val trailingSlash = name.endsWith("/")
                val core = if (trailingSlash) name.dropLast(1) else name
                if (core.isEmpty()) throw fail("archive-path", "ZIP 成员路径不合法")
                val parts = core.split("/")
                if (parts.any { it.isEmpty() || it == "." || it == ".." }) throw fail("archive-path", "ZIP 成员路径包含空段、. 或 ..")
                val host = (madeBy ushr 8) and 0xFF
                val mode = ((extAttrs ushr 16) and 0xFFFF).toInt()
                val unixType = if (host == 3 || host == 19) mode and 0xF000 else 0
                if (unixType == 0xA000) throw fail("archive-type", "ZIP 不允许符号链接")
                if (unixType != 0 && unixType != 0x8000 && unixType != 0x4000) throw fail("archive-type", "ZIP 只允许普通文件与目录")
                val dosDir = (extAttrs and 0x10L) != 0L
                val directory = trailingSlash || unixType == 0x4000 || dosDir
                if (directory && unixType == 0x8000) throw fail("archive-type", "ZIP 目录条目类型冲突")
                if (directory) {
                    if (comp != 0L || uncomp != 0L) throw fail("archive-type", "ZIP 目录条目不应包含数据")
                } else {
                    if (comp > maxArchiveBytes || uncomp > MAX_EXPANDED_BYTES) throw fail("archive-member-size", "ZIP 成员过大：" + name)
                    expanded += uncomp
                    if (expanded > MAX_EXPANDED_BYTES) throw fail("archive-expanded-size", "ZIP 声明的展开总量超过 64 MiB")
                }
                val normalized = Normalizer.normalize(core, Normalizer.Form.NFC).let { nfc ->
                    nfc.uppercase(Locale.ROOT).lowercase(Locale.ROOT)
                }
                if (keys.put(normalized, directory) != null) throw fail("archive-duplicate", "ZIP 中归一化重名：" + name)
                // 本地文件头与中央目录交叉验证；数据描述符允许本地大小/CRC 为零。
                if (localOffset < 0 || localOffset + 30 > cdOffset) throw fail("archive-header", "ZIP 本地文件头偏移越界：" + name)
                val local = ByteArray(30)
                raf.seek(localOffset)
                raf.readFully(local)
                if (le32(local, 0) != 0x04034b50L) throw fail("archive-header", "ZIP 本地文件头签名错误：" + name)
                val lflags = le16(local, 6)
                val lmethod = le16(local, 8)
                val lnameLen = le16(local, 26)
                val lextraLen = le16(local, 28)
                if (lflags != flags || lmethod != method) throw fail("archive-header", "ZIP 本地文件头与中央目录不一致：" + name)
                if (lnameLen != nameLen) throw fail("archive-header", "ZIP 本地文件名长度不一致：" + name)
                val lname = ByteArray(lnameLen)
                raf.seek(localOffset + 30)
                raf.readFully(lname)
                if (!lname.contentEquals(nameBytes)) throw fail("archive-header", "ZIP 本地文件名与中央目录不一致：" + name)
                val dataOffset = localOffset + 30 + lnameLen + lextraLen
                if (dataOffset < localOffset || dataOffset + comp > cdOffset) throw fail("archive-header", "ZIP 成员数据越界：" + name)
                ranges.add(longArrayOf(localOffset, dataOffset + comp))
                entries.add(Entry(name, normalized, directory, method, flags, crc, comp, uncomp, localOffset, dataOffset))
                p += recLen
            }
            if (p.toLong() != cdSize) throw fail("archive-header", "ZIP 中央目录有未消费的多余数据")
            ranges.sortBy { it[0] }
            for (i in 1 until ranges.size) if (ranges[i][0] < ranges[i - 1][1]) throw fail("archive-overlap", "ZIP 成员数据范围重叠")
            return DshGoZipArchive(raf, entries, len, expanded)
        }

        private fun decodeName(bytes: ByteArray): String {
            return try {
                val dec = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (e: Exception) {
                throw fail("archive-encoding", "ZIP 成员文件名不是合法 UTF-8")
            }
        }

        private fun le16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        private fun le32(b: ByteArray, o: Int): Long = (le16(b, o).toLong()) or (le16(b, o + 2).toLong() shl 16)
        private fun fail(code: String, msg: String): DshGoPetException = DshGoPetException(code, msg, "用标准 zip 工具重新打包，保持扁平文件名并去除链接/加密")
    }
}
