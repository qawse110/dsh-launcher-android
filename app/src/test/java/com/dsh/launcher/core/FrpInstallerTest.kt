package com.dsh.launcher.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FrpInstallerTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val prefix = "frp_0.72.1_linux_arm64/"

    @Before fun setUp() {
        deleteRec(FrpPrefs.rootDir(ctx))
        ctx.getSharedPreferences("frp_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun tearDown() { deleteRec(FrpPrefs.rootDir(ctx)) }
    private fun deleteRec(f: java.io.File) { if (f.exists()) f.deleteRecursively() }

    private fun elf(machine: Int = 0xb7): ByteArray = ByteArray(4096).also {
        byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2, 1, 1, 0).copyInto(it)
        it[18] = (machine and 0xff).toByte(); it[19] = ((machine shr 8) and 0xff).toByte()
    }
    private fun archive(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        GzipCompressorOutputStream(out).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                for ((name, bytes) in entries) {
                    val e = TarArchiveEntry(name); e.size = bytes.size.toLong()
                    tar.putArchiveEntry(e); tar.write(bytes); tar.closeArchiveEntry()
                }
                tar.finish()
            }
        }
        return out.toByteArray()
    }
    private fun sha(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { String.format("%02x", it.toInt() and 0xff) }
    private fun validArchive(exe: ByteArray = elf(), license: ByteArray = "Apache-2.0 test license".toByteArray()): ByteArray =
        archive(listOf("${prefix}frpc" to exe, "${prefix}LICENSE" to license, "${prefix}README.md" to "ignored".toByteArray()))
    private fun install(bytes: ByteArray, expectedSha: String = sha(bytes), expectedSize: Long = bytes.size.toLong()): FrpInstaller.Result =
        FrpInstaller.installArchiveForTest(ctx, ByteArrayInputStream(bytes), expectedSha, expectedSize)

    @Test fun validArchiveInstallsOnlyFrpcAndLicense() {
        val bytes = validArchive()
        var last = 0L
        val r = FrpInstaller.installArchiveForTest(ctx, ByteArrayInputStream(bytes), sha(bytes), bytes.size.toLong(), onProgress = { p, _ -> last = p })
        assertEquals(r.message, FrpInstaller.Status.INSTALLED, r.status)
        assertEquals(bytes.size.toLong(), last)
        val installed = FrpInstaller.inspectInstalled(ctx)
        assertNotNull(installed)
        assertEquals(FrpConfig.VERSION, installed!!.version)
        assertEquals(4096L, installed.sizeBytes)
        assertTrue(installed.binary.canExecute())
        assertTrue(installed.binary.length() == 4096L)
        assertEquals("Apache-2.0 test license", FrpInstaller.licenseFile(ctx).readText())
        assertFalse(java.io.File(FrpPrefs.rootDir(ctx), "$prefix/README.md").exists())
        assertFalse(java.io.File(FrpPrefs.rootDir(ctx), ".frp.archive.part").exists())
        assertTrue(FrpInstaller.isLatest(installed))
    }

    @Test fun hashMismatchRejectsArchiveWithoutInstalling() {
        val bytes = validArchive()
        val r = install(bytes, expectedSha = "0".repeat(64))
        assertEquals(FrpInstaller.Status.FAILED, r.status)
        assertTrue(r.message.contains("SHA-256"))
        assertNull(FrpInstaller.inspectInstalled(ctx))
        assertFalse(FrpInstaller.target(ctx).exists())
    }

    @Test fun wrongDeclaredSizeRejected() {
        val bytes = validArchive()
        val r = install(bytes, expectedSize = bytes.size.toLong() + 1)
        assertEquals(FrpInstaller.Status.FAILED, r.status)
        assertTrue(r.message.contains("长度"))
        assertNull(FrpInstaller.inspectInstalled(ctx))
    }

    @Test fun wrongArchitectureIsRejectedAndNoExecutableWritten() {
        val bytes = validArchive(exe = elf(0x3e))
        val r = install(bytes)
        assertEquals(FrpInstaller.Status.FAILED, r.status)
        assertTrue(r.message, r.message.contains("aarch64"))
        assertNull(FrpInstaller.inspectInstalled(ctx))
    }

    @Test fun archiveWithUnsafePathRejected() {
        val bytes = archive(listOf("../evil" to "x".toByteArray(), "${prefix}frpc" to elf(), "${prefix}LICENSE" to "lic".toByteArray()))
        val r = install(bytes)
        assertEquals(FrpInstaller.Status.FAILED, r.status)
        assertTrue(r.message.contains("路径"))
        assertFalse(java.io.File(ctx.filesDir.parentFile, "evil").exists())
    }

    @Test fun failedUpdatePreservesPreviousValidInstall() {
        val old = validArchive(license = "old license".toByteArray(), exe = elf().also { it[100] = 7 })
        assertEquals(FrpInstaller.Status.INSTALLED, install(old).status)
        val before = FrpInstaller.inspectInstalled(ctx)!!.sha256
        val bad = validArchive(exe = elf(0x3e))
        assertEquals(FrpInstaller.Status.FAILED, install(bad).status)
        val after = FrpInstaller.inspectInstalled(ctx)
        assertNotNull(after)
        assertEquals(before, after!!.sha256)
        assertEquals("old license", FrpInstaller.licenseFile(ctx).readText())
    }
}
