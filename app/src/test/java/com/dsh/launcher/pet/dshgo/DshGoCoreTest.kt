package com.dsh.launcher.pet.dshgo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DshGoCoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun writeZip(bytes: ByteArray): File = tmp.newFile().also { it.writeBytes(bytes) }

    private fun expectFail(block: () -> Unit): DshGoPetException {
        val e = try { block(); fail("expected rejection"); throw AssertionError("unreachable") }
        catch (e: DshGoPetException) { e }
        assertTrue(e.code.isNotBlank())
        return e
    }

    @Test fun validZipValidatesGeometryAndHashes() {
        val zip = writeZip(DshGoTestPacks.validZip())
        val v = DshGoPackageValidator.validate(zip)
        assertEquals("test-pet", v.manifest.id)
        assertEquals("测试团子", v.manifest.name)
        assertEquals(2, v.sheets["cat.png"]?.width)
        assertEquals(2, v.sheets["cat.png"]?.height)
        assertEquals(2, v.archiveEntries)
        val sha = DshGoHash.sha256File(zip)
        assertEquals(64, sha.length)
        assertEquals(sha, DshGoHash.sha256File(zip))
        assertNotEquals(DshGoHash.overlayId("author-a"), DshGoHash.overlayId("author-b"))
        assertTrue(DshGoHash.overlayId("author-a").startsWith("dshgo:"))
    }

    @Test fun corruptPngCrcAndTrailingBytesAreRejected() {
        val png = DshGoTestPacks.png(2, 2)
        val bad = png.copyOf()
        bad[45] = (bad[45].toInt() xor 0x40).toByte()
        expectFail { DshGoPng.validate(bad) }
        expectFail { DshGoPng.validate(png + byteArrayOf(1)) }
        expectFail { DshGoPng.validate(ByteArray(0)) }
    }

    @Test fun malformedPackAndUnsafeArchiveRejected() {
        expectFail { DshGoManifestParser.parse("{\"schema\":1,\"schema\":1}".toByteArray()) }
        val fractional = String(DshGoTestPacks.manifest(), Charsets.UTF_8).replace("\"canvas\":{\"w\":2", "\"canvas\":{\"w\":1.5")
        expectFail { DshGoManifestParser.parse(fractional.toByteArray()) }
        expectFail { DshGoPackageValidator.validate(writeZip(DshGoTestPacks.zipBytes("../evil.png" to ByteArray(3)))) }
        // pack 在唯一一层文件夹内时，图集也必须位于同一前缀下。
        expectFail { DshGoPackageValidator.validate(writeZip(DshGoTestPacks.zipBytes("pet/pack.json" to DshGoTestPacks.manifest(), "cat.png" to DshGoTestPacks.png(2, 2)))) }
        expectFail { DshGoPackageValidator.validate(writeZip(DshGoTestPacks.validZip()), maxArchiveBytes = 10) }
    }

    @Test fun zipPayloadCrcIsEnforcedWithoutDecodingBitmaps() {
        val bytes = DshGoTestPacks.validZip()
        val dataStart = (0 until bytes.size - 10).first { i -> bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4B.toByte() && bytes[i + 2] == 0x03.toByte() && bytes[i + 3] == 0x04.toByte() }
        // Local file header 固定 30 字节，再跳过文件名与扩展字段，只翻转压缩载荷中的一字节。
        val nameLen = (bytes[dataStart + 26].toInt() and 0xFF) or ((bytes[dataStart + 27].toInt() and 0xFF) shl 8)
        val extraLen = (bytes[dataStart + 28].toInt() and 0xFF) or ((bytes[dataStart + 29].toInt() and 0xFF) shl 8)
        val payload = dataStart + 30 + nameLen + extraLen
        val bad = bytes.copyOf()
        bad[payload] = (bad[payload].toInt() xor 0xFF).toByte()
        expectFail { DshGoPackageValidator.validate(writeZip(bad)) }
    }
}
