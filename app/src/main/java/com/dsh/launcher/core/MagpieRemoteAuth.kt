package com.dsh.launcher.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Magpie 配置网页专属远程凭据：43字符 URL-safe Base64 随机 key，符合官方允许字符集/长度。
 * 只以 AndroidKeyStore AES-256-GCM 密文保存于 noBackupFilesDir；不存明文 prefs、不进日志/Intent。
 */
object MagpieRemoteAuth {
    private const val ALIAS = "magpie_remote_web_key_v1"
    private const val FILE = "magpie-remote-key.bin"
    private const val AAD = "magpie-remote-web-key:v1"
    private const val KEYSPEC = "AndroidKeyStore"
    private const val STORE_VER: Byte = 1
    private val KEY_RE = Regex("^[A-Za-z0-9_-]{43}$")
    private val random = SecureRandom()

    private fun keyFile(ctx: Context) = File(ctx.applicationContext.noBackupFilesDir, FILE)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSPEC).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSPEC)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return gen.generateKey()
    }

    private fun newKey(): String {
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun encrypt(value: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return byteArrayOf(STORE_VER, iv.size.toByte()) + iv + ct
    }

    /** 仅 JVM fake 测试绕过 AndroidKeyStore；生产恒为 null，绝不在真机使用内存替代。 */
    @Volatile internal var testOverride: String? = null

    @Synchronized
    fun getOrCreate(ctx: Context): String {
        testOverride?.let { return it }
        val file = keyFile(ctx)
        if (file.isFile) {
            try {
                val raw = file.readBytes()
                if (raw.size > 34 && raw[0] == STORE_VER) {
                    val ivLen = raw[1].toInt() and 0xff
                    if (ivLen in 12..16 && raw.size > 2 + ivLen) {
                        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, raw.copyOfRange(2, 2 + ivLen)))
                        cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
                        val key = String(cipher.doFinal(raw.copyOfRange(2 + ivLen, raw.size)), Charsets.UTF_8)
                        if (KEY_RE.matches(key)) return key
                    }
                }
                throw IllegalStateException("invalid key store record")
            } catch (t: Throwable) {
                if (t is java.security.KeyStoreException || t is java.security.UnrecoverableKeyException || t is javax.crypto.AEADBadTagException) {
                    throw IllegalStateException("Magpie 远程密钥无法解密；请重置远程密钥后重试", t)
                }
                // 无有效旧记录/旧格式：只在明确不存在时重建，损坏密文不可静默覆盖旧会话。
                if (file.length() > 0) throw IllegalStateException("Magpie 远程密钥记录损坏；请重置远程密钥后重试", t)
            }
        }
        val key = newKey()
        store(ctx, key)
        return key
    }

    private fun store(ctx: Context, key: String) {
        val encrypted = encrypt(key)
        val dir = ctx.applicationContext.noBackupFilesDir.apply { mkdirs() }
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeBytes(encrypted)
        runCatching { tmp.setReadable(false, false); tmp.setReadable(true, true); tmp.setWritable(false, false); tmp.setWritable(true, true) }
        if (keyFile(ctx).exists()) keyFile(ctx).delete()
        if (!tmp.renameTo(keyFile(ctx))) { tmp.delete(); throw IllegalStateException("无法保存 Magpie 远程密钥") }
    }

    @Synchronized
    fun reset(ctx: Context): String {
        val key = newKey()
        store(ctx, key)
        return key
    }

    internal fun isWellFormed(key: String): Boolean = KEY_RE.matches(key)
}
