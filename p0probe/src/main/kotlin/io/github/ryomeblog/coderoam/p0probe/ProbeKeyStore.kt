package io.github.ryomeblog.coderoam.p0probe

import android.content.Context
import io.github.ryomeblog.coderoam.core.setup.SshKeys
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * P0専用の接続鍵保管。アプリ専用領域に保存し、バックアップ対象外。
 * 製品版（P1）では Android Keystore 鍵で暗号化する（DESIGN.md §8）。秘密鍵はログ・画面に出さない。
 */
class ProbeKeyStore(context: Context, profileId: String) {
    private val dir = File(context.noBackupFilesDir, "p0-keys/$profileId").apply { mkdirs() }
    private val priv = File(dir, "id_ed25519.pk8")
    private val pub = File(dir, "id_ed25519.x509")
    private val bc = BouncyCastleProvider()

    fun loadOrCreate(): KeyPair {
        if (priv.exists() && pub.exists()) {
            val kf = KeyFactory.getInstance("Ed25519", bc)
            return KeyPair(
                kf.generatePublic(X509EncodedKeySpec(pub.readBytes())),
                kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes())),
            )
        }
        val kp = KeyPairGenerator.getInstance("Ed25519", bc).generateKeyPair()
        pub.writeBytes(kp.public.encoded)
        priv.writeBytes(kp.private.encoded)
        priv.setReadable(false, false); priv.setReadable(true, true)
        return kp
    }

    fun authorizedKey(kp: KeyPair): String =
        SshKeys.ed25519AuthorizedKey(SshKeys.ed25519RawFromX509(kp.public.encoded), COMMENT)

    fun delete() {
        priv.delete(); pub.delete()
    }

    companion object {
        const val COMMENT = "coderoam-p0"
    }
}
