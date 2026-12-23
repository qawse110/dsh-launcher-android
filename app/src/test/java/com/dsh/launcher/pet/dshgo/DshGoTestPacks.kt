package com.dsh.launcher.pet.dshgo

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 自包含的合法 RGBA PNG / ZIP / pack.json 合成器，仅用于 JVM 单测。 */
object DshGoTestPacks {
    const val CORE_STATES = "{\"idle\":[\"idle\"],\"thinking\":[\"idle\"],\"working\":[\"idle\"],\"juggling\":[\"idle\"],\"sweeping\":[\"idle\"],\"notification\":[\"idle\"],\"carrying\":[\"idle\"],\"attention\":[\"idle\"],\"error\":[\"idle\"],\"sleeping\":[\"idle\"],\"waking\":[\"idle\"]}"

    fun manifest(states: String = CORE_STATES, extra: String = ""): ByteArray {
        return ("{\"schema\":1,\"id\":\"test-pet\",\"name\":\"测试团子\",\"author\":\"Tester\",\"license\":\"CC0-1.0\",\"source\":\"https://example.org/test-pet\",\"canvas\":{\"w\":2,\"h\":2},\"contentBox\":{\"x\":0,\"y\":0,\"w\":2,\"h\":2},\"animations\":{\"idle\":{\"sheet\":\"cat.png\",\"frameW\":2,\"frameH\":2,\"cols\":1,\"box\":{\"x\":0,\"y\":0,\"w\":2,\"h\":2},\"frames\":[{\"i\":0,\"ms\":100}]}},\"states\":" + states + extra + "}").toByteArray(Charsets.UTF_8)
    }

    fun png(w: Int, h: Int, rgba: Int = 0x80443322.toInt()): ByteArray {
        val raw = ByteArray(h * (1 + w * 4))
        for (y in 0 until h) {
            val row = y * (1 + w * 4)
            raw[row] = 0
            for (x in 0 until w) {
                val p = row + 1 + x * 4
                raw[p] = (rgba ushr 24).toByte()
                raw[p + 1] = (rgba ushr 16).toByte()
                raw[p + 2] = (rgba ushr 8).toByte()
                raw[p + 3] = rgba.toByte()
            }
        }
        val def = Deflater(9)
        def.setInput(raw)
        def.finish()
        val compressed = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!def.finished()) {
            val n = def.deflate(buf)
            if (n > 0) compressed.write(buf, 0, n)
        }
        def.end()
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(6).put(0).put(0).put(0).array()
        chunk(out, "IHDR", ihdr)
        chunk(out, "IDAT", compressed.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val t = type.toByteArray(Charsets.ISO_8859_1)
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(t)
        out.write(data)
        val crc = CRC32()
        crc.update(t)
        crc.update(data)
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }

    fun zipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    fun validZip(pack: ByteArray = manifest(), sheet: ByteArray = png(2, 2)): ByteArray = zipBytes("pack.json" to pack, "cat.png" to sheet)
}
