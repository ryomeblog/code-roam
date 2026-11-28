package io.github.ryomeblog.coderoam.core.storage

import io.github.ryomeblog.coderoam.core.setup.SshKeys
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * 接続先ごとの Ed25519 クライアント鍵。秘密鍵は SecretCipher で暗号化して保存し、画面・ログに出さない。
 * 保存先は noBackupFilesDir 配下（Auto Backup 対象外）。
 */
class ClientKeyStore(private val dir: File, private val cipher: SecretCipher) {
    private val bc = BouncyCastleProvider()

    @Synchronized
    fun loadOrCreate(profileId: String): KeyPair {
        require(Regex("^[a-z0-9_-]{1,32}$").matches(profileId))
        val pub = File(dir, "$profileId.pub")
        val priv = File(dir, "$profileId.key.enc")
        if (pub.exists() && priv.exists()) {
            val kf = KeyFactory.getInstance("Ed25519", bc)
            return KeyPair(
                kf.generatePublic(X509EncodedKeySpec(pub.readBytes())),
                kf.generatePrivate(PKCS8EncodedKeySpec(cipher.decrypt(priv.readBytes()))),
            )
        }
        dir.mkdirs()
        val kp = KeyPairGenerator.getInstance("Ed25519", bc).generateKeyPair()
        pub.writeBytes(kp.public.encoded)
        priv.writeBytes(cipher.encrypt(kp.private.encoded))
        return kp
    }

    fun authorizedKey(profileId: String): String =
        SshKeys.ed25519AuthorizedKey(SshKeys.ed25519RawFromX509(loadOrCreate(profileId).public.encoded), "coderoam-$profileId")

    @Synchronized
    fun delete(profileId: String) {
        File(dir, "$profileId.pub").delete()
        File(dir, "$profileId.key.enc").delete()
    }
}
