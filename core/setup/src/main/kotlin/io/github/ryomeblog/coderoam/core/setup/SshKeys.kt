package io.github.ryomeblog.coderoam.core.setup

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64

/** OpenSSH形式の公開鍵・ホスト鍵指紋の純粋関数。Android/SSHJに依存しない。 */
object SshKeys {
    private const val ED25519 = "ssh-ed25519"
    private val ED25519_LINE = Regex("^ssh-ed25519 [A-Za-z0-9+/]{68} [A-Za-z0-9._@-]{1,64}$")

    /** X.509 SubjectPublicKeyInfo の Ed25519 プレフィックス（RFC 8410）。 */
    private val ED25519_SPKI_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
    )

    /** 生の32バイトEd25519公開鍵から authorized_keys 1行を作る。 */
    fun ed25519AuthorizedKey(raw: ByteArray, comment: String): String {
        require(raw.size == 32) { "Ed25519公開鍵は32バイト" }
        require(Regex("^[A-Za-z0-9._@-]{1,64}$").matches(comment)) { "コメントに使えない文字があります" }
        val blob = ByteArrayOutputStream().apply {
            writeSshString(ED25519.toByteArray())
            writeSshString(raw)
        }.toByteArray()
        return "$ED25519 ${Base64.getEncoder().encodeToString(blob)} $comment"
    }

    /** JCAの `PublicKey.encoded`（X.509形式）から生32バイトを取り出す。 */
    fun ed25519RawFromX509(encoded: ByteArray): ByteArray {
        require(encoded.size == 44 && encoded.copyOfRange(0, 12).contentEquals(ED25519_SPKI_PREFIX)) {
            "Ed25519のX.509公開鍵ではありません"
        }
        return encoded.copyOfRange(12, 44)
    }

    /** 準備コマンドへ埋め込む前の厳格な形式検査。シェル特殊文字を含まないことも保証する。 */
    fun isValidEd25519AuthorizedKey(line: String): Boolean = ED25519_LINE.matches(line)

    /**
     * SSHワイヤ形式のホスト公開鍵blobから `ssh-keygen -lf` 互換の指紋を作る。
     * 形式: `SHA256:` + base64(パディングなし)
     */
    fun sha256Fingerprint(hostKeyBlob: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(hostKeyBlob)
        return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
    }

    /** 定数時間比較（指紋はタイミング攻撃対象ではないが、比較方法を統一する）。 */
    fun fingerprintMatches(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(expected.toByteArray(), actual.toByteArray())

    private fun ByteArrayOutputStream.writeSshString(bytes: ByteArray) {
        val n = bytes.size
        write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        write(bytes)
    }
}
