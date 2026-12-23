package com.dsh.launcher.pet.dshgo

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater

/**
 * 不依赖 BitmapFactory 的 PNG 结构校验。BitmapFactory 返回非空并不能证明 CRC/zlib/尾随数据合法；
 * 这里逐块验证，Android 安装门随后再做一次真实像素解码核对尺寸。
 */
object DshGoPng {
    const val MAX_SHEET_BYTES = 8 * 1024 * 1024
    const val MAX_SIDE = 4096
    const val MAX_DECODED_BYTES = 16 * 1024 * 1024
    private const val MAX_META_CHUNK = 1 * 1024 * 1024
    private const val MAX_META_TOTAL = 64 * 1024 * 1024
    private const val SIGNATURE = "\u0089PNG\r\n\u001a\n"

    data class Info(val width: Int, val height: Int, val bytes: Int)

    private fun err(code: String, msg: String): Nothing = throw DshGoPetException(code, msg, "重新导出合法 PNG；不要使用 APNG 或损坏/带尾随数据的图片")

    fun validate(bytes: ByteArray): Info {
        if (bytes.isEmpty() || bytes.size > MAX_SHEET_BYTES) err("sheet-size", "PNG 为空或超过 8 MiB")
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (bytes.size < 8 || !bytes.copyOfRange(0, 8).contentEquals(sig)) err("png-signature", "PNG 签名不正确")
        var pos = 8
        var width = 0
        var height = 0
        var bitDepth = 0
        var colorType = 0
        var interlace = 0
        var sawIhdr = false
        var sawIend = false
        var sawPlte = false
        var sawTrns = false
        var idatState = 0 // 0 none, 1 in IDAT run, 2 after IDAT
        val idat = ByteArrayOutputStream()
        var paletteEntries = 0
        var metaTotal = 0L

        while (pos < bytes.size) {
            if (sawIend) err("png-trailing", "IEND 后还有尾随数据")
            if (bytes.size - pos < 12) err("png-truncated", "PNG 块不完整")
            val len = readU32(bytes, pos)
            if (len < 0 || len > bytes.size - pos - 12) err("png-truncated", "PNG 块长度超出文件")
            val typeStart = pos + 4
            val dataStart = pos + 8
            val type = String(bytes, typeStart, 4, Charsets.ISO_8859_1)
            if (!type.all { it in 'A'..'Z' || it in 'a'..'z' }) err("png-chunk-type", "PNG 块类型不是四个字母")
            val crc = CRC32()
            crc.update(bytes, typeStart, 4 + len)
            val storedCrc = readU32(bytes, dataStart + len)
            if (crc.value != (storedCrc.toLong() and 0xFFFFFFFFL)) err("png-crc", "PNG 块 CRC 不正确：" + type)
            val dataEnd = dataStart + len
            if (type == "acTL" || type == "fcTL" || type == "fdAT") err("png-apng", "不接受 APNG 动画块：" + type)
            if (!sawIhdr && type != "IHDR") err("png-ihdr", "PNG 首个块必须是 IHDR")
            when (type) {
                "IHDR" -> {
                    if (sawIhdr) err("png-ihdr", "IHDR 只能出现一次")
                    if (len != 13) err("png-ihdr", "IHDR 长度必须为 13")
                    sawIhdr = true
                    width = readU32(bytes, dataStart)
                    height = readU32(bytes, dataStart + 4)
                    if (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE) err("sheet-side", "PNG 每边必须在 1–$MAX_SIDE px")
                    if (width.toLong() * height.toLong() * 4L > MAX_DECODED_BYTES) err("sheet-decoded-size", "PNG 解码后的 RGBA 缓冲超过 16 MiB")
                    bitDepth = bytes[dataStart + 8].toInt() and 0xFF
                    colorType = bytes[dataStart + 9].toInt() and 0xFF
                    val compression = bytes[dataStart + 10].toInt() and 0xFF
                    val filter = bytes[dataStart + 11].toInt() and 0xFF
                    interlace = bytes[dataStart + 12].toInt() and 0xFF
                    if (!validDepthColor(colorType, bitDepth)) err("png-ihdr", "PNG 颜色类型与位深组合不合法")
                    if (compression != 0 || filter != 0 || interlace !in 0..1) err("png-ihdr", "PNG 压缩/滤波/交错字段不合法")
                }
                "PLTE" -> {
                    if (sawPlte || sawTrns || idatState != 0) err("png-plte", "PLTE 位置或数量不合法")
                    if (colorType == 0 || colorType == 4) err("png-plte", "灰度 PNG 不能带调色板")
                    if (len == 0 || len % 3 != 0 || len / 3 > 256) err("png-plte", "PLTE 长度不合法")
                    paletteEntries = len / 3
                    if (colorType == 3 && paletteEntries > (1 shl bitDepth)) err("png-plte", "调色板条目数超过位深")
                    if (colorType == 3 && paletteEntries == 0) err("png-plte", "索引 PNG 缺少调色板")
                    sawPlte = true
                }
                "tRNS" -> {
                    if (sawTrns || idatState != 0) err("png-trns", "tRNS 位置或数量不合法")
                    when (colorType) {
                        0 -> if (len != 2) err("png-trns", "灰度 tRNS 长度必须为 2")
                        2 -> if (len != 6) err("png-trns", "真彩 tRNS 长度必须为 6")
                        3 -> if (!sawPlte || len == 0 || len > paletteEntries) err("png-trns", "索引 tRNS 长度不合法")
                        else -> err("png-trns", "该颜色类型不允许 tRNS")
                    }
                    sawTrns = true
                }
                "IDAT" -> {
                    if (colorType == 3 && !sawPlte) err("png-plte", "索引 PNG 缺少 PLTE")
                    if (idatState == 2) err("png-idat", "IDAT 必须连续")
                    idatState = 1
                    if ((idat.size().toLong() + len.toLong()) > MAX_SHEET_BYTES.toLong()) err("sheet-size", "PNG 压缩像素数据过大")
                    idat.write(bytes, dataStart, len)
                }
                "IEND" -> {
                    if (len != 0) err("png-iend", "IEND 长度必须为 0")
                    if (idat.size() == 0) err("png-idat", "PNG 缺少 IDAT")
                    if (sawIend) err("png-iend", "IEND 重复")
                    sawIend = true
                }
                else -> {
                    if (idatState == 1) idatState = 2
                    if (type[0] in 'A'..'Z') err("png-critical", "未知关键 PNG 块：" + type)
                    if (type == "iCCP" || type == "zTXt" || type == "iTXt" || type == "tEXt") {
                        val used = validateMetadata(type, bytes, dataStart, len)
                        metaTotal += used
                        if (metaTotal > MAX_META_TOTAL) err("png-metadata-size", "PNG 元数据总量超过 64 MiB")
                    }
                }
            }
            pos = dataEnd + 4
            if (type == "IEND") {
                if (pos != bytes.size) err("png-trailing", "IEND 后还有尾随数据")
                break
            }
        }
        if (!sawIhdr || !sawIend) err("png-truncated", "PNG 缺少 IHDR 或 IEND")
        if (idat.size() == 0) err("png-idat", "PNG 缺少 IDAT")
        verifyZlib(width, height, bitDepth, colorType, interlace, idat.toByteArray())
        return Info(width, height, bytes.size)
    }

    private fun validDepthColor(color: Int, depth: Int): Boolean = when (color) {
        0 -> depth in intArrayOf(1, 2, 4, 8, 16).toSet()
        2 -> depth == 8 || depth == 16
        3 -> depth in intArrayOf(1, 2, 4, 8).toSet()
        4 -> depth == 8 || depth == 16
        6 -> depth == 8 || depth == 16
        else -> false
    }

    private fun verifyZlib(w: Int, h: Int, depth: Int, color: Int, interlace: Int, compressed: ByteArray) {
        val channels = when (color) { 0 -> 1; 2 -> 3; 3 -> 1; 4 -> 2; else -> 4 }
        val bpp = channels * depth
        val rows = ArrayList<Int>()
        if (interlace == 0) {
            val rowBytes = (w.toLong() * bpp.toLong() + 7L) / 8L
            if (rowBytes > Int.MAX_VALUE) err("png-size", "PNG 扫描行过大")
            repeat(h) { rows.add(rowBytes.toInt()) }
        } else {
            val xs = intArrayOf(0, 4, 0, 2, 0, 1, 0)
            val ys = intArrayOf(0, 0, 4, 0, 2, 0, 1)
            val dx = intArrayOf(8, 8, 4, 4, 2, 2, 1)
            val dy = intArrayOf(8, 8, 8, 4, 4, 2, 2)
            for (p in 0 until 7) {
                val pw = if (w > xs[p]) (w - xs[p] + dx[p] - 1) / dx[p] else 0
                val ph = if (h > ys[p]) (h - ys[p] + dy[p] - 1) / dy[p] else 0
                if (pw == 0 || ph == 0) continue
                val rowBytes = (pw.toLong() * bpp.toLong() + 7L) / 8L
                repeat(ph) { rows.add(rowBytes.toInt()) }
            }
        }
        val expected = rows.sumOf { 1L + it.toLong() }
        val inf = Inflater(false)
        try {
            inf.setInput(compressed)
            val buf = ByteArray(8192)
            var total = 0L
            var rowIndex = 0
            var inRow = 0
            while (true) {
                val n = inf.inflate(buf)
                if (n > 0) {
                    for (i in 0 until n) {
                        if (total >= expected) err("png-zlib", "PNG 解压后数据超过预期扫描行")
                        val b = buf[i].toInt() and 0xFF
                        if (inRow == 0) {
                            if (b !in 0..4) err("png-filter", "PNG 扫描行滤波类型不合法")
                            rowIndex++
                        }
                        total++
                        inRow++
                        if (rowIndex > 0 && inRow == rows[rowIndex - 1] + 1) {
                            inRow = 0
                            if (rowIndex == rows.size) {
                                // 最后一行已完整；下一次输出会由 total>=expected 拒绝。
                            }
                        }
                    }
                    continue
                }
                if (inf.finished()) break
                if (inf.needsInput()) err("png-zlib", "PNG zlib 数据被截断")
                if (inf.needsDictionary()) err("png-zlib", "PNG zlib 需要不支持的字典")
                // inflate 返回 0 但未完成且不需要输入：避免死循环
                if (n == 0) {
                    if (inf.remaining == 0 && !inf.finished()) err("png-zlib", "PNG zlib 数据被截断")
                    else err("png-zlib", "PNG zlib 流无法继续")
                }
            }
            if (!inf.finished()) err("png-zlib", "PNG zlib 流未正常结束")
            if (inf.remaining != 0) err("png-zlib", "PNG zlib 流后还有多余字节")
            if (total != expected) err("png-zlib", "PNG 解压后扫描行长度不正确")
        } catch (e: DshGoPetException) {
            throw e
        } catch (e: Exception) {
            err("png-zlib", "PNG zlib 解压失败：" + (e.message ?: "数据损坏"))
        } finally {
            inf.end()
        }
    }

    private fun validateMetadata(type: String, bytes: ByteArray, start: Int, len: Int): Long {
        if (len < 2) err("png-metadata", type + " 块过短")
        val dataEnd = start + len
        when (type) {
            "tEXt" -> {
                val nul = findNul(bytes, start, dataEnd)
                checkKeyword(bytes, start, nul, dataEnd)
                return (dataEnd - nul - 1).toLong()
            }
            "zTXt" -> {
                val nul = findNul(bytes, start, dataEnd)
                checkKeyword(bytes, start, nul, dataEnd)
                if (nul + 1 >= dataEnd || bytes[nul + 1].toInt() != 0) err("png-metadata", "zTXt 压缩方法不合法")
                return inflateBounded(bytes, nul + 2, dataEnd, MAX_META_CHUNK, "zTXt").size.toLong()
            }
            "iCCP" -> {
                val nul = findNul(bytes, start, dataEnd)
                checkKeyword(bytes, start, nul, dataEnd)
                if (nul + 1 >= dataEnd || bytes[nul + 1].toInt() != 0) err("png-metadata", "iCCP 压缩方法不合法")
                return inflateBounded(bytes, nul + 2, dataEnd, MAX_META_CHUNK, "iCCP").size.toLong()
            }
            "iTXt" -> {
                val nul = findNul(bytes, start, dataEnd)
                checkKeyword(bytes, start, nul, dataEnd)
                var p = nul + 1
                if (p + 1 >= dataEnd) err("png-metadata", "iTXt 字段不完整")
                val flag = bytes[p++].toInt() and 0xFF
                val method = bytes[p++].toInt() and 0xFF
                if (flag !in 0..1 || method != 0) err("png-metadata", "iTXt 压缩标志或方法不合法")
                val langEnd = findNulOrEnd(bytes, p, dataEnd) ?: err("png-metadata", "iTXt 语言标签未终止")
                p = langEnd + 1
                if (p > dataEnd) err("png-metadata", "iTXt 字段不完整")
                val transEnd = findNulOrEnd(bytes, p, dataEnd) ?: err("png-metadata", "iTXt 翻译关键词未终止")
                p = transEnd + 1
                return if (flag == 1) inflateBounded(bytes, p, dataEnd, MAX_META_CHUNK, "iTXt").size.toLong()
                else (dataEnd - p).toLong()
            }
            else -> return 0L
        }
    }

    private fun checkKeyword(bytes: ByteArray, start: Int, nul: Int, end: Int) {
        val n = nul - start
        if (n < 1 || n > 79 || nul >= end) err("png-metadata", "PNG 文本关键词长度不合法")
        var prevSpace = false
        for (i in start until nul) {
            val c = bytes[i].toInt() and 0xFF
            if (c < 32 || c > 126) err("png-metadata", "PNG 文本关键词含非法字符")
            if (c == 32 && (i == start || i == nul - 1 || prevSpace)) err("png-metadata", "PNG 关键词首尾或连续空格不合法")
            prevSpace = c == 32
        }
    }

    private fun findNul(bytes: ByteArray, start: Int, end: Int): Int {
        for (i in start until end) if (bytes[i].toInt() == 0) return i
        err("png-metadata", "PNG 文本关键词缺少终止 NUL")
    }

    private fun findNulOrEnd(bytes: ByteArray, start: Int, end: Int): Int? {
        for (i in start until end) if (bytes[i].toInt() == 0) return i
        return null
    }

    private fun inflateBounded(bytes: ByteArray, start: Int, end: Int, limit: Int, label: String): ByteArray {
        val inf = Inflater(false)
        try {
            inf.setInput(bytes, start, end - start)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = inf.inflate(buf)
                if (n > 0) {
                    if (out.size().toLong() + n.toLong() > limit.toLong()) err("png-metadata-size", label + " 解压超过 1 MiB")
                    out.write(buf, 0, n)
                    continue
                }
                if (inf.finished()) break
                if (inf.needsInput() || inf.needsDictionary()) err("png-metadata", label + " 压缩流不完整")
                err("png-metadata", label + " 压缩流无法解压")
            }
            if (!inf.finished() || inf.remaining != 0) err("png-metadata", label + " zlib 未精确结束")
            return out.toByteArray()
        } catch (e: DshGoPetException) {
            throw e
        } catch (e: Exception) {
            err("png-metadata", label + " zlib 数据损坏")
        } finally {
            inf.end()
        }
    }

    private fun readU32(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
    }
}
