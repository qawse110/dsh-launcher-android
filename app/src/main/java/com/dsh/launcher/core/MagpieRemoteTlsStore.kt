package com.dsh.launcher.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 持久化 Magpie 远程 HTTPS 身份：整个 CA/叶私钥与证书载荷用 AndroidKeyStore AES-256-GCM 加密，
 * 只写 noBackupFilesDir。根 CA 跨密钥轮换、应用重启保持稳定；IP 变化只续签叶证书。
 */
object MagpieRemoteTlsStore {
    private const val ALIAS = "magpie_remote_tls_v1"
    private const val FILE = "magpie-remote-tls.bin"
    private const val AAD = "magpie-remote-tls-payload:v1"
    private const val KEYSPEC = "AndroidKeyStore"
    private const val STORE_VER: Byte = 1
    private const val MAX_FILE = 256 * 1024
    @Volatile private var cached: MagpieRemoteTls.Identity? = null
    @Volatile internal var testOverride: MagpieRemoteTls.Identity? = null

    private fun file(ctx: Context) = File(ctx.applicationContext.noBackupFilesDir, FILE)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSPEC).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSPEC)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).setRandomizedEncryptionRequired(true).build()
        )
        return gen.generateKey()
    }

    private fun encrypt(payload: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        val ct = cipher.doFinal(payload)
        return byteArrayOf(STORE_VER, iv.size.toByte()) + iv + ct
    }

    private fun decrypt(raw: ByteArray): ByteArray? {
        if (raw.size !in 34..MAX_FILE || raw[0] != STORE_VER) return null
        val ivLen = raw[1].toInt() and 0xff
        if (ivLen !in 12..16 || raw.size <= 2 + ivLen) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, raw.copyOfRange(2, 2 + ivLen)))
        cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(raw.copyOfRange(2 + ivLen, raw.size))
    }

    private fun save(ctx: Context, identity: MagpieRemoteTls.Identity) {
        val encrypted = encrypt(MagpieRemoteTls.encodeEncryptedPayload(identity))
        check(encrypted.size <= MAX_FILE) { "远程 TLS 密文过大" }
        val dir = ctx.applicationContext.noBackupFilesDir.apply { mkdirs() }
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeBytes(encrypted)
        runCatching { tmp.setReadable(false, false); tmp.setReadable(true, true); tmp.setWritable(false, false); tmp.setWritable(true, true) }
        val dest = file(ctx)
        if (dest.exists() && !dest.delete()) { tmp.delete(); throw IllegalStateException("无法替换远程 TLS 身份") }
        if (!tmp.renameTo(dest)) { tmp.delete(); throw IllegalStateException("无法保存远程 TLS 身份") }
        cached = identity
    }

    /** 后台线程调用；AndroidKeyStore 不可用/密文损坏时生成新的本地根 CA，避免阻断远程功能。 */
    @Synchronized
    fun getOrCreate(ctx: Context, ip: String): MagpieRemoteTls.Identity {
        testOverride?.let { return it }
        val app = ctx.applicationContext
        cached?.let { old ->
            MagpieRemoteTls.usable(old, ip)?.let { fresh ->
                if (fresh !== old) runCatching { save(app, fresh) }
                return fresh
            }
        }
        val stored = if (file(app).isFile) runCatching {
            val raw = file(app).readBytes()
            if (raw.size > MAX_FILE) null else decrypt(raw)?.let { MagpieRemoteTls.decodePayload(it) }
        }.getOrNull() else null
        val next = MagpieRemoteTls.usable(stored, ip) ?: MagpieRemoteTls.issue(ip)
        save(app, next)
        return next
    }

    internal fun resetForTest() { cached = null; testOverride = null }
}
