package com.konglong.kbot.shell.adb

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.konglong.kbot.shell.proto.AdbPublicKeyCodec
import com.konglong.kbot.shell.proto.SelfSignedCert
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.ZonedDateTime
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** 这台手机在 adbd 眼里的身份：RSA 密钥对 + 自签证书。 */
class AdbIdentity(val keyPair: KeyPair, val certificate: X509Certificate) {
    /** 配对时交给设备的公钥行。 */
    val publicKeyLine: ByteArray by lazy {
        AdbPublicKeyCodec.line(keyPair.public as RSAPublicKey, "kbot@${Build.MODEL.replace(' ', '_')}")
    }
}

/**
 * 身份落在应用私有目录。私钥用 Android Keystore 里的 AES-GCM 密钥加密后再写盘，
 * 所以文件被拷走也解不开；任何内容都不进日志。
 */
class IdentityStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "kbot_shell").apply { mkdirs() }
    private val keyFile = File(dir, "identity.key")
    private val certFile = File(dir, "identity.crt")
    private val pairedFile = File(dir, "paired")

    @Synchronized
    fun loadOrCreate(): AdbIdentity {
        load()?.let { return it }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val cert = SelfSignedCert.create(
            kp, "kbot", ZonedDateTime.now().minusDays(1), ZonedDateTime.now().plusYears(30),
            BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE),
        )
        // Keystore 的 GCM 密钥必须由它自己生成 IV
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrapKey()) }
        keyFile.writeBytes(cipher.iv + cipher.doFinal(kp.private.encoded))
        certFile.writeBytes(cert.encoded)
        return AdbIdentity(kp, cert)
    }

    private fun load(): AdbIdentity? {
        if (!keyFile.exists() || !certFile.exists()) return null
        return try {
            val raw = keyFile.readBytes()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, raw.copyOf(12)))
            }
            val priv = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(cipher.doFinal(raw, 12, raw.size - 12)))
            val cert = CertificateFactory.getInstance("X509").generateCertificate(certFile.inputStream()) as X509Certificate
            AdbIdentity(KeyPair(cert.publicKey, priv), cert)
        } catch (e: Exception) {
            // Keystore 密钥丢了（比如恢复了备份）或文件损坏：旧配对作废，重新生成
            forget()
            null
        }
    }

    var paired: Boolean
        get() = pairedFile.exists()
        set(v) {
            if (v) pairedFile.writeText("1") else pairedFile.delete()
        }

    /** 删掉身份和配对记录。 */
    @Synchronized
    fun forget() {
        keyFile.delete(); certFile.delete(); pairedFile.delete()
    }

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ALIAS = "kbot.shell.identity.wrap"
    }
}
