package com.dsh.launcher.core

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Magpie 远程 PWA 的纯 JVM 证书逻辑：本机生成私有根 CA 与仅含 Tailscale IP SAN 的服务器证书。
 * 根私钥只进入 AndroidKeyStore AES-GCM 密文；此处不写文件、不记录密钥或证书文本。
 */
object MagpieRemoteTls {
    data class Identity(
        val caCert: X509Certificate,
        val caKey: PrivateKey,
        val leafCert: X509Certificate,
        val leafKey: PrivateKey,
        val ip: String,
    )

    private val random = SecureRandom()
    private const val CA_DAYS = 3650L
    private const val LEAF_DAYS = 397L
    private const val RENEW_BEFORE_MS = 7L * 24 * 60 * 60 * 1000

    fun issue(ip: String): Identity {
        require(isTailscaleIpv4(ip)) { "远程证书只允许 Tailscale IPv4" }
        val caKeys = newEcKeys()
        val caName = X500Name("CN=Magpie Remote CA " + randomHex(4))
        val now = System.currentTimeMillis()
        val caBuilder: JcaX509v3CertificateBuilder = JcaX509v3CertificateBuilder(
            caName, serial(), Date(now - TimeUnit.DAYS.toMillis(1)), Date(now + TimeUnit.DAYS.toMillis(CA_DAYS)), caName, caKeys.second,
        )
        caBuilder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
        caBuilder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))
        val caCert = JcaX509CertificateConverter().getCertificate(builderWithKeyId(caBuilder, caKeys.second).build(signer(caKeys.first)))
        val leaf = newLeaf(caCert, caKeys.first, ip)
        return Identity(caCert, caKeys.first, leaf.cert, leaf.key, ip)
    }

    fun renewLeaf(caCert: X509Certificate, caKey: PrivateKey, ip: String): Identity {
        val leaf = newLeaf(caCert, caKey, ip)
        return Identity(caCert, caKey, leaf.cert, leaf.key, ip)
    }

    private data class Leaf(val cert: X509Certificate, val key: PrivateKey)

    private fun newLeaf(caCert: X509Certificate, caKey: PrivateKey, ip: String): Leaf {
        val keys = newEcKeys()
        val now = System.currentTimeMillis()
        val builder: JcaX509v3CertificateBuilder = JcaX509v3CertificateBuilder(
            X500Name(caCert.subjectX500Principal.name), serial(), Date(now - TimeUnit.MINUTES.toMillis(5)),
            Date(now + TimeUnit.DAYS.toMillis(LEAF_DAYS)), X500Name("CN=Magpie Remote $ip"), keys.second,
        )
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
        builder.addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
        builder.addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.iPAddress, ip)))
        val cert = JcaX509CertificateConverter().getCertificate(builderWithKeyId(builder, keys.second).build(signer(caKey)))
        return Leaf(cert, keys.first)
    }

    private fun builderWithKeyId(builder: JcaX509v3CertificateBuilder, publicKey: java.security.PublicKey): JcaX509v3CertificateBuilder {
        builder.addExtension(Extension.subjectKeyIdentifier, false, org.bouncycastle.asn1.x509.SubjectKeyIdentifier(publicKey.encoded))
        return builder
    }

    private fun signer(key: PrivateKey) = JcaContentSignerBuilder("SHA256withECDSA").build(key)

    private fun newEcKeys(): Pair<PrivateKey, java.security.PublicKey> {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), random)
        val pair = gen.generateKeyPair()
        return pair.private to pair.public
    }

    private fun serial() = BigInteger(160, random).max(BigInteger.ONE)

    private fun randomHex(bytes: Int): String = ByteArray(bytes).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    fun isTailscaleIpv4(ip: String): Boolean = LanAccessPolicy.isTailscaleCgnat(ip)

    fun ipSans(cert: X509Certificate): List<String> = runCatching {
        cert.subjectAlternativeNames.orEmpty().mapNotNull { entry ->
            if (entry.firstOrNull() == GeneralName.iPAddress) entry.getOrNull(1) as? String else null
        }.distinct()
    }.getOrDefault(emptyList())

    /** 返回仍可用于当前 IP 的身份；CA 到期前 30 天或叶证书即将到期时只重建所需部分。 */
    fun usable(identity: Identity?, ip: String, now: Long = System.currentTimeMillis()): Identity? {
        val old = identity ?: return null
        if (old.caCert.notAfter.time <= now + TimeUnit.DAYS.toMillis(30)) return null
        if (!runCatching { old.caCert.publicKey.let { k -> old.caCert.verify(k) } }.isSuccess) return null
        if (old.leafCert.notAfter.time > now + RENEW_BEFORE_MS && ip in ipSans(old.leafCert)) {
            val signed = runCatching { old.leafCert.verify(old.caCert.publicKey) }.isSuccess
            if (signed) return old.copy(ip = ip)
        }
        return renewLeaf(old.caCert, old.caKey, ip)
    }

    fun sslContext(identity: Identity): SSLContext {
        val password = CharArray(24) { ('a' + random.nextInt(26)) }
        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry("magpie-remote", identity.leafKey, password, arrayOf(identity.leafCert, identity.caCert))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, password)
        password.fill('\u0000')
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(kmf.keyManagers, null, SecureRandom())
        return ctx
    }

    /** PEM 仅包含公开根证书，供 Bootstrap 明文只读页下载安装；不含任何私钥。 */
    fun caPem(cert: X509Certificate): String = "-----BEGIN CERTIFICATE-----\n" +
        android.util.Base64.encodeToString(cert.encoded, android.util.Base64.NO_WRAP).chunked(64).joinToString("\n") +
        "\n-----END CERTIFICATE-----\n"

    fun fingerprint(cert: X509Certificate): String = java.security.MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        .joinToString(":") { "%02X".format(it) }

    // ---- AndroidKeyStore 密文载荷；调用方只把密文写应用 noBackup 私有文件 ----

    private const val RECORD_MAGIC = 0x4d47544c // MGTL
    private const val RECORD_VERSION = 1

    fun encodeEncryptedPayload(identity: Identity): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(RECORD_MAGIC); out.writeInt(RECORD_VERSION); out.writeUTF(identity.ip)
            writeBlob(out, identity.caCert.encoded); writeBlob(out, identity.caKey.encoded)
            writeBlob(out, identity.leafCert.encoded); writeBlob(out, identity.leafKey.encoded)
        }
        return bytes.toByteArray()
    }

    fun decodePayload(raw: ByteArray): Identity? = runCatching {
        DataInputStream(ByteArrayInputStream(raw)).use { input ->
            if (input.readInt() != RECORD_MAGIC || input.readInt() != RECORD_VERSION) return null
            val ip = input.readUTF()
            if (!isTailscaleIpv4(ip)) return null
            val cf = CertificateFactory.getInstance("X.509")
            val ca = cf.generateCertificate(ByteArrayInputStream(readBlob(input))) as X509Certificate
            val caKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(readBlob(input)))
            val leaf = cf.generateCertificate(ByteArrayInputStream(readBlob(input))) as X509Certificate
            val leafKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(readBlob(input)))
            if (input.available() != 0) return null
            Identity(ca, caKey, leaf, leafKey, ip)
        }
    }.getOrNull()

    private fun writeBlob(out: DataOutputStream, value: ByteArray) { out.writeInt(value.size); out.write(value) }
    private fun readBlob(input: DataInputStream): ByteArray {
        val len = input.readInt()
        if (len !in 1..65536) throw IllegalArgumentException("invalid TLS record")
        return ByteArray(len).also { input.readFully(it) }
    }
}
