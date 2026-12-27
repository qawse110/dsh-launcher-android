package com.dsh.launcher.core

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** PEM 证书链与未加密私钥只存应用私有目录；错误信息不包含密钥内容。 */
object FrpCertStore {
    private const val MAX_BYTES = 256 * 1024
    data class CertStatus(
        val certPresent: Boolean = false,
        val keyPresent: Boolean = false,
        val certSummary: String? = null,
        val keySummary: String? = null,
    ) { val pairPresent: Boolean get() = certPresent && keyPresent }

    fun dir(ctx: Context): File = File(FrpPrefs.rootDir(ctx), "certs")
    fun certFile(ctx: Context): File = File(dir(ctx), "server.crt")
    fun keyFile(ctx: Context): File = File(dir(ctx), "server.key")

    fun status(ctx: Context): CertStatus {
        val c = certFile(ctx); val k = keyFile(ctx)
        val cs = if (c.isFile && c.length() in 1..MAX_BYTES.toLong()) runCatching { summarizeCert(c.readBytes()) }.getOrNull() else null
        val ks = if (k.isFile && k.length() in 1..MAX_BYTES.toLong()) keySummary(k.readBytes()) else null
        return CertStatus(cs != null, ks != null, cs, ks)
    }

    fun importCertificate(ctx: Context, bytes: ByteArray): Result<String> = runCatching {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) throw IllegalArgumentException("证书文件为空或超过 256 KiB")
        val summary = summarizeCert(bytes) ?: throw IllegalArgumentException("需要 PEM 证书链（-----BEGIN CERTIFICATE-----）")
        writeAtomic(certFile(ctx), bytes, executable = false)
        summary
    }

    fun importKey(ctx: Context, bytes: ByteArray): Result<String> = runCatching {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) throw IllegalArgumentException("私钥文件为空或超过 256 KiB")
        val summary = keySummary(bytes) ?: throw IllegalArgumentException("需要未加密 PEM 私钥（PRIVATE KEY / RSA PRIVATE KEY / EC PRIVATE KEY）")
        writeAtomic(keyFile(ctx), bytes, executable = false)
        summary
    }

    private fun summarizeCert(bytes: ByteArray): String? {
        val text = String(bytes, Charsets.US_ASCII)
        if (!text.contains("-----BEGIN CERTIFICATE-----")) return null
        val cf = CertificateFactory.getInstance("X.509")
        val list = cf.generateCertificates(ByteArrayInputStream(bytes)).toList()
        val leaf = list.firstOrNull() as? X509Certificate ?: return null
        val now = System.currentTimeMillis()
        if (leaf.notAfter.time < now) throw IllegalArgumentException("证书已过期（notAfter=" + format(leaf.notAfter) + "）")
        if (leaf.notBefore.time > now + 300_000L) throw IllegalArgumentException("证书尚未生效（notBefore=" + format(leaf.notBefore) + "）")
        val subject = leaf.subjectX500Principal.name
        val sans = runCatching { leaf.subjectAlternativeNames?.filter { it.firstOrNull() == 2 }?.mapNotNull { it.getOrNull(1) as? String }?.distinct() }.getOrNull().orEmpty()
        val d = if (sans.isNotEmpty()) " SAN=" + sans.joinToString(",") else ""
        return "已导入 " + list.size + " 张证书；有效期至 " + format(leaf.notAfter) + d + "；" + subject.take(120)
    }

    private fun keySummary(bytes: ByteArray): String? {
        if (bytes.size > MAX_BYTES) return null
        val text = String(bytes, Charsets.US_ASCII)
        if (text.contains("-----BEGIN ENCRYPTED PRIVATE KEY-----")) throw IllegalArgumentException("不支持带口令加密的私钥，请导出未加密 PEM 私钥")
        return when {
            text.contains("-----BEGIN PRIVATE KEY-----") -> "PKCS#8 未加密私钥"
            text.contains("-----BEGIN RSA PRIVATE KEY-----") -> "RSA 未加密私钥"
            text.contains("-----BEGIN EC PRIVATE KEY-----") -> "EC 未加密私钥"
            else -> null
        }
    }

    private fun format(d: Date): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d)

    private fun writeAtomic(dest: File, bytes: ByteArray, executable: Boolean) {
        val dir = dest.parentFile ?: error("无证书目录")
        if (!dir.isDirectory && !dir.mkdirs()) error("无法创建证书目录")
        val tmp = File(dir, dest.name + ".tmp")
        if (tmp.exists()) tmp.delete()
        FileOutputStream(tmp).use { out -> out.write(bytes); out.flush(); out.fd.sync() }
        tmp.setReadable(false, false); tmp.setReadable(true, true)
        tmp.setWritable(false, false); tmp.setWritable(true, true)
        tmp.setExecutable(false, false)
        if (dest.exists() && !dest.delete()) { tmp.delete(); error("无法替换原证书文件") }
        if (!tmp.renameTo(dest)) { tmp.delete(); error("无法保存证书文件") }
        dest.setReadable(false, false); dest.setReadable(true, true)
        dest.setWritable(false, false); dest.setWritable(true, true)
        dest.setExecutable(false, false)
    }

    fun clear(ctx: Context) {
        runCatching { certFile(ctx).delete() }
        runCatching { keyFile(ctx).delete() }
        runCatching { File(dir(ctx), "server.crt.tmp").delete() }
        runCatching { File(dir(ctx), "server.key.tmp").delete() }
    }
}
